package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Exact 4-point projective homography warper with Gaussian elimination solver
 * and bilinear interpolation.
 */
object PerspectiveWarper {

    fun warp(src: ImageBuffer, quad: CropQuad): ImageBuffer {
        val norm = quad.clamped().ordered()
        if (norm.isFull()) return src

        val sw = src.width
        val sh = src.height
        val maxSX = (sw - 1).toDouble()
        val maxSY = (sh - 1).toDouble()

        val tlX = norm.topLeft.x * maxSX
        val tlY = norm.topLeft.y * maxSY
        val trX = norm.topRight.x * maxSX
        val trY = norm.topRight.y * maxSY
        val brX = norm.bottomRight.x * maxSX
        val brY = norm.bottomRight.y * maxSY
        val blX = norm.bottomLeft.x * maxSX
        val blY = norm.bottomLeft.y * maxSY

        val widthTop = hypot(trX - tlX, trY - tlY)
        val widthBot = hypot(brX - blX, brY - blY)
        val heightLeft = hypot(blX - tlX, blY - tlY)
        val heightRight = hypot(brX - trX, brY - trY)

        val maxSide = max(sw, sh)
        val outW = max(widthTop, widthBot).roundToInt().coerceIn(64, maxSide)
        val outH = max(heightLeft, heightRight).roundToInt().coerceIn(64, maxSide)

        // Inverse homography: destination rectangle -> source quadrilateral
        val dstPts = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf((outW - 1).toDouble(), 0.0),
            doubleArrayOf((outW - 1).toDouble(), (outH - 1).toDouble()),
            doubleArrayOf(0.0, (outH - 1).toDouble())
        )
        val srcPts = arrayOf(
            doubleArrayOf(tlX, tlY),
            doubleArrayOf(trX, trY),
            doubleArrayOf(brX, brY),
            doubleArrayOf(blX, blY)
        )

        val h = solveHomography(dstPts, srcPts) ?: return src
        val h00 = h[0]
        val h01 = h[1]
        val h02 = h[2]
        val h10 = h[3]
        val h11 = h[4]
        val h12 = h[5]
        val h20 = h[6]
        val h21 = h[7]

        val out = IntArray(outW * outH)
        val sPix = src.pixels
        val fill = ImageOps.estimatePaperFillColor(src)

        for (y in 0 until outH) {
            val dy = y.toDouble()
            val rowOffset = y * outW
            val xNumBase = h01 * dy + h02
            val yNumBase = h11 * dy + h12
            val wBase = h21 * dy + 1.0
            for (x in 0 until outW) {
                val dx = x.toDouble()
                val denom = h20 * dx + wBase
                if (abs(denom) < 1e-8) {
                    out[rowOffset + x] = fill
                    continue
                }
                val sx = ((h00 * dx + xNumBase) / denom).toFloat()
                val sy = ((h10 * dx + yNumBase) / denom).toFloat()
                out[rowOffset + x] = if (sx < 0f || sx > sw - 1f || sy < 0f || sy > sh - 1f) {
                    fill
                } else {
                    ImageOps.sampleBilinear(sPix, sw, sh, sx, sy)
                }
            }
        }
        return ImageBuffer(outW, outH, out)
    }

    /**
     * Applies an unclamped 2D rectification homography (mapping output rectangle back to
     * [rectifyQuad] in post-crop coordinates) using edge-clamped bilinear sampling so local
     * shadows blend seamlessly with zero corner wedges or clipped edge characters.
     */
    fun warpRectify(src: ImageBuffer, rectifyQuad: CropQuad): ImageBuffer {
        val sw = src.width
        val sh = src.height
        val maxSX = (sw - 1).toDouble()
        val maxSY = (sh - 1).toDouble()

        val dstPts = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf(maxSX, 0.0),
            doubleArrayOf(maxSX, maxSY),
            doubleArrayOf(0.0, maxSY)
        )
        // Intentionally do NOT call clamped() or ordered() on rectifyQuad
        val srcPts = arrayOf(
            doubleArrayOf(rectifyQuad.topLeft.x * maxSX, rectifyQuad.topLeft.y * maxSY),
            doubleArrayOf(rectifyQuad.topRight.x * maxSX, rectifyQuad.topRight.y * maxSY),
            doubleArrayOf(rectifyQuad.bottomRight.x * maxSX, rectifyQuad.bottomRight.y * maxSY),
            doubleArrayOf(rectifyQuad.bottomLeft.x * maxSX, rectifyQuad.bottomLeft.y * maxSY)
        )

        val h = solveHomography(dstPts, srcPts) ?: return src
        val h00 = h[0]
        val h01 = h[1]
        val h02 = h[2]
        val h10 = h[3]
        val h11 = h[4]
        val h12 = h[5]
        val h20 = h[6]
        val h21 = h[7]

        val out = IntArray(sw * sh)
        val sPix = src.pixels
        val clampX = (sw - 1).toFloat()
        val clampY = (sh - 1).toFloat()
        val fill = ImageOps.estimatePaperFillColor(src)

        for (y in 0 until sh) {
            val dy = y.toDouble()
            val rowOffset = y * sw
            val xNumBase = h01 * dy + h02
            val yNumBase = h11 * dy + h12
            val wBase = h21 * dy + 1.0
            for (x in 0 until sw) {
                val dx = x.toDouble()
                val denom = h20 * dx + wBase
                if (abs(denom) < 1e-8) {
                    out[rowOffset + x] = fill
                    continue
                }
                val sx = ((h00 * dx + xNumBase) / denom).toFloat()
                val sy = ((h10 * dx + yNumBase) / denom).toFloat()
                out[rowOffset + x] = if (sx < 0f || sx > clampX || sy < 0f || sy > clampY) {
                    fill
                } else {
                    ImageOps.sampleBilinear(sPix, sw, sh, sx, sy)
                }
            }
        }
        return ImageBuffer(sw, sh, out)
    }

    /**
     * Solves for 3x3 homography matrix (normalized with h22 = 1) mapping
     * each `from[i]` -> `to[i]` using Gaussian elimination with partial pivoting.
     */
    fun solveHomography(from: Array<DoubleArray>, to: Array<DoubleArray>): DoubleArray? {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = from[i][0]
            val y = from[i][1]
            val u = to[i][0]
            val v = to[i][1]

            val r0 = i * 2
            a[r0][0] = x
            a[r0][1] = y
            a[r0][2] = 1.0
            a[r0][3] = 0.0
            a[r0][4] = 0.0
            a[r0][5] = 0.0
            a[r0][6] = -u * x
            a[r0][7] = -u * y
            a[r0][8] = u

            val r1 = r0 + 1
            a[r1][0] = 0.0
            a[r1][1] = 0.0
            a[r1][2] = 0.0
            a[r1][3] = x
            a[r1][4] = y
            a[r1][5] = 1.0
            a[r1][6] = -v * x
            a[r1][7] = -v * y
            a[r1][8] = v
        }

        // Forward elimination with partial pivoting
        for (col in 0 until 8) {
            var pivotRow = col
            var maxAbs = abs(a[col][col])
            for (row in col + 1 until 8) {
                val cur = abs(a[row][col])
                if (cur > maxAbs) {
                    maxAbs = cur
                    pivotRow = row
                }
            }
            if (maxAbs < 1e-10) return null

            if (pivotRow != col) {
                val tmp = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmp
            }

            val pivot = a[col][col]
            for (j in col..8) a[col][j] /= pivot

            for (row in 0 until 8) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor != 0.0) {
                    for (j in col..8) {
                        a[row][j] -= factor * a[col][j]
                    }
                }
            }
        }

        return DoubleArray(8) { a[it][8] }
    }
}

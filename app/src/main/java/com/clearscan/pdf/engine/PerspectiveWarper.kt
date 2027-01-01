package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Exact 4-point projective homography warper with Gaussian elimination solver,
 * bilinear interpolation, Zhang & He (2007) 3D planar aspect recovery, document
 * aspect normalization, and residual outer-desk border trimming.
 */
object PerspectiveWarper {

    /**
     * Computes target output dimensions from source size and normalized [quad],
     * applying Zhang & He 3D planar aspect recovery for oblique trapezoids and
     * optional [DocumentAspect] proportion normalization.
     */
    fun computeOutputDimensions(
        sw: Int,
        sh: Int,
        quad: CropQuad,
        documentAspect: DocumentAspect = DocumentAspect.ORIGINAL,
        maxOutDim: Int = 0
    ): Pair<Int, Int> {
        val norm = quad.clamped().ordered()
        val maxSX = max(1.0, (sw - 1).toDouble())
        val maxSY = max(1.0, (sh - 1).toDouble())

        val tl = doubleArrayOf(norm.topLeft.x * maxSX, norm.topLeft.y * maxSY)
        val tr = doubleArrayOf(norm.topRight.x * maxSX, norm.topRight.y * maxSY)
        val br = doubleArrayOf(norm.bottomRight.x * maxSX, norm.bottomRight.y * maxSY)
        val bl = doubleArrayOf(norm.bottomLeft.x * maxSX, norm.bottomLeft.y * maxSY)

        val widthTop = hypot(tr[0] - tl[0], tr[1] - tl[1])
        val widthBot = hypot(br[0] - bl[0], br[1] - bl[1])
        val heightLeft = hypot(bl[0] - tl[0], bl[1] - tl[1])
        val heightRight = hypot(br[0] - tr[0], br[1] - tr[1])

        val baseW = if (norm.isFull()) sw.toDouble().coerceAtLeast(64.0) else max(widthTop, widthBot).coerceAtLeast(64.0)
        val baseH = if (norm.isFull()) sh.toDouble().coerceAtLeast(64.0) else max(heightLeft, heightRight).coerceAtLeast(64.0)
        var outW = baseW
        var outH = baseH

        if (!norm.isFull()) {
            val zhangRatio = estimateZhangHeWidthOverHeight(tl, tr, br, bl, sw.toDouble(), sh.toDouble())
            if (zhangRatio != null) {
                val longSide = max(baseW, baseH)
                if (zhangRatio >= 1.0) {
                    outW = longSide
                    outH = (longSide / zhangRatio).coerceAtLeast(64.0)
                } else {
                    outH = longSide
                    outW = (longSide * zhangRatio).coerceAtLeast(64.0)
                }
            }
        }

        when (documentAspect) {
            DocumentAspect.ORIGINAL -> Unit
            DocumentAspect.A4, DocumentAspect.FOLIO -> {
                val r = documentAspect.portraitRatio.toDouble()
                if (outH >= outW) {
                    outH = outW * r
                } else {
                    outW = outH * r
                }
            }
            DocumentAspect.AUTO_DOCUMENT -> {
                val longOverShort = max(outW, outH) / max(1.0, min(outW, outH))
                if (longOverShort in 1.06..1.37) {
                    val target = DocumentAspect.A4.portraitRatio.toDouble()
                    if (outH >= outW) {
                        outH = outW * target
                    } else {
                        outW = outH * target
                    }
                }
            }
        }

        val limit = if (maxOutDim > 0) maxOutDim.toDouble() else max(sw.toDouble(), sh.toDouble()) * 1.25
        val longest = max(outW, outH)
        if (longest > limit) {
            val r = limit / longest
            outW *= r
            outH *= r
        }
        return outW.roundToInt().coerceAtLeast(64) to outH.roundToInt().coerceAtLeast(64)
    }

    /**
     * Zhang & He (2007) closed-form aspect ratio estimator for a photographed rectangle.
     * Returns width / height when perspective foreshortening is significant and well-conditioned.
     */
    private fun estimateZhangHeWidthOverHeight(
        tl: DoubleArray,
        tr: DoubleArray,
        br: DoubleArray,
        bl: DoubleArray,
        sw: Double,
        sh: Double
    ): Double? {
        val cx = sw * 0.5
        val cy = sh * 0.5
        val m1x = tl[0] - cx; val m1y = tl[1] - cy
        val m2x = tr[0] - cx; val m2y = tr[1] - cy
        val m3x = bl[0] - cx; val m3y = bl[1] - cy
        val m4x = br[0] - cx; val m4y = br[1] - cy

        fun det3(
            ax: Double, ay: Double, az: Double,
            bx: Double, by: Double, bz: Double,
            dx: Double, dy: Double, dz: Double
        ): Double = ax * (by * dz - bz * dy) - ay * (bx * dz - bz * dx) + az * (bx * dy - by * dx)

        val d = det3(m2x, m2y, 1.0, m3x, m3y, 1.0, m4x, m4y, 1.0)
        if (abs(d) < 1e-6) return null
        val k2 = det3(m1x, m1y, 1.0, m3x, m3y, 1.0, m4x, m4y, 1.0) / d
        val k3 = det3(m2x, m2y, 1.0, m1x, m1y, 1.0, m4x, m4y, 1.0) / d
        if (!k2.isFinite() || !k3.isFinite()) return null
        if (abs(k2 - 1.0) <= 0.02 && abs(k3 - 1.0) <= 0.02) return null

        val denom = (k2 - 1.0) * (k3 - 1.0)
        val n2x = k2 * m2x - m1x
        val n2y = k2 * m2y - m1y
        val n3x = k3 * m3x - m1x
        val n3y = k3 * m3y - m1y
        val f2 = if (abs(denom) > 1e-4) -(n2x * n3x + n2y * n3y) / denom else Double.NaN
        val maxDim = max(sw, sh)
        val f = if (f2.isFinite() && f2 > 0.0 && sqrt(f2) in (0.45 * maxDim)..(3.0 * maxDim)) {
            sqrt(f2)
        } else {
            0.85 * maxDim
        }

        val w3d = sqrt(n2x * n2x + n2y * n2y + (k2 - 1.0) * (k2 - 1.0) * f * f)
        val h3d = sqrt(n3x * n3x + n3y * n3y + (k3 - 1.0) * (k3 - 1.0) * f * f)
        if (!w3d.isFinite() || !h3d.isFinite() || w3d <= 1.0 || h3d <= 1.0) return null
        return (w3d / h3d).coerceIn(0.45, 2.25)
    }

    /**
     * Detects and trims thin non-paper outer strips (e.g. residual wooden desk slivers
     * left by ML Kit / scanner auto-crop) up to 9% inward per edge.
     */
    fun detectResidualBorderCrop(src: ImageBuffer): CropQuad {
        val small = ImageOps.downsample(src, 300)
        val w = small.width
        val h = small.height
        if (w < 40 || h < 40) return CropQuad.FULL

        val histR = IntArray(256)
        val histG = IntArray(256)
        val histB = IntArray(256)
        val x0 = (w * 0.20f).toInt()
        val x1 = (w * 0.80f).toInt().coerceAtLeast(x0 + 1)
        val y0 = (h * 0.20f).toInt()
        val y1 = (h * 0.80f).toInt().coerceAtLeast(y0 + 1)
        var cnt = 0
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                val c = small.pixels[row + x]
                histR[(c ushr 16) and 0xFF]++
                histG[(c ushr 8) and 0xFF]++
                histB[c and 0xFF]++
                cnt++
            }
        }
        val pR = ImageOps.histogramPercentile(histR, cnt, 0.85f).toFloat()
        val pG = ImageOps.histogramPercentile(histG, cnt, 0.85f).toFloat()
        val pB = ImageOps.histogramPercentile(histB, cnt, 0.85f).toFloat()
        val paperLum = 0.299f * pR + 0.587f * pG + 0.114f * pB
        if (paperLum < 120f) return CropQuad.FULL

        fun isNonPaper(c: Int): Boolean {
            val r = ((c ushr 16) and 0xFF).toFloat()
            val g = ((c ushr 8) and 0xFF).toFloat()
            val b = (c and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val diff = abs(r - pR) + abs(g - pG) + abs(b - pB)
            return lum < paperLum - 40f || diff > 95f
        }

        val maxTrimX = (w * 0.09f).toInt().coerceAtLeast(2)
        val maxTrimY = (h * 0.09f).toInt().coerceAtLeast(2)
        val sxStart = (w * 0.15f).toInt()
        val sxEnd = (w * 0.85f).toInt().coerceAtLeast(sxStart + 1)
        val syStart = (h * 0.15f).toInt()
        val syEnd = (h * 0.85f).toInt().coerceAtLeast(syStart + 1)

        var topPx = 0
        for (y in 0 until maxTrimY) {
            var bad = 0
            val row = y * w
            for (x in sxStart until sxEnd) if (isNonPaper(small.pixels[row + x])) bad++
            if (bad.toFloat() / (sxEnd - sxStart) >= 0.42f) topPx++ else break
        }
        var botPx = 0
        for (y in h - 1 downTo h - maxTrimY) {
            var bad = 0
            val row = y * w
            for (x in sxStart until sxEnd) if (isNonPaper(small.pixels[row + x])) bad++
            if (bad.toFloat() / (sxEnd - sxStart) >= 0.42f) botPx++ else break
        }
        var leftPx = 0
        for (x in 0 until maxTrimX) {
            var bad = 0
            for (y in syStart until syEnd) if (isNonPaper(small.pixels[y * w + x])) bad++
            if (bad.toFloat() / (syEnd - syStart) >= 0.42f) leftPx++ else break
        }
        var rightPx = 0
        for (x in w - 1 downTo w - maxTrimX) {
            var bad = 0
            for (y in syStart until syEnd) if (isNonPaper(small.pixels[y * w + x])) bad++
            if (bad.toFloat() / (syEnd - syStart) >= 0.42f) rightPx++ else break
        }

        val minX = max(2, (w * 0.012f).roundToInt())
        val minY = max(2, (h * 0.012f).roundToInt())
        val l = if (leftPx >= minX) ((leftPx + 1).toFloat() / (w - 1f)) else 0f
        val r = if (rightPx >= minX) (1f - (rightPx + 1).toFloat() / (w - 1f)) else 1f
        val t = if (topPx >= minY) ((topPx + 1).toFloat() / (h - 1f)) else 0f
        val b = if (botPx >= minY) (1f - (botPx + 1).toFloat() / (h - 1f)) else 1f
        if (l == 0f && r == 1f && t == 0f && b == 1f) return CropQuad.FULL
        return CropQuad(PointF2D(l, t), PointF2D(r, t), PointF2D(r, b), PointF2D(l, b)).clamped()
    }

    fun warp(
        src: ImageBuffer,
        quad: CropQuad,
        documentAspect: DocumentAspect = DocumentAspect.ORIGINAL
    ): ImageBuffer {
        val norm = quad.clamped().ordered()
        if (norm.isFull() && documentAspect == DocumentAspect.ORIGINAL) return src

        val sw = src.width
        val sh = src.height
        val maxSX = (sw - 1).toDouble()
        val maxSY = (sh - 1).toDouble()

        val (outW, outH) = computeOutputDimensions(sw, sh, norm, documentAspect, maxOutDim = 0)
        if (norm.isFull() && outW == sw && outH == sh) return src

        val sPix = src.pixels
        if (norm.isFull()) {
            val out = IntArray(outW * outH)
            val xs = if (outW > 1) (sw - 1).toFloat() / (outW - 1).toFloat() else 0f
            val ys = if (outH > 1) (sh - 1).toFloat() / (outH - 1).toFloat() else 0f
            for (y in 0 until outH) {
                val sy = y * ys
                val row = y * outW
                for (x in 0 until outW) {
                    out[row + x] = ImageOps.sampleBilinear(sPix, sw, sh, x * xs, sy)
                }
            }
            return ImageBuffer(outW, outH, out)
        }

        val tlX = norm.topLeft.x * maxSX
        val tlY = norm.topLeft.y * maxSY
        val trX = norm.topRight.x * maxSX
        val trY = norm.topRight.y * maxSY
        val brX = norm.bottomRight.x * maxSX
        val brY = norm.bottomRight.y * maxSY
        val blX = norm.bottomLeft.x * maxSX
        val blY = norm.bottomLeft.y * maxSY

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

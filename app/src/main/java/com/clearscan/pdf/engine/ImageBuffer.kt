package com.clearscan.pdf.engine

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class ImageBuffer(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive: ${width}x${height}" }
        require(pixels.size == width * height) {
            "Pixel buffer size ${pixels.size} does not match ${width}x${height}"
        }
    }

    fun copy(): ImageBuffer = ImageBuffer(width, height, pixels.copyOf())

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageBuffer) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + pixels.contentHashCode()
        return result
    }
}

data class PointF2D(val x: Float, val y: Float)

data class CropQuad(
    val topLeft: PointF2D,
    val topRight: PointF2D,
    val bottomRight: PointF2D,
    val bottomLeft: PointF2D
) {
    fun isFull(eps: Float = 0.005f): Boolean {
        return topLeft.x <= eps && topLeft.y <= eps &&
            topRight.x >= 1f - eps && topRight.y <= eps &&
            bottomRight.x >= 1f - eps && bottomRight.y >= 1f - eps &&
            bottomLeft.x <= eps && bottomLeft.y >= 1f - eps
    }

    fun clamped(): CropQuad {
        fun Float.safeUnit(def: Float): Float = if (isFinite()) coerceIn(0f, 1f) else def
        return CropQuad(
            topLeft = PointF2D(topLeft.x.safeUnit(0f), topLeft.y.safeUnit(0f)),
            topRight = PointF2D(topRight.x.safeUnit(1f), topRight.y.safeUnit(0f)),
            bottomRight = PointF2D(bottomRight.x.safeUnit(1f), bottomRight.y.safeUnit(1f)),
            bottomLeft = PointF2D(bottomLeft.x.safeUnit(0f), bottomLeft.y.safeUnit(1f))
        )
    }

    fun ordered(): CropQuad {
        val pts = listOf(topLeft, topRight, bottomRight, bottomLeft)
        val sortedBySum = pts.sortedBy { it.x + it.y }
        val tl = sortedBySum.first()
        val br = sortedBySum.last()
        val remaining = sortedBySum.subList(1, 3)
        val tr = if (remaining[0].x - remaining[0].y >= remaining[1].x - remaining[1].y) {
            remaining[0]
        } else {
            remaining[1]
        }
        val bl = if (tr === remaining[0]) remaining[1] else remaining[0]
        return CropQuad(tl, tr, br, bl)
    }

    fun asList(): List<PointF2D> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /**
     * Translates both endpoints of the specified edge ([edgeIndex]: 0=top, 1=right,
     * 2=bottom, 3=left) by ([dx], [dy]), clamping cleanly into [0f, 1f].
     */
    fun moveEdgeMidpoint(edgeIndex: Int, dx: Float, dy: Float): CropQuad = when (edgeIndex) {
        0 -> copy(
            topLeft = PointF2D((topLeft.x + dx).coerceIn(0f, 1f), (topLeft.y + dy).coerceIn(0f, 1f)),
            topRight = PointF2D((topRight.x + dx).coerceIn(0f, 1f), (topRight.y + dy).coerceIn(0f, 1f))
        )
        1 -> copy(
            topRight = PointF2D((topRight.x + dx).coerceIn(0f, 1f), (topRight.y + dy).coerceIn(0f, 1f)),
            bottomRight = PointF2D((bottomRight.x + dx).coerceIn(0f, 1f), (bottomRight.y + dy).coerceIn(0f, 1f))
        )
        2 -> copy(
            bottomRight = PointF2D((bottomRight.x + dx).coerceIn(0f, 1f), (bottomRight.y + dy).coerceIn(0f, 1f)),
            bottomLeft = PointF2D((bottomLeft.x + dx).coerceIn(0f, 1f), (bottomLeft.y + dy).coerceIn(0f, 1f))
        )
        3 -> copy(
            bottomLeft = PointF2D((bottomLeft.x + dx).coerceIn(0f, 1f), (bottomLeft.y + dy).coerceIn(0f, 1f)),
            topLeft = PointF2D((topLeft.x + dx).coerceIn(0f, 1f), (topLeft.y + dy).coerceIn(0f, 1f))
        )
        else -> this
    }

    /**
     * Rotates all 4 normalized corners clockwise by a multiple of 90° and re-orders them
     * canonically so crop coordinates remain aligned with an auto-rotated image.
     */
    fun rotated90Cw(degrees: Int): CropQuad {
        val norm = ((degrees % 360) + 360) % 360
        fun rot(p: PointF2D): PointF2D = when (norm) {
            90 -> PointF2D(1f - p.y, p.x)
            180 -> PointF2D(1f - p.x, 1f - p.y)
            270 -> PointF2D(p.y, 1f - p.x)
            else -> p
        }
        return if (norm == 0) this else CropQuad(
            topLeft = rot(topLeft),
            topRight = rot(topRight),
            bottomRight = rot(bottomRight),
            bottomLeft = rot(bottomLeft)
        ).clamped().ordered()
    }

    companion object {
        val FULL = CropQuad(
            topLeft = PointF2D(0f, 0f),
            topRight = PointF2D(1f, 0f),
            bottomRight = PointF2D(1f, 1f),
            bottomLeft = PointF2D(0f, 1f)
        )
    }
}

object ImageOps {

    fun downsample(src: ImageBuffer, maxDim: Int): ImageBuffer {
        val curMax = max(src.width, src.height)
        if (curMax <= maxDim || maxDim <= 0) return src
        val scale = maxDim.toFloat() / curMax.toFloat()
        val dstW = max(1, (src.width * scale).roundToInt())
        val dstH = max(1, (src.height * scale).roundToInt())
        val dst = IntArray(dstW * dstH)

        val xRatio = src.width.toFloat() / dstW.toFloat()
        val yRatio = src.height.toFloat() / dstH.toFloat()

        for (y in 0 until dstH) {
            val sy0 = (y * yRatio).toInt().coerceIn(0, src.height - 1)
            val sy1 = max(sy0 + 1, ((y + 1) * yRatio).toInt()).coerceAtMost(src.height)
            val rowOffset = y * dstW
            for (x in 0 until dstW) {
                val sx0 = (x * xRatio).toInt().coerceIn(0, src.width - 1)
                val sx1 = max(sx0 + 1, ((x + 1) * xRatio).toInt()).coerceAtMost(src.width)
                var sumR = 0
                var sumG = 0
                var sumB = 0
                var count = 0
                for (sy in sy0 until sy1) {
                    val sRow = sy * src.width
                    for (sx in sx0 until sx1) {
                        val c = src.pixels[sRow + sx]
                        sumR += (c ushr 16) and 0xFF
                        sumG += (c ushr 8) and 0xFF
                        sumB += c and 0xFF
                        count++
                    }
                }
                val r = sumR / count
                val g = sumG / count
                val b = sumB / count
                dst[rowOffset + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ImageBuffer(dstW, dstH, dst)
    }

    fun rotate90(src: ImageBuffer, degrees: Int): ImageBuffer {
        val norm = ((degrees % 360) + 360) % 360
        return when (norm) {
            0 -> src
            90 -> {
                val w = src.width
                val h = src.height
                val dst = IntArray(w * h)
                for (y in 0 until h) {
                    val sRow = y * w
                    val dx = h - 1 - y
                    for (x in 0 until w) {
                        dst[x * h + dx] = src.pixels[sRow + x]
                    }
                }
                ImageBuffer(h, w, dst)
            }
            180 -> {
                val n = src.pixels.size
                val dst = IntArray(n)
                for (i in 0 until n) {
                    dst[n - 1 - i] = src.pixels[i]
                }
                ImageBuffer(src.width, src.height, dst)
            }
            270 -> {
                val w = src.width
                val h = src.height
                val dst = IntArray(w * h)
                for (y in 0 until h) {
                    val sRow = y * w
                    for (x in 0 until w) {
                        val dy = w - 1 - x
                        dst[dy * h + y] = src.pixels[sRow + x]
                    }
                }
                ImageBuffer(h, w, dst)
            }
            else -> src
        }
    }

    /**
     * Rotates [src] clockwise in screen coordinates (x right, y down) by [angleDeg],
     * filling out-of-bounds pixels with [fillArgb].
     *
     * Inverse mapping (dst -> src):
     *   srcX = cx + dx * cosT + dy * sinT
     *   srcY = cy - dx * sinT + dy * cosT
     */
    fun rotateWithFill(src: ImageBuffer, angleDeg: Float, fillArgb: Int): ImageBuffer {
        if (kotlin.math.abs(angleDeg) < 0.05f) return src
        val w = src.width
        val h = src.height
        val dst = IntArray(w * h)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosT = cos(rad).toFloat()
        val sinT = sin(rad).toFloat()
        val maxX = w - 1f
        val maxY = h - 1f
        val sPix = src.pixels

        val fillR = (fillArgb ushr 16) and 0xFF
        val fillG = (fillArgb ushr 8) and 0xFF
        val fillB = fillArgb and 0xFF
        val opaqueFill = (0xFF shl 24) or (fillR shl 16) or (fillG shl 8) or fillB

        for (y in 0 until h) {
            val dy = y - cy
            val rowOffset = y * w
            val baseX = cx + dy * sinT
            val baseY = cy + dy * cosT
            for (x in 0 until w) {
                val dx = x - cx
                val sx = baseX + dx * cosT
                val sy = baseY - dx * sinT

                if (sx < 0f || sx > maxX || sy < 0f || sy > maxY) {
                    dst[rowOffset + x] = opaqueFill
                    continue
                }

                dst[rowOffset + x] = sampleBilinear(sPix, w, h, sx, sy)
            }
        }
        return ImageBuffer(w, h, dst)
    }

    /**
     * Rotates [src] clockwise by [angleDeg], clamping out-of-bounds samples to the
     * nearest border pixel so local shadows blend seamlessly with zero corner wedges.
     */
    fun rotateWithEdgeClamp(src: ImageBuffer, angleDeg: Float): ImageBuffer {
        if (kotlin.math.abs(angleDeg) < 0.05f) return src
        val w = src.width
        val h = src.height
        val dst = IntArray(w * h)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosT = cos(rad).toFloat()
        val sinT = sin(rad).toFloat()
        val maxX = w - 1f
        val maxY = h - 1f
        val sPix = src.pixels

        for (y in 0 until h) {
            val dy = y - cy
            val rowOffset = y * w
            val baseX = cx + dy * sinT
            val baseY = cy + dy * cosT
            for (x in 0 until w) {
                val dx = x - cx
                val sx = (baseX + dx * cosT).coerceIn(0f, maxX)
                val sy = (baseY - dx * sinT).coerceIn(0f, maxY)
                dst[rowOffset + x] = sampleBilinear(sPix, w, h, sx, sy)
            }
        }
        return ImageBuffer(w, h, dst)
    }

    fun sampleBilinear(pixels: IntArray, w: Int, h: Int, sx: Float, sy: Float): Int {
        val x0 = floor(sx).toInt().coerceIn(0, w - 1)
        val y0 = floor(sy).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = (sx - x0).coerceIn(0f, 1f)
        val fy = (sy - y0).coerceIn(0f, 1f)
        val ifx = 1f - fx
        val ify = 1f - fy

        val w00 = ifx * ify
        val w10 = fx * ify
        val w01 = ifx * fy
        val w11 = fx * fy

        val r0 = y0 * w
        val r1 = y1 * w
        val c00 = pixels[r0 + x0]
        val c10 = pixels[r0 + x1]
        val c01 = pixels[r1 + x0]
        val c11 = pixels[r1 + x1]

        val r = (w00 * ((c00 ushr 16) and 0xFF) +
            w10 * ((c10 ushr 16) and 0xFF) +
            w01 * ((c01 ushr 16) and 0xFF) +
            w11 * ((c11 ushr 16) and 0xFF)).roundToInt().coerceIn(0, 255)
        val g = (w00 * ((c00 ushr 8) and 0xFF) +
            w10 * ((c10 ushr 8) and 0xFF) +
            w01 * ((c01 ushr 8) and 0xFF) +
            w11 * ((c11 ushr 8) and 0xFF)).roundToInt().coerceIn(0, 255)
        val b = (w00 * (c00 and 0xFF) +
            w10 * (c10 and 0xFF) +
            w01 * (c01 and 0xFF) +
            w11 * (c11 and 0xFF)).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Computes 85th-percentile R, G, B on a downsampled copy so rotation-filled
     * corners match the document's paper tone seamlessly before whitening.
     */
    fun estimatePaperFillColor(src: ImageBuffer): Int {
        val small = downsample(src, 160)
        val histR = IntArray(256)
        val histG = IntArray(256)
        val histB = IntArray(256)
        val n = small.pixels.size
        for (i in 0 until n) {
            val c = small.pixels[i]
            histR[(c ushr 16) and 0xFF]++
            histG[(c ushr 8) and 0xFF]++
            histB[c and 0xFF]++
        }
        val r = histogramPercentile(histR, n, 0.85f)
        val g = histogramPercentile(histG, n, 0.85f)
        val b = histogramPercentile(histB, n, 0.85f)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun histogramPercentile(hist: IntArray, total: Int, percentile: Float): Int {
        val target = (total * percentile).toInt().coerceIn(0, max(0, total - 1))
        var acc = 0
        for (i in 0 until 256) {
            acc += hist[i]
            if (acc > target) return i
        }
        return 255
    }

    fun luminance(argb: Int): Float {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}

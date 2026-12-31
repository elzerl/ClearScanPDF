package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin automatic document boundary detector.
 *
 * Uses downsampled Sobel edges + Andrew's monotone chain convex hull to find
 * the strongest document quadrilateral. Safely falls back to [CropQuad.FULL]
 * when the image is uniform or lacks a confident quadrilateral.
 */
object DocumentEdgeDetector {

    private data class IntPt(val x: Int, val y: Int)

    fun detect(src: ImageBuffer): CropQuad {
        val small = ImageOps.downsample(src, 320)
        val w = small.width
        val h = small.height
        if (w < 32 || h < 32) return CropQuad.FULL

        val n = w * h
        val gray = FloatArray(n)
        for (i in 0 until n) {
            gray[i] = ImageOps.luminance(small.pixels[i])
        }

        // Light 3x3 Gaussian-like blur to suppress sensor noise
        val blurred = FloatArray(n)
        for (y in 0 until h) {
            val ym = max(0, y - 1) * w
            val y0 = y * w
            val yp = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val xm = max(0, x - 1)
                val xp = min(w - 1, x + 1)
                val v = gray[ym + xm] + 2f * gray[ym + x] + gray[ym + xp] +
                    2f * gray[y0 + xm] + 4f * gray[y0 + x] + 2f * gray[y0 + xp] +
                    gray[yp + xm] + 2f * gray[yp + x] + gray[yp + xp]
                blurred[y0 + x] = v / 16f
            }
        }

        // Sobel gradient magnitudes excluding outer 2% border
        val marginX = max(2, (w * 0.02f).toInt())
        val marginY = max(2, (h * 0.02f).toInt())
        val mag = FloatArray(n)
        val hist = IntArray(256)
        var validCount = 0

        for (y in marginY until h - marginY) {
            val ym = (y - 1) * w
            val y0 = y * w
            val yp = (y + 1) * w
            for (x in marginX until w - marginX) {
                val xm = x - 1
                val xp = x + 1
                val gx = -blurred[ym + xm] + blurred[ym + xp] -
                    2f * blurred[y0 + xm] + 2f * blurred[y0 + xp] -
                    blurred[yp + xm] + blurred[yp + xp]
                val gy = -blurred[ym + xm] - 2f * blurred[ym + x] - blurred[ym + xp] +
                    blurred[yp + xm] + 2f * blurred[yp + x] + blurred[yp + xp]
                val m = sqrt(gx * gx + gy * gy)
                mag[y0 + x] = m
                hist[m.toInt().coerceIn(0, 255)]++
                validCount++
            }
        }

        if (validCount < 100) return CropQuad.FULL

        // Top 12% of magnitudes, min threshold 28
        val threshold = max(28f, ImageOps.histogramPercentile(hist, validCount, 0.88f).toFloat())

        val edgePoints = ArrayList<IntPt>(2048)
        // Collect edge points; focus on outer extremes per row/col to keep hull clean and fast
        for (y in marginY until h - marginY) {
            val row = y * w
            var firstX = -1
            var lastX = -1
            for (x in marginX until w - marginX) {
                if (mag[row + x] >= threshold) {
                    if (firstX == -1) firstX = x
                    lastX = x
                }
            }
            if (firstX != -1) {
                edgePoints.add(IntPt(firstX, y))
                if (lastX != firstX) edgePoints.add(IntPt(lastX, y))
            }
        }

        if (edgePoints.size < 20) return CropQuad.FULL

        val hull = convexHull(edgePoints)
        if (hull.size < 4) return CropQuad.FULL

        // Extract extreme quadrilateral from convex hull
        val tl = hull.minByOrNull { it.x + it.y } ?: return CropQuad.FULL
        val br = hull.maxByOrNull { it.x + it.y } ?: return CropQuad.FULL
        val tr = hull.maxByOrNull { it.x - it.y } ?: return CropQuad.FULL
        val bl = hull.minByOrNull { it.x - it.y } ?: return CropQuad.FULL

        if (tl == tr || tr == br || br == bl || bl == tl) return CropQuad.FULL

        val quadPx = listOf(tl, tr, br, bl)
        if (!isValidConvexQuad(quadPx)) return CropQuad.FULL

        val area = polygonArea(quadPx)
        val totalArea = (w * h).toFloat()
        val areaRatio = area / totalArea
        if (areaRatio < 0.20f || areaRatio > 0.98f) return CropQuad.FULL

        return CropQuad(
            topLeft = PointF2D(tl.x.toFloat() / (w - 1), tl.y.toFloat() / (h - 1)),
            topRight = PointF2D(tr.x.toFloat() / (w - 1), tr.y.toFloat() / (h - 1)),
            bottomRight = PointF2D(br.x.toFloat() / (w - 1), br.y.toFloat() / (h - 1)),
            bottomLeft = PointF2D(bl.x.toFloat() / (w - 1), bl.y.toFloat() / (h - 1))
        ).clamped().ordered()
    }

    private fun convexHull(points: List<IntPt>): List<IntPt> {
        val sorted = points.distinct().sortedWith(compareBy<IntPt> { it.x }.thenBy { it.y })
        if (sorted.size <= 3) return sorted

        val lower = ArrayList<IntPt>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0L) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }

        val upper = ArrayList<IntPt>()
        for (i in sorted.indices.reversed()) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0L) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }

        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        lower.addAll(upper)
        return lower
    }

    private fun cross(o: IntPt, a: IntPt, b: IntPt): Long {
        return (a.x - o.x).toLong() * (b.y - o.y).toLong() -
            (a.y - o.y).toLong() * (b.x - o.x).toLong()
    }

    private fun polygonArea(pts: List<IntPt>): Float {
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(sum * 0.5).toFloat()
    }

    private fun isValidConvexQuad(pts: List<IntPt>): Boolean {
        if (pts.size != 4) return false
        var sign = 0
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val c = cross(p0, p1, p2)
            if (c == 0L) return false
            val curSign = if (c > 0L) 1 else -1
            if (sign == 0) sign = curSign
            else if (sign != curSign) return false

            // Check internal angle >= 45°
            val v1x = (p0.x - p1.x).toDouble()
            val v1y = (p0.y - p1.y).toDouble()
            val v2x = (p2.x - p1.x).toDouble()
            val v2y = (p2.y - p1.y).toDouble()
            val len1 = sqrt(v1x * v1x + v1y * v1y)
            val len2 = sqrt(v2x * v2x + v2y * v2y)
            if (len1 < 8.0 || len2 < 8.0) return false
            val cosAngle = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val angleDeg = Math.toDegrees(acos(cosAngle))
            if (angleDeg < 45.0 || angleDeg > 155.0) return false
        }
        return true
    }
}

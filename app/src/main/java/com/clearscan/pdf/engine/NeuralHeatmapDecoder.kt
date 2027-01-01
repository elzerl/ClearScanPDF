package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max

/**
 * Decoded result from the bundled DocAligner PP-LCNet100 BiFPN 4-corner heatmap network.
 */
data class NeuralQuadResult(
    val quad: CropQuad,
    val minConfidence: Float,
    val meanConfidence: Float
)

/**
 * Pure-Kotlin post-processor for 4-channel document corner heatmaps `[4, H, W]`.
 *
 * Uses intensity-weighted connected-component centroids around each corner's dominant peak
 * for subpixel precision, un-maps border padding back into original `[0..1]` image space,
 * and validates convexity, interior angles, area, and padded-border false-positive guards.
 */
object NeuralHeatmapDecoder {

    fun decode(
        heatmaps: FloatArray,
        hmW: Int,
        hmH: Int,
        padFracX: Float = 0f,
        padFracY: Float = 0f,
        minPeakThreshold: Float = 0.25f
    ): NeuralQuadResult? {
        if (hmW < 8 || hmH < 8) return null
        val planeSize = hmW * hmH
        if (heatmaps.size < 4 * planeSize) return null

        val pts = ArrayList<PointF2D>(4)
        val peaks = FloatArray(4)
        val visited = BooleanArray(planeSize)
        val queue = IntArray(planeSize)

        val invWm1 = (hmW - 1).toFloat()
        val invHm1 = (hmH - 1).toFloat()
        val scaleX = 1f + 2f * padFracX
        val scaleY = 1f + 2f * padFracY

        for (k in 0 until 4) {
            val base = k * planeSize
            var peak = 0f
            for (i in 0 until planeSize) {
                val v = heatmaps[base + i]
                if (v.isFinite() && v > peak) peak = v
            }
            peaks[k] = peak
            if (peak < minPeakThreshold) return null

            val tEff = max(minPeakThreshold, peak * 0.45f)
            visited.fill(false)

            var bestWeightSum = 0.0
            var bestXSum = 0.0
            var bestYSum = 0.0

            for (start in 0 until planeSize) {
                if (visited[start]) continue
                val startVal = heatmaps[base + start]
                if (!startVal.isFinite() || startVal < tEff) continue

                var head = 0
                var tail = 0
                visited[start] = true
                queue[tail++] = start

                var wSum = 0.0
                var xSum = 0.0
                var ySum = 0.0

                while (head < tail) {
                    val idx = queue[head++]
                    val v = heatmaps[base + idx]
                    val y = idx / hmW
                    val x = idx - y * hmW
                    val wv = v.toDouble()
                    wSum += wv
                    xSum += x.toDouble() * wv
                    ySum += y.toDouble() * wv

                    if (x > 0) {
                        val nIdx = idx - 1
                        if (!visited[nIdx] && heatmaps[base + nIdx] >= tEff) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                    if (x + 1 < hmW) {
                        val nIdx = idx + 1
                        if (!visited[nIdx] && heatmaps[base + nIdx] >= tEff) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                    if (y > 0) {
                        val nIdx = idx - hmW
                        if (!visited[nIdx] && heatmaps[base + nIdx] >= tEff) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                    if (y + 1 < hmH) {
                        val nIdx = idx + hmW
                        if (!visited[nIdx] && heatmaps[base + nIdx] >= tEff) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }

                if (wSum > bestWeightSum) {
                    bestWeightSum = wSum
                    bestXSum = xSum
                    bestYSum = ySum
                }
            }

            if (bestWeightSum <= 1e-6) return null

            val cxNorm = ((bestXSum / bestWeightSum).toFloat()) / invWm1
            val cyNorm = ((bestYSum / bestWeightSum).toFloat()) / invHm1
            val origX = (cxNorm * scaleX - padFracX).coerceIn(0f, 1f)
            val origY = (cyNorm * scaleY - padFracY).coerceIn(0f, 1f)
            pts.add(PointF2D(origX, origY))
        }

        val quad = CropQuad(pts[0], pts[1], pts[2], pts[3]).clamped().ordered()
        val ordered = quad.asList()
        if (!isValidConvexQuad(ordered)) return null

        val area = polygonArea(ordered)
        if (area < 0.08f || area > 0.985f) return null

        // Anti-false-positive guard for padded retry: reject full-frame border hallucinations
        // while keeping edge-hugging scans (e.g. a document touching the bottom/left edge).
        if (padFracX > 0.001f || padFracY > 0.001f) {
            if (area > 0.94f) return null
            var interiorCorners = 0
            for (p in ordered) {
                if (p.x in 0.03f..0.97f && p.y in 0.03f..0.97f) {
                    interiorCorners++
                }
            }
            if (interiorCorners < 2) return null
        }

        val minConf = minOf(peaks[0], peaks[1], peaks[2], peaks[3])
        val meanConf = (peaks[0] + peaks[1] + peaks[2] + peaks[3]) * 0.25f
        return NeuralQuadResult(quad = quad, minConfidence = minConf, meanConfidence = meanConf)
    }

    private fun isValidConvexQuad(pts: List<PointF2D>): Boolean {
        if (pts.size != 4) return false
        var sign = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val bcx = c.x - b.x
            val bcy = c.y - b.y
            val cross = abx * bcy - aby * bcx
            if (abs(cross) <= 1e-4f) return false
            val curSign = if (cross > 0f) 1 else -1
            if (sign == 0) {
                sign = curSign
            } else if (curSign != sign) {
                return false
            }

            val v1x = a.x - b.x
            val v1y = a.y - b.y
            val len1 = hypot(v1x.toDouble(), v1y.toDouble())
            val len2 = hypot(bcx.toDouble(), bcy.toDouble())
            if (len1 < 0.04 || len2 < 0.04) return false
            val cosAngle = ((v1x * bcx + v1y * bcy) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val angleDeg = Math.toDegrees(acos(cosAngle))
            if (angleDeg < 32.0 || angleDeg > 148.0) return false
        }
        return true
    }

    private fun polygonArea(pts: List<PointF2D>): Float {
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return (abs(sum) * 0.5).toFloat()
    }
}

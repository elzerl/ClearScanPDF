package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CornerSnapResult(
    val point: PointF2D,
    val snapped: Boolean,
    val label: String = ""
)

/**
 * Pure-Kotlin magnetic corner and edge snapper for interactive perspective cropping.
 *
 * Precomputes Sobel gradients, Harris corner peaks (on text-suppressed closed luminance),
 * and [DocumentEdgeDetector] corners once per displayed crop bitmap so manual dragging
 * magnetically locks onto real paper corners and borders with zero UI jank.
 */
class PaperCornerSnapper private constructor(
    private val w: Int,
    private val h: Int,
    private val gradX: FloatArray,
    private val gradY: FloatArray,
    private val gradMag: FloatArray,
    private val globalEdgeP90: Float,
    private val detectedCorners: List<PointF2D>,
    private val harrisCorners: List<PointF2D>
) {

    fun snapCorner(pt: PointF2D, snapRadiusNorm: Float = 0.045f): CornerSnapResult {
        val clamped = PointF2D(pt.x.coerceIn(0f, 1f), pt.y.coerceIn(0f, 1f))

        // 1. Priority: detected document quad corners
        var bestDet: PointF2D? = null
        var bestDetDist = snapRadiusNorm
        for (c in detectedCorners) {
            val d = hypot(clamped.x - c.x, clamped.y - c.y)
            if (d <= bestDetDist) {
                bestDetDist = d
                bestDet = c
            }
        }
        if (bestDet != null) {
            return CornerSnapResult(bestDet, true, "Pojok Kertas")
        }

        // 2. Harris corner peaks on closed luminance
        var bestHarris: PointF2D? = null
        var bestHarrisDist = snapRadiusNorm * 0.85f
        for (c in harrisCorners) {
            val d = hypot(clamped.x - c.x, clamped.y - c.y)
            if (d <= bestHarrisDist) {
                bestHarrisDist = d
                bestHarris = c
            }
        }
        if (bestHarris != null) {
            return CornerSnapResult(bestHarris, true, "Pojok Kertas")
        }

        // 3. Local strong gradient-ridge snap
        val radPx = max(2, (max(w, h) * 0.022f).roundToInt())
        val cx = (clamped.x * (w - 1)).roundToInt().coerceIn(1, w - 2)
        val cy = (clamped.y * (h - 1)).roundToInt().coerceIn(1, h - 2)
        val minThresh = max(45f, globalEdgeP90 * 0.75f)
        var bestMag = minThresh
        var bestX = -1
        var bestY = -1
        val y0 = max(1, cy - radPx)
        val y1 = min(h - 2, cy + radPx)
        val x0 = max(1, cx - radPx)
        val x1 = min(w - 2, cx + radPx)
        for (y in y0..y1) {
            val row = y * w
            for (x in x0..x1) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy > radPx * radPx) continue
                val m = gradMag[row + x]
                if (m > bestMag) {
                    bestMag = m
                    bestX = x
                    bestY = y
                }
            }
        }
        if (bestX != -1) {
            return CornerSnapResult(
                PointF2D(bestX / (w - 1f), bestY / (h - 1f)),
                true,
                "Tepi Kertas"
            )
        }

        return CornerSnapResult(clamped, false, "")
    }

    fun snapEdge(quad: CropQuad, edgeIndex: Int, snapRadiusNorm: Float = 0.032f): Pair<CropQuad, Boolean> {
        val pts = quad.asList()
        val a = pts[edgeIndex]
        val b = pts[(edgeIndex + 1) % 4]
        val abx = b.x - a.x
        val aby = b.y - a.y
        val len = hypot(abx, aby)
        if (len < 0.05f) return quad to false

        // Unit normal to the edge
        val nx = -aby / len
        val ny = abx / len

        val step = 1f / max(w, h).toFloat()
        val maxSteps = max(2, (snapRadiusNorm / step).roundToInt())
        val minScore = max(32f, globalEdgeP90 * 0.55f)

        fun scoreAt(shiftNorm: Float): Float {
            var acc = 0f
            for (s in 0..8) {
                val t = 0.20f + s * (0.60f / 8f)
                val px = a.x + abx * t + nx * shiftNorm
                val py = a.y + aby * t + ny * shiftNorm
                val ix = (px * (w - 1)).roundToInt()
                val iy = (py * (h - 1)).roundToInt()
                if (ix !in 1 until w - 1 || iy !in 1 until h - 1) continue
                val idx = iy * w + ix
                acc += abs(gradX[idx] * nx + gradY[idx] * ny)
            }
            return acc / 9f
        }

        val zeroScore = scoreAt(0f)
        var bestScore = zeroScore
        var bestD = 0f
        for (k in -maxSteps..maxSteps) {
            val d = k * step
            val sc = scoreAt(d)
            if (sc > bestScore) {
                bestScore = sc
                bestD = d
            }
        }

        if (bestScore >= minScore && (abs(bestD) < step * 0.5f || bestScore >= zeroScore * 1.12f)) {
            if (abs(bestD) < step * 0.25f) return quad to true
            val sx = nx * bestD
            val sy = ny * bestD
            val mutable = pts.toMutableList()
            val iNext = (edgeIndex + 1) % 4
            mutable[edgeIndex] = PointF2D((a.x + sx).coerceIn(0f, 1f), (a.y + sy).coerceIn(0f, 1f))
            mutable[iNext] = PointF2D((b.x + sx).coerceIn(0f, 1f), (b.y + sy).coerceIn(0f, 1f))
            return CropQuad(mutable[0], mutable[1], mutable[2], mutable[3]) to true
        }

        return quad to false
    }

    companion object {
        fun build(src: ImageBuffer): PaperCornerSnapper {
            val small = ImageOps.downsample(src, 320)
            val w = small.width
            val h = small.height
            val n = w * h

            val lum = FloatArray(n) { ImageOps.luminance(small.pixels[it]) }
            val closed = morphologicalCloseGray(lum, w, h, max(2, min(w, h) / 60))

            val gxArr = FloatArray(n)
            val gyArr = FloatArray(n)
            val magArr = FloatArray(n)
            val hist = IntArray(256)
            var valid = 0

            for (y in 1 until h - 1) {
                val ym = (y - 1) * w
                val y0 = y * w
                val yp = (y + 1) * w
                for (x in 1 until w - 1) {
                    val xm = x - 1
                    val xp = x + 1
                    val gx = -closed[ym + xm] + closed[ym + xp] -
                        2f * closed[y0 + xm] + 2f * closed[y0 + xp] -
                        closed[yp + xm] + closed[yp + xp]
                    val gy = -closed[ym + xm] - 2f * closed[ym + x] - closed[ym + xp] +
                        closed[yp + xm] + 2f * closed[yp + x] + closed[yp + xp]
                    val m = sqrt(gx * gx + gy * gy)
                    val idx = y0 + x
                    gxArr[idx] = gx
                    gyArr[idx] = gy
                    magArr[idx] = m
                    hist[(m * 0.25f).toInt().coerceIn(0, 255)]++
                    valid++
                }
            }

            val edgeP90 = if (valid > 0) {
                ImageOps.histogramPercentile(hist, valid, 0.90f) * 4f
            } else 80f

            // Harris corner response on 5x5 window
            val response = FloatArray(n)
            var maxR = 0f
            for (y in 3 until h - 3) {
                for (x in 3 until w - 3) {
                    var sxx = 0f
                    var syy = 0f
                    var sxy = 0f
                    for (dy in -2..2) {
                        val row = (y + dy) * w
                        for (dx in -2..2) {
                            val idx = row + (x + dx)
                            val gx = gxArr[idx]
                            val gy = gyArr[idx]
                            sxx += gx * gx
                            syy += gy * gy
                            sxy += gx * gy
                        }
                    }
                    val det = sxx * syy - sxy * sxy
                    val trace = sxx + syy
                    val r = det - 0.04f * trace * trace
                    if (r > 0f) {
                        response[y * w + x] = r
                        if (r > maxR) maxR = r
                    }
                }
            }

            // Non-maximum suppression (9x9) -> top 28 Harris corner peaks
            val peaks = ArrayList<Pair<PointF2D, Float>>()
            val rThresh = max(5000f, maxR * 0.12f)
            if (maxR > 5000f) {
                for (y in 4 until h - 4) {
                    val row = y * w
                    for (x in 4 until w - 4) {
                        val r = response[row + x]
                        if (r < rThresh) continue
                        var isMax = true
                        outer@ for (dy in -4..4) {
                            val nr = (y + dy) * w
                            for (dx in -4..4) {
                                if (dx == 0 && dy == 0) continue
                                if (response[nr + x + dx] >= r) {
                                    isMax = false
                                    break@outer
                                }
                            }
                        }
                        if (isMax) {
                            peaks.add(PointF2D(x / (w - 1f), y / (h - 1f)) to r)
                        }
                    }
                }
            }
            val topHarris = peaks
                .sortedByDescending { it.second }
                .take(28)
                .map { it.first }

            val detQuad = DocumentEdgeDetector.detect(small)
            val detCorners = if (!detQuad.isFull()) detQuad.asList() else emptyList()

            return PaperCornerSnapper(
                w = w,
                h = h,
                gradX = gxArr,
                gradY = gyArr,
                gradMag = magArr,
                globalEdgeP90 = edgeP90,
                detectedCorners = detCorners,
                harrisCorners = topHarris
            )
        }

        private fun morphologicalCloseGray(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
            val n = w * h
            val tmp = FloatArray(n)
            val dil = FloatArray(n)
            val ero = FloatArray(n)

            // Dilate (max)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var m = 0f
                    val l = max(0, x - radius)
                    val r = min(w - 1, x + radius)
                    for (k in l..r) if (src[row + k] > m) m = src[row + k]
                    tmp[row + x] = m
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var m = 0f
                    val t = max(0, y - radius)
                    val b = min(h - 1, y + radius)
                    for (k in t..b) if (tmp[k * w + x] > m) m = tmp[k * w + x]
                    dil[y * w + x] = m
                }
            }
            // Erode (min)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var m = 255f
                    val l = max(0, x - radius)
                    val r = min(w - 1, x + radius)
                    for (k in l..r) if (dil[row + k] < m) m = dil[row + k]
                    tmp[row + x] = m
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var m = 255f
                    val t = max(0, y - radius)
                    val b = min(h - 1, y + radius)
                    for (k in t..b) if (tmp[k * w + x] < m) m = tmp[k * w + x]
                    ero[y * w + x] = m
                }
            }
            return ero
        }
    }
}

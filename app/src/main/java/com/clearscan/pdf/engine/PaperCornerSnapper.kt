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
    private val harrisCorners: List<PointF2D>,
    val magneticTargets: List<PointF2D>
) {

    fun snapCorner(pt: PointF2D, snapRadiusNorm: Float = 0.068f): CornerSnapResult {
        val clamped = PointF2D(pt.x.coerceIn(0f, 1f), pt.y.coerceIn(0f, 1f))

        // 1. Priority: detected document quad corners (OpenCV / DocumentEdgeDetector)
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

        // 2. Harris corner peaks (dual-scale: outer paper + inner frame/table)
        var bestHarris: PointF2D? = null
        var bestHarrisDist = snapRadiusNorm * 0.90f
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
        val radPx = max(3, (max(w, h) * 0.032f).roundToInt())
        val cx = (clamped.x * (w - 1)).roundToInt().coerceIn(1, w - 2)
        val cy = (clamped.y * (h - 1)).roundToInt().coerceIn(1, h - 2)
        val minThresh = max(40f, globalEdgeP90 * 0.65f)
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

    /**
     * Snaps corner [cornerIdx] inside [quad]: prioritizes detected corners, Harris peaks,
     * and gradient ridges, then falls back to 90-degree orthogonal alignment with neighbor corners.
     */
    fun snapCornerInQuad(
        quad: CropQuad,
        cornerIdx: Int,
        snapRadiusNorm: Float = 0.068f
    ): CornerSnapResult {
        val pts = quad.asList()
        val pt = pts[cornerIdx]
        val baseSnap = snapCorner(pt, snapRadiusNorm)
        if (baseSnap.snapped) return baseSnap

        val hNeighborIdx = when (cornerIdx) {
            0 -> 1
            1 -> 0
            2 -> 3
            else -> 2
        }
        val vNeighborIdx = when (cornerIdx) {
            0 -> 3
            1 -> 2
            2 -> 1
            else -> 0
        }
        val hN = pts[hNeighborIdx]
        val vN = pts[vNeighborIdx]
        var nx = baseSnap.point.x
        var ny = baseSnap.point.y
        var ortho = false
        if (abs(ny - hN.y) <= 0.022f) {
            ny = hN.y
            ortho = true
        }
        if (abs(nx - vN.x) <= 0.022f) {
            nx = vN.x
            ortho = true
        }
        return if (ortho) {
            CornerSnapResult(PointF2D(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f)), true, "Lurus 90°")
        } else {
            baseSnap
        }
    }

    /**
     * One-tap magnetic lock: snaps all 4 handles of [quad] onto detected paper corners
     * (or strongest nearby corners/edges). Returns updated quad and count of locked corners.
     */
    fun snapQuad(quad: CropQuad): Pair<CropQuad, Int> {
        if (quad.isFull() && detectedCorners.size == 4) {
            return CropQuad(
                detectedCorners[0],
                detectedCorners[1],
                detectedCorners[2],
                detectedCorners[3]
            ).clamped().ordered() to 4
        }

        val pts = quad.asList().toMutableList()
        val snappedFlags = BooleanArray(4)
        var lockedCount = 0
        for (i in 0 until 4) {
            val res = snapCorner(pts[i], snapRadiusNorm = 0.09f)
            if (res.snapped) {
                pts[i] = res.point
                snappedFlags[i] = true
                lockedCount++
            }
        }
        var current = CropQuad(pts[0], pts[1], pts[2], pts[3]).clamped().ordered()
        for (edge in 0..3) {
            val nextIdx = (edge + 1) % 4
            if (!snappedFlags[edge] || !snappedFlags[nextIdx]) {
                val (edgeQuad, snapped) = snapEdge(current, edge, snapRadiusNorm = 0.055f)
                if (snapped) {
                    current = edgeQuad.clamped().ordered()
                }
            }
        }
        return current to lockedCount
    }

    fun snapEdge(quad: CropQuad, edgeIndex: Int, snapRadiusNorm: Float = 0.048f): Pair<CropQuad, Boolean> {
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
        val minScore = max(28f, globalEdgeP90 * 0.50f)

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
        fun build(src: ImageBuffer, externalCorners: List<PointF2D> = emptyList()): PaperCornerSnapper {
            val small = ImageOps.downsample(src, 320)
            val w = small.width
            val h = small.height
            val n = w * h

            val lum = FloatArray(n) { ImageOps.luminance(small.pixels[it]) }
            val closed = morphologicalCloseGray(lum, w, h, max(2, min(w, h) / 60))
            val light = boxBlur3x3(lum, w, h)

            val (gxClosed, gyClosed, magClosed, p90Closed) = computeSobel(closed, w, h)
            val (gxLight, gyLight, magLight, p90Light) = computeSobel(light, w, h)

            // Dual-scale gradient fusion: outer paper edges + inner rectangular frames/tables
            val gxArr = FloatArray(n)
            val gyArr = FloatArray(n)
            val magArr = FloatArray(n)
            for (i in 0 until n) {
                val ml = magLight[i] * 0.72f
                if (magClosed[i] >= ml) {
                    gxArr[i] = gxClosed[i]
                    gyArr[i] = gyClosed[i]
                    magArr[i] = magClosed[i]
                } else {
                    gxArr[i] = gxLight[i]
                    gyArr[i] = gyLight[i]
                    magArr[i] = ml
                }
            }
            val edgeP90 = max(p90Closed, p90Light * 0.72f)

            val harrisClosed = extractHarrisPeaks(gxClosed, gyClosed, w, h, limit = 24)
            val harrisLight = extractHarrisPeaks(gxLight, gyLight, w, h, limit = 12)
            val mergedHarris = ArrayList<PointF2D>(harrisClosed.size + harrisLight.size)
            mergedHarris.addAll(harrisClosed)
            for (pt in harrisLight) {
                if (mergedHarris.none { hypot(it.x - pt.x, it.y - pt.y) < 0.03f }) {
                    mergedHarris.add(pt)
                }
            }

            val detQuad = DocumentEdgeDetector.detect(small)
            val fallbackDet = if (!detQuad.isFull()) detQuad.asList() else emptyList()
            val priorityCorners = if (externalCorners.size == 4) {
                externalCorners.map { PointF2D(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
            } else {
                fallbackDet
            }

            val targets = ArrayList<PointF2D>(8)
            for (c in priorityCorners) {
                if (targets.size < 8) targets.add(c)
            }
            if (targets.size < 8) {
                for (c in fallbackDet) {
                    if (targets.size >= 8) break
                    if (targets.none { hypot(it.x - c.x, it.y - c.y) < 0.04f }) targets.add(c)
                }
            }
            if (targets.size < 8) {
                for (c in mergedHarris) {
                    if (targets.size >= 8) break
                    if (targets.none { hypot(it.x - c.x, it.y - c.y) < 0.05f }) targets.add(c)
                }
            }

            return PaperCornerSnapper(
                w = w,
                h = h,
                gradX = gxArr,
                gradY = gyArr,
                gradMag = magArr,
                globalEdgeP90 = edgeP90,
                detectedCorners = priorityCorners,
                harrisCorners = mergedHarris,
                magneticTargets = targets
            )
        }

        private class SobelData(
            val gx: FloatArray,
            val gy: FloatArray,
            val mag: FloatArray,
            val p90: Float
        ) {
            operator fun component1() = gx
            operator fun component2() = gy
            operator fun component3() = mag
            operator fun component4() = p90
        }

        private fun computeSobel(field: FloatArray, w: Int, h: Int): SobelData {
            val n = w * h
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
                    val gx = -field[ym + xm] + field[ym + xp] -
                        2f * field[y0 + xm] + 2f * field[y0 + xp] -
                        field[yp + xm] + field[yp + xp]
                    val gy = -field[ym + xm] - 2f * field[ym + x] - field[ym + xp] +
                        field[yp + xm] + 2f * field[yp + x] + field[yp + xp]
                    val m = sqrt(gx * gx + gy * gy)
                    val idx = y0 + x
                    gxArr[idx] = gx
                    gyArr[idx] = gy
                    magArr[idx] = m
                    hist[(m * 0.25f).toInt().coerceIn(0, 255)]++
                    valid++
                }
            }
            val p90 = if (valid > 0) ImageOps.histogramPercentile(hist, valid, 0.90f) * 4f else 80f
            return SobelData(gxArr, gyArr, magArr, p90)
        }

        private fun extractHarrisPeaks(
            gxArr: FloatArray,
            gyArr: FloatArray,
            w: Int,
            h: Int,
            limit: Int
        ): List<PointF2D> {
            val n = w * h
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
            return peaks.sortedByDescending { it.second }.take(limit).map { it.first }
        }

        private fun boxBlur3x3(src: FloatArray, w: Int, h: Int): FloatArray {
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val y0 = max(0, y - 1)
                val y1 = min(h - 1, y + 1)
                val row = y * w
                for (x in 0 until w) {
                    val x0 = max(0, x - 1)
                    val x1 = min(w - 1, x + 1)
                    var acc = 0f
                    var cnt = 0
                    for (ny in y0..y1) {
                        val nr = ny * w
                        for (nx in x0..x1) {
                            acc += src[nr + nx]
                            cnt++
                        }
                    }
                    out[row + x] = acc / cnt.toFloat()
                }
            }
            return out
        }

        private fun morphologicalCloseGray(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
            val n = w * h
            val tmp = FloatArray(n)
            val dil = FloatArray(n)
            val ero = FloatArray(n)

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

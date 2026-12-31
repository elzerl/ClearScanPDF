package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin automatic document boundary detector.
 *
 * Uses center-seeded shadow-invariant paper segmentation (after luminance-ranked
 * morphological closing to erase printed text/tables/paperclips), multi-threshold
 * candidate evaluation, iterative edge-line collapse, and trimmed orthogonal
 * least-squares line refinement to isolate paper cleanly off wooden, textured,
 * glared, or dark desks.
 */
object DocumentEdgeDetector {

    private data class Pt(val x: Float, val y: Float)
    private data class IntPt(val x: Int, val y: Int)
    private data class Line(val a: Double, val b: Double, val c: Double)

    private data class Candidate(
        val quad: CropQuad,
        val score: Float
    )

    fun detect(src: ImageBuffer): CropQuad {
        val small = ImageOps.downsample(src, 280)
        val w = small.width
        val h = small.height
        if (w < 40 || h < 40) return CropQuad.FULL

        val n = w * h
        val closeRadius = max(2, min(w, h) / 55)
        val closed = morphologicalCloseRgb(small.pixels, w, h, closeRadius)

        val closedLum = FloatArray(n)
        for (i in 0 until n) {
            closedLum[i] = ImageOps.luminance(closed[i])
        }
        val gradMag = computeSobelMagnitude(closedLum, w, h)

        // Center-seeded paper color estimation (brightest 65% in central 30%..70% box)
        val cx0 = (w * 0.30f).toInt()
        val cx1 = (w * 0.70f).toInt().coerceAtLeast(cx0 + 1)
        val cy0 = (h * 0.30f).toInt()
        val cy1 = (h * 0.70f).toInt().coerceAtLeast(cy0 + 1)

        val centerEntries = ArrayList<Int>((cx1 - cx0) * (cy1 - cy0))
        for (y in cy0 until cy1) {
            val row = y * w
            for (x in cx0 until cx1) {
                centerEntries.add(closed[row + x])
            }
        }
        if (centerEntries.size < 20) return CropQuad.FULL

        val sortedByLum = centerEntries.sortedBy { ImageOps.luminance(it) }
        val startBright = (sortedByLum.size * 0.35f).toInt().coerceIn(0, sortedByLum.size - 1)
        val brightSample = sortedByLum.subList(startBright, sortedByLum.size)

        val pR = brightSample.map { (it ushr 16) and 0xFF }.sorted()[brightSample.size / 2].toFloat()
        val pG = brightSample.map { (it ushr 8) and 0xFF }.sorted()[brightSample.size / 2].toFloat()
        val pB = brightSample.map { it and 0xFF }.sorted()[brightSample.size / 2].toFloat()
        val pL = 0.299f * pR + 0.587f * pG + 0.114f * pB
        val pSum = max(30f, pR + pG + pB)
        val pr = pR / pSum
        val pg = pG / pSum
        val pb = pB / pSum

        // Shadow-invariant chromaticity + asymmetric luminance distance map
        val dist = FloatArray(n)
        val distHist = IntArray(256)
        val centerDists = ArrayList<Float>(centerEntries.size)

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val c = closed[idx]
                val r = ((c ushr 16) and 0xFF).toFloat()
                val g = ((c ushr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                val lum = closedLum[idx]
                val cSum = max(15f, r + g + b)
                val chromaErr = (abs(r / cSum - pr) + abs(g / cSum - pg) + abs(b / cSum - pb)) * 255f
                val lumDiff = if (lum < pL) (pL - lum) * 0.65f else (lum - pL) * 0.35f
                val d = chromaErr * 2.2f + lumDiff
                dist[idx] = d
                distHist[d.toInt().coerceIn(0, 255)]++
                if (x in cx0 until cx1 && y in cy0 until cy1) {
                    centerDists.add(d)
                }
            }
        }

        centerDists.sort()
        val p80Center = centerDists[(centerDists.size * 0.80f).toInt().coerceIn(0, centerDists.size - 1)]
        val tOtsu = computeOtsuThreshold(distHist, n).toFloat()

        val thresholds = listOf(
            max(24f, p80Center * 1.9f + 12f),
            tOtsu.coerceIn(22f, 130f),
            max(36f, p80Center * 2.6f + 22f)
        )

        var bestNonFull: Candidate? = null
        var sawFull = false

        for (t in thresholds) {
            val cand = evaluateThreshold(dist, gradMag, w, h, t) ?: continue
            if (cand.quad.isFull()) {
                sawFull = true
            } else {
                if (bestNonFull == null || cand.score > bestNonFull.score) {
                    bestNonFull = cand
                }
            }
        }

        if (bestNonFull != null) {
            return bestNonFull.quad
        }

        if (sawFull) {
            val fallback = detectWhiteOnWhiteFallback(gradMag, w, h)
            if (fallback != null) return fallback
        }

        return CropQuad.FULL
    }

    private fun evaluateThreshold(
        dist: FloatArray,
        gradMag: FloatArray,
        w: Int,
        h: Int,
        threshold: Float
    ): Candidate? {
        val n = w * h
        val rawMask = BooleanArray(n) { dist[it] <= threshold }

        // 3x3 morphological opening breaks thin bridges between paper and desk glare
        val eroded = morph3x3(rawMask, w, h, dilate = false)
        val opened = morph3x3(eroded, w, h, dilate = true)

        val comp = findLargestCentralComponent(opened, w, h) ?: return null
        val filled = fillInteriorHoles(comp, w, h)

        var compArea = 0
        for (b in filled) if (b) compArea++
        val areaRatio = compArea.toFloat() / n.toFloat()
        if (areaRatio < 0.16f) return null
        if (areaRatio >= 0.97f) return Candidate(CropQuad.FULL, 0.50f)

        val boundary = ArrayList<IntPt>(w * 4 + h * 4)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (!filled[idx]) continue
                val isBorder = x == 0 || x == w - 1 || y == 0 || y == h - 1 ||
                    !filled[idx - 1] || !filled[idx + 1] ||
                    !filled[idx - w] || !filled[idx + w]
                if (isBorder) boundary.add(IntPt(x, y))
            }
        }
        if (boundary.size < 20) return null

        val hullInt = convexHull(boundary)
        if (hullInt.size < 4) return null

        val hull = ensureCcw(hullInt.map { Pt(it.x.toFloat(), it.y.toFloat()) })
        val collapsed = collapseToFourCorners(hull, w.toFloat(), h.toFloat()) ?: return null
        val ordered = orderCorners(collapsed)

        val refined = refineWithTrimmedLines(ordered, boundary, w.toFloat(), h.toFloat())
        val clamped = refined.map {
            Pt(
                it.x.coerceIn(0f, (w - 1).toFloat()),
                it.y.coerceIn(0f, (h - 1).toFloat())
            )
        }
        val quadPx = orderCorners(applyInwardTrim(clamped, w.toFloat(), h.toFloat()))

        if (!isValidConvexQuad(quadPx)) return null
        val quadAreaRatio = polygonArea(quadPx) / n.toFloat()
        if (quadAreaRatio < 0.16f || quadAreaRatio > 0.985f) return null

        val iou = computeQuadComponentIoU(quadPx, filled, w, h)
        if (iou < 0.78f) return null

        val edgeSupport = computeEdgeSupport(quadPx, gradMag, w, h)
        var score = iou * 0.72f + edgeSupport * 0.28f
        if (iou >= 0.86f && quadAreaRatio <= 0.94f) {
            score += 0.05f
        }

        val normQuad = CropQuad(
            topLeft = PointF2D(quadPx[0].x / (w - 1f), quadPx[0].y / (h - 1f)),
            topRight = PointF2D(quadPx[1].x / (w - 1f), quadPx[1].y / (h - 1f)),
            bottomRight = PointF2D(quadPx[2].x / (w - 1f), quadPx[2].y / (h - 1f)),
            bottomLeft = PointF2D(quadPx[3].x / (w - 1f), quadPx[3].y / (h - 1f))
        ).clamped().ordered()

        return Candidate(normQuad, score)
    }

    private fun detectWhiteOnWhiteFallback(gradMag: FloatArray, w: Int, h: Int): CropQuad? {
        val marginX = max(2, (w * 0.02f).toInt())
        val marginY = max(2, (h * 0.02f).toInt())
        val hist = IntArray(256)
        var valid = 0
        for (y in marginY until h - marginY) {
            val row = y * w
            for (x in marginX until w - marginX) {
                hist[gradMag[row + x].toInt().coerceIn(0, 255)]++
                valid++
            }
        }
        if (valid < 100) return null
        val threshold = max(30f, ImageOps.histogramPercentile(hist, valid, 0.88f).toFloat())

        val pts = ArrayList<IntPt>(1024)
        for (y in marginY until h - marginY) {
            val row = y * w
            var firstX = -1
            var lastX = -1
            for (x in marginX until w - marginX) {
                if (gradMag[row + x] >= threshold) {
                    if (firstX == -1) firstX = x
                    lastX = x
                }
            }
            if (firstX != -1) {
                pts.add(IntPt(firstX, y))
                if (lastX != firstX) pts.add(IntPt(lastX, y))
            }
        }
        if (pts.size < 20) return null
        val hullInt = convexHull(pts)
        if (hullInt.size < 4) return null
        val hull = ensureCcw(hullInt.map { Pt(it.x.toFloat(), it.y.toFloat()) })
        val quadPx = orderCorners(collapseToFourCorners(hull, w.toFloat(), h.toFloat()) ?: return null)
        if (!isValidConvexQuad(quadPx, minAngle = 55.0, maxAngle = 125.0)) return null
        val areaRatio = polygonArea(quadPx) / (w * h).toFloat()
        if (areaRatio < 0.22f || areaRatio > 0.92f) return null

        val continuity = computeEdgeContinuity(quadPx, gradMag, w, h, threshold * 0.85f)
        if (continuity < 0.55f) return null

        return CropQuad(
            topLeft = PointF2D(quadPx[0].x / (w - 1f), quadPx[0].y / (h - 1f)),
            topRight = PointF2D(quadPx[1].x / (w - 1f), quadPx[1].y / (h - 1f)),
            bottomRight = PointF2D(quadPx[2].x / (w - 1f), quadPx[2].y / (h - 1f)),
            bottomLeft = PointF2D(quadPx[3].x / (w - 1f), quadPx[3].y / (h - 1f))
        ).clamped().ordered()
    }

    /**
     * Luminance-ranked morphological closing (dilate then erode) on RGB so dark text,
     * table lines, and paperclips inside the sheet vanish while outer edges stay crisp.
     */
    private fun morphologicalCloseRgb(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val n = w * h
        val lum = FloatArray(n) { ImageOps.luminance(src[it]) }
        val tmp = IntArray(n)
        val tmpLum = FloatArray(n)
        val dilated = IntArray(n)
        val dilLum = FloatArray(n)

        // Dilation: pick RGB of brightest luminance pixel
        rankFilterHorizontal(src, lum, tmp, tmpLum, w, h, radius, pickMax = true)
        rankFilterVertical(tmp, tmpLum, dilated, dilLum, w, h, radius, pickMax = true)

        // Erosion: pick RGB of darkest luminance pixel
        val eroded = IntArray(n)
        val eroLum = FloatArray(n)
        rankFilterHorizontal(dilated, dilLum, tmp, tmpLum, w, h, radius, pickMax = false)
        rankFilterVertical(tmp, tmpLum, eroded, eroLum, w, h, radius, pickMax = false)
        return eroded
    }

    private fun rankFilterHorizontal(
        src: IntArray,
        srcLum: FloatArray,
        dst: IntArray,
        dstLum: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean
    ) {
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val l = max(0, x - radius)
                val r = min(w - 1, x + radius)
                var bestIdx = row + l
                var bestVal = srcLum[bestIdx]
                for (k in (l + 1)..r) {
                    val idx = row + k
                    val v = srcLum[idx]
                    if (if (pickMax) v > bestVal else v < bestVal) {
                        bestVal = v
                        bestIdx = idx
                    }
                }
                dst[row + x] = src[bestIdx]
                dstLum[row + x] = bestVal
            }
        }
    }

    private fun rankFilterVertical(
        src: IntArray,
        srcLum: FloatArray,
        dst: IntArray,
        dstLum: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean
    ) {
        for (x in 0 until w) {
            for (y in 0 until h) {
                val t = max(0, y - radius)
                val b = min(h - 1, y + radius)
                var bestIdx = t * w + x
                var bestVal = srcLum[bestIdx]
                for (k in (t + 1)..b) {
                    val idx = k * w + x
                    val v = srcLum[idx]
                    if (if (pickMax) v > bestVal else v < bestVal) {
                        bestVal = v
                        bestIdx = idx
                    }
                }
                dst[y * w + x] = src[bestIdx]
                dstLum[y * w + x] = bestVal
            }
        }
    }

    private fun computeSobelMagnitude(gray: FloatArray, w: Int, h: Int): FloatArray {
        val mag = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val ym = (y - 1) * w
            val y0 = y * w
            val yp = (y + 1) * w
            for (x in 1 until w - 1) {
                val xm = x - 1
                val xp = x + 1
                val gx = -gray[ym + xm] + gray[ym + xp] -
                    2f * gray[y0 + xm] + 2f * gray[y0 + xp] -
                    gray[yp + xm] + gray[yp + xp]
                val gy = -gray[ym + xm] - 2f * gray[ym + x] - gray[ym + xp] +
                    gray[yp + xm] + 2f * gray[yp + x] + gray[yp + xp]
                mag[y0 + x] = sqrt(gx * gx + gy * gy)
            }
        }
        return mag
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int): Int {
        var sumAll = 0.0
        for (i in 0 until 256) sumAll += i * hist[i].toDouble()

        var sumB = 0.0
        var wB = 0
        var maxBetween = -1.0
        var bestT = 40
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxBetween) {
                maxBetween = between
                bestT = t
            }
        }
        return bestT
    }

    private fun morph3x3(src: BooleanArray, w: Int, h: Int, dilate: Boolean): BooleanArray {
        val dst = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - 1)
            val y1 = min(h - 1, y + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x1 = min(w - 1, x + 1)
                var res = !dilate
                outer@ for (ny in y0..y1) {
                    val row = ny * w
                    for (nx in x0..x1) {
                        val v = src[row + nx]
                        if (dilate && v) {
                            res = true
                            break@outer
                        }
                        if (!dilate && !v) {
                            res = false
                            break@outer
                        }
                    }
                }
                dst[y * w + x] = res
            }
        }
        return dst
    }

    private fun findLargestCentralComponent(mask: BooleanArray, w: Int, h: Int): BooleanArray? {
        val n = w * h
        val visited = BooleanArray(n)
        val queue = IntArray(n)

        val cx0 = (w * 0.25f).toInt()
        val cx1 = (w * 0.75f).toInt()
        val cy0 = (h * 0.25f).toInt()
        val cy1 = (h * 0.75f).toInt()

        var bestCentralCount = 0
        var bestTotalCount = 0
        var bestSeed = -1

        for (i in 0 until n) {
            if (!mask[i] || visited[i]) continue
            var head = 0
            var tail = 0
            visited[i] = true
            queue[tail++] = i
            var centralCount = 0
            while (head < tail) {
                val cur = queue[head++]
                val x = cur % w
                val y = cur / w
                if (x in cx0..cx1 && y in cy0..cy1) centralCount++

                if (x > 0) {
                    val nb = cur - 1
                    if (mask[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (x < w - 1) {
                    val nb = cur + 1
                    if (mask[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (y > 0) {
                    val nb = cur - w
                    if (mask[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (y < h - 1) {
                    val nb = cur + w
                    if (mask[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
            }
            if (centralCount > bestCentralCount || (centralCount == bestCentralCount && tail > bestTotalCount)) {
                bestCentralCount = centralCount
                bestTotalCount = tail
                bestSeed = i
            }
        }

        if (bestSeed == -1 || bestCentralCount < 20) return null

        val out = BooleanArray(n)
        var head = 0
        var tail = 0
        out[bestSeed] = true
        queue[tail++] = bestSeed
        while (head < tail) {
            val cur = queue[head++]
            val x = cur % w
            val y = cur / w
            if (x > 0) {
                val nb = cur - 1
                if (mask[nb] && !out[nb]) { out[nb] = true; queue[tail++] = nb }
            }
            if (x < w - 1) {
                val nb = cur + 1
                if (mask[nb] && !out[nb]) { out[nb] = true; queue[tail++] = nb }
            }
            if (y > 0) {
                val nb = cur - w
                if (mask[nb] && !out[nb]) { out[nb] = true; queue[tail++] = nb }
            }
            if (y < h - 1) {
                val nb = cur + w
                if (mask[nb] && !out[nb]) { out[nb] = true; queue[tail++] = nb }
            }
        }
        return out
    }

    private fun fillInteriorHoles(comp: BooleanArray, w: Int, h: Int): BooleanArray {
        val n = w * h
        val exterior = BooleanArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0

        fun seed(idx: Int) {
            if (!comp[idx] && !exterior[idx]) {
                exterior[idx] = true
                queue[tail++] = idx
            }
        }

        for (x in 0 until w) {
            seed(x)
            seed((h - 1) * w + x)
        }
        for (y in 0 until h) {
            seed(y * w)
            seed(y * w + (w - 1))
        }

        while (head < tail) {
            val cur = queue[head++]
            val x = cur % w
            val y = cur / w
            if (x > 0) seed(cur - 1)
            if (x < w - 1) seed(cur + 1)
            if (y > 0) seed(cur - w)
            if (y < h - 1) seed(cur + w)
        }

        return BooleanArray(n) { !exterior[it] }
    }

    private fun collapseToFourCorners(hull: List<Pt>, w: Float, h: Float): List<Pt>? {
        val poly = hull.toMutableList()
        val minX = -0.18f * w
        val maxX = 1.18f * w
        val minY = -0.18f * h
        val maxY = 1.18f * h

        while (poly.size > 4) {
            val m = poly.size
            var bestIdx = -1
            var bestAddedArea = Double.MAX_VALUE
            var bestIntersection: Pt? = null

            for (i in 0 until m) {
                val pPrev = poly[(i - 1 + m) % m]
                val v0 = poly[i]
                val v1 = poly[(i + 1) % m]
                val pNext = poly[(i + 2) % m]

                val d1x = (v0.x - pPrev.x).toDouble()
                val d1y = (v0.y - pPrev.y).toDouble()
                val d2x = (v1.x - pNext.x).toDouble()
                val d2y = (v1.y - pNext.y).toDouble()

                val denom = d1x * d2y - d1y * d2x
                if (abs(denom) < 1e-6) continue

                val dx = (pNext.x - pPrev.x).toDouble()
                val dy = (pNext.y - pPrev.y).toDouble()
                val t1 = (dx * d2y - dy * d2x) / denom
                val t2 = (dx * d1y - dy * d1x) / denom
                if (t1 < 1.0 || t2 < 1.0) continue

                val px = (pPrev.x + t1 * d1x).toFloat()
                val py = (pPrev.y + t1 * d1y).toFloat()
                if (px < minX || px > maxX || py < minY || py > maxY) continue

                val addedArea = abs(crossF(v0, Pt(px, py), v1).toDouble()) * 0.5
                if (addedArea < bestAddedArea) {
                    bestAddedArea = addedArea
                    bestIdx = i
                    bestIntersection = Pt(px, py)
                }
            }

            if (bestIdx != -1 && bestIntersection != null) {
                val iNext = (bestIdx + 1) % poly.size
                if (iNext == 0) {
                    poly[bestIdx] = bestIntersection
                    poly.removeAt(0)
                } else {
                    poly[bestIdx] = bestIntersection
                    poly.removeAt(iNext)
                }
            } else {
                // Fallback: remove vertex contributing smallest inscribed triangle area
                var dropIdx = 0
                var minTriArea = Double.MAX_VALUE
                for (i in 0 until m) {
                    val a = poly[(i - 1 + m) % m]
                    val b = poly[i]
                    val c = poly[(i + 1) % m]
                    val area = abs(crossF(a, b, c).toDouble()) * 0.5
                    if (area < minTriArea) {
                        minTriArea = area
                        dropIdx = i
                    }
                }
                poly.removeAt(dropIdx)
            }
        }
        return if (poly.size == 4) poly else null
    }

    private fun refineWithTrimmedLines(
        corners: List<Pt>,
        boundary: List<IntPt>,
        w: Float,
        h: Float
    ): List<Pt> {
        val lines = Array<Line?>(4) { null }
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val len = hypot(abx, aby)
            if (len < 12f) continue
            val ux = abx / len
            val uy = aby / len

            val sidePts = ArrayList<Pt>()
            for (p in boundary) {
                val vx = p.x - a.x
                val vy = p.y - a.y
                val proj = (vx * ux + vy * uy) / len
                if (proj < 0.12f || proj > 0.88f) continue
                val perp = abs(vx * (-uy) + vy * ux)
                if (perp <= 5.0f) {
                    sidePts.add(Pt(p.x.toFloat(), p.y.toFloat()))
                }
            }
            if (sidePts.size >= 8) {
                lines[i] = fitOrthogonalLine(sidePts)
            }
        }

        val maxShift = max(w, h) * 0.12f
        val refined = ArrayList<Pt>(4)
        for (i in 0 until 4) {
            val lPrev = lines[(i + 3) % 4]
            val lCur = lines[i]
            val fallback = corners[i]
            if (lPrev == null || lCur == null) {
                refined.add(fallback)
                continue
            }
            val inter = intersectLines(lPrev, lCur)
            if (inter == null || hypot(inter.x - fallback.x, inter.y - fallback.y) > maxShift) {
                refined.add(fallback)
            } else {
                refined.add(inter)
            }
        }
        return refined
    }

    private fun fitOrthogonalLine(pts: List<Pt>): Line? {
        var meanX = 0.0
        var meanY = 0.0
        for (p in pts) {
            meanX += p.x
            meanY += p.y
        }
        meanX /= pts.size
        meanY /= pts.size

        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (p in pts) {
            val dx = p.x - meanX
            val dy = p.y - meanY
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        val trace = sxx + syy
        if (trace < 1e-6) return null
        val diff = sxx - syy
        val disc = sqrt(diff * diff + 4.0 * sxy * sxy)
        // Normal corresponds to the smallest eigenvalue of the covariance matrix
        val lambdaMin = 0.5 * (trace - disc)
        var nx = sxy
        var ny = lambdaMin - sxx
        if (hypot(nx, ny) < 1e-8) {
            nx = lambdaMin - syy
            ny = sxy
        }
        val nLen = hypot(nx, ny)
        if (nLen < 1e-8) return null
        val a = nx / nLen
        val b = ny / nLen
        val c = -(a * meanX + b * meanY)
        return Line(a, b, c)
    }

    private fun intersectLines(l1: Line, l2: Line): Pt? {
        val det = l1.a * l2.b - l2.a * l1.b
        if (abs(det) < 1e-7) return null
        val x = (l1.b * l2.c - l2.b * l1.c) / det
        val y = (l2.a * l1.c - l1.a * l2.c) / det
        return Pt(x.toFloat(), y.toFloat())
    }

    private fun applyInwardTrim(pts: List<Pt>, w: Float, h: Float): List<Pt> {
        val cx = pts.map { it.x }.average().toFloat()
        val cy = pts.map { it.y }.average().toFloat()
        val trimX = w * 0.005f
        val trimY = h * 0.005f
        return pts.map { p ->
            val nx = p.x / (w - 1f)
            val ny = p.y / (h - 1f)
            val tx = if (nx > 0.02f && nx < 0.98f) {
                if (p.x < cx) p.x + trimX else p.x - trimX
            } else p.x
            val ty = if (ny > 0.02f && ny < 0.98f) {
                if (p.y < cy) p.y + trimY else p.y - trimY
            } else p.y
            Pt(tx.coerceIn(0f, w - 1f), ty.coerceIn(0f, h - 1f))
        }
    }

    private fun computeQuadComponentIoU(quad: List<Pt>, comp: BooleanArray, w: Int, h: Int): Float {
        // Ensure consistent orientation for cross-product half-plane test
        val q = ensureCcw(quad)
        var inter = 0
        var union = 0
        for (y in 0 until h) {
            val yf = y.toFloat()
            val row = y * w
            for (x in 0 until w) {
                val xf = x.toFloat()
                val inside = crossCoords(q[0], q[1], xf, yf) >= 0f &&
                    crossCoords(q[1], q[2], xf, yf) >= 0f &&
                    crossCoords(q[2], q[3], xf, yf) >= 0f &&
                    crossCoords(q[3], q[0], xf, yf) >= 0f
                val c = comp[row + x]
                if (inside && c) inter++
                if (inside || c) union++
            }
        }
        return if (union > 0) inter.toFloat() / union.toFloat() else 0f
    }

    private fun computeEdgeSupport(quad: List<Pt>, gradMag: FloatArray, w: Int, h: Int): Float {
        var sum = 0f
        var count = 0
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val naX = a.x / (w - 1f)
            val naY = a.y / (h - 1f)
            val nbX = b.x / (w - 1f)
            val nbY = b.y / (h - 1f)
            // Skip sides lying directly along image borders
            if ((naX < 0.025f && nbX < 0.025f) || (naX > 0.975f && nbX > 0.975f) ||
                (naY < 0.025f && nbY < 0.025f) || (naY > 0.975f && nbY > 0.975f)
            ) continue

            val steps = max(12, hypot(b.x - a.x, b.y - a.y).roundToInt() / 3)
            for (s in 1 until steps) {
                val t = s.toFloat() / steps.toFloat()
                val sx = (a.x + (b.x - a.x) * t).roundToInt().coerceIn(1, w - 2)
                val sy = (a.y + (b.y - a.y) * t).roundToInt().coerceIn(1, h - 2)
                var localMax = 0f
                for (dy in -2..2) {
                    val row = (sy + dy).coerceIn(0, h - 1) * w
                    for (dx in -2..2) {
                        val g = gradMag[row + (sx + dx).coerceIn(0, w - 1)]
                        if (g > localMax) localMax = g
                    }
                }
                sum += (localMax / 80f).coerceIn(0f, 1f)
                count++
            }
        }
        return if (count > 0) sum / count else 0.5f
    }

    private fun computeEdgeContinuity(
        quad: List<Pt>,
        gradMag: FloatArray,
        w: Int,
        h: Int,
        threshold: Float
    ): Float {
        var hits = 0
        var total = 0
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val steps = max(12, ceil(hypot(b.x - a.x, b.y - a.y) / 3f).toInt())
            for (s in 1 until steps) {
                val t = s.toFloat() / steps.toFloat()
                val sx = (a.x + (b.x - a.x) * t).roundToInt().coerceIn(1, w - 2)
                val sy = (a.y + (b.y - a.y) * t).roundToInt().coerceIn(1, h - 2)
                var found = false
                outer@ for (dy in -2..2) {
                    val row = (sy + dy).coerceIn(0, h - 1) * w
                    for (dx in -2..2) {
                        if (gradMag[row + (sx + dx).coerceIn(0, w - 1)] >= threshold) {
                            found = true
                            break@outer
                        }
                    }
                }
                if (found) hits++
                total++
            }
        }
        return if (total > 0) hits.toFloat() / total.toFloat() else 0f
    }

    private fun orderCorners(pts: List<Pt>): List<Pt> {
        val sortedBySum = pts.sortedBy { it.x + it.y }
        val tl = sortedBySum.first()
        val br = sortedBySum.last()
        val rem = sortedBySum.subList(1, 3)
        val tr = if (rem[0].x - rem[0].y >= rem[1].x - rem[1].y) rem[0] else rem[1]
        val bl = if (tr === rem[0]) rem[1] else rem[0]
        return listOf(tl, tr, br, bl)
    }

    private fun ensureCcw(pts: List<Pt>): List<Pt> {
        var signedArea = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            signedArea += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return if (signedArea < 0.0) pts.reversed() else pts
    }

    private fun convexHull(points: List<IntPt>): List<IntPt> {
        val sorted = points.distinct().sortedWith(compareBy<IntPt> { it.x }.thenBy { it.y })
        if (sorted.size <= 3) return sorted

        val lower = ArrayList<IntPt>()
        for (p in sorted) {
            while (lower.size >= 2 && crossI(lower[lower.size - 2], lower[lower.size - 1], p) <= 0L) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }

        val upper = ArrayList<IntPt>()
        for (i in sorted.indices.reversed()) {
            val p = sorted[i]
            while (upper.size >= 2 && crossI(upper[upper.size - 2], upper[upper.size - 1], p) <= 0L) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }

        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        lower.addAll(upper)
        return lower
    }

    private fun crossI(o: IntPt, a: IntPt, b: IntPt): Long {
        return (a.x - o.x).toLong() * (b.y - o.y).toLong() -
            (a.y - o.y).toLong() * (b.x - o.x).toLong()
    }

    private fun crossF(o: Pt, a: Pt, b: Pt): Float {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    }

    private fun crossCoords(a: Pt, b: Pt, px: Float, py: Float): Float {
        return (b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)
    }

    private fun polygonArea(pts: List<Pt>): Float {
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(sum * 0.5).toFloat()
    }

    private fun isValidConvexQuad(
        pts: List<Pt>,
        minAngle: Double = 48.0,
        maxAngle: Double = 135.0
    ): Boolean {
        if (pts.size != 4) return false
        var sign = 0
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val c = crossF(p0, p1, p2)
            if (abs(c) < 1f) return false
            val curSign = if (c > 0f) 1 else -1
            if (sign == 0) sign = curSign
            else if (sign != curSign) return false

            val v1x = (p0.x - p1.x).toDouble()
            val v1y = (p0.y - p1.y).toDouble()
            val v2x = (p2.x - p1.x).toDouble()
            val v2y = (p2.y - p1.y).toDouble()
            val len1 = sqrt(v1x * v1x + v1y * v1y)
            val len2 = sqrt(v2x * v2x + v2y * v2y)
            if (len1 < 10.0 || len2 < 10.0) return false
            val cosAngle = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val angleDeg = Math.toDegrees(acos(cosAngle))
            if (angleDeg < minAngle || angleDeg > maxAngle) return false
        }
        return true
    }
}

package com.clearscan.pdf.engine

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Normalized [0..1] detected visual guide line overlaid during the animated
 * "Rata Cetak" alignment process (character baselines & table/margin guides).
 */
data class DeskewGuideLine(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val isVertical: Boolean
)

/**
 * Result of analyzing a post-crop document image for start-to-end character baselines,
 * left/right text margins, and table column/row geometry.
 */
data class RectificationResult(
    /** CW-positive rigid rotation angle in degrees (used when [rectifyQuad] is null). */
    val deskewAngleDeg: Float,
    /**
     * Unclamped normalized quad in post-crop coordinates mapping distorted content
     * directly to an upright, orthogonal, print-flat rectangle (may lie slightly outside 0..1).
     */
    val rectifyQuad: CropQuad?,
    val textLineCount: Int,
    val verticalGuideCount: Int,
    val confidence: Float,
    val summary: String,
    val horizontalGuides: List<DeskewGuideLine> = emptyList(),
    val verticalGuides: List<DeskewGuideLine> = emptyList(),
    val textBoxes: List<DetectedTextBox> = emptyList(),
    val detectedWordCount: Int = 0,
    val ocrEngineTag: String = "Struktural"
)

/**
 * Print-ready 2D document rectifier ("Rata Cetak Otomatis").
 *
 * Combines:
 * 1. Optional on-device Neural OCR line/word boxes (ML Kit) for high-precision baselines & margins.
 * 2. Shadow/yellow-invariant ink extraction (local background subtraction).
 * 3. Long vertical/horizontal table border detection (run-length + thinness filter).
 * 4. Character-level start-to-end text-line baseline tracking with Huber IRLS (structural fallback).
 * 5. First-letter & last-letter margin RANSAC for plain-text paragraphs without table borders.
 * 6. 2D slope-field fitting (keystone + shear) producing either a precise rigid rotation
 *    or an unclamped zero-clipping homography quad with optional Pass-2 residual refinement.
 */
object TextGridRectifier {

    private const val MAX_DIM = 960
    private const val MIN_INK_PIXELS = 80

    private data class SlopeObs(val pos: Double, val slope: Double, val weight: Double)
    private data class MarginFit(
        val meanX: Double,
        val slope: Double,
        val spanY: Double,
        val c: Double,
        val minY: Double,
        val maxY: Double
    )

    private data class FieldConsensus(
        val inlierWeightFrac: Double,
        val weightedMedianResidual: Double,
        val inlierCount: Int
    )

    private class Glyph(
        var minX: Int,
        var maxX: Int,
        var minY: Int,
        var maxY: Int,
        var area: Int
    ) {
        val cx: Float get() = (minX + maxX) * 0.5f
        val cy: Float get() = (minY + maxY) * 0.5f
        val w: Int get() = maxX - minX + 1
        val h: Int get() = maxY - minY + 1
    }

    private class TextLine(
        val glyphs: MutableList<Glyph>,
        var lastX: Float,
        var lastBaseY: Float,
        var estSlope: Float = 0f
    )

    fun analyze(
        src: ImageBuffer,
        externalText: TextDetectionResult? = null
    ): RectificationResult {
        val small = ImageOps.downsample(src, MAX_DIM)
        val w = small.width
        val h = small.height
        val neuralText = externalText?.takeIf { it.engineTag.contains("Neural") }
        val outEngineTag = externalText?.engineTag ?: "Struktural"
        val outWordCount = externalText?.wordCount ?: 0
        if (w < 60 || h < 60) {
            return RectificationResult(
                0f, null, 0, 0, 0f, "Ukuran terlalu kecil",
                detectedWordCount = outWordCount,
                ocrEngineTag = outEngineTag
            )
        }

        val n = w * h
        val gray = FloatArray(n) { ImageOps.luminance(small.pixels[it]) }
        val bg = estimateGrayBackground(gray, w, h)

        val diff = FloatArray(n)
        var sum = 0.0
        var sumSq = 0.0
        for (i in 0 until n) {
            val d = (bg[i] - gray[i]).coerceAtLeast(0f)
            diff[i] = d
            sum += d
            sumSq += d * d
        }
        val mean = (sum / n).toFloat()
        val variance = (sumSq / n - mean * mean).toFloat().coerceAtLeast(0f)
        val threshold = max(18f, mean + 1.15f * sqrt(variance))

        val ink = BooleanArray(n)
        var inkCount = 0
        for (i in 0 until n) {
            if (diff[i] >= threshold) {
                ink[i] = true
                inkCount++
            }
        }
        if (inkCount < MIN_INK_PIXELS && (neuralText == null || neuralText.lines.size < 2)) {
            return RectificationResult(
                0f, null, 0, 0, 0f, "Halaman kosong",
                detectedWordCount = outWordCount,
                ocrEngineTag = outEngineTag
            )
        }

        // Step 3: Separate vertical & horizontal thin table borders from character glyphs
        val vEdge = BooleanArray(n)
        val hEdge = BooleanArray(n)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                if (!ink[idx]) continue

                // Vertical run allowing +/-1px horizontal drift
                var vRun = 1
                for (dy in 1..6) {
                    val ny = y + dy
                    if (ny >= h) break
                    val nr = ny * w
                    if (ink[nr + x] || ink[nr + x - 1] || ink[nr + x + 1]) vRun++ else break
                }
                for (dy in 1..6) {
                    val ny = y - dy
                    if (ny < 0) break
                    val nr = ny * w
                    if (ink[nr + x] || ink[nr + x - 1] || ink[nr + x + 1]) vRun++ else break
                }
                var hThick = 1
                for (dx in 1..4) {
                    if (x + dx < w && ink[row + x + dx]) hThick++ else break
                }
                for (dx in 1..4) {
                    if (x - dx >= 0 && ink[row + x - dx]) hThick++ else break
                }
                if (vRun >= 11 && hThick <= 4) vEdge[idx] = true

                // Horizontal run allowing +/-1px vertical drift
                var hRun = 1
                for (dx in 1..8) {
                    val nx = x + dx
                    if (nx >= w) break
                    if (ink[row + nx] || ink[row - w + nx] || ink[row + w + nx]) hRun++ else break
                }
                for (dx in 1..8) {
                    val nx = x - dx
                    if (nx < 0) break
                    if (ink[row + nx] || ink[row - w + nx] || ink[row + w + nx]) hRun++ else break
                }
                var vThick = 1
                for (dy in 1..4) {
                    if (y + dy < h && ink[(y + dy) * w + x]) vThick++ else break
                }
                for (dy in 1..4) {
                    if (y - dy >= 0 && ink[(y - dy) * w + x]) vThick++ else break
                }
                if (hRun >= 14 && vThick <= 4) hEdge[idx] = true
            }
        }

        val vertObs = ArrayList<SlopeObs>()
        val horizObs = ArrayList<SlopeObs>()
        val rawVertGuides = ArrayList<Pair<Double, DeskewGuideLine>>()
        val rawTextGuides = ArrayList<Pair<Double, DeskewGuideLine>>()
        val rawRuleGuides = ArrayList<Pair<Double, DeskewGuideLine>>()
        val invW = (w - 1).coerceAtLeast(1).toFloat()
        val invH = (h - 1).coerceAtLeast(1).toFloat()
        val queue = IntArray(n)
        val visited = BooleanArray(n)

        // Vertical table rules: fit x = k*y + c
        val minVertLen = max(28, (h * 0.10f).toInt())
        for (i in 0 until n) {
            if (!vEdge[i] || visited[i]) continue
            var head = 0
            var tail = 0
            visited[i] = true
            queue[tail++] = i
            var minY = h
            var maxY = 0
            var sx = 0.0
            var sy = 0.0
            var syy = 0.0
            var sxy = 0.0
            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                sx += cx
                sy += cy
                syy += cy.toDouble() * cy
                sxy += cx.toDouble() * cy
                val y0 = max(0, cy - 2)
                val y1 = min(h - 1, cy + 2)
                val x0 = max(0, cx - 2)
                val x1 = min(w - 1, cx + 2)
                for (ny in y0..y1) {
                    val nr = ny * w
                    for (nx in x0..x1) {
                        val nb = nr + nx
                        if (vEdge[nb] && !visited[nb]) {
                            visited[nb] = true
                            queue[tail++] = nb
                        }
                    }
                }
            }
            val spanY = maxY - minY + 1
            if (spanY >= minVertLen && tail >= minVertLen) {
                val mx = sx / tail
                val my = sy / tail
                val vyy = syy - tail * my * my
                val vxy = sxy - tail * mx * my
                if (vyy > 10.0) {
                    val slope = vxy / vyy
                    if (abs(slope) < 0.32) {
                        var errSq = 0.0
                        for (k in 0 until tail) {
                            val cx = queue[k] % w
                            val cy = queue[k] / w
                            val err = cx - (mx + slope * (cy - my))
                            errSq += err * err
                        }
                        if (sqrt(errSq / tail) < 3.5) {
                            vertObs.add(SlopeObs(mx, slope, spanY.toDouble()))
                            val gx1 = ((mx + slope * (minY - my)) / invW).toFloat().coerceIn(0f, 1f)
                            val gy1 = (minY / invH).coerceIn(0f, 1f)
                            val gx2 = ((mx + slope * (maxY - my)) / invW).toFloat().coerceIn(0f, 1f)
                            val gy2 = (maxY / invH).coerceIn(0f, 1f)
                            rawVertGuides.add(spanY.toDouble() to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = true))
                        }
                    }
                }
            }
        }

        // Horizontal table rules: fit y = m*x + b
        visited.fill(false)
        val minHorizLen = max(28, (w * 0.12f).toInt())
        for (i in 0 until n) {
            if (!hEdge[i] || visited[i]) continue
            var head = 0
            var tail = 0
            visited[i] = true
            queue[tail++] = i
            var minX = w
            var maxX = 0
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var sxy = 0.0
            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                sx += cx
                sy += cy
                sxx += cx.toDouble() * cx
                sxy += cx.toDouble() * cy
                val y0 = max(0, cy - 2)
                val y1 = min(h - 1, cy + 2)
                val x0 = max(0, cx - 2)
                val x1 = min(w - 1, cx + 2)
                for (ny in y0..y1) {
                    val nr = ny * w
                    for (nx in x0..x1) {
                        val nb = nr + nx
                        if (hEdge[nb] && !visited[nb]) {
                            visited[nb] = true
                            queue[tail++] = nb
                        }
                    }
                }
            }
            val spanX = maxX - minX + 1
            if (spanX >= minHorizLen && tail >= minHorizLen) {
                val mx = sx / tail
                val my = sy / tail
                val vxx = sxx - tail * mx * mx
                val vxy = sxy - tail * mx * my
                if (vxx > 10.0) {
                    val slope = vxy / vxx
                    if (abs(slope) < 0.32) {
                        var errSq = 0.0
                        for (k in 0 until tail) {
                            val cx = queue[k] % w
                            val cy = queue[k] / w
                            val err = cy - (my + slope * (cx - mx))
                            errSq += err * err
                        }
                        if (sqrt(errSq / tail) < 3.5) {
                            horizObs.add(SlopeObs(my, slope, spanX.toDouble()))
                            val gx1 = (minX / invW).coerceIn(0f, 1f)
                            val gy1 = ((my + slope * (minX - mx)) / invH).toFloat().coerceIn(0f, 1f)
                            val gx2 = (maxX / invW).coerceIn(0f, 1f)
                            val gy2 = ((my + slope * (maxX - mx)) / invH).toFloat().coerceIn(0f, 1f)
                            rawRuleGuides.add(spanX.toDouble() to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = false))
                        }
                    }
                }
            }
        }

        // Step 4: Text-line baselines from on-device Neural OCR (preferred) or structural glyphs
        var textLineCount = 0
        val lineStarts = ArrayList<Pair<Double, Double>>() // (y, x)
        val lineEnds = ArrayList<Pair<Double, Double>>()   // (y, x)
        val detectedBoxes = ArrayList<DetectedTextBox>()
        var neuralSkippedIllustration = false

        if (neuralText != null) {
            if (neuralText.lines.size >= 2) {
                for (line in neuralText.lines) {
                    val trimmed = line.text.trim()
                    if (trimmed.length < 2) continue
                    val tlX = line.topLeft.x * invW
                    val tlY = line.topLeft.y * invH
                    val trX = line.topRight.x * invW
                    val trY = line.topRight.y * invH
                    val brX = line.bottomRight.x * invW
                    val brY = line.bottomRight.y * invH
                    val blX = line.bottomLeft.x * invW
                    val blY = line.bottomLeft.y * invH

                    val spanX = (max(trX, brX) - min(tlX, blX)).toDouble()
                    if (spanX < w * 0.07) continue

                    val slope: Double
                    val intercept: Double
                    if (line.words.size >= 3) {
                        val wc = line.words.size
                        val xs = DoubleArray(wc) { 0.5 * (line.words[it].bottomLeft.x + line.words[it].bottomRight.x) * invW }
                        val ys = DoubleArray(wc) { 0.5 * (line.words[it].bottomLeft.y + line.words[it].bottomRight.y) * invH }
                        val fit = fitHuberLine(xs, ys, wc, delta = 1.8, iterations = 5)
                        if (fit != null) {
                            slope = fit.first
                            intercept = fit.second
                        } else {
                            val dxb = (brX - blX).toDouble()
                            if (abs(dxb) < 1.0) continue
                            slope = (brY - blY).toDouble() / dxb
                            intercept = blY - slope * blX
                        }
                    } else {
                        val dxb = (brX - blX).toDouble()
                        if (abs(dxb) < 1.0) continue
                        slope = (brY - blY).toDouble() / dxb
                        intercept = blY - slope * blX
                    }
                    if (abs(slope) >= 0.34) continue

                    val midX = 0.5 * (blX + brX)
                    val yCenter = slope * midX + intercept
                    horizObs.add(SlopeObs(yCenter, slope, spanX * 1.8))

                    val gx1 = (blX / invW).coerceIn(0f, 1f)
                    val gy1 = ((slope * blX + intercept) / invH).toFloat().coerceIn(0f, 1f)
                    val gx2 = (brX / invW).coerceIn(0f, 1f)
                    val gy2 = ((slope * brX + intercept) / invH).toFloat().coerceIn(0f, 1f)
                    rawTextGuides.add(spanX to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = false))

                    detectedBoxes.add(
                        DetectedTextBox(
                            text = trimmed,
                            topLeft = line.topLeft,
                            topRight = line.topRight,
                            bottomRight = line.bottomRight,
                            bottomLeft = line.bottomLeft
                        )
                    )
                    textLineCount++
                    lineStarts.add(0.5 * (tlY + blY) to 0.5 * (tlX + blX))
                    lineEnds.add(0.5 * (trY + brY) to 0.5 * (trX + brX))
                }
            } else {
                // Pure illustration/photo verified by Neural OCR: do NOT run noisy glyph tracking
                neuralSkippedIllustration = true
            }
        } else {
            val textOnly = BooleanArray(n) { ink[it] && !vEdge[it] && !hEdge[it] }
            visited.fill(false)
            val glyphs = ArrayList<Glyph>()
            val maxGlyphH = (h * 0.07f).toInt().coerceAtLeast(8)
            val maxGlyphW = (w * 0.14f).toInt().coerceAtLeast(8)
            for (i in 0 until n) {
                if (!textOnly[i] || visited[i]) continue
                var head = 0
                var tail = 0
                visited[i] = true
                queue[tail++] = i
                var minX = w
                var maxX = 0
                var minY = h
                var maxY = 0
                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % w
                    val cy = cur / w
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    val y0 = max(0, cy - 1)
                    val y1 = min(h - 1, cy + 1)
                    val x0 = max(0, cx - 1)
                    val x1 = min(w - 1, cx + 1)
                    for (ny in y0..y1) {
                        val nr = ny * w
                        for (nx in x0..x1) {
                            val nb = nr + nx
                            if (textOnly[nb] && !visited[nb]) {
                                visited[nb] = true
                                queue[tail++] = nb
                            }
                        }
                    }
                }
                val gh = maxY - minY + 1
                val gw = maxX - minX + 1
                if (gh in 3..maxGlyphH && gw in 2..maxGlyphW && tail >= 5) {
                    glyphs.add(Glyph(minX, maxX, minY, maxY, tail))
                }
            }

            if (glyphs.size >= 8) {
                val heights = glyphs.map { it.h }.sorted()
                val medH = heights[heights.size / 2].toFloat().coerceIn(5f, 28f)
                val filtered = glyphs
                    .filter { it.h >= medH * 0.45f && it.h <= medH * 2.2f }
                    .sortedBy { it.minX }

                val activeLines = ArrayList<TextLine>()
                for (gl in filtered) {
                    var bestLine: TextLine? = null
                    var bestScore = Double.MAX_VALUE
                    val gx = gl.cx
                    val gy = gl.maxY.toFloat()
                    for (ln in activeLines) {
                        val dx = gx - ln.lastX
                        if (dx < -medH * 0.3f || dx > medH * 4.5f) continue
                        val predY = ln.lastBaseY + ln.estSlope * dx
                        val dy = abs(gy - predY)
                        if (dy <= medH * 0.70f) {
                            val score = dy * 2.0 + dx * 0.15
                            if (score < bestScore) {
                                bestScore = score
                                bestLine = ln
                            }
                        }
                    }
                    if (bestLine == null) {
                        activeLines.add(TextLine(mutableListOf(gl), gx, gy))
                    } else {
                        bestLine.glyphs.add(gl)
                        if (bestLine.glyphs.size >= 3) {
                            val first = bestLine.glyphs.first()
                            val span = gx - first.cx
                            if (span > medH * 2f) {
                                val s = (gy - first.maxY) / span
                                if (abs(s) < 0.32f) {
                                    bestLine.estSlope = bestLine.estSlope * 0.6f + s * 0.4f
                                }
                            }
                        }
                        bestLine.lastX = gx
                        bestLine.lastBaseY = gy
                    }
                }

                val minLineSpan = max(42, (w * 0.14f).toInt()).toDouble()
                for (ln in activeLines) {
                    if (ln.glyphs.size < 5) continue
                    val first = ln.glyphs.first()
                    val last = ln.glyphs.last()
                    val spanX = (last.maxX - first.minX).toDouble()
                    if (spanX < minLineSpan) continue

                    val inkSpanRatio = ln.glyphs.sumOf { it.w }.toDouble() / max(1.0, spanX)
                    if (inkSpanRatio < 0.22) continue

                    val gaps = DoubleArray(ln.glyphs.size - 1) { k ->
                        (ln.glyphs[k + 1].minX - ln.glyphs[k].maxX).toDouble().coerceAtLeast(0.0)
                    }
                    gaps.sort()
                    val medGap = gaps[gaps.size / 2]
                    if (medGap > medH * 3.0) continue

                    val gCount = ln.glyphs.size
                    val xs = DoubleArray(gCount) { ln.glyphs[it].cx.toDouble() }
                    val ys = DoubleArray(gCount) { ln.glyphs[it].maxY.toDouble() }
                    val fit = fitHuberLine(xs, ys, gCount, delta = 1.5, iterations = 5) ?: continue
                    val m = fit.first
                    val b = fit.second
                    if (abs(m) >= 0.32) continue

                    // Reject noisy lines with large baseline residual
                    var errSq = 0.0
                    var inliers = 0
                    val maxErr = (medH * 0.65f).toDouble()
                    for (k in 0 until gCount) {
                        val r = abs(ys[k] - (m * xs[k] + b))
                        if (r <= maxErr) {
                            errSq += r * r
                            inliers++
                        }
                    }
                    val rmse = if (inliers > 0) sqrt(errSq / inliers) else Double.MAX_VALUE
                    if (inliers < 4 || rmse >= medH * 0.45) continue
                    if (gCount == 5 && rmse >= medH * 0.25) continue

                    val yCenter = m * (first.minX + spanX * 0.5) + b
                    horizObs.add(SlopeObs(yCenter, m, spanX * 1.4))
                    val gx1 = (first.minX / invW).coerceIn(0f, 1f)
                    val gy1 = ((m * first.minX + b) / invH).toFloat().coerceIn(0f, 1f)
                    val gx2 = (last.maxX / invW).coerceIn(0f, 1f)
                    val gy2 = ((m * last.maxX + b) / invH).toFloat().coerceIn(0f, 1f)
                    rawTextGuides.add(spanX to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = false))

                    val boxMinY = (ln.glyphs.minOf { it.minY } / invH).coerceIn(0f, 1f)
                    val boxMaxY = (ln.glyphs.maxOf { it.maxY } / invH).coerceIn(0f, 1f)
                    detectedBoxes.add(
                        DetectedTextBox(
                            text = "",
                            topLeft = PointF2D(gx1, boxMinY),
                            topRight = PointF2D(gx2, boxMinY),
                            bottomRight = PointF2D(gx2, boxMaxY),
                            bottomLeft = PointF2D(gx1, boxMaxY)
                        )
                    )
                    textLineCount++
                    lineStarts.add(first.cy.toDouble() to first.minX.toDouble())
                    lineEnds.add(last.cy.toDouble() to last.maxX.toDouble())
                }
            }
        }

        // Step 5: First-letter & last-letter margin RANSAC (handles plain paragraphs without table lines)
        fitMarginRansac(lineStarts, h)?.let { mf ->
            vertObs.add(SlopeObs(mf.meanX, mf.slope, mf.spanY * 0.9))
            val gx1 = ((mf.slope * mf.minY + mf.c) / invW).toFloat().coerceIn(0f, 1f)
            val gy1 = (mf.minY / invH).toFloat().coerceIn(0f, 1f)
            val gx2 = ((mf.slope * mf.maxY + mf.c) / invW).toFloat().coerceIn(0f, 1f)
            val gy2 = (mf.maxY / invH).toFloat().coerceIn(0f, 1f)
            rawVertGuides.add(mf.spanY * 0.95 to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = true))
        }
        fitMarginRansac(lineEnds, h)?.let { mf ->
            vertObs.add(SlopeObs(mf.meanX, mf.slope, mf.spanY * 0.8))
            val gx1 = ((mf.slope * mf.minY + mf.c) / invW).toFloat().coerceIn(0f, 1f)
            val gy1 = (mf.minY / invH).toFloat().coerceIn(0f, 1f)
            val gx2 = ((mf.slope * mf.maxY + mf.c) / invW).toFloat().coerceIn(0f, 1f)
            val gy2 = (mf.maxY / invH).toFloat().coerceIn(0f, 1f)
            rawVertGuides.add(mf.spanY * 0.85 to DeskewGuideLine(gx1, gy1, gx2, gy2, isVertical = true))
        }

        // Prioritize character baselines + longest table rows (max 28) and longest vertical guides (max 10)
        val horizontalGuides = (rawTextGuides.sortedByDescending { it.first }.take(20) +
            rawRuleGuides.sortedByDescending { it.first }.take(14))
            .map { it.second }
            .take(28)
        val verticalGuides = rawVertGuides
            .sortedByDescending { it.first }
            .map { it.second }
            .take(10)

        // Step 6: Fit 2D slope fields and choose rigid rotation vs 2D print-flat homography
        if (neuralSkippedIllustration && (rawRuleGuides.size < 4 || rawVertGuides.size < 2)) {
            return RectificationResult(
                deskewAngleDeg = 0f,
                rectifyQuad = null,
                textLineCount = textLineCount,
                verticalGuideCount = 0,
                confidence = 0.9f,
                summary = "Sudah lurus (ilustrasi/grafis)",
                horizontalGuides = emptyList(),
                verticalGuides = emptyList(),
                textBoxes = emptyList(),
                detectedWordCount = outWordCount,
                ocrEngineTag = outEngineTag
            )
        }

        if (horizObs.size < 2) {
            val dr = AutoDeskewer.detectSkewAngle(src)
            val trusted = dr.confidence >= 1.85f && abs(dr.angleDegrees) <= 8.0f
            val angle = if (trusted) dr.angleDegrees else 0f
            val summary = if (!trusted || abs(angle) < 0.15f) {
                "Sudah lurus"
            } else {
                "Proyeksi • ${formatDeg(angle)}"
            }
            return RectificationResult(
                deskewAngleDeg = angle,
                rectifyQuad = null,
                textLineCount = textLineCount,
                verticalGuideCount = 0,
                confidence = if (trusted) dr.confidence else 0.5f,
                summary = summary,
                horizontalGuides = horizontalGuides,
                verticalGuides = verticalGuides,
                textBoxes = detectedBoxes,
                detectedWordCount = outWordCount,
                ocrEngineTag = outEngineTag
            )
        }

        val hMinPos = horizObs.minOf { it.pos }
        val hMaxPos = horizObs.maxOf { it.pos }
        val canFitHorizKeystone = horizObs.size >= 6 &&
            hMinPos < h * 0.42 &&
            hMaxPos > h * 0.58 &&
            (hMaxPos - hMinPos) >= h * 0.42
        val constHFit = doubleArrayOf(0.0, weightedMedianSlope(horizObs))
        val hFit = if (canFitHorizKeystone) {
            val candFit = fitLinearFieldRobust(horizObs)
            val candCons = evaluateLinearFieldConsensus(horizObs, candFit, 0.026)
            if (candCons.inlierCount >= 5 && candCons.inlierWeightFrac >= 0.72 && candCons.weightedMedianResidual <= 0.015) {
                candFit
            } else {
                constHFit
            }
        } else {
            constHFit
        }
        val hCons = evaluateLinearFieldConsensus(horizObs, hFit, 0.026)
        val horizTrusted = hCons.inlierCount >= 3 && hCons.inlierWeightFrac >= 0.68 && hCons.weightedMedianResidual <= 0.016
        if (!horizTrusted) {
            return RectificationResult(
                deskewAngleDeg = 0f,
                rectifyQuad = null,
                textLineCount = textLineCount,
                verticalGuideCount = 0,
                confidence = 0.6f,
                summary = "Sudah lurus (grafis/ilustrasi)",
                horizontalGuides = emptyList(),
                verticalGuides = emptyList(),
                textBoxes = emptyList(),
                detectedWordCount = outWordCount,
                ocrEngineTag = outEngineTag
            )
        }

        var mTop = hFit[1]
        var mBot = hFit[0] * h + hFit[1]
        if (abs(mTop - mBot) > 0.14) {
            val mid = (mTop + mBot) * 0.5
            val sign = if (mBot >= mTop) 1.0 else -1.0
            mTop = mid - sign * 0.07
            mBot = mid + sign * 0.07
        }
        val mMid = (mTop + mBot) * 0.5
        val rawDeg = (-Math.toDegrees(atan(mMid))).toFloat()
        val pureDeskewDeg = if (abs(rawDeg) < 0.15f) 0f else (rawDeg * 10f).roundToInt() / 10f

        var kL = -mMid
        var kR = -mMid
        var trustedVertCount = 0
        if (vertObs.size >= 2) {
            val vMinPos = vertObs.minOf { it.pos }
            val vMaxPos = vertObs.maxOf { it.pos }
            val canFitVertKeystone = vMinPos < w * 0.45 &&
                vMaxPos > w * 0.55 &&
                (vMaxPos - vMinPos) >= w * 0.32
            if (vertObs.size == 2) {
                val substantial = vertObs.all { it.weight >= h * 0.24 }
                val consistent = abs(vertObs[0].slope - vertObs[1].slope) <= 0.18
                if (substantial && consistent) {
                    val vFit = if (canFitVertKeystone) fitLinearFieldRobust(vertObs) else doubleArrayOf(0.0, weightedMedianSlope(vertObs))
                    var candKL = vFit[1]
                    var candKR = vFit[0] * w + vFit[1]
                    if (abs(candKL - candKR) > 0.18) {
                        val mid = (candKL + candKR) * 0.5
                        val sign = if (candKR >= candKL) 1.0 else -1.0
                        candKL = mid - sign * 0.09
                        candKR = mid + sign * 0.09
                    }
                    if (abs(0.5 * (candKL + candKR) + mMid) <= 0.16) {
                        kL = candKL
                        kR = candKR
                        trustedVertCount = 2
                    }
                }
            } else {
                val candVFit = if (canFitVertKeystone) fitLinearFieldRobust(vertObs) else doubleArrayOf(0.0, weightedMedianSlope(vertObs))
                val vCons = evaluateLinearFieldConsensus(vertObs, candVFit, 0.030)
                if (vCons.inlierCount >= 2 && vCons.inlierWeightFrac >= 0.68 && vCons.weightedMedianResidual <= 0.018) {
                    var candKL = candVFit[1]
                    var candKR = candVFit[0] * w + candVFit[1]
                    if (abs(candKL - candKR) > 0.18) {
                        val mid = (candKL + candKR) * 0.5
                        val sign = if (candKR >= candKL) 1.0 else -1.0
                        candKL = mid - sign * 0.09
                        candKR = mid + sign * 0.09
                    }
                    if (abs(0.5 * (candKL + candKR) + mMid) <= 0.16) {
                        kL = candKL
                        kR = candKR
                        trustedVertCount = vCons.inlierCount
                    }
                }
            }
        } else if (vertObs.size == 1) {
            val k = vertObs[0].slope
            if (vertObs[0].weight >= h * 0.22 && abs(k + mMid) <= 0.16) {
                kL = k
                kR = k
                trustedVertCount = 1
            }
        }

        val horizKeystone = abs(mBot - mTop)
        val vertKeystone = abs(kR - kL)
        val shear = abs(0.5 * (kL + kR) + mMid)
        val nonRigid = max(max(horizKeystone, vertKeystone), shear)

        if (nonRigid >= 0.012) {
            val safeQuad = buildZeroClipRectifyQuad(ink, w, h, mTop, mBot, kL, kR)
            if (safeQuad != null) {
                val refinedQuad = refineResidualAngleIfImproved(small, safeQuad)
                return RectificationResult(
                    deskewAngleDeg = 0f,
                    rectifyQuad = refinedQuad,
                    textLineCount = textLineCount,
                    verticalGuideCount = trustedVertCount,
                    confidence = 2.2f,
                    summary = buildSummary(is2D = true, angleDeg = 0f, textLines = textLineCount, vertGuides = trustedVertCount),
                    horizontalGuides = horizontalGuides,
                    verticalGuides = verticalGuides,
                    textBoxes = detectedBoxes,
                    detectedWordCount = outWordCount,
                    ocrEngineTag = outEngineTag
                )
            }
        }

        return RectificationResult(
            deskewAngleDeg = pureDeskewDeg,
            rectifyQuad = null,
            textLineCount = textLineCount,
            verticalGuideCount = trustedVertCount,
            confidence = 1.8f,
            summary = buildSummary(is2D = false, angleDeg = pureDeskewDeg, textLines = textLineCount, vertGuides = trustedVertCount),
            horizontalGuides = horizontalGuides,
            verticalGuides = verticalGuides,
            textBoxes = detectedBoxes,
            detectedWordCount = outWordCount,
            ocrEngineTag = outEngineTag
        )
    }

    /**
     * Pass-2 precision check: warps the downsampled image with [candidate], checks residual skew
     * via Radon projection, and gently rotates [candidate]'s 4 corners only if doing so strictly
     * reduces residual skew while remaining a valid zero-clipping homography quad.
     */
    private fun refineResidualAngleIfImproved(small: ImageBuffer, candidate: CropQuad): CropQuad {
        val w = small.width.toDouble()
        val h = small.height.toDouble()
        val maxX = (small.width - 1).toDouble()
        val maxY = (small.height - 1).toDouble()

        val warped1 = PerspectiveWarper.warpRectify(small, candidate)
        val res1 = AutoDeskewer.detectSkewAngle(warped1)
        val absRes1 = abs(res1.angleDegrees)
        if (absRes1 < 0.25f || absRes1 > 2.2f || res1.confidence < 1.35f) {
            return candidate
        }

        // Convert normalized quad corners into pixel space, rotate around centroid by -res1
        val ptsPx = candidate.asList().map {
            doubleArrayOf(it.x.toDouble() * maxX, it.y.toDouble() * maxY)
        }
        val cx = ptsPx.sumOf { it[0] } * 0.25
        val cy = ptsPx.sumOf { it[1] } * 0.25
        val rad = Math.toRadians((-res1.angleDegrees).toDouble())
        val cosA = cos(rad)
        val sinA = sin(rad)

        val rotatedPx = Array(4) { i ->
            val dx = ptsPx[i][0] - cx
            val dy = ptsPx[i][1] - cy
            doubleArrayOf(
                cx + dx * cosA - dy * sinA,
                cy + dx * sinA + dy * cosA
            )
        }
        if (!isValidRectifyQuad(rotatedPx, w, h, marginFrac = 0.24)) {
            return candidate
        }

        val refined = CropQuad(
            topLeft = PointF2D((rotatedPx[0][0] / maxX).toFloat(), (rotatedPx[0][1] / maxY).toFloat()),
            topRight = PointF2D((rotatedPx[1][0] / maxX).toFloat(), (rotatedPx[1][1] / maxY).toFloat()),
            bottomRight = PointF2D((rotatedPx[2][0] / maxX).toFloat(), (rotatedPx[2][1] / maxY).toFloat()),
            bottomLeft = PointF2D((rotatedPx[3][0] / maxX).toFloat(), (rotatedPx[3][1] / maxY).toFloat())
        )
        val warped2 = PerspectiveWarper.warpRectify(small, refined)
        val res2 = AutoDeskewer.detectSkewAngle(warped2)
        return if (abs(res2.angleDegrees) < absRes1 - 0.05f) refined else candidate
    }

    private fun buildZeroClipRectifyQuad(
        ink: BooleanArray,
        w: Int,
        h: Int,
        mTop: Double,
        mBot: Double,
        kL: Double,
        kR: Double
    ): CropQuad? {
        val wd = w.toDouble()
        val hd = h.toDouble()
        val maxX = (w - 1).toDouble()
        val maxY = (h - 1).toDouble()

        val tl = intersect(-mTop, 1.0, mTop * wd * 0.5, 1.0, -kL, kL * hd * 0.5) ?: return null
        val tr = intersect(-mTop, 1.0, mTop * wd * 0.5, 1.0, -kR, kR * hd * 0.5 - wd) ?: return null
        val br = intersect(-mBot, 1.0, mBot * wd * 0.5 - hd, 1.0, -kR, kR * hd * 0.5 - wd) ?: return null
        val bl = intersect(-mBot, 1.0, mBot * wd * 0.5 - hd, 1.0, -kL, kL * hd * 0.5) ?: return null

        val rawCorners = arrayOf(tl, tr, br, bl)
        if (!isValidRectifyQuad(rawCorners, wd, hd, marginFrac = 0.22)) return null

        val rectCorners = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf(maxX, 0.0),
            doubleArrayOf(maxX, maxY),
            doubleArrayOf(0.0, maxY)
        )
        val hFwd = PerspectiveWarper.solveHomography(rawCorners, rectCorners) ?: return null
        val hInv = PerspectiveWarper.solveHomography(rectCorners, rawCorners) ?: return null

        // Ink bounding box (ignore outermost 2px scan border artifacts)
        var inkMinX = w
        var inkMaxX = -1
        var inkMinY = h
        var inkMaxY = -1
        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                if (ink[row + x]) {
                    if (x < inkMinX) inkMinX = x
                    if (x > inkMaxX) inkMaxX = x
                    if (y < inkMinY) inkMinY = y
                    if (y > inkMaxY) inkMaxY = y
                }
            }
        }

        var dstL = 0.0
        var dstR = maxX
        var dstT = 0.0
        var dstB = maxY

        if (inkMaxX > inkMinX && inkMaxY > inkMinY) {
            val inkCorners = arrayOf(
                doubleArrayOf(inkMinX.toDouble(), inkMinY.toDouble()),
                doubleArrayOf(inkMaxX.toDouble(), inkMinY.toDouble()),
                doubleArrayOf(inkMaxX.toDouble(), inkMaxY.toDouble()),
                doubleArrayOf(inkMinX.toDouble(), inkMaxY.toDouble())
            )
            var uMin = Double.MAX_VALUE
            var uMax = -Double.MAX_VALUE
            var vMin = Double.MAX_VALUE
            var vMax = -Double.MAX_VALUE
            for (pt in inkCorners) {
                val p = projectPoint(hFwd, pt[0], pt[1]) ?: continue
                if (p[0] < uMin) uMin = p[0]
                if (p[0] > uMax) uMax = p[0]
                if (p[1] < vMin) vMin = p[1]
                if (p[1] > vMax) vMax = p[1]
            }
            val marginX = 0.015 * wd
            val marginY = 0.015 * hd
            val capX = 0.10 * wd
            val capY = 0.10 * hd
            if (uMin < marginX) dstL = (uMin - marginX).coerceAtLeast(-capX)
            if (uMax > maxX - marginX) dstR = (uMax + marginX).coerceAtMost(maxX + capX)
            if (vMin < marginY) dstT = (vMin - marginY).coerceAtLeast(-capY)
            if (vMax > maxY - marginY) dstB = (vMax + marginY).coerceAtMost(maxY + capY)
        }

        val sTL = projectPoint(hInv, dstL, dstT) ?: return null
        val sTR = projectPoint(hInv, dstR, dstT) ?: return null
        val sBR = projectPoint(hInv, dstR, dstB) ?: return null
        val sBL = projectPoint(hInv, dstL, dstB) ?: return null

        val safeCorners = arrayOf(sTL, sTR, sBR, sBL)
        if (!isValidRectifyQuad(safeCorners, wd, hd, marginFrac = 0.24)) return null

        // Intentionally UNCLAMPED so out-of-frame expansion preserves edge characters
        return CropQuad(
            topLeft = PointF2D((sTL[0] / maxX).toFloat(), (sTL[1] / maxY).toFloat()),
            topRight = PointF2D((sTR[0] / maxX).toFloat(), (sTR[1] / maxY).toFloat()),
            bottomRight = PointF2D((sBR[0] / maxX).toFloat(), (sBR[1] / maxY).toFloat()),
            bottomLeft = PointF2D((sBL[0] / maxX).toFloat(), (sBL[1] / maxY).toFloat())
        )
    }

    private fun isValidRectifyQuad(
        pts: Array<DoubleArray>,
        w: Double,
        h: Double,
        marginFrac: Double = 0.22
    ): Boolean {
        val minX = -marginFrac * w
        val maxX = (1.0 + marginFrac) * w
        val minY = -marginFrac * h
        val maxY = (1.0 + marginFrac) * h
        for (p in pts) {
            if (!p[0].isFinite() || !p[1].isFinite()) return false
            if (p[0] < minX || p[0] > maxX || p[1] < minY || p[1] > maxY) return false
        }

        var sign = 0
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val cross = (p1[0] - p0[0]) * (p2[1] - p0[1]) - (p1[1] - p0[1]) * (p2[0] - p0[0])
            if (abs(cross) < 1.0) return false
            val cur = if (cross > 0.0) 1 else -1
            if (sign == 0) sign = cur else if (sign != cur) return false

            val v1x = p0[0] - p1[0]
            val v1y = p0[1] - p1[1]
            val v2x = p2[0] - p1[0]
            val v2y = p2[1] - p1[1]
            val len1 = sqrt(v1x * v1x + v1y * v1y)
            val len2 = sqrt(v2x * v2x + v2y * v2y)
            if (len1 < 20.0 || len2 < 20.0) return false
            val cosA = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val deg = Math.toDegrees(acos(cosA))
            if (deg < 72.0 || deg > 108.0) return false
        }

        var area2 = 0.0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            area2 += a[0] * b[1] - b[0] * a[1]
        }
        val ratio = abs(area2 * 0.5) / (w * h)
        return ratio in 0.72..1.35
    }

    private fun projectPoint(h: DoubleArray, x: Double, y: Double): DoubleArray? {
        val denom = h[6] * x + h[7] * y + 1.0
        if (abs(denom) < 1e-8) return null
        return doubleArrayOf(
            (h[0] * x + h[1] * y + h[2]) / denom,
            (h[3] * x + h[4] * y + h[5]) / denom
        )
    }

    private fun intersect(
        a1: Double, b1: Double, c1: Double,
        a2: Double, b2: Double, c2: Double
    ): DoubleArray? {
        val det = a1 * b2 - a2 * b1
        if (abs(det) < 1e-7) return null
        return doubleArrayOf(
            (b1 * c2 - b2 * c1) / det,
            (a2 * c1 - a1 * c2) / det
        )
    }

    private fun fitHuberLine(
        xs: DoubleArray,
        ys: DoubleArray,
        n: Int,
        delta: Double,
        iterations: Int
    ): Pair<Double, Double>? {
        if (n < 2) return null
        var sx = 0.0
        var sy = 0.0
        for (i in 0 until n) {
            sx += xs[i]
            sy += ys[i]
        }
        val mx = sx / n
        val my = sy / n
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - mx
            sxx += dx * dx
            sxy += dx * (ys[i] - my)
        }
        if (sxx < 1.0) return null
        var m = sxy / sxx
        var b = my - m * mx

        for (it in 0 until iterations) {
            var sw = 0.0
            var wx = 0.0
            var wy = 0.0
            var wxx = 0.0
            var wxy = 0.0
            for (i in 0 until n) {
                val r = abs(ys[i] - (m * xs[i] + b))
                val w = if (r <= delta) 1.0 else delta / r
                sw += w
                wx += w * xs[i]
                wy += w * ys[i]
                wxx += w * xs[i] * xs[i]
                wxy += w * xs[i] * ys[i]
            }
            val det = sw * wxx - wx * wx
            if (abs(det) < 1e-9) break
            m = (sw * wxy - wx * wy) / det
            b = (wxx * wy - wx * wxy) / det
        }
        return m to b
    }

    private fun fitLinearFieldRobust(obs: List<SlopeObs>): DoubleArray {
        if (obs.isEmpty()) return doubleArrayOf(0.0, 0.0)
        if (obs.size == 1) return doubleArrayOf(0.0, obs[0].slope)
        var a = 0.0
        var b = weightedMedianSlope(obs)
        val delta = 0.015 // ~0.85 deg Huber threshold
        for (it in 0 until 10) {
            var sw = 0.0
            var sp = 0.0
            var sy = 0.0
            var spp = 0.0
            var spy = 0.0
            for (o in obs) {
                val res = abs(o.slope - (a * o.pos + b))
                val w = o.weight * if (res <= delta) 1.0 else delta / res
                sw += w
                sp += w * o.pos
                sy += w * o.slope
                spp += w * o.pos * o.pos
                spy += w * o.pos * o.slope
            }
            val det = sw * spp - sp * sp
            if (abs(det) < 1e-9) {
                a = 0.0
                if (sw > 1e-9) b = sy / sw
                break
            }
            a = (sw * spy - sp * sy) / det
            b = (spp * sy - sp * spy) / det
        }
        return doubleArrayOf(a, b)
    }

    private fun weightedMedianSlope(obs: List<SlopeObs>): Double {
        if (obs.isEmpty()) return 0.0
        val sorted = obs.sortedBy { it.slope }
        val totalW = sorted.sumOf { it.weight }
        var acc = 0.0
        for (o in sorted) {
            acc += o.weight
            if (acc >= totalW * 0.5) return o.slope
        }
        return sorted.last().slope
    }

    private fun evaluateLinearFieldConsensus(
        obs: List<SlopeObs>,
        fit: DoubleArray,
        inlierTol: Double
    ): FieldConsensus {
        if (obs.isEmpty()) return FieldConsensus(0.0, Double.MAX_VALUE, 0)
        var totalW = 0.0
        var inlierW = 0.0
        var inlierCount = 0
        val resList = ArrayList<Pair<Double, Double>>(obs.size)
        for (o in obs) {
            val res = abs(o.slope - (fit[0] * o.pos + fit[1]))
            totalW += o.weight
            resList.add(res to o.weight)
            if (res <= inlierTol) {
                inlierW += o.weight
                inlierCount++
            }
        }
        resList.sortBy { it.first }
        var acc = 0.0
        var wMed = resList.last().first
        for ((res, w) in resList) {
            acc += w
            if (acc >= totalW * 0.5) {
                wMed = res
                break
            }
        }
        val frac = inlierW / max(1e-9, totalW)
        return FieldConsensus(frac, wMed, inlierCount)
    }

    private fun fitMarginRansac(yxPts: List<Pair<Double, Double>>, h: Int): MarginFit? {
        val n = yxPts.size
        if (n < 5) return null
        val minDy = h * 0.15
        var bestK = 0.0
        var bestC = 0.0
        var bestInliers = 0
        var bestSpanY = 0.0

        for (i in 0 until n) {
            val pi = yxPts[i]
            for (j in i + 1 until n) {
                val pj = yxPts[j]
                val dy = pj.first - pi.first
                if (abs(dy) < minDy) continue
                val k = (pj.second - pi.second) / dy
                if (abs(k) > 0.30) continue
                val c = pi.second - k * pi.first
                var cnt = 0
                var minY = Double.MAX_VALUE
                var maxY = -Double.MAX_VALUE
                for (p in yxPts) {
                    if (abs(p.second - (k * p.first + c)) <= 4.5) {
                        cnt++
                        if (p.first < minY) minY = p.first
                        if (p.first > maxY) maxY = p.first
                    }
                }
                val span = maxY - minY
                if (cnt > bestInliers || (cnt == bestInliers && span > bestSpanY)) {
                    bestInliers = cnt
                    bestSpanY = span
                    bestK = k
                    bestC = c
                }
            }
        }
        if (bestInliers < 5 || bestSpanY < h * 0.22) return null

        val ys = DoubleArray(bestInliers)
        val xs = DoubleArray(bestInliers)
        var idx = 0
        var meanX = 0.0
        var inlierMinY = Double.MAX_VALUE
        var inlierMaxY = -Double.MAX_VALUE
        for (p in yxPts) {
            if (abs(p.second - (bestK * p.first + bestC)) <= 4.5 && idx < bestInliers) {
                ys[idx] = p.first
                xs[idx] = p.second
                meanX += p.second
                if (p.first < inlierMinY) inlierMinY = p.first
                if (p.first > inlierMaxY) inlierMaxY = p.first
                idx++
            }
        }
        val fit = fitHuberLine(ys, xs, idx, delta = 1.5, iterations = 5) ?: return null
        if (abs(fit.first) >= 0.30) return null
        return MarginFit(
            meanX = meanX / idx,
            slope = fit.first,
            spanY = bestSpanY,
            c = fit.second,
            minY = inlierMinY,
            maxY = inlierMaxY
        )
    }

    private fun estimateGrayBackground(gray: FloatArray, w: Int, h: Int): FloatArray {
        val bw = max(8, (w + 3) / 4)
        val bh = max(8, (h + 3) / 4)
        val small = FloatArray(bw * bh)

        for (by in 0 until bh) {
            val sy0 = by * h / bh
            val sy1 = max(sy0 + 1, (by + 1) * h / bh).coerceAtMost(h)
            for (bx in 0 until bw) {
                val sx0 = bx * w / bw
                val sx1 = max(sx0 + 1, (bx + 1) * w / bw).coerceAtMost(w)
                var maxVal = 0f
                for (sy in sy0 until sy1) {
                    val sRow = sy * w
                    for (sx in sx0 until sx1) {
                        val v = gray[sRow + sx]
                        if (v > maxVal) maxVal = v
                    }
                }
                small[by * bw + bx] = maxVal
            }
        }

        val radius = max(2, min(bw, bh) / 22)
        val temp = FloatArray(bw * bh)
        val dil = FloatArray(bw * bh)

        for (y in 0 until bh) {
            val row = y * bw
            for (x in 0 until bw) {
                var m = 0f
                val l = max(0, x - radius)
                val r = min(bw - 1, x + radius)
                for (k in l..r) if (small[row + k] > m) m = small[row + k]
                temp[row + x] = m
            }
        }
        for (x in 0 until bw) {
            for (y in 0 until bh) {
                var m = 0f
                val t = max(0, y - radius)
                val b = min(bh - 1, y + radius)
                for (k in t..b) if (temp[k * bw + x] > m) m = temp[k * bw + x]
                dil[y * bw + x] = m
            }
        }

        for (y in 0 until bh) {
            val row = y * bw
            for (x in 0 until bw) {
                var acc = 0f
                val l = max(0, x - radius)
                val r = min(bw - 1, x + radius)
                for (k in l..r) acc += dil[row + k]
                temp[row + x] = acc / (r - l + 1)
            }
        }
        for (x in 0 until bw) {
            for (y in 0 until bh) {
                var acc = 0f
                val t = max(0, y - radius)
                val b = min(bh - 1, y + radius)
                for (k in t..b) acc += temp[k * bw + x]
                dil[y * bw + x] = acc / (b - t + 1)
            }
        }

        val bg = FloatArray(w * h)
        val xs = if (w > 1) (bw - 1).toFloat() / (w - 1).toFloat() else 0f
        val ys = if (h > 1) (bh - 1).toFloat() / (h - 1).toFloat() else 0f
        for (y in 0 until h) {
            val fyTotal = y * ys
            val y0 = floor(fyTotal).toInt().coerceIn(0, bh - 1)
            val y1 = min(y0 + 1, bh - 1)
            val fy = fyTotal - y0
            val ify = 1f - fy
            val r0 = y0 * bw
            val r1 = y1 * bw
            val outRow = y * w
            for (x in 0 until w) {
                val fxTotal = x * xs
                val x0 = floor(fxTotal).toInt().coerceIn(0, bw - 1)
                val x1 = min(x0 + 1, bw - 1)
                val fx = fxTotal - x0
                val ifx = 1f - fx
                bg[outRow + x] = ifx * ify * dil[r0 + x0] +
                    fx * ify * dil[r0 + x1] +
                    ifx * fy * dil[r1 + x0] +
                    fx * fy * dil[r1 + x1]
            }
        }
        return bg
    }

    private fun buildSummary(is2D: Boolean, angleDeg: Float, textLines: Int, vertGuides: Int): String {
        return if (is2D) {
            when {
                textLines > 0 && vertGuides > 0 -> "Rata 2D • $textLines baris & $vertGuides garis"
                vertGuides > 0 -> "Rata 2D • $vertGuides garis kolom"
                else -> "Rata 2D • $textLines baris teks"
            }
        } else {
            if (abs(angleDeg) < 0.1f) {
                if (textLines > 0) "Sudah lurus • $textLines baris" else "Sudah lurus (0,0°)"
            } else {
                val prefix = if (textLines > 0) "$textLines baris" else "Garis"
                "$prefix • ${formatDeg(angleDeg)}"
            }
        }
    }

    private fun formatDeg(angle: Float): String {
        val formatted = String.format(Locale.US, "%+.1f°", angle).replace('.', ',')
        return if (abs(angle) < 0.05f) "0,0°" else formatted
    }
}

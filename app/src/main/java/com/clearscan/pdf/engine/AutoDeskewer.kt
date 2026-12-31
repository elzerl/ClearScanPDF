package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class DeskewResult(
    val angleDegrees: Float,
    val confidence: Float
)

/**
 * Projection-profile / Radon-style automatic deskew engine.
 *
 * Uses local background subtraction before thresholding so aged yellow paper
 * and uneven shadows never interfere with text-line skew detection.
 * Positive returned [DeskewResult.angleDegrees] means rotate clockwise by that
 * angle to straighten the document (matches [ImageOps.rotateWithFill]).
 */
object AutoDeskewer {

    private const val MAX_DIM = 600
    private const val MAX_POINTS = 10_000
    private const val MIN_POINTS = 80

    fun detectSkewAngle(src: ImageBuffer): DeskewResult {
        val small = ImageOps.downsample(src, MAX_DIM)
        val w = small.width
        val h = small.height
        val n = w * h

        val gray = FloatArray(n)
        for (i in 0 until n) {
            gray[i] = ImageOps.luminance(small.pixels[i])
        }

        val bg = estimateGrayBackground(gray, w, h)
        val signal = FloatArray(n)
        var sum = 0.0
        var sumSq = 0.0

        for (y in 0 until h) {
            val row = y * w
            val ym = max(0, y - 1) * w
            val yp = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val idx = row + x
                val ink = (bg[idx] - gray[idx]).coerceAtLeast(0f)
                val vGrad = abs(gray[yp + x] - gray[ym + x]) * 0.5f
                val s = max(ink, vGrad)
                signal[idx] = s
                sum += s
                sumSq += s * s
            }
        }

        val mean = (sum / n).toFloat()
        val variance = (sumSq / n - mean * mean).toFloat().coerceAtLeast(0f)
        val std = sqrt(variance)
        val threshold = max(18f, mean + 1.15f * std)

        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val radius = min(w, h) * 0.46f
        val radiusSq = radius * radius

        // First count qualifying foreground points inside the inscribed circle
        var totalFg = 0
        for (y in 1 until h - 1) {
            val dy = y - cy
            val dySq = dy * dy
            val row = y * w
            for (x in 1 until w - 1) {
                val dx = x - cx
                if (dx * dx + dySq <= radiusSq && signal[row + x] >= threshold) {
                    totalFg++
                }
            }
        }

        if (totalFg < MIN_POINTS) {
            return DeskewResult(0f, 0f)
        }

        val stride = max(1, (totalFg + MAX_POINTS - 1) / MAX_POINTS)
        val cap = (totalFg + stride - 1) / stride
        val ptsX = FloatArray(cap)
        val ptsY = FloatArray(cap)
        var ptCount = 0
        var seen = 0

        for (y in 1 until h - 1) {
            val dy = y - cy
            val dySq = dy * dy
            val row = y * w
            for (x in 1 until w - 1) {
                val dx = x - cx
                if (dx * dx + dySq <= radiusSq && signal[row + x] >= threshold) {
                    if (seen % stride == 0 && ptCount < cap) {
                        ptsX[ptCount] = dx
                        ptsY[ptCount] = dy
                        ptCount++
                    }
                    seen++
                }
            }
        }

        if (ptCount < MIN_POINTS) {
            return DeskewResult(0f, 0f)
        }

        val binOffset = ceil(radius).toInt() + 2
        val bins = IntArray(binOffset * 2 + 4)

        // Coarse sweep: -18.0 to +18.0 in 0.75° steps
        var bestCoarseAngle = 0f
        var bestCoarseScore = -1.0
        var scoreSum = 0.0
        var stepCount = 0

        var angle = -18.0f
        while (angle <= 18.001f) {
            val score = projectionScore(ptsX, ptsY, ptCount, angle, bins, binOffset)
            scoreSum += score
            stepCount++
            if (score > bestCoarseScore) {
                bestCoarseScore = score
                bestCoarseAngle = angle
            }
            angle += 0.75f
        }

        val meanCoarseScore = if (stepCount > 0) scoreSum / stepCount else 1.0
        val coarseConfidence = if (meanCoarseScore > 1e-6) (bestCoarseScore / meanCoarseScore).toFloat() else 0f

        // Fine sweep: [bestCoarse - 1.2°, bestCoarse + 1.2°] in 0.1° steps
        var bestFineAngle = bestCoarseAngle
        var bestFineScore = bestCoarseScore
        val fineStart = (bestCoarseAngle - 1.2f).coerceAtLeast(-20.0f)
        val fineEnd = (bestCoarseAngle + 1.2f).coerceAtMost(20.0f)
        angle = fineStart
        while (angle <= fineEnd + 0.001f) {
            val score = projectionScore(ptsX, ptsY, ptCount, angle, bins, binOffset)
            if (score > bestFineScore) {
                bestFineScore = score
                bestFineAngle = angle
            }
            angle += 0.1f
        }

        val confidence = if (meanCoarseScore > 1e-6) (bestFineScore / meanCoarseScore).toFloat() else coarseConfidence
        if (confidence < 1.12f || abs(bestFineAngle) < 0.25f) {
            return DeskewResult(0f, confidence)
        }

        val rounded = (bestFineAngle * 10f).roundToInt() / 10f
        return DeskewResult(rounded, confidence)
    }

    private fun projectionScore(
        ptsX: FloatArray,
        ptsY: FloatArray,
        count: Int,
        angleDeg: Float,
        bins: IntArray,
        offset: Int
    ): Double {
        bins.fill(0)
        val rad = Math.toRadians(angleDeg.toDouble())
        val sinT = sin(rad).toFloat()
        val cosT = cos(rad).toFloat()
        val maxIdx = bins.size - 1

        var minBin = maxIdx
        var maxBin = 0

        for (i in 0 until count) {
            val yRot = (ptsX[i] * sinT + ptsY[i] * cosT).toInt() + offset
            val idx = yRot.coerceIn(0, maxIdx)
            bins[idx]++
            if (idx < minBin) minBin = idx
            if (idx > maxBin) maxBin = idx
        }

        var diffEnergy = 0.0
        var sumSq = 0.0
        var prev = 0
        for (i in minBin..maxBin) {
            val cur = bins[i]
            val d = (cur - prev).toDouble()
            diffEnergy += d * d
            sumSq += cur.toDouble() * cur.toDouble()
            prev = cur
        }
        // Handle trailing edge drop to 0
        diffEnergy += prev.toDouble() * prev.toDouble()
        return diffEnergy + 0.25 * sumSq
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

        // 1D max dilation (simple window sufficient on small buffer)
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

        // Smooth box blur pass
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

        // Bilinear upsample back to w x h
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
}

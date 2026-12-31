package com.clearscan.pdf.engine

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single normalized white-out brush stroke drawn manually by the user on the document preview.
 * Coordinates are normalized to [0..1] in post-geometry (post-crop, post-rectify) space.
 */
data class EraseStroke(
    val points: List<PointF2D>,
    val radiusNorm: Float = 0.032f
)

/**
 * Optional artifact cleanup settings for a scanned page.
 * [autoRemoveBlackMarks] is strictly OFF by default because automatic removal
 * can occasionally affect text touching dark page borders.
 */
data class CleanParams(
    val autoRemoveBlackMarks: Boolean = false,
    val autoStrength: Float = 0.65f,
    val eraseStrokes: List<EraseStroke> = emptyList()
) {
    val isActive: Boolean get() = autoRemoveBlackMarks || eraseStrokes.isNotEmpty()
}

/**
 * Soft alpha mask in downsampled space (values 0f..1f) used to blend black artifacts
 * smoothly toward pure white without losing thin text or table borders.
 */
data class CleanMask(
    val width: Int,
    val height: Int,
    val alpha: FloatArray
)

/**
 * Pure-Kotlin optional black-mark, dark-border, folded-corner shadow, and manual white-out cleaner.
 * Zero Android imports so it executes identically on device and in JVM unit tests.
 */
object BlackMarkCleaner {

    private const val MAX_MASK_DIM = 860
    private const val PURE_WHITE = 0xFFFFFFFF.toInt()

    fun apply(src: ImageBuffer, params: CleanParams): ImageBuffer {
        if (!params.isActive) return src
        var current = src
        if (params.autoRemoveBlackMarks) {
            current = cleanAuto(current, params.autoStrength)
        }
        if (params.eraseStrokes.isNotEmpty()) {
            current = applyManualStrokes(current, params.eraseStrokes)
        }
        return current
    }

    fun computeAutoMask(src: ImageBuffer, strength: Float = 0.65f): CleanMask {
        val small = ImageOps.downsample(src, MAX_MASK_DIM)
        val mw = small.width
        val mh = small.height
        val n = mw * mh
        if (mw < 16 || mh < 16) {
            return CleanMask(mw, mh, FloatArray(n))
        }

        val s = strength.coerceIn(0.2f, 1.0f)
        val darkLuma = 216f + 24f * s
        val darkMinC = 204f + 24f * s
        val softLuma = 236f + 14f * s
        val softMinC = 228f + 14f * s

        val luma = FloatArray(n)
        val dark = BooleanArray(n)
        val soft = BooleanArray(n)

        for (i in 0 until n) {
            val px = small.pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            val mc = min(r, min(g, b)).toFloat()
            luma[i] = y
            if (y < darkLuma || mc < darkMinC) dark[i] = true
            if (y < softLuma || mc < softMinC) soft[i] = true
        }

        // Thin-line barrier: 3x3 erosion on dark and 5x5 erosion on soft removes <=4px text & table rules
        val thickDark = erode3x3(dark, mw, mh)
        val thickSoft = erode3x3(erode3x3(soft, mw, mh), mw, mh)
        val thick = BooleanArray(n) { thickDark[it] || thickSoft[it] }

        val minDim = min(mw, mh)
        val cleaned = BooleanArray(n)
        val visited = BooleanArray(n)
        val queue = IntArray(n)

        // Detector 1: Border-connected thick dark wedges, folded corners, black bars
        val rim = max(5, (minDim * (0.028f + 0.028f * s)).roundToInt())
        val maxDepth = (minDim * (0.24f + 0.16f * s)).roundToInt()
        val maxComponentArea = (n * 0.35f).toInt()

        for (y in 0 until mh) {
            val row = y * mw
            for (x in 0 until mw) {
                val idx = row + x
                val inRim = x < rim || x >= mw - rim || y < rim || y >= mh - rim
                if (!inRim || !thick[idx] || visited[idx]) continue

                var head = 0
                var tail = 0
                visited[idx] = true
                queue[tail++] = idx

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % mw
                    val cy = cur / mw
                    val y0 = max(0, cy - 1)
                    val y1 = min(mh - 1, cy + 1)
                    val x0 = max(0, cx - 1)
                    val x1 = min(mw - 1, cx + 1)
                    for (ny in y0..y1) {
                        val nr = ny * mw
                        for (nx in x0..x1) {
                            val nb = nr + nx
                            if (thick[nb] && !visited[nb]) {
                                val distEdge = min(min(nx, mw - 1 - nx), min(ny, mh - 1 - ny))
                                if (distEdge <= maxDepth) {
                                    visited[nb] = true
                                    queue[tail++] = nb
                                }
                            }
                        }
                    }
                }

                // Safety guard: ignore giant dark areas (e.g. inverted / dark-background photo)
                if (tail <= maxComponentArea) {
                    for (k in 0 until tail) {
                        cleaned[queue[k]] = true
                    }
                }
            }
        }

        // Detector 2: Outer border-band scan frames & thin edge strips (union frame check)
        val stripX = max(8, (mw * (0.045f + 0.045f * s)).roundToInt())
        val stripY = max(8, (mh * (0.040f + 0.040f * s)).roundToInt())
        val rimEdge = max(4, (minDim * (0.020f + 0.018f * s)).roundToInt())
        val minLongH = (mh * 0.14f).toInt()
        val maxThinX = (mw * 0.045f).toInt()
        val minLongW = (mw * 0.14f).toInt()
        val maxThinY = (mh * 0.045f).toInt()

        visited.fill(false)
        for (y in 0 until mh) {
            val row = y * mw
            for (x in 0 until mw) {
                val idx = row + x
                val inBand = x < stripX || x >= mw - stripX || y < stripY || y >= mh - stripY
                if (!inBand || !dark[idx] || cleaned[idx] || visited[idx]) continue

                var head = 0
                var tail = 0
                visited[idx] = true
                queue[tail++] = idx
                var allInBand = true
                var touchesRim = false
                var touchesCleaned = false
                var minX = x
                var maxX = x
                var minY = y
                var maxY = y

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % mw
                    val cy = cur / mw
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    if (cx >= stripX && cx < mw - stripX && cy >= stripY && cy < mh - stripY) {
                        allInBand = false
                    }
                    if (cx < rimEdge || cx >= mw - rimEdge || cy < rimEdge || cy >= mh - rimEdge) {
                        touchesRim = true
                    }
                    val y0 = max(0, cy - 1)
                    val y1 = min(mh - 1, cy + 1)
                    val x0 = max(0, cx - 1)
                    val x1 = min(mw - 1, cx + 1)
                    for (ny in y0..y1) {
                        val nr = ny * mw
                        for (nx in x0..x1) {
                            val nb = nr + nx
                            if (cleaned[nb]) {
                                touchesCleaned = true
                            } else if (dark[nb] && !visited[nb]) {
                                visited[nb] = true
                                queue[tail++] = nb
                            }
                        }
                    }
                }

                if (allInBand) {
                    val spanX = maxX - minX + 1
                    val spanY = maxY - minY + 1
                    val isLongEdgeLine = (spanY >= minLongH && spanX <= maxThinX) ||
                        (spanX >= minLongW && spanY <= maxThinY)
                    if (touchesRim || touchesCleaned || isLongEdgeLine) {
                        for (k in 0 until tail) {
                            cleaned[queue[k]] = true
                        }
                    }
                }
            }
        }

        // Detector 3: Margin punch-holes & heavy edge blots (only when strength >= 0.45)
        // Restricted to left/right outer 11% and top 7% (never bottom-center text band)
        if (s >= 0.45f) {
            val marginX = (mw * 0.11f).toInt()
            val marginTop = (mh * 0.07f).toInt()
            val minHole = max(8, (minDim * 0.018f).toInt())
            val maxHole = max(18, (minDim * 0.085f).toInt())
            visited.fill(false)

            for (y in 0 until mh) {
                val row = y * mw
                for (x in 0 until mw) {
                    val idx = row + x
                    if (!thickDark[idx] || cleaned[idx] || visited[idx]) continue
                    val nearEdge = x < marginX || x >= mw - marginX || y < marginTop
                    if (!nearEdge) continue

                    var head = 0
                    var tail = 0
                    visited[idx] = true
                    queue[tail++] = idx
                    var minX = x
                    var maxX = x
                    var minY = y
                    var maxY = y
                    var lumaSum = 0.0

                    while (head < tail) {
                        val cur = queue[head++]
                        val cx = cur % mw
                        val cy = cur / mw
                        if (cx < minX) minX = cx
                        if (cx > maxX) maxX = cx
                        if (cy < minY) minY = cy
                        if (cy > maxY) maxY = cy
                        lumaSum += luma[cur]
                        val y0 = max(0, cy - 1)
                        val y1 = min(mh - 1, cy + 1)
                        val x0 = max(0, cx - 1)
                        val x1 = min(mw - 1, cx + 1)
                        for (ny in y0..y1) {
                            val nr = ny * mw
                            for (nx in x0..x1) {
                                val nb = nr + nx
                                if (thickDark[nb] && !cleaned[nb] && !visited[nb]) {
                                    visited[nb] = true
                                    queue[tail++] = nb
                                }
                            }
                        }
                    }

                    val whollyInMargin = maxX < marginX || minX >= mw - marginX || maxY < marginTop
                    if (!whollyInMargin) continue

                    val bw = maxX - minX + 1
                    val bh = maxY - minY + 1
                    val larger = max(bw, bh)
                    val smaller = min(bw, bh)
                    val fillRatio = tail.toFloat() / (bw * bh).toFloat()
                    val aspect = smaller.toFloat() / larger.toFloat()
                    val meanLuma = lumaSum / tail.toDouble()

                    if (bw in minHole..maxHole && bh in minHole..maxHole &&
                        fillRatio >= 0.55f && aspect >= 0.60f && meanLuma < 115.0
                    ) {
                        // Isolation ring guard: punch holes sit in white margin, not inside words/tables
                        val rx0 = max(0, minX - 5)
                        val rx1 = min(mw - 1, maxX + 5)
                        val ry0 = max(0, minY - 5)
                        val ry1 = min(mh - 1, maxY + 5)
                        val ix0 = minX - 2
                        val ix1 = maxX + 2
                        val iy0 = minY - 2
                        val iy1 = maxY + 2
                        var ringTotal = 0
                        var ringDark = 0
                        for (ry in ry0..ry1) {
                            val rr = ry * mw
                            val inInnerY = ry in iy0..iy1
                            for (rx in rx0..rx1) {
                                if (inInnerY && rx in ix0..ix1) continue
                                ringTotal++
                                val ri = rr + rx
                                if (dark[ri] && !cleaned[ri]) ringDark++
                            }
                        }
                        if (ringTotal > 0 && ringDark.toFloat() / ringTotal.toFloat() <= 0.12f) {
                            for (k in 0 until tail) {
                                val ci = queue[k]
                                cleaned[ci] = true
                                val cx = ci % mw
                                val cy = ci / mw
                                val y0 = max(0, cy - 1)
                                val y1 = min(mh - 1, cy + 1)
                                val x0 = max(0, cx - 1)
                                val x1 = min(mw - 1, cx + 1)
                                for (ny in y0..y1) {
                                    val nr = ny * mw
                                    for (nx in x0..x1) {
                                        val nb = nr + nx
                                        if (dark[nb]) cleaned[nb] = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Expand cleaned mask strictly into adjacent soft halo pixels to clear folded-corner fringes
        val haloSteps = 4 + (3f * s).roundToInt()
        var maskCur = cleaned
        var maskNext = BooleanArray(n)
        repeat(haloSteps) {
            System.arraycopy(maskCur, 0, maskNext, 0, n)
            for (y in 0 until mh) {
                val y0 = max(0, y - 1)
                val y1 = min(mh - 1, y + 1)
                val row = y * mw
                for (x in 0 until mw) {
                    val idx = row + x
                    if (!maskCur[idx] && soft[idx]) {
                        val x0 = max(0, x - 1)
                        val x1 = min(mw - 1, x + 1)
                        var hit = false
                        outer@ for (ny in y0..y1) {
                            val nr = ny * mw
                            for (nx in x0..x1) {
                                if (maskCur[nr + nx]) {
                                    hit = true
                                    break@outer
                                }
                            }
                        }
                        if (hit) maskNext[idx] = true
                    }
                }
            }
            val tmp = maskCur
            maskCur = maskNext
            maskNext = tmp
        }

        // One extra outward 1px expansion into very faint shadow rim (luma < 252 || minC < 248)
        System.arraycopy(maskCur, 0, maskNext, 0, n)
        for (y in 0 until mh) {
            val y0 = max(0, y - 1)
            val y1 = min(mh - 1, y + 1)
            val row = y * mw
            for (x in 0 until mw) {
                val idx = row + x
                if (maskCur[idx]) continue
                val px = small.pixels[idx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val mc = min(r, min(g, b))
                if (luma[idx] < 252f || mc < 248) {
                    val x0 = max(0, x - 1)
                    val x1 = min(mw - 1, x + 1)
                    var hit = false
                    outer@ for (ny in y0..y1) {
                        val nr = ny * mw
                        for (nx in x0..x1) {
                            if (maskCur[nr + nx]) {
                                hit = true
                                break@outer
                            }
                        }
                    }
                    if (hit) maskNext[idx] = true
                }
            }
        }
        val finalCore = maskNext

        // Core-preserving outward feathering: cleaned core stays pure white (1.0f),
        // only exterior neighboring pixels receive gentle anti-aliased blending.
        val feathered = FloatArray(n)
        for (y in 0 until mh) {
            val y0 = max(0, y - 1)
            val y1 = min(mh - 1, y + 1)
            val row = y * mw
            for (x in 0 until mw) {
                val idx = row + x
                if (finalCore[idx]) {
                    feathered[idx] = 1f
                } else {
                    val x0 = max(0, x - 1)
                    val x1 = min(mw - 1, x + 1)
                    var nbCount = 0
                    for (ny in y0..y1) {
                        val nr = ny * mw
                        for (nx in x0..x1) {
                            if (finalCore[nr + nx]) nbCount++
                        }
                    }
                    if (nbCount > 0) {
                        feathered[idx] = (nbCount / 8f) * 0.65f
                    }
                }
            }
        }
        return CleanMask(mw, mh, feathered)
    }

    fun cleanAuto(src: ImageBuffer, strength: Float = 0.65f): ImageBuffer {
        val mask = computeAutoMask(src, strength)
        val w = src.width
        val h = src.height
        val mw = mask.width
        val mh = mask.height
        val out = src.pixels.copyOf()

        val sxScale = if (w > 1) (mw - 1).toFloat() / (w - 1).toFloat() else 0f
        val syScale = if (h > 1) (mh - 1).toFloat() / (h - 1).toFloat() else 0f
        val alphaData = mask.alpha

        for (y in 0 until h) {
            val fyTotal = y * syScale
            val y0 = floor(fyTotal).toInt().coerceIn(0, mh - 1)
            val y1 = min(y0 + 1, mh - 1)
            val fy = fyTotal - y0
            val ify = 1f - fy
            val r0 = y0 * mw
            val r1 = y1 * mw
            val outRow = y * w
            for (x in 0 until w) {
                val fxTotal = x * sxScale
                val x0 = floor(fxTotal).toInt().coerceIn(0, mw - 1)
                val x1 = min(x0 + 1, mw - 1)
                val fx = fxTotal - x0
                val ifx = 1f - fx
                val a = ifx * ify * alphaData[r0 + x0] +
                    fx * ify * alphaData[r0 + x1] +
                    ifx * fy * alphaData[r1 + x0] +
                    fx * fy * alphaData[r1 + x1]
                if (a <= 0.004f) continue
                val idx = outRow + x
                if (a >= 0.996f) {
                    out[idx] = PURE_WHITE
                } else {
                    val c = out[idx]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val nr = (r + (255 - r) * a).roundToInt().coerceIn(0, 255)
                    val ng = (g + (255 - g) * a).roundToInt().coerceIn(0, 255)
                    val nb = (b + (255 - b) * a).roundToInt().coerceIn(0, 255)
                    out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
        return ImageBuffer(w, h, out)
    }

    fun applyManualStrokes(src: ImageBuffer, strokes: List<EraseStroke>): ImageBuffer {
        if (strokes.isEmpty()) return src
        val w = src.width
        val h = src.height
        val out = src.pixels.copyOf()
        val minDim = min(w, h).toFloat()

        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val rad = (stroke.radiusNorm * minDim).coerceAtLeast(1f)
            val radSq = rad * rad
            val pad = ceil(rad).toInt() + 1

            if (stroke.points.size == 1) {
                val p = stroke.points[0]
                val cx = p.x * (w - 1)
                val cy = p.y * (h - 1)
                paintCircleWhite(out, w, h, cx, cy, rad, radSq, pad)
            } else {
                for (i in 0 until stroke.points.lastIndex) {
                    val p0 = stroke.points[i]
                    val p1 = stroke.points[i + 1]
                    val x0 = p0.x * (w - 1)
                    val y0 = p0.y * (h - 1)
                    val x1 = p1.x * (w - 1)
                    val y1 = p1.y * (h - 1)
                    paintCapsuleWhite(out, w, h, x0, y0, x1, y1, radSq, pad)
                }
            }
        }
        return ImageBuffer(w, h, out)
    }

    private fun paintCircleWhite(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Float,
        cy: Float,
        rad: Float,
        radSq: Float,
        pad: Int
    ) {
        val minX = max(0, floor(cx - pad).toInt())
        val maxX = min(w - 1, ceil(cx + pad).toInt())
        val minY = max(0, floor(cy - pad).toInt())
        val maxY = min(h - 1, ceil(cy + pad).toInt())
        for (y in minY..maxY) {
            val dy = y - cy
            val dySq = dy * dy
            val row = y * w
            for (x in minX..maxX) {
                val dx = x - cx
                if (dx * dx + dySq <= radSq) {
                    pixels[row + x] = PURE_WHITE
                }
            }
        }
    }

    private fun paintCapsuleWhite(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        radSq: Float,
        pad: Int
    ) {
        val minX = max(0, floor(min(x0, x1) - pad).toInt())
        val maxX = min(w - 1, ceil(max(x0, x1) + pad).toInt())
        val minY = max(0, floor(min(y0, y1) - pad).toInt())
        val maxY = min(h - 1, ceil(max(y0, y1) + pad).toInt())
        val vx = x1 - x0
        val vy = y1 - y0
        val lenSq = vx * vx + vy * vy

        for (y in minY..maxY) {
            val row = y * w
            for (x in minX..maxX) {
                val dSq = if (lenSq < 1e-4f) {
                    val dx = x - x0
                    val dy = y - y0
                    dx * dx + dy * dy
                } else {
                    val t = (((x - x0) * vx + (y - y0) * vy) / lenSq).coerceIn(0f, 1f)
                    val px = x0 + t * vx
                    val py = y0 + t * vy
                    val dx = x - px
                    val dy = y - py
                    dx * dx + dy * dy
                }
                if (dSq <= radSq) {
                    pixels[row + x] = PURE_WHITE
                }
            }
        }
    }

    private fun erode3x3(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                if (src[idx] &&
                    src[idx - 1] && src[idx + 1] &&
                    src[idx - w] && src[idx + w] &&
                    src[idx - w - 1] && src[idx - w + 1] &&
                    src[idx + w - 1] && src[idx + w + 1]
                ) {
                    out[idx] = true
                }
            }
        }
        return out
    }
}

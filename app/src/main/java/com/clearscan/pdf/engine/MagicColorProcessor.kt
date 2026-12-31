package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin CamScanner-style Magic Color document enhancement engine.
 *
 * Removes yellowed paper tint and uneven shadows using per-channel local
 * background estimation (morphological dilation + smooth box blur) followed
 * by flat-field chromatic division, levels stretch, selective vibrance, and
 * background-safe luminance unsharp masking.
 */
object MagicColorProcessor {

    private class BackgroundField(
        val width: Int,
        val height: Int,
        val r: FloatArray,
        val g: FloatArray,
        val b: FloatArray
    )

    fun enhance(src: ImageBuffer, params: EnhanceParams): ImageBuffer {
        if (params.preset == FilterPreset.ORIGINAL &&
            params.paperWhiten <= 0.001f &&
            abs(params.brightness) <= 0.001f &&
            abs(params.contrast) <= 0.001f &&
            params.inkDetail <= 0.001f &&
            abs(params.colorVibrance - 0.5f) <= 0.001f
        ) {
            return src.copy()
        }

        val w = src.width
        val h = src.height
        val sPix = src.pixels
        val out = IntArray(w * h)

        val whiten = params.paperWhiten.coerceIn(0f, 1f)
        val brightness = params.brightness.coerceIn(-0.5f, 0.5f)
        val contrast = params.contrast.coerceIn(-0.5f, 0.5f)
        val inkDetail = params.inkDetail.coerceIn(0f, 1f)
        val vibrance = params.colorVibrance.coerceIn(0f, 1f)

        val bg = if (whiten > 0.001f) estimateBackgroundField(src) else null

        val whiteClip = (255f - whiten * 11f - brightness.coerceAtLeast(0f) * 16f).coerceIn(228f, 255f)
        val blackClip = (inkDetail * 16f + contrast.coerceAtLeast(0f) * 18f).coerceIn(0f, 46f)
        val levelsScale = 255f / max(1f, whiteClip - blackClip)

        val brightnessShift = brightness * 52f
        val isDocMode = params.preset == FilterPreset.AI_CLARITY ||
            params.preset == FilterPreset.MAGIC_COLOR ||
            params.preset == FilterPreset.SHARPEN ||
            params.preset == FilterPreset.WHITE_PAPER ||
            params.preset == FilterPreset.NO_SHADOW ||
            params.preset == FilterPreset.BW_DOCUMENT ||
            params.preset == FilterPreset.BW_CRISP ||
            params.preset == FilterPreset.GRAYSCALE ||
            params.preset == FilterPreset.ECO_PRINT
        val satScale = vibrance * 2.0f

        val bwCenter = 202f - brightness * 65f
        val bwHalfWidth = 24f

        val bgW = bg?.width ?: 1
        val bgH = bg?.height ?: 1
        val xScale = if (w > 1) (bgW - 1).toFloat() / (w - 1).toFloat() else 0f
        val yScale = if (h > 1) (bgH - 1).toFloat() / (h - 1).toFloat() else 0f

        for (y in 0 until h) {
            val rowOffset = y * w
            val by = y * yScale
            val y0 = floor(by).toInt().coerceIn(0, bgH - 1)
            val y1 = min(y0 + 1, bgH - 1)
            val fy = by - y0
            val ify = 1f - fy
            val bgRow0 = y0 * bgW
            val bgRow1 = y1 * bgW

            for (x in 0 until w) {
                val c = sPix[rowOffset + x]
                val sr = ((c ushr 16) and 0xFF).toFloat()
                val sg = ((c ushr 8) and 0xFF).toFloat()
                val sb = (c and 0xFF).toFloat()

                var r = sr
                var g = sg
                var b = sb

                if (bg != null) {
                    val bx = x * xScale
                    val x0 = floor(bx).toInt().coerceIn(0, bgW - 1)
                    val x1 = min(x0 + 1, bgW - 1)
                    val fx = bx - x0
                    val ifx = 1f - fx

                    val w00 = ifx * ify
                    val w10 = fx * ify
                    val w01 = ifx * fy
                    val w11 = fx * fy

                    val i00 = bgRow0 + x0
                    val i10 = bgRow0 + x1
                    val i01 = bgRow1 + x0
                    val i11 = bgRow1 + x1

                    val br = w00 * bg.r[i00] + w10 * bg.r[i10] + w01 * bg.r[i01] + w11 * bg.r[i11]
                    val bgg = w00 * bg.g[i00] + w10 * bg.g[i10] + w01 * bg.g[i01] + w11 * bg.g[i11]
                    val bb = w00 * bg.b[i00] + w10 * bg.b[i10] + w01 * bg.b[i01] + w11 * bg.b[i11]

                    val nr = (sr * 255f / br).coerceIn(0f, 255f)
                    val ng = (sg * 255f / bgg).coerceIn(0f, 255f)
                    val nb = (sb * 255f / bb).coerceIn(0f, 255f)

                    r = sr + (nr - sr) * whiten
                    g = sg + (ng - sg) * whiten
                    b = sb + (nb - sb) * whiten
                }

                // Stage B: Gentle levels stretch cleans residual yellow tint without blowing out thin ink
                if (whiten > 0.001f || blackClip > 0.5f) {
                    r = ((r - blackClip) * levelsScale).coerceIn(0f, 255f)
                    g = ((g - blackClip) * levelsScale).coerceIn(0f, 255f)
                    b = ((b - blackClip) * levelsScale).coerceIn(0f, 255f)
                }

                // Stage C: Chroma-aware document contrast & ink shadow pull
                // Neutral text/table borders get high pivot (236) + strong ink pull,
                // while saturated blue signatures & red stamps stay vivid around pivot (148).
                val chroma0 = max(r, max(g, b)) - min(r, min(g, b))
                val neutralW = if (isDocMode) {
                    1f - ((chroma0 - 42f) / 52f).coerceIn(0f, 1f)
                } else 0f
                val pivot = when {
                    isDocMode -> 148f + (236f - 148f) * neutralW
                    params.preset == FilterPreset.LIGHTEN -> 185f
                    else -> 128f
                }
                val contrastFactor = if (isDocMode) {
                    (1f + contrast * (1.2f + 1.0f * neutralW)).coerceIn(0.45f, 2.35f)
                } else {
                    (1f + contrast * 1.35f).coerceIn(0.45f, 2.0f)
                }

                r = (((r + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)
                g = (((g + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)
                b = (((b + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)

                if (inkDetail > 0.01f) {
                    val nr = r / 255f
                    val ng = g / 255f
                    val nb = b / 255f
                    val lumN = 0.299f * nr + 0.587f * ng + 0.114f * nb
                    if (lumN < 0.945f) {
                        val effGamma = 1f + inkDetail * (0.15f + 1.65f * neutralW)
                        val darkened = lumN.pow(effGamma)
                        val ratio = if (lumN > 0.001f) darkened / lumN else 0f
                        val blend = ((0.945f - lumN) / 0.13f).coerceIn(0f, 1f)
                        val adj = 1f + (ratio - 1f) * blend
                        r = (r * adj).coerceIn(0f, 255f)
                        g = (g * adj).coerceIn(0f, 255f)
                        b = (b * adj).coerceIn(0f, 255f)
                    }
                }

                val lum = 0.299f * r + 0.587f * g + 0.114f * b

                when (params.preset) {
                    FilterPreset.BW_DOCUMENT -> {
                        val t = ((lum - (bwCenter - bwHalfWidth)) / (2f * bwHalfWidth)).coerceIn(0f, 1f)
                        val smooth = t * t * (3f - 2f * t)
                        val v = (smooth * 255f).roundToInt().coerceIn(0, 255)
                        out[rowOffset + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    FilterPreset.BW_CRISP -> {
                        val crispCenter = 208f - brightness * 65f
                        val crispHalf = 14f
                        val t = ((lum - (crispCenter - crispHalf)) / (2f * crispHalf)).coerceIn(0f, 1f)
                        val smooth = t * t * (3f - 2f * t)
                        val v = (smooth * 255f).roundToInt().coerceIn(0, 255)
                        out[rowOffset + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    FilterPreset.GRAYSCALE -> {
                        val v = if (lum > 243f) 255 else lum.roundToInt().coerceIn(0, 255)
                        out[rowOffset + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    FilterPreset.ECO_PRINT -> {
                        val v = if (lum > 240f) 255 else (lum * 0.78f + 52f).roundToInt().coerceIn(48, 255)
                        out[rowOffset + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    else -> {
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        val chroma = maxC - minC

                        // Selective vibrance: boost stamps/colored inks, avoid color noise in text/paper
                        if (chroma > 10f && abs(satScale - 1f) > 0.01f) {
                            val ramp = ((chroma - 10f) / 16f).coerceIn(0f, 1f)
                            val effScale = 1f + (satScale - 1f) * ramp
                            r = (lum + (r - lum) * effScale).coerceIn(0f, 255f)
                            g = (lum + (g - lum) * effScale).coerceIn(0f, 255f)
                            b = (lum + (b - lum) * effScale).coerceIn(0f, 255f)
                        }

                        val finalLum = 0.299f * r + 0.587f * g + 0.114f * b
                        val finalChroma = max(r, max(g, b)) - min(r, min(g, b))

                        val rr: Int
                        val gg: Int
                        val bb: Int
                        if (whiten > 0.30f && finalLum > 238f && finalChroma < 18f) {
                            if (finalLum >= 244f) {
                                rr = 255
                                gg = 255
                                bb = 255
                            } else {
                                val t = (finalLum - 238f) / 6f
                                rr = (r + (255f - r) * t).roundToInt().coerceIn(0, 255)
                                gg = (g + (255f - g) * t).roundToInt().coerceIn(0, 255)
                                bb = (b + (255f - b) * t).roundToInt().coerceIn(0, 255)
                            }
                        } else {
                            rr = r.roundToInt().coerceIn(0, 255)
                            gg = g.roundToInt().coerceIn(0, 255)
                            bb = b.roundToInt().coerceIn(0, 255)
                        }
                        out[rowOffset + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                }
            }
        }

        // Stage D: Background-safe luminance unsharp mask for crisp text edges
        if (inkDetail > 0.15f && w >= 3 && h >= 3) {
            val mult = when (params.preset) {
                FilterPreset.SHARPEN -> 1.12f
                FilterPreset.AI_CLARITY -> 1.05f
                FilterPreset.NO_SHADOW -> 0.72f
                else -> 0.85f
            }
            val amount = (inkDetail - 0.15f) * mult
            applyUnsharpMask(out, w, h, amount)
        }

        return ImageBuffer(w, h, out)
    }

    private fun estimateBackgroundField(src: ImageBuffer): BackgroundField {
        val small = ImageOps.downsample(src, 240)
        val bw = small.width
        val bh = small.height
        val n = bw * bh

        val rArr = FloatArray(n)
        val gArr = FloatArray(n)
        val bArr = FloatArray(n)
        val scoreArr = FloatArray(n)
        val histR = IntArray(256)
        val histG = IntArray(256)
        val histB = IntArray(256)

        for (i in 0 until n) {
            val c = small.pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            rArr[i] = r.toFloat()
            gArr[i] = g.toFloat()
            bArr[i] = b.toFloat()
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            // Prefer bright, less-saturated paper pixels over vivid blue/red/green ink
            scoreArr[i] = lum - 0.35f * chroma
            histR[r]++
            histG[g]++
            histB[b]++
        }

        val globalR = ImageOps.histogramPercentile(histR, n, 0.88f).toFloat()
        val globalG = ImageOps.histogramPercentile(histG, n, 0.88f).toFloat()
        val globalB = ImageOps.histogramPercentile(histB, n, 0.88f).toFloat()

        val rClose = max(4, (min(bw, bh) * 0.032f).toInt())

        // Stage 1 (Coupled Dilation): pick RGB of the whitest paper pixel in the window
        // so text, table lines, and bright channels of colored ink never bleed into the field.
        val tmpScore = FloatArray(n)
        val tmpR = FloatArray(n)
        val tmpG = FloatArray(n)
        val tmpB = FloatArray(n)
        rankCoupledHorizontal(scoreArr, rArr, gArr, bArr, tmpScore, tmpR, tmpG, tmpB, bw, bh, rClose, pickMax = true)

        val dilR = FloatArray(n)
        val dilG = FloatArray(n)
        val dilB = FloatArray(n)
        rankCoupledVertical(tmpScore, tmpR, tmpG, tmpB, null, dilR, dilG, dilB, bw, bh, rClose, pickMax = true)

        // Stage 2 (Coupled Erosion): restore localized shadow boundaries while preventing
        // vivid colored blocks/stamps from bleeding outward.
        val erodeScore = FloatArray(n)
        for (i in 0 until n) {
            val r = dilR[i]
            val g = dilG[i]
            val b = dilB[i]
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            erodeScore[i] = lum + 1.2f * chroma
        }
        rankCoupledHorizontal(erodeScore, dilR, dilG, dilB, tmpScore, tmpR, tmpG, tmpB, bw, bh, rClose, pickMax = false)

        val eroR = FloatArray(n)
        val eroG = FloatArray(n)
        val eroB = FloatArray(n)
        rankCoupledVertical(tmpScore, tmpR, tmpG, tmpB, null, eroR, eroG, eroB, bw, bh, rClose, pickMax = false)

        // Stage 3 (Compact Smooth Blur + Floor Clamp)
        val rBlur = max(2, rClose / 2)
        val rField = blurAndClampBackground(eroR, tmpR, bw, bh, rBlur, max(40f, globalR * 0.52f))
        val gField = blurAndClampBackground(eroG, tmpG, bw, bh, rBlur, max(40f, globalG * 0.52f))
        val bField = blurAndClampBackground(eroB, tmpB, bw, bh, rBlur, max(40f, globalB * 0.52f))

        return BackgroundField(bw, bh, rField, gField, bField)
    }

    private fun blurAndClampBackground(
        cur: FloatArray,
        buf: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        minFloor: Float
    ): FloatArray {
        // Two passes of separable 1D box blur to produce a smooth illumination surface
        repeat(2) {
            boxBlurHorizontal(cur, buf, w, h, radius)
            boxBlurVertical(buf, cur, w, h, radius)
        }

        // Floor clamp protects large solid dark headers/photos from blowing out to white
        for (i in cur.indices) {
            if (cur[i] < minFloor) cur[i] = minFloor
        }
        return cur
    }

    private fun rankCoupledHorizontal(
        srcScore: FloatArray,
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        dstScore: FloatArray,
        dstR: FloatArray,
        dstG: FloatArray,
        dstB: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean
    ) {
        val deque = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            var head = 0
            var tail = 0
            val primeEnd = min(w - 1, radius)
            for (i in 0..primeEnd) {
                val v = srcScore[row + i]
                while (tail > head && if (pickMax) srcScore[row + deque[tail - 1]] <= v else srcScore[row + deque[tail - 1]] >= v) tail--
                deque[tail++] = i
            }
            for (x in 0 until w) {
                val left = x - radius
                if (deque[head] < left) head++
                if (x > 0) {
                    val addIdx = x + radius
                    if (addIdx < w) {
                        val v = srcScore[row + addIdx]
                        while (tail > head && if (pickMax) srcScore[row + deque[tail - 1]] <= v else srcScore[row + deque[tail - 1]] >= v) tail--
                        deque[tail++] = addIdx
                    }
                }
                val best = row + deque[head]
                dstScore[row + x] = srcScore[best]
                dstR[row + x] = srcR[best]
                dstG[row + x] = srcG[best]
                dstB[row + x] = srcB[best]
            }
        }
    }

    private fun rankCoupledVertical(
        srcScore: FloatArray,
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        dstScore: FloatArray?,
        dstR: FloatArray,
        dstG: FloatArray,
        dstB: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean
    ) {
        val deque = IntArray(h)
        for (x in 0 until w) {
            var head = 0
            var tail = 0
            val primeEnd = min(h - 1, radius)
            for (i in 0..primeEnd) {
                val v = srcScore[i * w + x]
                while (tail > head && if (pickMax) srcScore[deque[tail - 1] * w + x] <= v else srcScore[deque[tail - 1] * w + x] >= v) tail--
                deque[tail++] = i
            }
            for (y in 0 until h) {
                val left = y - radius
                if (deque[head] < left) head++
                if (y > 0) {
                    val addIdx = y + radius
                    if (addIdx < h) {
                        val v = srcScore[addIdx * w + x]
                        while (tail > head && if (pickMax) srcScore[deque[tail - 1] * w + x] <= v else srcScore[deque[tail - 1] * w + x] >= v) tail--
                        deque[tail++] = addIdx
                    }
                }
                val best = deque[head] * w + x
                val dst = y * w + x
                if (dstScore != null) dstScore[dst] = srcScore[best]
                dstR[dst] = srcR[best]
                dstG[dst] = srcG[best]
                dstB[dst] = srcB[best]
            }
        }
    }

    private fun boxBlurHorizontal(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val prefix = FloatArray(w + 1)
        for (y in 0 until h) {
            val row = y * w
            prefix[0] = 0f
            for (x in 0 until w) {
                prefix[x + 1] = prefix[x] + src[row + x]
            }
            for (x in 0 until w) {
                val l = max(0, x - radius)
                val r = min(w - 1, x + radius)
                dst[row + x] = (prefix[r + 1] - prefix[l]) / (r - l + 1)
            }
        }
    }

    private fun boxBlurVertical(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val prefix = FloatArray(h + 1)
        for (x in 0 until w) {
            prefix[0] = 0f
            for (y in 0 until h) {
                prefix[y + 1] = prefix[y] + src[y * w + x]
            }
            for (y in 0 until h) {
                val t = max(0, y - radius)
                val b = min(h - 1, y + radius)
                dst[y * w + x] = (prefix[b + 1] - prefix[t]) / (b - t + 1)
            }
        }
    }

    private fun applyUnsharpMask(pixels: IntArray, w: Int, h: Int, amount: Float) {
        val n = w * h
        val tempR = IntArray(n)
        val tempG = IntArray(n)
        val tempB = IntArray(n)

        // Horizontal [1, 2, 1] / 4
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val xm = max(0, x - 1)
                val xp = min(w - 1, x + 1)
                val c0 = pixels[row + xm]
                val c1 = pixels[row + x]
                val c2 = pixels[row + xp]
                tempR[row + x] = (((c0 ushr 16) and 0xFF) + 2 * ((c1 ushr 16) and 0xFF) + ((c2 ushr 16) and 0xFF)) shr 2
                tempG[row + x] = (((c0 ushr 8) and 0xFF) + 2 * ((c1 ushr 8) and 0xFF) + ((c2 ushr 8) and 0xFF)) shr 2
                tempB[row + x] = ((c0 and 0xFF) + 2 * (c1 and 0xFF) + (c2 and 0xFF)) shr 2
            }
        }

        // Vertical [1, 2, 1] / 4 and add sharpened delta (skip spotless white pixels)
        for (y in 0 until h) {
            val ym = max(0, y - 1) * w
            val y0 = y * w
            val yp = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val idx = y0 + x
                val c = pixels[idx]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                if (lum >= 245f) continue

                val br = (tempR[ym + x] + 2 * tempR[idx] + tempR[yp + x]) shr 2
                val bg = (tempG[ym + x] + 2 * tempG[idx] + tempG[yp + x]) shr 2
                val bb = (tempB[ym + x] + 2 * tempB[idx] + tempB[yp + x]) shr 2

                val nr = (r + (r - br) * amount).roundToInt().coerceIn(0, 255)
                val ng = (g + (g - bg) * amount).roundToInt().coerceIn(0, 255)
                val nb = (b + (b - bb) * amount).roundToInt().coerceIn(0, 255)
                pixels[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
    }
}

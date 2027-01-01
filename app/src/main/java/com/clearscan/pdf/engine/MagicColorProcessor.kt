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

    /**
     * Classifies document content on a downsampled copy to automatically select:
     * - [FilterPreset.CAMSCAN_PRO] for colorful/illustrated covers, cards, and photos
     * - [FilterPreset.MAGIC_COLOR] for aged/yellowed paper documents
     * - [FilterPreset.AI_CLARITY] for neutral white text/table pages
     */
    fun chooseRecommendedPreset(
        src: ImageBuffer,
        textInfo: TextDetectionResult? = null
    ): FilterPreset {
        val small = ImageOps.downsample(src, 200)
        val n = small.width * small.height
        if (n <= 0) return FilterPreset.AI_CLARITY

        val histRAll = IntArray(256)
        val histGAll = IntArray(256)
        val histBAll = IntArray(256)
        val histRLow = IntArray(256)
        val histGLow = IntArray(256)
        val histBLow = IntArray(256)
        var lowCount = 0
        var midtoneCount = 0

        for (c in small.pixels) {
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            if (lum in 70f..222f) midtoneCount++
            histRAll[r]++
            histGAll[g]++
            histBAll[b]++
            if (chroma < 32 && lum >= 130f) {
                histRLow[r]++
                histGLow[g]++
                histBLow[b]++
                lowCount++
            }
        }

        val useLow = lowCount >= (n * 0.15f).toInt()
        val p90R = ImageOps.histogramPercentile(if (useLow) histRLow else histRAll, if (useLow) lowCount else n, 0.90f)
        val p90G = ImageOps.histogramPercentile(if (useLow) histGLow else histGAll, if (useLow) lowCount else n, 0.90f)
        val p90B = ImageOps.histogramPercentile(if (useLow) histBLow else histBAll, if (useLow) lowCount else n, 0.90f)

        // Normalize against global paper tint so uniformly yellowed paper (R > G > B) does NOT
        // trigger CAMSCAN_PRO, and require rawChroma >= 26 so neutral dark shadows do not trigger it.
        val refR = max(80f, p90R.toFloat())
        val refG = max(80f, p90G.toFloat())
        val refB = max(80f, p90B.toFloat())
        var vividNormCount = 0
        var pastelDivCount = 0
        for (c in small.pixels) {
            val r = ((c ushr 16) and 0xFF).toFloat()
            val g = ((c ushr 8) and 0xFF).toFloat()
            val b = (c and 0xFF).toFloat()
            val rawChroma = max(r, max(g, b)) - min(r, min(g, b))
            val rn = (r * 255f / refR).coerceIn(0f, 255f)
            val gn = (g * 255f / refG).coerceIn(0f, 255f)
            val bn = (b * 255f / refB).coerceIn(0f, 255f)
            val normChroma = max(rn, max(gn, bn)) - min(rn, min(gn, bn))
            if (rawChroma >= 26f && normChroma >= 34f) vividNormCount++
            if (rawChroma >= 14f && normChroma >= 16f) {
                val isPinkPurple = (rn - gn >= 12f) && (bn >= gn - 4f)
                val isBlueCyan = (bn - rn >= 10f)
                val isGreen = (gn - rn >= 10f)
                if (isPinkPurple || isBlueCyan || isGreen) pastelDivCount++
            }
        }

        val vividFrac = vividNormCount.toFloat() / n.toFloat()
        val pastelDivFrac = pastelDivCount.toFloat() / n.toFloat()
        val midtoneFrac = midtoneCount.toFloat() / n.toFloat()
        val docPreset = if ((p90R - p90B) > 16) FilterPreset.MAGIC_COLOR else FilterPreset.AI_CLARITY

        if (textInfo != null) {
            // Dense printed document with minor stamps/headers stays razor-sharp (MAGIC_COLOR / AI_CLARITY)
            if (textInfo.lines.size >= 6 && textInfo.wordCount >= 25 && vividFrac < 0.14f && pastelDivFrac < 0.12f) {
                return docPreset
            }
            // Sparse-text illustration/coloring page keeps natural pastel tones (CAMSCAN_PRO)
            if (textInfo.wordCount <= 8 && (pastelDivFrac >= 0.035f || vividFrac >= 0.045f)) {
                return FilterPreset.CAMSCAN_PRO
            }
        }

        if (vividFrac >= 0.07f || pastelDivFrac >= 0.045f || (vividFrac >= 0.04f && midtoneFrac >= 0.40f)) {
            return FilterPreset.CAMSCAN_PRO
        }

        return docPreset
    }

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

        if (params.preset == FilterPreset.CAMSCAN_PRO) {
            return enhanceCamScanPro(src, params)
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
                // while pastel pinks/blues, blue signatures & red stamps stay vivid around pivot (148).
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
            applyUnsharpMask(out, w, h, amount, skipLum = 245f)
        }

        return ImageBuffer(w, h, out)
    }

    /**
     * CamScanner "Mempertajam / Ajaib Pro" style pipeline tailored for colorful,
     * illustrated, or pastel documents:
     * - Large-radius global-anchored illumination field removes uneven/yellow lighting
     *   without bleaching pastel tones, card shadows, or skies.
     * - Balanced midtone contrast (pivot 144) + soft highlight shoulder (>230) instead of white-snap.
     * - Dark-outline pull (<0.82) + natural vibrance + crisp unsharp mask.
     */
    private fun enhanceCamScanPro(src: ImageBuffer, params: EnhanceParams): ImageBuffer {
        val w = src.width
        val h = src.height
        val sPix = src.pixels
        val out = IntArray(w * h)

        val whiten = params.paperWhiten.coerceIn(0f, 1f)
        val effWhiten = (whiten * 0.90f).coerceIn(0f, 0.90f)
        val brightnessShift = params.brightness.coerceIn(-0.5f, 0.5f) * 48f
        val contrastFactor = (1f + params.contrast.coerceIn(-0.5f, 0.5f) * 1.10f).coerceIn(0.55f, 1.75f)
        val inkDetail = params.inkDetail.coerceIn(0f, 1f)
        val satScale = params.colorVibrance.coerceIn(0f, 1f) * 2.0f

        val bg = if (effWhiten > 0.001f) estimateGentlePhotoBackground(src) else null
        val bgW = bg?.width ?: 1
        val bgH = bg?.height ?: 1
        val xScale = if (w > 1) (bgW - 1).toFloat() / (w - 1).toFloat() else 0f
        val yScale = if (h > 1) (bgH - 1).toFloat() / (h - 1).toFloat() else 0f
        val pivot = 132f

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

                    var nr = sr * 255f / br
                    var ng = sg * 255f / bgg
                    var nb = sb * 255f / bb
                    val maxN = max(nr, max(ng, nb))
                    if (maxN > 255f) {
                        val s = 255f / maxN
                        nr *= s
                        ng *= s
                        nb *= s
                    }

                    r = sr + (nr - sr) * effWhiten
                    g = sg + (ng - sg) * effWhiten
                    b = sb + (nb - sb) * effWhiten
                }

                // Balanced midtone contrast around pivot 132 with hue-preserving highlight scaling
                r = (((r + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
                g = (((g + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
                b = (((b + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
                val maxC = max(r, max(g, b))
                if (maxC > 255f) {
                    val s = 255f / maxC
                    r *= s
                    g *= s
                    b *= s
                }

                // Crisp dark-outline & text pull (only below 0.58 luminance so midtones stay luminous)
                if (inkDetail > 0.01f) {
                    val lumN = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    if (lumN < 0.58f) {
                        val effGamma = 1f + inkDetail * 0.42f
                        val darkened = lumN.pow(effGamma)
                        val ratio = if (lumN > 0.001f) darkened / lumN else 0f
                        val blend = ((0.58f - lumN) / 0.18f).coerceIn(0f, 1f)
                        val adj = 1f + (ratio - 1f) * blend
                        r = (r * adj).coerceIn(0f, 255f)
                        g = (g * adj).coerceIn(0f, 255f)
                        b = (b * adj).coerceIn(0f, 255f)
                    }
                }

                // Gamut-safe, hue-preserving natural vibrance (no aggressive 238..244 -> 255 white-snap)
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (chroma > 8f && abs(satScale - 1f) > 0.01f) {
                    val ramp = ((chroma - 8f) / 14f).coerceIn(0f, 1f)
                    val effScale = 1f + (satScale - 1f) * ramp
                    r = (lum + (r - lum) * effScale).coerceAtLeast(0f)
                    g = (lum + (g - lum) * effScale).coerceAtLeast(0f)
                    b = (lum + (b - lum) * effScale).coerceAtLeast(0f)
                    val maxV = max(r, max(g, b))
                    if (maxV > 255f) {
                        val s = 255f / maxV
                        r *= s
                        g *= s
                        b *= s
                    }
                }

                // Gentle neutral-only paper-floor polish cleans white coloring margins without touching pastels
                val finalLum = 0.299f * r + 0.587f * g + 0.114f * b
                val finalChroma = max(r, max(g, b)) - min(r, min(g, b))
                if (whiten > 0.40f && finalLum > 244f && finalChroma < 8f) {
                    val t = ((finalLum - 244f) / 6f).coerceIn(0f, 1f)
                    r += (255f - r) * t
                    g += (255f - g) * t
                    b += (255f - b) * t
                }

                val rr = r.roundToInt().coerceIn(0, 255)
                val gg = g.roundToInt().coerceIn(0, 255)
                val bb = b.roundToInt().coerceIn(0, 255)
                out[rowOffset + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }

        if (inkDetail > 0.15f && w >= 3 && h >= 3) {
            val amount = (inkDetail - 0.15f) * 1.08f
            applyUnsharpMask(out, w, h, amount, skipLum = 250f)
        }
        return ImageBuffer(w, h, out)
    }

    private fun estimateGentlePhotoBackground(src: ImageBuffer): BackgroundField {
        val small = ImageOps.downsample(src, 240)
        val bw = small.width
        val bh = small.height
        val n = bw * bh

        val lumArr = FloatArray(n)
        val histRAll = IntArray(256)
        val histGAll = IntArray(256)
        val histBAll = IntArray(256)
        val histRLow = IntArray(256)
        val histGLow = IntArray(256)
        val histBLow = IntArray(256)
        var lowCount = 0

        for (i in 0 until n) {
            val c = small.pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            lumArr[i] = lum
            histRAll[r]++
            histGAll[g]++
            histBAll[b]++
            if (chroma < 30 && lum >= 120f) {
                histRLow[r]++
                histGLow[g]++
                histBLow[b]++
                lowCount++
            }
        }

        val useLow = lowCount >= (n * 0.12f).toInt()
        val wbR = max(80f, ImageOps.histogramPercentile(if (useLow) histRLow else histRAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
        val wbG = max(80f, ImageOps.histogramPercentile(if (useLow) histGLow else histGAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
        val wbB = max(80f, ImageOps.histogramPercentile(if (useLow) histBLow else histBAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
        val wbLum = max(60f, 0.299f * wbR + 0.587f * wbG + 0.114f * wbB)

        val rLarge = max(16, (min(bw, bh) * 0.18f).toInt())
        val tmpLum = FloatArray(n)
        val dilLum = FloatArray(n)
        maxFilterHorizontal(lumArr, tmpLum, bw, bh, rLarge)
        maxFilterVertical(tmpLum, dilLum, bw, bh, rLarge)

        val rBlur = max(6, rLarge / 2)
        repeat(2) {
            boxBlurHorizontal(dilLum, tmpLum, bw, bh, rBlur)
            boxBlurVertical(tmpLum, dilLum, bw, bh, rBlur)
        }

        // Single scalar illumination shade multiplies global paper white balance so large
        // pastel pink/sky/yellow areas never lose their hue.
        val rField = FloatArray(n)
        val gField = FloatArray(n)
        val bField = FloatArray(n)
        for (i in 0 until n) {
            val effLum = dilLum[i] * 0.55f + wbLum * 0.45f
            val shade = (effLum / wbLum).coerceIn(0.62f, 1.05f)
            rField[i] = (wbR * shade).coerceIn(40f, 255f)
            gField[i] = (wbG * shade).coerceIn(40f, 255f)
            bField[i] = (wbB * shade).coerceIn(40f, 255f)
        }

        return BackgroundField(bw, bh, rField, gField, bField)
    }

    private fun maxFilterHorizontal(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val deque = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            var head = 0
            var tail = 0
            val primeEnd = min(w - 1, radius)
            for (i in 0..primeEnd) {
                val v = src[row + i]
                while (tail > head && src[row + deque[tail - 1]] <= v) tail--
                deque[tail++] = i
            }
            for (x in 0 until w) {
                if (deque[head] < x - radius) head++
                if (x > 0) {
                    val addIdx = x + radius
                    if (addIdx < w) {
                        val v = src[row + addIdx]
                        while (tail > head && src[row + deque[tail - 1]] <= v) tail--
                        deque[tail++] = addIdx
                    }
                }
                dst[row + x] = src[row + deque[head]]
            }
        }
    }

    private fun maxFilterVertical(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val deque = IntArray(h)
        for (x in 0 until w) {
            var head = 0
            var tail = 0
            val primeEnd = min(h - 1, radius)
            for (i in 0..primeEnd) {
                val v = src[i * w + x]
                while (tail > head && src[deque[tail - 1] * w + x] <= v) tail--
                deque[tail++] = i
            }
            for (y in 0 until h) {
                if (deque[head] < y - radius) head++
                if (y > 0) {
                    val addIdx = y + radius
                    if (addIdx < h) {
                        val v = src[addIdx * w + x]
                        while (tail > head && src[deque[tail - 1] * w + x] <= v) tail--
                        deque[tail++] = addIdx
                    }
                }
                dst[y * w + x] = src[deque[head] * w + x]
            }
        }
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

    private fun applyUnsharpMask(pixels: IntArray, w: Int, h: Int, amount: Float, skipLum: Float = 245f) {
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
                if (lum >= skipLum) continue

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

package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MagicColorProcessorTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    private fun buildShadowedYellowDocument(w: Int = 600, h: Int = 800): ImageBuffer {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val ty = y.toFloat() / (h - 1)
            for (x in 0 until w) {
                val tx = x.toFloat() / (w - 1)
                // Smooth shadow darkening toward bottom-right corner
                val shadow = 1f - 0.22f * (tx * 0.55f + ty * 0.45f)
                val r = (235f * shadow).toInt()
                val g = (210f * shadow).toInt()
                val b = (145f * shadow).toInt()
                pixels[y * w + x] = rgb(r, g, b)
            }
        }

        // Dark printed text block
        for (row in 0 until 8) {
            val yStart = 120 + row * 48
            for (y in yStart until yStart + 10) {
                for (x in 80 until 520) {
                    // Word gaps
                    if (((x - 80) % 72) in 58..71) continue
                    pixels[y * w + x] = rgb(38, 34, 30)
                }
            }
        }

        // Blue pen signature patch
        for (y in 560 until 595) {
            for (x in 110 until 230) {
                pixels[y * w + x] = rgb(30, 68, 185)
            }
        }

        // Red stamp patch
        for (y in 550 until 625) {
            for (x in 380 until 455) {
                pixels[y * w + x] = rgb(200, 42, 42)
            }
        }

        return ImageBuffer(w, h, pixels)
    }

    private fun sampleAvgRgb(img: ImageBuffer, cx: Int, cy: Int, r: Int = 5): Triple<Float, Float, Float> {
        var sr = 0f
        var sg = 0f
        var sb = 0f
        var cnt = 0
        for (y in (cy - r)..(cy + r)) {
            for (x in (cx - r)..(cx + r)) {
                val c = img.pixels[y * img.width + x]
                sr += (c ushr 16) and 0xFF
                sg += (c ushr 8) and 0xFF
                sb += c and 0xFF
                cnt++
            }
        }
        return Triple(sr / cnt, sg / cnt, sb / cnt)
    }

    @Test
    fun magicColorTurnsLitAndShadowedYellowPaperWhiteWhileKeepingInkAndColors() {
        val src = buildShadowedYellowDocument()
        val res = MagicColorProcessor.enhance(src, FilterPreset.MAGIC_COLOR.defaultParams())

        // Lit yellow corner (top-left)
        val (lr, lg, lb) = sampleAvgRgb(res, 40, 40)
        assertTrue("Lit paper should be white: ($lr, $lg, $lb)", lr >= 245f && lg >= 245f && lb >= 245f)
        assertTrue("Lit paper should be neutral: |$lr - $lb|", abs(lr - lb) <= 6f)

        // Shadowed yellow corner (bottom-right)
        val (sr, sg, sb) = sampleAvgRgb(res, 560, 760)
        assertTrue("Shadowed paper should be white: ($sr, $sg, $sb)", sr >= 245f && sg >= 245f && sb >= 245f)
        assertTrue("Shadowed paper should be neutral: |$sr - $sb|", abs(sr - sb) <= 6f)

        // Dark printed text
        val (tr, tg, tb) = sampleAvgRgb(res, 100, 125, r = 2)
        val textLum = 0.299f * tr + 0.587f * tg + 0.114f * tb
        assertTrue("Text should stay dark: lum=$textLum ($tr,$tg,$tb)", textLum < 80f)

        // Blue pen
        val (br, _, bb) = sampleAvgRgb(res, 170, 577)
        assertTrue("Blue pen should remain blue: ($br, $bb)", bb > br + 50f)

        // Red stamp
        val (rr, _, rb) = sampleAvgRgb(res, 417, 587)
        assertTrue("Red stamp should remain red: ($rr, $rb)", rr > rb + 50f)
    }

    @Test
    fun whitePaperPresetProducesSpotlessWhiteBackground() {
        val src = buildShadowedYellowDocument()
        val res = MagicColorProcessor.enhance(src, FilterPreset.WHITE_PAPER.defaultParams())
        val (lr, lg, lb) = sampleAvgRgb(res, 40, 40)
        val (sr, sg, sb) = sampleAvgRgb(res, 560, 760)
        assertTrue("Top-left should be pure white: ($lr,$lg,$lb)", lr >= 250f && lg >= 250f && lb >= 250f)
        assertTrue("Bottom-right should be pure white: ($sr,$sg,$sb)", sr >= 250f && sg >= 250f && sb >= 250f)
    }

    @Test
    fun paperWhitenZeroPreservesYellowWhileOneWhitens() {
        val src = buildShadowedYellowDocument()
        val zeroParams = EnhanceParams(
            preset = FilterPreset.ORIGINAL,
            paperWhiten = 0f,
            brightness = 0f,
            contrast = 0f,
            inkDetail = 0f,
            colorVibrance = 0.5f
        )
        val unwhitened = MagicColorProcessor.enhance(src, zeroParams)
        val (yr, _, yb) = sampleAvgRgb(unwhitened, 40, 40)
        assertTrue("With whiten=0, yellow tint should persist: R=$yr B=$yb", yr - yb > 60f)

        val whitened = MagicColorProcessor.enhance(src, zeroParams.copy(paperWhiten = 1f))
        val (wr, wg, wb) = sampleAvgRgb(whitened, 40, 40)
        assertTrue("With whiten=1, yellow tint should be removed: ($wr,$wg,$wb)", wr >= 245f && wg >= 245f && wb >= 245f)
    }

    @Test
    fun bwAndGrayscaleOutputNeutralChannelsWithWhiteBackground() {
        val src = buildShadowedYellowDocument()

        val bw = MagicColorProcessor.enhance(src, FilterPreset.BW_DOCUMENT.defaultParams())
        for (i in 0 until bw.pixels.size step 37) {
            val c = bw.pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            assertEquals("BW pixel R==G", r, g)
            assertEquals("BW pixel G==B", g, b)
        }
        val (bwr, _, _) = sampleAvgRgb(bw, 560, 760)
        assertTrue("BW background should be pure white: $bwr", bwr >= 254f)

        val gs = MagicColorProcessor.enhance(src, FilterPreset.GRAYSCALE.defaultParams())
        for (i in 0 until gs.pixels.size step 37) {
            val c = gs.pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            assertEquals("Gray pixel R==G", r, g)
            assertEquals("Gray pixel G==B", g, b)
        }
        val (gsr, _, _) = sampleAvgRgb(gs, 560, 760)
        assertTrue("Grayscale background should be pure white: $gsr", gsr >= 250f)
    }

    @Test
    fun magicColorPreservesThinTextAndTableBordersWithoutOverexposure() {
        val w = 600
        val h = 800
        val pixels = IntArray(w * h) { rgb(238, 224, 175) }

        // Thin gray text strokes RGB(150, 145, 130)
        for (row in 0 until 8) {
            val y = 140 + row * 40
            for (x in 80 until 520) {
                if (((x - 80) % 48) in 38..47) continue
                pixels[y * w + x] = rgb(150, 145, 130)
                pixels[(y + 1) * w + x] = rgb(150, 145, 130)
                pixels[(y + 2) * w + x] = rgb(150, 145, 130)
            }
        }

        // Faint table border RGB(185, 180, 165)
        for (x in 80 until 520) {
            pixels[520 * w + x] = rgb(185, 180, 165)
            pixels[521 * w + x] = rgb(185, 180, 165)
        }

        val res = MagicColorProcessor.enhance(ImageBuffer(w, h, pixels), FilterPreset.MAGIC_COLOR.defaultParams())

        val (pr, pg, pb) = sampleAvgRgb(res, 40, 40)
        assertTrue("Paper should be white: ($pr, $pg, $pb)", pr >= 246f && pg >= 246f && pb >= 246f)
        assertTrue("Paper should be neutral: |$pr - $pb|", abs(pr - pb) <= 5f)

        // Sample directly on thin text row
        var textLumSum = 0f
        var textCnt = 0
        for (x in 90 until 110) {
            textLumSum += ImageOps.luminance(res.pixels[141 * w + x])
            textCnt++
        }
        val textLum = textLumSum / textCnt
        assertTrue("Thin gray text should darken clearly (<115), got $textLum", textLum < 115f)

        // Sample directly on faint table border
        var borderLumSum = 0f
        var borderCnt = 0
        for (x in 150 until 300) {
            borderLumSum += ImageOps.luminance(res.pixels[520 * w + x])
            borderCnt++
        }
        val borderLum = borderLumSum / borderCnt
        assertTrue("Faint table border should stay visible (<175), got $borderLum", borderLum < 175f)
    }

    @Test
    fun aiClarityPresetKeepsThinTextSharpAndPaperSpotless() {
        val w = 600
        val h = 800
        val pixels = IntArray(w * h) { rgb(238, 224, 175) }
        for (row in 0 until 8) {
            val y = 140 + row * 40
            for (x in 80 until 520) {
                if (((x - 80) % 48) in 38..47) continue
                pixels[y * w + x] = rgb(150, 145, 130)
                pixels[(y + 1) * w + x] = rgb(150, 145, 130)
                pixels[(y + 2) * w + x] = rgb(150, 145, 130)
            }
        }
        val res = MagicColorProcessor.enhance(ImageBuffer(w, h, pixels), FilterPreset.AI_CLARITY.defaultParams())
        val (pr, pg, pb) = sampleAvgRgb(res, 40, 40)
        assertTrue("AI HD paper should be white: ($pr,$pg,$pb)", pr >= 245f && pg >= 245f && pb >= 245f)
        var textLumSum = 0f
        var cnt = 0
        for (x in 90 until 110) {
            textLumSum += ImageOps.luminance(res.pixels[141 * w + x])
            cnt++
        }
        assertTrue("AI HD thin text should be crisp dark (<115), got ${textLumSum / cnt}", textLumSum / cnt < 115f)
    }

    @Test
    fun morphologicalClosingEliminatesLocalTopShadowWhilePreservingThinTableLines() {
        val w = 600
        val h = 800
        val pixels = IntArray(w * h) { rgb(176, 188, 192) }

        // Localized top shadow band (simulating phone/hand shadow above document header)
        for (y in 0..95) {
            for (x in 150..450) {
                pixels[y * w + x] = rgb(142, 152, 156)
            }
        }

        // Dark printed text rows
        for (row in 0 until 8) {
            val yStart = 140 + row * 40
            for (y in yStart until yStart + 6) {
                for (x in 80 until 520) {
                    if (((x - 80) % 52) in 42..51) continue
                    pixels[y * w + x] = rgb(95, 102, 106)
                }
            }
        }

        // Thin 2px table borders
        for (x in 80 until 520) {
            pixels[520 * w + x] = rgb(148, 154, 158)
            pixels[521 * w + x] = rgb(148, 154, 158)
        }

        val res = MagicColorProcessor.enhance(ImageBuffer(w, h, pixels), FilterPreset.AI_CLARITY.defaultParams())

        // Localized top shadow center must be spotless white
        val (sr, sg, sb) = sampleAvgRgb(res, 300, 45)
        assertTrue("Top shadow center should be spotless white: ($sr, $sg, $sb)", sr >= 248f && sg >= 248f && sb >= 248f)

        // Unshadowed corner must be spotless white
        val (cr, cg, cb) = sampleAvgRgb(res, 40, 40)
        assertTrue("Unshadowed corner should be spotless white: ($cr, $cg, $cb)", cr >= 252f && cg >= 252f && cb >= 252f)

        // Text row must stay deep dark
        var textLumSum = 0f
        var textCnt = 0
        for (x in 90 until 115) {
            textLumSum += ImageOps.luminance(res.pixels[142 * w + x])
            textCnt++
        }
        val textLum = textLumSum / textCnt
        assertTrue("Text row should be deep dark (<65), got $textLum", textLum < 65f)

        // Thin 2px table border must stay clearly visible
        var borderLumSum = 0f
        var borderCnt = 0
        for (x in 150 until 300) {
            borderLumSum += ImageOps.luminance(res.pixels[520 * w + x])
            borderCnt++
        }
        val borderLum = borderLumSum / borderCnt
        assertTrue("Thin 2px table border should stay visible (<180), got $borderLum", borderLum < 180f)
    }

    @Test
    fun newTemplatesSharpenNoShadowBwCrispAndEcoPrintWorkCorrectly() {
        val src = buildShadowedYellowDocument()

        val sharpen = MagicColorProcessor.enhance(src, FilterPreset.SHARPEN.defaultParams())
        val (shr, shg, shb) = sampleAvgRgb(sharpen, 560, 760)
        assertTrue("SHARPEN shadowed paper should be white: ($shr,$shg,$shb)", shr >= 245f && shg >= 245f && shb >= 245f)

        val noShadow = MagicColorProcessor.enhance(src, FilterPreset.NO_SHADOW.defaultParams())
        val (nsr, nsg, nsb) = sampleAvgRgb(noShadow, 560, 760)
        assertTrue("NO_SHADOW shadowed paper should be white: ($nsr,$nsg,$nsb)", nsr >= 248f && nsg >= 248f && nsb >= 248f)

        val bwCrisp = MagicColorProcessor.enhance(src, FilterPreset.BW_CRISP.defaultParams())
        for (i in 0 until bwCrisp.pixels.size step 41) {
            val c = bwCrisp.pixels[i]
            assertEquals("BW_CRISP R==G", (c ushr 16) and 0xFF, (c ushr 8) and 0xFF)
            assertEquals("BW_CRISP G==B", (c ushr 8) and 0xFF, c and 0xFF)
        }
        val (bcr, _, _) = sampleAvgRgb(bwCrisp, 560, 760)
        assertTrue("BW_CRISP background should be pure white: $bcr", bcr >= 254f)

        val eco = MagicColorProcessor.enhance(src, FilterPreset.ECO_PRINT.defaultParams())
        for (i in 0 until eco.pixels.size step 41) {
            val c = eco.pixels[i]
            assertEquals("ECO_PRINT R==G", (c ushr 16) and 0xFF, (c ushr 8) and 0xFF)
            assertEquals("ECO_PRINT G==B", (c ushr 8) and 0xFF, c and 0xFF)
        }
        val (ecob, _, _) = sampleAvgRgb(eco, 560, 760)
        assertTrue("ECO_PRINT background should be pure white: $ecob", ecob >= 254f)

        val (btr, btg, btb) = sampleAvgRgb(bwCrisp, 100, 125, r = 2)
        val (etr, etg, etb) = sampleAvgRgb(eco, 100, 125, r = 2)
        val bwTextLum = 0.299f * btr + 0.587f * btg + 0.114f * btb
        val ecoTextLum = 0.299f * etr + 0.587f * etg + 0.114f * etb
        assertTrue("ECO_PRINT ink ($ecoTextLum) should be lighter than BW_CRISP ink ($bwTextLum)", ecoTextLum > bwTextLum)
    }

    @Test
    fun folioPaperSizeMatchesF4Dimensions() {
        val folio = com.clearscan.pdf.io.PdfPageSize.FOLIO
        assertEquals("Folio (F4)", folio.label)
        assertEquals(610, folio.widthPt)
        assertEquals(935, folio.heightPt)
    }

    @Test
    fun camScanProPreservesPastelsMidtonesAndVividColorsWithoutBleaching() {
        val w = 400
        val h = 500
        val pixels = IntArray(w * h) { rgb(232, 230, 224) }

        // Pastel sky background patch
        for (y in 20 until 150) {
            for (x in 20 until 380) {
                pixels[y * w + x] = rgb(188, 212, 232)
            }
        }
        // Pastel pink dress illustration block
        for (y in 180 until 320) {
            for (x in 80 until 210) {
                pixels[y * w + x] = rgb(235, 192, 206)
            }
        }
        // Vivid green foliage block
        for (y in 180 until 320) {
            for (x in 230 until 360) {
                pixels[y * w + x] = rgb(92, 152, 96)
            }
        }
        // Dark line-art outlines
        for (y in 360 until 450) {
            for (x in 60 until 340 step 18) {
                pixels[y * w + x] = rgb(44, 42, 40)
                pixels[y * w + x + 1] = rgb(44, 42, 40)
            }
        }

        val src = ImageBuffer(w, h, pixels)
        val out = MagicColorProcessor.enhance(src, FilterPreset.CAMSCAN_PRO.defaultParams())

        // Pastel pink should keep its pink hue (R > G and R > B) and NOT bleach to flat 255 white
        val (pr, pg, pb) = sampleAvgRgb(out, 145, 250)
        assertTrue("Pastel pink should stay pinkish: ($pr, $pg, $pb)", pr > pg + 18f && pr > pb + 8f)
        assertTrue("Pastel pink should not clip to flat white: ($pr, $pg, $pb)", pg < 238f)

        // Pastel sky should keep blue tint
        val (sr, _, sb) = sampleAvgRgb(out, 200, 80)
        assertTrue("Pastel sky should keep blue tint: ($sr, $sb)", sb > sr + 18f)

        // Zero bleaching inside pastel illustration blocks (sky + pink dress)
        var pastelPixels = 0
        var bleachedPastel = 0
        for (y in 20 until 150) {
            for (x in 20 until 380) {
                val px = out.pixels[y * w + x]
                pastelPixels++
                if (((px ushr 16) and 0xFF) >= 250 && ((px ushr 8) and 0xFF) >= 250 && (px and 0xFF) >= 250) bleachedPastel++
            }
        }
        for (y in 180 until 320) {
            for (x in 80 until 210) {
                val px = out.pixels[y * w + x]
                pastelPixels++
                if (((px ushr 16) and 0xFF) >= 250 && ((px ushr 8) and 0xFF) >= 250 && (px and 0xFF) >= 250) bleachedPastel++
            }
        }
        val bleachedFrac = bleachedPastel.toFloat() / pastelPixels.toFloat()
        assertTrue("CAMSCAN_PRO should not bleach pastel blocks (bleached=${bleachedFrac * 100}%)", bleachedFrac < 0.01f)

        // Neutral paper border should lift cleanly to bright white (>= 242)
        val (br, bg, bb) = sampleAvgRgb(out, 10, 10)
        assertTrue("Paper border should lift to bright white: ($br, $bg, $bb)", br >= 242f && bg >= 242f && bb >= 242f)

        // Dark outlines should stay deep dark (<60)
        val darkLum = ImageOps.luminance(out.pixels[400 * w + 60])
        assertTrue("Dark outline should be crisp dark (<60), got $darkLum", darkLum < 60f)
    }

    @Test
    fun chooseRecommendedPresetDistinguishesColorfulYellowAndWhiteDocs() {
        // 1. Colorful illustrated card -> CAMSCAN_PRO
        val w = 240
        val h = 320
        val colorful = IntArray(w * h) { rgb(242, 240, 236) }
        for (y in 40 until 200) {
            for (x in 40 until 200) {
                colorful[y * w + x] = rgb(210, 120, 165)
            }
        }
        assertEquals(FilterPreset.CAMSCAN_PRO, MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(w, h, colorful)))

        // 2. Aged yellowed document -> MAGIC_COLOR
        val yellowDoc = buildShadowedYellowDocument()
        val yellowOnly = IntArray(300 * 400) { rgb(235, 212, 152) }
        for (y in 60 until 320 step 24) {
            for (x in 30 until 270) yellowOnly[y * 300 + x] = rgb(40, 36, 30)
        }
        assertEquals(FilterPreset.MAGIC_COLOR, MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(300, 400, yellowOnly)))
        // Yellowed paper with ~20% neutral dark ink/shadow should still route to MAGIC_COLOR
        val yellowWithDarkInk = IntArray(300 * 400) { rgb(232, 206, 146) }
        for (y in 0 until 80) {
            for (x in 0 until 300) yellowWithDarkInk[y * 300 + x] = rgb(36, 34, 30)
        }
        assertEquals(FilterPreset.MAGIC_COLOR, MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(300, 400, yellowWithDarkInk)))
        // Even with small blue/red patches (<8%), check yellow doc stays CAMSCAN_PRO/MAGIC_COLOR cleanly
        val yellowPreset = MagicColorProcessor.chooseRecommendedPreset(yellowDoc)
        assertTrue("Expected MAGIC_COLOR or CAMSCAN_PRO on yellow doc with patches, got $yellowPreset",
            yellowPreset == FilterPreset.MAGIC_COLOR || yellowPreset == FilterPreset.CAMSCAN_PRO)

        // 3. Clean neutral white text page -> AI_CLARITY
        val whiteDoc = IntArray(300 * 400) { rgb(248, 248, 248) }
        for (y in 60 until 320 step 24) {
            for (x in 30 until 270) whiteDoc[y * 300 + x] = rgb(30, 30, 30)
        }
        assertEquals(FilterPreset.AI_CLARITY, MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(300, 400, whiteDoc)))
    }

    @Test
    fun openCvEngineFallsBackSafelyOnJvm() {
        // Must never throw UnsatisfiedLinkError on JVM unit test runner
        val ready = OpenCvEngine.ensureInitialized()
        assertTrue("Expected Boolean result without exception", ready || !ready)
    }

    @Test
    fun pdfSizeEstimatorOrdersQualitiesMonotonically() {
        val ultra = com.clearscan.pdf.io.PdfSizeEstimator.estimatePageExportBytes(
            sourceWidth = 2400, sourceHeight = 3200, thumbBytes = 28_000L, rawBytes = 1_800_000L,
            quality = com.clearscan.pdf.io.PdfQuality.ULTRA_HD, preset = FilterPreset.CAMSCAN_PRO
        )
        val high = com.clearscan.pdf.io.PdfSizeEstimator.estimatePageExportBytes(
            sourceWidth = 2400, sourceHeight = 3200, thumbBytes = 28_000L, rawBytes = 1_800_000L,
            quality = com.clearscan.pdf.io.PdfQuality.HIGH, preset = FilterPreset.CAMSCAN_PRO
        )
        val med = com.clearscan.pdf.io.PdfSizeEstimator.estimatePageExportBytes(
            sourceWidth = 2400, sourceHeight = 3200, thumbBytes = 28_000L, rawBytes = 1_800_000L,
            quality = com.clearscan.pdf.io.PdfQuality.MEDIUM, preset = FilterPreset.CAMSCAN_PRO
        )
        val compact = com.clearscan.pdf.io.PdfSizeEstimator.estimatePageExportBytes(
            sourceWidth = 2400, sourceHeight = 3200, thumbBytes = 28_000L, rawBytes = 1_800_000L,
            quality = com.clearscan.pdf.io.PdfQuality.COMPACT, preset = FilterPreset.CAMSCAN_PRO
        )
        assertTrue("Expected ULTRA_HD ($ultra) > HIGH ($high) > MEDIUM ($med) > COMPACT ($compact) > 0",
            ultra > high && high > med && med > compact && compact > 0L)
    }

    @Test
    fun chooseRecommendedPresetSelectsCamScanProForPastelColoredPencilDrawing() {
        val w = 300
        val h = 400
        val pastelPage = IntArray(w * h) { rgb(252, 252, 252) }
        // ~6% soft pastel pink + blue + lilac colored-pencil shading (raw chroma ~28-35, white margin dominates)
        for (y in 120 until 210) {
            for (x in 110 until 155) {
                pastelPage[y * w + x] = rgb(245, 208, 224) // pastel pink dress
            }
        }
        for (y in 210 until 260) {
            for (x in 110 until 155) {
                pastelPage[y * w + x] = rgb(208, 224, 244) // pastel blue
            }
        }
        for (y in 120 until 180) {
            for (x in 155 until 185) {
                pastelPage[y * w + x] = rgb(224, 208, 240) // pastel lilac
            }
        }
        // Dark coloring-book outlines
        for (x in 108..187) {
            pastelPage[120 * w + x] = rgb(38, 36, 38)
            pastelPage[259 * w + x] = rgb(38, 36, 38)
        }
        assertEquals(
            FilterPreset.CAMSCAN_PRO,
            MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(w, h, pastelPage))
        )

        // Neutral uncolored line-art page stays AI_CLARITY
        val bwLineArt = IntArray(w * h) { rgb(252, 252, 252) }
        for (x in 80..220) {
            bwLineArt[100 * w + x] = rgb(36, 36, 36)
            bwLineArt[300 * w + x] = rgb(36, 36, 36)
        }
        assertEquals(
            FilterPreset.AI_CLARITY,
            MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(w, h, bwLineArt))
        )
    }

    @Test
    fun chooseRecommendedPresetUsesTextDensityToKeepPrintedDocsCrispAndIllustrationsCamScanPro() {
        val w = 300
        val h = 400
        // White printed document with ~9% blue stamp/header (would normally trip CAMSCAN_PRO without OCR info)
        val printedForm = IntArray(w * h) { rgb(248, 248, 248) }
        for (y in 20 until 56) {
            for (x in 20 until 280) {
                printedForm[y * w + x] = rgb(70, 120, 210)
            }
        }
        val denseLines = (0 until 10).map { idx ->
            val y = 0.20f + idx * 0.06f
            DetectedTextLine(
                text = "Baris dokumen resmi nomor $idx teks cetak",
                topLeft = PointF2D(0.10f, y),
                topRight = PointF2D(0.90f, y),
                bottomRight = PointF2D(0.90f, y + 0.03f),
                bottomLeft = PointF2D(0.10f, y + 0.03f)
            )
        }
        val denseText = TextDetectionResult(
            lines = denseLines,
            fullText = denseLines.joinToString("\n") { it.text },
            wordCount = 60,
            engineTag = "AI Neural OCR"
        )
        assertEquals(
            FilterPreset.AI_CLARITY,
            MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(w, h, printedForm), denseText)
        )

        // Sparse-text illustration with gentle pastel tint (~4%) stays CAMSCAN_PRO
        val illus = IntArray(w * h) { rgb(252, 252, 252) }
        for (y in 120 until 200) {
            for (x in 110 until 170) {
                illus[y * w + x] = rgb(245, 206, 224)
            }
        }
        val sparseText = TextDetectionResult(
            lines = emptyList(),
            fullText = "",
            wordCount = 0,
            engineTag = "AI Neural OCR"
        )
        assertEquals(
            FilterPreset.CAMSCAN_PRO,
            MagicColorProcessor.chooseRecommendedPreset(ImageBuffer(w, h, illus), sparseText)
        )
    }
}

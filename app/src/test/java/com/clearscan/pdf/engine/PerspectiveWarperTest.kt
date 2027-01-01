package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PerspectiveWarperTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    @Test
    fun fullQuadTakesFastPath() {
        val buf = ImageBuffer(100, 120, IntArray(100 * 120) { rgb(220, 200, 150) })
        val out = PerspectiveWarper.warp(buf, CropQuad.FULL)
        assertSame(buf, out)
    }

    @Test
    fun warpMapsTrapezoidCornersAccurately() {
        val w = 400
        val h = 400
        val pixels = IntArray(w * h) { rgb(30, 30, 30) }

        // Place four distinct colored markers right inside a trapezoid
        val tl = 80 to 60
        val tr = 320 to 60
        val br = 360 to 340
        val bl = 40 to 340

        fun paintBlock(cx: Int, cy: Int, color: Int) {
            for (y in (cy - 18)..(cy + 18)) {
                for (x in (cx - 18)..(cx + 18)) {
                    if (x in 0 until w && y in 0 until h) {
                        pixels[y * w + x] = color
                    }
                }
            }
        }

        paintBlock(tl.first, tl.second, rgb(255, 0, 0))   // Red TL
        paintBlock(tr.first, tr.second, rgb(0, 255, 0))   // Green TR
        paintBlock(br.first, br.second, rgb(0, 0, 255))   // Blue BR
        paintBlock(bl.first, bl.second, rgb(255, 255, 0)) // Yellow BL

        val quad = CropQuad(
            topLeft = PointF2D(tl.first.toFloat() / (w - 1), tl.second.toFloat() / (h - 1)),
            topRight = PointF2D(tr.first.toFloat() / (w - 1), tr.second.toFloat() / (h - 1)),
            bottomRight = PointF2D(br.first.toFloat() / (w - 1), br.second.toFloat() / (h - 1)),
            bottomLeft = PointF2D(bl.first.toFloat() / (w - 1), bl.second.toFloat() / (h - 1))
        )

        val warped = PerspectiveWarper.warp(ImageBuffer(w, h, pixels), quad)

        // Check corners of warped rectangle match source markers
        val cTL = warped.pixels[2 * warped.width + 2]
        assertTrue("Warped TL should be red", ((cTL ushr 16) and 0xFF) > 200 && (cTL and 0xFF) < 60)

        val cTR = warped.pixels[2 * warped.width + (warped.width - 3)]
        assertTrue("Warped TR should be green", ((cTR ushr 8) and 0xFF) > 200 && ((cTR ushr 16) and 0xFF) < 60)

        val cBR = warped.pixels[(warped.height - 3) * warped.width + (warped.width - 3)]
        assertTrue("Warped BR should be blue", (cBR and 0xFF) > 200 && ((cBR ushr 16) and 0xFF) < 60)

        val cBL = warped.pixels[(warped.height - 3) * warped.width + 2]
        assertTrue("Warped BL should be yellow", ((cBL ushr 16) and 0xFF) > 200 && ((cBL ushr 8) and 0xFF) > 200 && (cBL and 0xFF) < 60)
    }

    @Test
    fun edgeDetectorLocatesBrightCardOnDarkDeskAndFallsBackOnUniform() {
        val w = 320
        val h = 400
        val deskPixels = IntArray(w * h) { rgb(32, 36, 42) }
        for (y in 60 until 340) {
            for (x in 48 until 272) {
                deskPixels[y * w + x] = rgb(238, 224, 180)
            }
        }
        val detected = DocumentEdgeDetector.detect(ImageBuffer(w, h, deskPixels))
        assertTrue("Detected quad should not be FULL for card on desk: $detected", !detected.isFull())
        assertTrue("TL.x near 0.15: ${detected.topLeft.x}", abs(detected.topLeft.x - 48f / 319f) < 0.08f)
        assertTrue("TL.y near 0.15: ${detected.topLeft.y}", abs(detected.topLeft.y - 60f / 399f) < 0.08f)
        assertTrue("BR.x near 0.85: ${detected.bottomRight.x}", abs(detected.bottomRight.x - 271f / 319f) < 0.08f)
        assertTrue("BR.y near 0.85: ${detected.bottomRight.y}", abs(detected.bottomRight.y - 339f / 399f) < 0.08f)

        val uniform = ImageBuffer(w, h, IntArray(w * h) { rgb(230, 210, 150) })
        val fallback = DocumentEdgeDetector.detect(uniform)
        assertEquals(CropQuad.FULL, fallback)
    }

    @Test
    fun edgeDetectorCropsWhitePaperOffTexturedWoodDeskWithGlare() {
        val w = 360
        val h = 480
        val pixels = IntArray(w * h)
        // Golden-brown wood grain desk + glossy glare streak along the left
        for (y in 0 until h) {
            for (x in 0 until w) {
                val grain = kotlin.math.sin(x * 0.25 + kotlin.math.sin(y * 0.03) * 3.0) * 18.0
                val fine = kotlin.math.sin(y * 0.09 + x * 0.02) * 8.0
                val glare = if (x in 15..85 && y in 80..360) 45.0 * (1.0 - abs(x - 50) / 35.0) else 0.0
                pixels[y * w + x] = rgb(
                    (178 + grain + fine + glare).toInt(),
                    (132 + grain * 0.8 + fine * 0.7 + glare * 0.9).toInt(),
                    (66 + grain * 0.5 + fine * 0.5 + glare * 0.7).toInt()
                )
            }
        }

        // Trapezoid white/cream paper sheet (right edge close to border, slight tilt)
        val tl = PointF2D(0.24f, 0.09f)
        val tr = PointF2D(0.95f, 0.11f)
        val br = PointF2D(0.97f, 0.88f)
        val bl = PointF2D(0.18f, 0.86f)
        val gt = CropQuad(tl, tr, br, bl)

        fun cross(ax: Float, ay: Float, bx: Float, by: Float, px: Float, py: Float): Float {
            return (bx - ax) * (py - ay) - (by - ay) * (px - ax)
        }

        for (y in 0 until h) {
            val ny = y.toFloat() / (h - 1)
            for (x in 0 until w) {
                val nx = x.toFloat() / (w - 1)
                val inside = cross(tl.x, tl.y, tr.x, tr.y, nx, ny) >= 0f &&
                    cross(tr.x, tr.y, br.x, br.y, nx, ny) >= 0f &&
                    cross(br.x, br.y, bl.x, bl.y, nx, ny) >= 0f &&
                    cross(bl.x, bl.y, tl.x, tl.y, nx, ny) >= 0f
                if (inside) {
                    val shade = 1f - 0.12f * (nx * 0.5f + ny * 0.5f)
                    val isText = ny in 0.20f..0.78f && nx in 0.30f..0.86f && (y % 22 in 0..3) && (x % 38 < 29)
                    val isClip = nx in 0.35f..0.38f && ny in 0.09f..0.15f
                    pixels[y * w + x] = when {
                        isText -> rgb(55, 52, 48)
                        isClip -> rgb(90, 92, 95)
                        else -> rgb((246 * shade).toInt(), (244 * shade).toInt(), (238 * shade).toInt())
                    }
                }
            }
        }

        val detected = DocumentEdgeDetector.detect(ImageBuffer(w, h, pixels))
        assertTrue("Expected auto-crop non-FULL on wooden desk: $detected", !detected.isFull())
        assertTrue("TL error too large: got ${detected.topLeft}, expected ${gt.topLeft}",
            abs(detected.topLeft.x - gt.topLeft.x) <= 0.06f && abs(detected.topLeft.y - gt.topLeft.y) <= 0.06f)
        assertTrue("TR error too large: got ${detected.topRight}, expected ${gt.topRight}",
            abs(detected.topRight.x - gt.topRight.x) <= 0.06f && abs(detected.topRight.y - gt.topRight.y) <= 0.06f)
        assertTrue("BR error too large: got ${detected.bottomRight}, expected ${gt.bottomRight}",
            abs(detected.bottomRight.x - gt.bottomRight.x) <= 0.06f && abs(detected.bottomRight.y - gt.bottomRight.y) <= 0.06f)
        assertTrue("BL error too large: got ${detected.bottomLeft}, expected ${gt.bottomLeft}",
            abs(detected.bottomLeft.x - gt.bottomLeft.x) <= 0.06f && abs(detected.bottomLeft.y - gt.bottomLeft.y) <= 0.06f)
    }

    @Test
    fun edgeDetectorCropsYellowPaperOffDarkDesk() {
        val w = 360
        val h = 480
        val pixels = IntArray(w * h) { rgb(38, 34, 30) }
        for (y in 55 until 425) {
            for (x in 45 until 315) {
                val isText = y in 100..380 && x in 80..280 && (y % 20 in 0..3)
                pixels[y * w + x] = if (isText) rgb(40, 36, 30) else rgb(232, 208, 142)
            }
        }
        val detected = DocumentEdgeDetector.detect(ImageBuffer(w, h, pixels))
        assertTrue("Expected non-FULL for yellow paper on dark desk: $detected", !detected.isFull())
        assertTrue("TL.x near 45/359: ${detected.topLeft.x}", abs(detected.topLeft.x - 45f / 359f) <= 0.06f)
        assertTrue("BR.x near 314/359: ${detected.bottomRight.x}", abs(detected.bottomRight.x - 314f / 359f) <= 0.06f)
    }

    @Test
    fun moveEdgeMidpointTranslatesAndClampsEdgesCorrectly() {
        val q = CropQuad(
            topLeft = PointF2D(0.2f, 0.2f),
            topRight = PointF2D(0.8f, 0.2f),
            bottomRight = PointF2D(0.8f, 0.8f),
            bottomLeft = PointF2D(0.2f, 0.8f)
        )
        // Edge 0 (top) moves down by +0.1
        val topMoved = q.moveEdgeMidpoint(0, 0f, 0.1f)
        assertEquals(0.3f, topMoved.topLeft.y, 0.001f)
        assertEquals(0.3f, topMoved.topRight.y, 0.001f)
        assertEquals(0.8f, topMoved.bottomLeft.y, 0.001f)

        // Edge 1 (right) clamps cleanly at 1.0
        val rightClamped = q.moveEdgeMidpoint(1, 0.5f, 0f)
        assertEquals(1.0f, rightClamped.topRight.x, 0.001f)
        assertEquals(1.0f, rightClamped.bottomRight.x, 0.001f)

        // Edge 2 (bottom) moves up by -0.15
        val botMoved = q.moveEdgeMidpoint(2, 0f, -0.15f)
        assertEquals(0.65f, botMoved.bottomLeft.y, 0.001f)
        assertEquals(0.65f, botMoved.bottomRight.y, 0.001f)

        // Edge 3 (left) clamps cleanly at 0.0
        val leftClamped = q.moveEdgeMidpoint(3, -0.5f, 0f)
        assertEquals(0.0f, leftClamped.topLeft.x, 0.001f)
        assertEquals(0.0f, leftClamped.bottomLeft.x, 0.001f)
    }

    @Test
    fun autoDocumentAspectRestoresSquishedPortraitToA4AndRecoversTrapezoid3DAspect() {
        // 1. Squished portrait (436x513, H/W = 1.177 like oblique ClearScan crop) -> A4 (1.414)
        val squished = ImageBuffer(436, 513, IntArray(436 * 513) { rgb(245, 245, 245) })
        val origOut = PerspectiveWarper.warp(squished, CropQuad.FULL, DocumentAspect.ORIGINAL)
        assertSame(squished, origOut)

        val autoOut = PerspectiveWarper.warp(squished, CropQuad.FULL, DocumentAspect.AUTO_DOCUMENT)
        val autoRatio = autoOut.height.toFloat() / autoOut.width.toFloat()
        assertEquals(1.414f, autoRatio, 0.02f)

        val folioOut = PerspectiveWarper.warp(squished, CropQuad.FULL, DocumentAspect.FOLIO)
        val folioRatio = folioOut.height.toFloat() / folioOut.width.toFloat()
        assertEquals(1.533f, folioRatio, 0.02f)

        // Square photo stays square under AUTO_DOCUMENT (< 1.06 guard)
        val square = ImageBuffer(300, 300, IntArray(300 * 300) { rgb(240, 240, 240) })
        val squareAuto = PerspectiveWarper.warp(square, CropQuad.FULL, DocumentAspect.AUTO_DOCUMENT)
        assertEquals(1.0f, squareAuto.height.toFloat() / squareAuto.width.toFloat(), 0.01f)

        // 2. Oblique trapezoid quad triggers Zhang & He 3D planar aspect recovery (> naive edge ratio)
        val trap = CropQuad(
            topLeft = PointF2D(0.22f, 0.16f),
            topRight = PointF2D(0.78f, 0.16f),
            bottomRight = PointF2D(0.92f, 0.88f),
            bottomLeft = PointF2D(0.08f, 0.88f)
        )
        val (naiveW, naiveH) = PerspectiveWarper.computeOutputDimensions(1000, 1000, CropQuad.FULL, DocumentAspect.ORIGINAL)
        assertEquals(1000, naiveW)
        assertEquals(1000, naiveH)
        val (recW, recH) = PerspectiveWarper.computeOutputDimensions(1000, 1000, trap, DocumentAspect.ORIGINAL)
        val recRatio = recH.toFloat() / recW.toFloat()
        assertTrue("Expected Zhang & He recovered ratio ($recRatio) > naive 0.86", recRatio > 0.88f && recRatio < 2.2f)
    }

    @Test
    fun detectResidualBorderCropTrimsWoodSliverWithoutCuttingPaper() {
        val w = 300
        val h = 400
        val pixels = IntArray(w * h) { rgb(252, 252, 252) }
        // Add 6% right wooden desk sliver and 2% top wood sliver
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x >= (w * 0.94f).toInt() || y < (h * 0.02f).toInt()) {
                    pixels[y * w + x] = rgb(165, 118, 68)
                }
            }
        }
        val trimmed = PerspectiveWarper.detectResidualBorderCrop(ImageBuffer(w, h, pixels))
        assertTrue("Expected residual border crop non-FULL: $trimmed", !trimmed.isFull())
        assertTrue("Expected right edge trimmed inward (<0.95): ${trimmed.topRight.x}", trimmed.topRight.x < 0.95f)
        assertTrue("Expected top edge trimmed downward (>0.01): ${trimmed.topLeft.y}", trimmed.topLeft.y > 0.01f)
        assertEquals("Clean left edge should stay untouched", 0f, trimmed.topLeft.x, 0.001f)
        assertEquals("Clean bottom edge should stay untouched", 1f, trimmed.bottomLeft.y, 0.001f)

        // Clean white paper with dark text lines must NOT be trimmed
        val clean = IntArray(w * h) { rgb(252, 252, 252) }
        for (y in 40 until 360 step 24) {
            for (x in 30 until 270) {
                clean[y * w + x] = rgb(36, 36, 36)
            }
        }
        assertEquals(CropQuad.FULL, PerspectiveWarper.detectResidualBorderCrop(ImageBuffer(w, h, clean)))
    }

    @Test
    fun cropQuadRotated90CwPreservesNormalizedCornerGeometry() {
        val q = CropQuad(
            topLeft = PointF2D(0.10f, 0.20f),
            topRight = PointF2D(0.80f, 0.20f),
            bottomRight = PointF2D(0.80f, 0.90f),
            bottomLeft = PointF2D(0.10f, 0.90f)
        )
        assertEquals(q, q.rotated90Cw(0))
        val r90 = q.rotated90Cw(90)
        // Old top edge (y=0.20) becomes right edge (x=0.80); old left edge (x=0.10) becomes top edge (y=0.10)
        assertEquals(0.10f, r90.topLeft.x, 0.001f)
        assertEquals(0.10f, r90.topLeft.y, 0.001f)
        assertEquals(0.80f, r90.topRight.x, 0.001f)
        assertEquals(0.10f, r90.topRight.y, 0.001f)
        assertEquals(0.80f, r90.bottomRight.x, 0.001f)
        assertEquals(0.80f, r90.bottomRight.y, 0.001f)

        val r360 = q.rotated90Cw(90).rotated90Cw(90).rotated90Cw(90).rotated90Cw(90)
        assertEquals(q.topLeft.x, r360.topLeft.x, 0.001f)
        assertEquals(q.topLeft.y, r360.topLeft.y, 0.001f)
        assertEquals(q.bottomRight.x, r360.bottomRight.x, 0.001f)
        assertEquals(q.bottomRight.y, r360.bottomRight.y, 0.001f)
    }
}

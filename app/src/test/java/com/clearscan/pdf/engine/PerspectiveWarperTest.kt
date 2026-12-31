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
}

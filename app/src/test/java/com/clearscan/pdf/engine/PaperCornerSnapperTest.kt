package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class PaperCornerSnapperTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    /**
     * Renders a bright slightly tilted sheet on a dark wooden desk so its 4 corners
     * and edges are clearly defined.
     */
    private fun buildSheetOnDesk(w: Int = 360, h: Int = 480): Pair<ImageBuffer, CropQuad> {
        val pixels = IntArray(w * h) { rgb(95, 68, 42) }
        val trueQuad = CropQuad(
            topLeft = PointF2D(0.18f, 0.14f),
            topRight = PointF2D(0.84f, 0.17f),
            bottomRight = PointF2D(0.88f, 0.85f),
            bottomLeft = PointF2D(0.13f, 0.82f)
        )
        val q = trueQuad.asList()
        fun cross(a: PointF2D, b: PointF2D, px: Float, py: Float): Float =
            (b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)

        for (y in 0 until h) {
            val ny = y.toFloat() / (h - 1f)
            for (x in 0 until w) {
                val nx = x.toFloat() / (w - 1f)
                val inside = cross(q[0], q[1], nx, ny) >= 0f &&
                    cross(q[1], q[2], nx, ny) >= 0f &&
                    cross(q[2], q[3], nx, ny) >= 0f &&
                    cross(q[3], q[0], nx, ny) >= 0f
                if (inside) {
                    pixels[y * w + x] = rgb(245, 243, 238)
                }
            }
        }
        return ImageBuffer(w, h, pixels) to trueQuad
    }

    @Test
    fun snapsCornerMagneticallyToPaperCornerOnDesk() {
        val (img, trueQuad) = buildSheetOnDesk()
        val snapper = PaperCornerSnapper.build(img)

        // Query ~0.025 away from true top-left corner
        val nearTl = PointF2D(trueQuad.topLeft.x + 0.020f, trueQuad.topLeft.y - 0.015f)
        val res = snapper.snapCorner(nearTl)

        assertTrue("Expected corner near paper TL to snap magnetically", res.snapped)
        val err = hypot(res.point.x - trueQuad.topLeft.x, res.point.y - trueQuad.topLeft.y)
        assertTrue("Expected snapped corner error < 0.018f, got $err", err < 0.018f)
    }

    @Test
    fun snapsEdgeMidpointToPaperBorder() {
        val (img, trueQuad) = buildSheetOnDesk()
        val snapper = PaperCornerSnapper.build(img)

        // Shift top edge upward by ~0.020
        val shifted = CropQuad(
            topLeft = PointF2D(trueQuad.topLeft.x, trueQuad.topLeft.y - 0.020f),
            topRight = PointF2D(trueQuad.topRight.x, trueQuad.topRight.y - 0.020f),
            bottomRight = trueQuad.bottomRight,
            bottomLeft = trueQuad.bottomLeft
        )
        val beforeErr = abs((shifted.topLeft.y + shifted.topRight.y) * 0.5f - (trueQuad.topLeft.y + trueQuad.topRight.y) * 0.5f)
        val (snappedQuad, snapped) = snapper.snapEdge(shifted, edgeIndex = 0)
        val afterErr = abs((snappedQuad.topLeft.y + snappedQuad.topRight.y) * 0.5f - (trueQuad.topLeft.y + trueQuad.topRight.y) * 0.5f)

        assertTrue("Expected top edge near paper border to snap", snapped)
        assertTrue("Expected snap to reduce edge error ($afterErr < $beforeErr)", afterErr < beforeErr)
    }

    @Test
    fun doesNotSnapWhenFarFromAnyCornerOrEdge() {
        val (img, _) = buildSheetOnDesk()
        val snapper = PaperCornerSnapper.build(img)

        val center = PointF2D(0.50f, 0.50f)
        val res = snapper.snapCorner(center)
        assertFalse("Uniform center should not snap", res.snapped)
        assertEquals(center.x, res.point.x, 1e-5f)
        assertEquals(center.y, res.point.y, 1e-5f)
    }

    @Test
    fun snapQuadLocksOffsetHandlesToDetectedPaperCorners() {
        val (img, trueQuad) = buildSheetOnDesk()
        val snapper = PaperCornerSnapper.build(img, externalCorners = trueQuad.asList())

        val offsetQuad = CropQuad(
            topLeft = PointF2D(trueQuad.topLeft.x + 0.04f, trueQuad.topLeft.y + 0.03f),
            topRight = PointF2D(trueQuad.topRight.x - 0.04f, trueQuad.topRight.y + 0.03f),
            bottomRight = PointF2D(trueQuad.bottomRight.x - 0.03f, trueQuad.bottomRight.y - 0.04f),
            bottomLeft = PointF2D(trueQuad.bottomLeft.x + 0.03f, trueQuad.bottomLeft.y - 0.03f)
        )
        val (locked, count) = snapper.snapQuad(offsetQuad)
        assertEquals("Expected all 4 corners to lock onto paper quad", 4, count)
        assertTrue(hypot(locked.topLeft.x - trueQuad.topLeft.x, locked.topLeft.y - trueQuad.topLeft.y) < 0.01f)
        assertTrue(hypot(locked.bottomRight.x - trueQuad.bottomRight.x, locked.bottomRight.y - trueQuad.bottomRight.y) < 0.01f)
    }

    @Test
    fun snapCornerInQuadProvidesOrthogonal90Assist() {
        // Uniform image so no paper corner/edge interferes with 90-degree assist
        val blank = ImageBuffer(300, 400, IntArray(300 * 400) { rgb(245, 245, 245) })
        val snapper = PaperCornerSnapper.build(blank)

        val almostRect = CropQuad(
            topLeft = PointF2D(0.20f, 0.20f),
            topRight = PointF2D(0.80f, 0.20f),
            bottomRight = PointF2D(0.812f, 0.788f), // slightly off both x=0.80 and y=0.80
            bottomLeft = PointF2D(0.20f, 0.80f)
        )
        val res = snapper.snapCornerInQuad(almostRect, cornerIdx = 2)
        assertTrue("Expected 90° orthogonal snap assist", res.snapped)
        assertEquals("Lurus 90°", res.label)
        assertEquals(0.80f, res.point.x, 1e-4f)
        assertEquals(0.80f, res.point.y, 1e-4f)
    }
}

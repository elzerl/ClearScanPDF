package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackMarkCleanerTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    private fun isWhite(px: Int): Boolean {
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        return r >= 245 && g >= 245 && b >= 245
    }

    @Test
    fun defaultCleanParamsIsOffAndNoOps() {
        val params = CleanParams()
        assertFalse(params.autoRemoveBlackMarks)
        assertTrue(params.eraseStrokes.isEmpty())
        assertFalse(params.isActive)

        val buf = ImageBuffer(40, 40, IntArray(40 * 40) { rgb(30, 30, 30) })
        val out = BlackMarkCleaner.apply(buf, params)
        assertSame(buf, out)
    }

    @Test
    fun autoCleanRemovesWedgeBorderAndPunchHoleWhilePreservingTableAndText() {
        val w = 400
        val h = 500
        val pixels = IntArray(w * h) { rgb(255, 255, 255) }
        val dark = rgb(22, 22, 22)

        // Folded corner dark wedge at top-left
        for (y in 0 until 95) {
            for (x in 0 until (80 - y * 0.7f).toInt().coerceAtLeast(0)) {
                pixels[y * w + x] = dark
            }
        }
        // Thin dark left scan border line + bottom dark bar
        for (y in 120 until 495) {
            pixels[y * w + 5] = dark
            pixels[y * w + 6] = dark
        }
        for (y in 482 until 498) {
            for (x in 15 until 385) {
                pixels[y * w + x] = dark
            }
        }
        // Margin punch hole on the left
        val holeCx = 28
        val holeCy = 260
        for (y in holeCy - 10..holeCy + 10) {
            for (x in holeCx - 10..holeCx + 10) {
                val dx = x - holeCx
                val dy = y - holeCy
                if (dx * dx + dy * dy <= 8 * 8) {
                    pixels[y * w + x] = rgb(15, 15, 15)
                }
            }
        }

        // Legitimate printed table + text strokes in interior (1-2px thin)
        val tablePixels = ArrayList<Int>()
        for (tx in intArrayOf(90, 180, 310)) {
            for (y in 70..410) {
                pixels[y * w + tx] = rgb(18, 18, 18)
                tablePixels.add(y * w + tx)
            }
        }
        for (ty in intArrayOf(70, 150, 230, 310, 410)) {
            for (x in 90..310) {
                pixels[ty * w + x] = rgb(18, 18, 18)
                tablePixels.add(ty * w + x)
            }
        }
        for (row in 0 until 4) {
            val y = 105 + row * 80
            for (x in 105 until 165 step 8) {
                for (dy in 0..8) {
                    val idx = (y + dy) * w + x
                    pixels[idx] = rgb(18, 18, 18)
                    tablePixels.add(idx)
                }
            }
        }

        val src = ImageBuffer(w, h, pixels)
        val cleaned = BlackMarkCleaner.cleanAuto(src, strength = 0.65f)

        // Folded corner wedge should now be white
        assertTrue("Top-left dark wedge should be cleaned", isWhite(cleaned.pixels[20 * w + 15]))
        // Bottom black bar should now be white
        assertTrue("Bottom dark bar should be cleaned", isWhite(cleaned.pixels[490 * w + 200]))
        // Left thin border line should now be white
        assertTrue("Left scan border should be cleaned", isWhite(cleaned.pixels[300 * w + 5]))
        // Left punch hole should now be white
        assertTrue("Margin punch hole should be cleaned", isWhite(cleaned.pixels[holeCy * w + holeCx]))

        // >= 99% of legitimate table & text strokes must stay intact
        val preserved = tablePixels.count { !isWhite(cleaned.pixels[it]) }
        val pct = preserved.toDouble() / tablePixels.size.toDouble()
        assertTrue("Expected >=99% table/text preservation, got ${pct * 100}%", pct >= 0.99)
    }

    @Test
    fun darkBackgroundSafetyGuardPreventsWipingWholeImage() {
        val w = 200
        val h = 200
        val darkAll = ImageBuffer(w, h, IntArray(w * h) { rgb(25, 25, 25) })
        val out = BlackMarkCleaner.cleanAuto(darkAll, strength = 0.7f)
        val stillDark = out.pixels.count { !isWhite(it) }
        assertTrue("Safety guard should preserve dark-background image, dark count=$stillDark", stillDark > w * h * 0.9)
    }

    @Test
    fun manualEraseStrokesHandleSingleTapAndDragCapsule() {
        val w = 200
        val h = 200
        val src = ImageBuffer(w, h, IntArray(w * h) { rgb(10, 10, 10) })
        val strokes = listOf(
            // Single tap at (0.25, 0.25)
            EraseStroke(listOf(PointF2D(0.25f, 0.25f)), radiusNorm = 0.05f),
            // Horizontal drag from (0.2, 0.75) to (0.8, 0.75)
            EraseStroke(listOf(PointF2D(0.2f, 0.75f), PointF2D(0.8f, 0.75f)), radiusNorm = 0.04f)
        )
        val out = BlackMarkCleaner.applyManualStrokes(src, strokes)

        assertTrue("Tap center should be pure white", out.pixels[50 * w + 50] == 0xFFFFFFFF.toInt())
        assertTrue("Capsule midpoint should be pure white", out.pixels[150 * w + 100] == 0xFFFFFFFF.toInt())
        assertEquals("Untouched corner should stay dark", rgb(10, 10, 10), out.pixels[10 * w + 10])
    }
}

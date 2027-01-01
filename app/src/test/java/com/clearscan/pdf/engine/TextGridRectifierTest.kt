package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

class TextGridRectifierTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    /**
     * Renders synthetic glyph-like blocks along 12 horizontal lines (NO table borders)
     * then applies rotation (+4.2° CW) and optional horizontal shear.
     */
    private fun buildPlainParagraph(
        w: Int = 600,
        h: Int = 800,
        rotateCwDeg: Double = 0.0,
        shearX: Double = 0.0
    ): ImageBuffer {
        val clean = IntArray(w * h) { rgb(255, 255, 255) }
        val ink = rgb(20, 20, 20)
        for (line in 0 until 12) {
            val yBase = 115 + line * 48
            var x = 72
            while (x < 515) {
                val gw = 6 + ((x + line * 3) % 5)
                val gh = 11 + ((x + line * 7) % 3)
                val yTop = yBase - gh
                for (yy in yTop..yBase) {
                    for (xx in x until (x + gw).coerceAtMost(520)) {
                        // Draw hollow-ish glyph strokes so connected components stay distinct
                        if (yy == yTop || yy == yBase || xx == x || xx == x + gw - 1 || yy == yTop + gh / 2) {
                            clean[yy * w + xx] = ink
                        }
                    }
                }
                x += gw + 4 + if (((x / 40 + line) % 4) == 0) 9 else 0
            }
        }
        return warpAffineClean(clean, w, h, rotateCwDeg, shearX)
    }

    /**
     * Renders a multi-column table where the left column slants +5.5° (dx/dy > 0)
     * and the right column slants -1.0° (dx/dy < 0), mirroring the trapezoidal distortion
     * reported in photo-20261231-131802-jfbxr1.jpg.
     */
    private fun buildTrapezoidalTable(w: Int = 600, h: Int = 800): ImageBuffer {
        val clean = IntArray(w * h) { rgb(255, 255, 255) }
        val ink = rgb(18, 18, 18)

        val colXs = intArrayOf(60, 120, 255, 435, 540)
        val rowYs = intArrayOf(75, 165, 255, 345, 435, 525, 615, 705)

        // Vertical borders (2px)
        for (cx in colXs) {
            for (y in rowYs.first()..rowYs.last()) {
                clean[y * w + cx] = ink
                clean[y * w + cx + 1] = ink
            }
        }
        // Horizontal borders (2px)
        for (ry in rowYs) {
            for (x in colXs.first()..colXs.last()) {
                clean[ry * w + x] = ink
                clean[(ry + 1) * w + x] = ink
            }
        }
        // Small text glyphs inside cells
        for (r in 0 until rowYs.lastIndex) {
            val y0 = rowYs[r] + 22
            for (line in 0 until 2) {
                val yb = y0 + line * 22
                var x = colXs[1] + 12
                while (x < colXs[2] - 12) {
                    val gw = 6
                    for (yy in (yb - 9)..yb) {
                        for (xx in x until x + gw) {
                            if (yy == yb - 9 || yy == yb || xx == x || xx == x + gw - 1) {
                                clean[yy * w + xx] = ink
                            }
                        }
                    }
                    x += 10
                }
            }
        }

        // Apply projective warp so left edge slants +5.5 deg (bottom-left pushed right)
        // and right edge slants -1.0 deg (bottom-right pushed left slightly)
        val topL = doubleArrayOf(56.0, 68.0)
        val topR = doubleArrayOf(546.0, 64.0)
        val botR = doubleArrayOf(532.0, 725.0)
        val botL = doubleArrayOf(118.0, 718.0)

        val dstPts = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf((w - 1).toDouble(), 0.0),
            doubleArrayOf((w - 1).toDouble(), (h - 1).toDouble()),
            doubleArrayOf(0.0, (h - 1).toDouble())
        )
        val srcQuad = arrayOf(topL, topR, botR, botL)
        val hInv = PerspectiveWarper.solveHomography(srcQuad, dstPts)!!

        val out = IntArray(w * h) { rgb(255, 255, 255) }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val denom = hInv[6] * x + hInv[7] * y + 1.0
                val sx = ((hInv[0] * x + hInv[1] * y + hInv[2]) / denom).roundToInt()
                val sy = ((hInv[3] * x + hInv[4] * y + hInv[5]) / denom).roundToInt()
                if (sx in 0 until w && sy in 0 until h) {
                    out[y * w + x] = clean[sy * w + sx]
                }
            }
        }
        return ImageBuffer(w, h, out)
    }

    private fun warpAffineClean(
        clean: IntArray,
        w: Int,
        h: Int,
        rotateCwDeg: Double,
        shearX: Double
    ): ImageBuffer {
        // Forward transform centered at (cx, cy): x' = cx + (x1 + shearX*y1), y' = cy + y1 where (x1, y1) = rotCW(x-cx, y-cy)
        val cx = (w - 1) * 0.5
        val cy = (h - 1) * 0.5
        val rad = Math.toRadians(rotateCwDeg)
        val c = cos(rad)
        val s = sin(rad)
        val out = IntArray(w * h) { rgb(255, 255, 255) }

        for (y in 0 until h) {
            val dy = y - cy
            for (x in 0 until w) {
                val dx = x - cx
                // Inverse shear: x1 = dx - shearX*dy, y1 = dy
                val x1 = dx - shearX * dy
                val y1 = dy
                // Inverse CW rotation: src = R(-rad) * (x1, y1)
                val sx = (cx + x1 * c + y1 * s).roundToInt()
                val sy = (cy - x1 * s + y1 * c).roundToInt()
                if (sx in 0 until w && sy in 0 until h) {
                    out[y * w + x] = clean[sy * w + sx]
                }
            }
        }
        return ImageBuffer(w, h, out)
    }

    @Test
    fun detectsStartToEndCharacterBaselineSkewOnPlainParagraph() {
        val src = buildPlainParagraph(rotateCwDeg = 4.2, shearX = 0.0)
        val res = TextGridRectifier.analyze(src)

        assertTrue("Expected >= 6 detected text lines, got ${res.textLineCount}", res.textLineCount >= 6)
        assertTrue("Expected non-empty horizontalGuides", res.horizontalGuides.isNotEmpty())
        assertTrue("Expected valid normalized horizontalGuides", res.horizontalGuides.all {
            it.x1 in 0f..1f && it.y1 in 0f..1f && it.x2 in 0f..1f && it.y2 in 0f..1f && !it.isVertical
        })
        if (res.rectifyQuad == null) {
            assertTrue(
                "Expected deskew angle near -4.2° (CCW to undo +4.2° CW), got ${res.deskewAngleDeg}",
                abs(res.deskewAngleDeg - (-4.2f)) <= 0.6f
            )
        } else {
            val rectified = PerspectiveWarper.warpRectify(src, res.rectifyQuad!!)
            val after = TextGridRectifier.analyze(rectified)
            assertTrue("Residual angle should be tiny after 2D rectify, got ${after.deskewAngleDeg}", abs(after.deskewAngleDeg) <= 0.6f)
        }
    }

    @Test
    fun rectifiesShearedPlainParagraphUsingFirstLetterMargin() {
        val src = buildPlainParagraph(rotateCwDeg = 4.2, shearX = tan(Math.toRadians(3.7)))
        val res = TextGridRectifier.analyze(src)

        assertTrue("Expected >= 6 text lines, got ${res.textLineCount}", res.textLineCount >= 6)
        assertTrue("Expected >= 1 vertical margin guide from first/last chars, got ${res.verticalGuideCount}", res.verticalGuideCount >= 1)
        assertTrue("Expected non-empty verticalGuides", res.verticalGuides.isNotEmpty())
        assertNotNull("Expected 2D rectifyQuad for sheared plain paragraph", res.rectifyQuad)

        val rectified = PerspectiveWarper.warpRectify(src, res.rectifyQuad!!)
        val after = TextGridRectifier.analyze(rectified)
        assertTrue("Residual skew after rectification should be <= 0.8°, got ${after.deskewAngleDeg}", abs(after.deskewAngleDeg) <= 0.8f)
    }

    @Test
    fun rectifiesTrapezoidalTableLikePrintedPage() {
        val src = buildTrapezoidalTable()
        val res = TextGridRectifier.analyze(src)

        assertNotNull("Expected 2D rectifyQuad for trapezoidal table", res.rectifyQuad)
        assertTrue("Expected >= 2 vertical table guides, got ${res.verticalGuideCount}", res.verticalGuideCount >= 2)
        assertTrue("Expected non-empty verticalGuides for table", res.verticalGuides.size >= 2)
        assertTrue("Expected valid normalized verticalGuides", res.verticalGuides.all {
            it.x1 in 0f..1f && it.y1 in 0f..1f && it.x2 in 0f..1f && it.y2 in 0f..1f && it.isVertical
        })

        val rectified = PerspectiveWarper.warpRectify(src, res.rectifyQuad!!)
        val after = TextGridRectifier.analyze(rectified)
        assertNull("After print-ready 2D rectification, residual keystone should vanish (${after.summary})", after.rectifyQuad)
        assertTrue("Residual angle after 2D rectification should be <= 0.6°, got ${after.deskewAngleDeg}", abs(after.deskewAngleDeg) <= 0.6f)
    }

    @Test
    fun handlesBlankPageSafely() {
        val blank = ImageBuffer(400, 500, IntArray(400 * 500) { rgb(255, 255, 255) })
        val res = TextGridRectifier.analyze(blank)
        assertEquals(0f, res.deskewAngleDeg, 0.001f)
        assertNull(res.rectifyQuad)
        assertEquals(0, res.textLineCount)
        assertTrue(res.horizontalGuides.isEmpty())
        assertTrue(res.verticalGuides.isEmpty())
    }

    @Test
    fun doesNotHallucinate2DWarpOnIllustratedDrawingWithDiagonalLines() {
        val w = 600
        val h = 800
        val pixels = IntArray(w * h) { rgb(255, 255, 255) }
        val ink = rgb(35, 35, 35)

        fun drawLine(x0: Int, y0: Int, x1: Int, y1: Int, thick: Int = 2) {
            val steps = kotlin.math.max(abs(x1 - x0), abs(y1 - y0)).coerceAtLeast(1)
            for (s in 0..steps) {
                val x = (x0 + (x1 - x0) * s / steps.toFloat()).roundToInt()
                val y = (y0 + (y1 - y0) * s / steps.toFloat()).roundToInt()
                for (dy in 0 until thick) {
                    for (dx in 0 until thick) {
                        val px = x + dx
                        val py = y + dy
                        if (px in 0 until w && py in 0 until h) pixels[py * w + px] = ink
                    }
                }
            }
        }

        // Upright rectangular frame borders (straight page)
        drawLine(24, 24, 576, 24, 2)
        drawLine(24, 776, 576, 776, 2)
        drawLine(24, 24, 24, 776, 2)
        drawLine(576, 24, 576, 776, 2)

        // Slanted 3/4-perspective dressing table lines clustered in lower half (slope ~ +0.16)
        drawLine(260, 470, 540, 515, 2)
        drawLine(280, 510, 535, 551, 2)
        drawLine(310, 545, 520, 579, 2)
        drawLine(250, 580, 510, 622, 2)
        drawLine(295, 620, 505, 654, 2)
        drawLine(270, 650, 495, 686, 2)

        // Chaotic diagonal curtain/chair illustration strokes
        drawLine(75, 220, 125, 420, 2)
        drawLine(145, 360, 95, 540, 2)
        drawLine(490, 220, 440, 410, 2)
        drawLine(530, 540, 470, 720, 2)
        drawLine(90, 560, 155, 730, 2)

        // Scattered star/heart-like dots around the lower half
        val dots = arrayOf(
            80 to 600, 110 to 604, 145 to 602, 190 to 607, 235 to 605, 285 to 612, 340 to 610,
            95 to 665, 130 to 670, 170 to 668, 220 to 674, 265 to 678, 320 to 680,
            180 to 460, 215 to 466, 250 to 469, 300 to 475, 355 to 480
        )
        for ((dx, dy) in dots) {
            for (yy in dy until (dy + 9).coerceAtMost(h)) {
                for (xx in dx until (dx + 8).coerceAtMost(w)) {
                    if (yy == dy || yy == dy + 8 || xx == dx || xx == dx + 7) {
                        pixels[yy * w + xx] = ink
                    }
                }
            }
        }

        val res = TextGridRectifier.analyze(ImageBuffer(w, h, pixels))
        assertNull("Illustrated page should NOT trigger hallucinated 2D warp: ${res.summary}", res.rectifyQuad)
        assertTrue("Illustrated page should stay nearly upright (<= 1.0°), got ${res.deskewAngleDeg}", abs(res.deskewAngleDeg) <= 1.0f)
    }
}

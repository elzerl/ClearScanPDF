package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AutoDeskewerTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    private fun buildTextDocumentOnShadowedYellowPaper(w: Int = 640, h: Int = 820): ImageBuffer {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val ty = y.toFloat() / (h - 1)
            for (x in 0 until w) {
                val tx = x.toFloat() / (w - 1)
                val shadow = 1f - 0.24f * (tx * 0.5f + ty * 0.5f)
                pixels[y * w + x] = rgb(
                    (236f * shadow).toInt(),
                    (212f * shadow).toInt(),
                    (146f * shadow).toInt()
                )
            }
        }

        // Draw 18 crisp horizontal text lines inside the document
        for (line in 0 until 18) {
            val baseY = 100 + line * 36
            val lineEnd = if (line % 5 == 4) 410 else 560
            for (x in 80 until lineEnd) {
                val mod = (x - 80) % 52
                if (mod in 42..51) continue
                val strokeH = if (mod % 9 == 0) 9 else 6
                for (y in baseY until baseY + strokeH) {
                    if (y in 0 until h) {
                        pixels[y * w + x] = rgb(36, 32, 28)
                    }
                }
            }
        }
        return ImageBuffer(w, h, pixels)
    }

    @Test
    fun detectsAndCorrectsPositiveAndNegativeSkewAngles() {
        val upright = buildTextDocumentOnShadowedYellowPaper()
        val fill = ImageOps.estimatePaperFillColor(upright)
        val testSkews = listOf(6.5f, -4.2f, 11.0f, 0.0f)

        for (appliedSkew in testSkews) {
            val tilted = if (abs(appliedSkew) < 0.01f) {
                upright
            } else {
                ImageOps.rotateWithFill(upright, appliedSkew, fill)
            }

            val result = AutoDeskewer.detectSkewAngle(tilted)
            val expectedCorrection = -appliedSkew
            val error = abs(result.angleDegrees - expectedCorrection)
            assertTrue(
                "Applied=$appliedSkew, expected=$expectedCorrection, got=${result.angleDegrees} (conf=${result.confidence})",
                error <= 0.6f
            )

            // Round-trip verification: rotating by detected angle should yield residual skew < 0.6°
            val straightened = ImageOps.rotateWithFill(tilted, result.angleDegrees, fill)
            val residual = AutoDeskewer.detectSkewAngle(straightened)
            assertTrue(
                "Residual skew after correcting $appliedSkew by ${result.angleDegrees} should be <0.6°, got ${residual.angleDegrees}",
                abs(residual.angleDegrees) < 0.6f
            )
        }
    }

    @Test
    fun blankYellowPageReturnsZeroSkew() {
        val w = 320
        val h = 420
        val pixels = IntArray(w * h) { rgb(235, 210, 145) }
        val res = AutoDeskewer.detectSkewAngle(ImageBuffer(w, h, pixels))
        assertEquals(0f, res.angleDegrees, 0.001f)
    }
}

package com.clearscan.pdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

class NeuralHeatmapDecoderTest {

    private fun buildHeatmaps(
        corners: List<Pair<Float, Float>>,
        peaks: List<Float> = listOf(0.92f, 0.90f, 0.88f, 0.91f),
        hmW: Int = 128,
        hmH: Int = 128,
        sigma: Float = 2.6f
    ): FloatArray {
        val plane = hmW * hmH
        val out = FloatArray(4 * plane)
        val inv2s2 = 1f / (2f * sigma * sigma)
        for (k in 0 until 4) {
            val cx = corners[k].first * (hmW - 1)
            val cy = corners[k].second * (hmH - 1)
            val pk = peaks[k]
            val base = k * plane
            for (y in 0 until hmH) {
                val dy = y - cy
                val row = base + y * hmW
                for (x in 0 until hmW) {
                    val dx = x - cx
                    out[row + x] = pk * exp(-(dx * dx + dy * dy) * inv2s2)
                }
            }
        }
        return out
    }

    @Test
    fun decodesSubpixelGaussianCornersAccurately() {
        val expected = listOf(
            0.143f to 0.118f,
            0.872f to 0.164f,
            0.831f to 0.889f,
            0.112f to 0.846f
        )
        val hm = buildHeatmaps(expected)
        val res = NeuralHeatmapDecoder.decode(hm, 128, 128)
        assertNotNull("Expected valid quad result", res)
        res!!
        assertEquals(0.88f, res.minConfidence, 0.025f)
        assertEquals(0.9025f, res.meanConfidence, 0.025f)
        assertEquals(expected[0].first, res.quad.topLeft.x, 0.005f)
        assertEquals(expected[0].second, res.quad.topLeft.y, 0.005f)
        assertEquals(expected[1].first, res.quad.topRight.x, 0.005f)
        assertEquals(expected[1].second, res.quad.topRight.y, 0.005f)
        assertEquals(expected[2].first, res.quad.bottomRight.x, 0.005f)
        assertEquals(expected[2].second, res.quad.bottomRight.y, 0.005f)
        assertEquals(expected[3].first, res.quad.bottomLeft.x, 0.005f)
        assertEquals(expected[3].second, res.quad.bottomLeft.y, 0.005f)
    }

    @Test
    fun unpadsEdgeHuggingDocumentCoordinatesWithPadFrac() {
        val pad = 0.12f
        val orig = listOf(
            0.20f to 0.13f,
            0.92f to 0.15f,
            1.00f to 0.97f,
            0.00f to 0.92f
        )
        val padded = orig.map { (x, y) ->
            ((x + pad) / (1f + 2f * pad)) to ((y + pad) / (1f + 2f * pad))
        }
        val hm = buildHeatmaps(padded)
        val res = NeuralHeatmapDecoder.decode(hm, 128, 128, padFracX = pad, padFracY = pad)
        assertNotNull("Edge-hugging padded doc (like mf46rb) should be accepted", res)
        res!!
        assertEquals(orig[0].first, res.quad.topLeft.x, 0.008f)
        assertEquals(orig[0].second, res.quad.topLeft.y, 0.008f)
        assertEquals(orig[1].first, res.quad.topRight.x, 0.008f)
        assertEquals(orig[1].second, res.quad.topRight.y, 0.008f)
        assertEquals(orig[2].first, res.quad.bottomRight.x, 0.008f)
        assertEquals(orig[2].second, res.quad.bottomRight.y, 0.008f)
        assertEquals(orig[3].first, res.quad.bottomLeft.x, 0.008f)
        assertEquals(orig[3].second, res.quad.bottomLeft.y, 0.008f)
    }

    @Test
    fun rejectsLowPeakAndBlankHeatmaps() {
        val blank = FloatArray(4 * 128 * 128)
        assertNull(NeuralHeatmapDecoder.decode(blank, 128, 128))

        val weakCorner = buildHeatmaps(
            corners = listOf(0.15f to 0.15f, 0.85f to 0.15f, 0.85f to 0.85f, 0.15f to 0.85f),
            peaks = listOf(0.90f, 0.88f, 0.18f, 0.86f)
        )
        assertNull("Single corner below threshold must reject", NeuralHeatmapDecoder.decode(weakCorner, 128, 128))
    }

    @Test
    fun rejectsPaddedFullFrameBorderHallucination() {
        val pad = 0.12f
        val fullCorners = listOf(
            0.00f to 0.00f,
            1.00f to 0.00f,
            1.00f to 1.00f,
            0.00f to 1.00f
        ).map { (x, y) ->
            ((x + pad) / (1f + 2f * pad)) to ((y + pad) / (1f + 2f * pad))
        }
        val hm = buildHeatmaps(fullCorners)
        assertNull(
            "Padded full-frame [0..1] detection must be rejected",
            NeuralHeatmapDecoder.decode(hm, 128, 128, padFracX = pad, padFracY = pad)
        )
    }

    @Test
    fun rejectsConcaveCollapsedAndTinyQuads() {
        // Concave dart
        val concave = buildHeatmaps(
            listOf(0.15f to 0.15f, 0.85f to 0.15f, 0.45f to 0.45f, 0.15f to 0.85f)
        )
        assertNull("Concave quad must be rejected", NeuralHeatmapDecoder.decode(concave, 128, 128))

        // Tiny quad (area = 0.04 < 0.08)
        val tiny = buildHeatmaps(
            listOf(0.40f to 0.40f, 0.60f to 0.40f, 0.60f to 0.60f, 0.40f to 0.60f)
        )
        assertNull("Tiny quad must be rejected", NeuralHeatmapDecoder.decode(tiny, 128, 128))

        // Multiple blobs in channel 0: picks the heavier dominant peak, ignoring minor distractor
        val main = listOf(0.20f to 0.20f, 0.80f to 0.20f, 0.80f to 0.80f, 0.20f to 0.80f)
        val hm = buildHeatmaps(main, sigma = 3.0f)
        // Add a smaller secondary blob in channel 0 near (0.90, 0.90) with lower peak (0.55)
        for (y in 105..124) {
            for (x in 105..124) {
                val dx = x - 115f
                val dy = y - 115f
                val v = 0.55f * exp(-(dx * dx + dy * dy) / 8f)
                if (v > hm[y * 128 + x]) hm[y * 128 + x] = v
            }
        }
        val res = NeuralHeatmapDecoder.decode(hm, 128, 128)
        assertNotNull(res)
        assertTrue("Dominant peak should win over distractor", res!!.quad.topLeft.x < 0.25f && res.quad.topLeft.y < 0.25f)
    }
}

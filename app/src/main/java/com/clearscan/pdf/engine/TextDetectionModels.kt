package com.clearscan.pdf.engine

import kotlin.math.abs
import kotlin.math.atan2

/**
 * Pure-Kotlin normalized [0..1] quadrilateral bounding box for a detected word or text line.
 */
data class DetectedTextBox(
    val text: String,
    val topLeft: PointF2D,
    val topRight: PointF2D,
    val bottomRight: PointF2D,
    val bottomLeft: PointF2D,
    val confidence: Float = 1f
)

/**
 * Pure-Kotlin normalized [0..1] text line containing reading-order words and baseline angle.
 */
data class DetectedTextLine(
    val text: String,
    val topLeft: PointF2D,
    val topRight: PointF2D,
    val bottomRight: PointF2D,
    val bottomLeft: PointF2D,
    val angleDeg: Float = 0f,
    val words: List<DetectedTextBox> = emptyList()
)

/**
 * Unified output from neural or structural text detection.
 */
data class TextDetectionResult(
    val lines: List<DetectedTextLine> = emptyList(),
    val fullText: String = "",
    val wordCount: Int = 0,
    val textAreaRatio: Float = 0f,
    val suggestedRotation90: Int = 0,
    val engineTag: String = "Struktural"
)

/**
 * Estimates whether a scanned page is rotated by 90°, 180°, or 270° clockwise
 * based on the consensus directed reading vector of detected neural text lines.
 */
object TextOrientationAnalyzer {

    fun detectCardinalRotation90(lines: List<DetectedTextLine>): Int {
        val qualifying = lines.filter { it.text.trim().length >= 2 }
        if (qualifying.size < 4) return 0
        val totalChars = qualifying.sumOf { line -> line.text.count { !it.isWhitespace() } }
        if (totalChars < 20) return 0

        var upright = 0
        var need270 = 0 // reading downward (+90°) -> rotate 270° CW (or 90° CCW)
        var need90 = 0  // reading upward (-90°) -> rotate 90° CW
        var need180 = 0 // upside down (±180°) -> rotate 180° CW

        for (line in qualifying) {
            val dx = (line.topRight.x - line.topLeft.x).toDouble()
            val dy = (line.topRight.y - line.topLeft.y).toDouble()
            if (dx * dx + dy * dy < 1e-6) continue
            val deg = Math.toDegrees(atan2(dy, dx))
            when {
                abs(deg) <= 22.0 -> upright++
                abs(deg - 90.0) <= 22.0 -> need270++
                abs(deg + 90.0) <= 22.0 -> need90++
                abs(deg) >= 158.0 -> need180++
            }
        }

        val total = qualifying.size.toDouble()
        return when {
            need270 / total >= 0.78 -> 270
            need90 / total >= 0.78 -> 90
            need180 / total >= 0.78 -> 180
            upright / total >= 0.50 -> 0
            else -> 0
        }
    }
}

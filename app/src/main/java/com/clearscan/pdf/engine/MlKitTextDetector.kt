package com.clearscan.pdf.engine

import android.graphics.Bitmap
import android.graphics.Point
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bundled 100% offline Google ML Kit neural text detector.
 *
 * Returns null safely on JVM unit tests, recycled/tiny bitmaps, timeouts, or runtime failures
 * so callers fall back seamlessly to the pure-Kotlin structural text detector.
 */
object MlKitTextDetector {

    private const val MAX_OCR_DIM = 1600
    private const val TIMEOUT_SEC = 6L

    @Volatile
    private var recognizer: TextRecognizer? = null

    private fun getRecognizer(): TextRecognizer? {
        recognizer?.let { return it }
        return synchronized(this) {
            recognizer ?: runCatching {
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }.getOrNull()?.also { recognizer = it }
        }
    }

    fun detect(bitmap: Bitmap): TextDetectionResult? {
        if (bitmap.isRecycled || bitmap.width < 40 || bitmap.height < 40) return null
        val client = getRecognizer() ?: return null

        val longest = max(bitmap.width, bitmap.height)
        val scale = if (longest > MAX_OCR_DIM) MAX_OCR_DIM.toFloat() / longest.toFloat() else 1f
        val work = if (scale < 1f) {
            runCatching {
                Bitmap.createScaledBitmap(
                    bitmap,
                    max(1, (bitmap.width * scale).roundToInt()),
                    max(1, (bitmap.height * scale).roundToInt()),
                    true
                )
            }.getOrNull() ?: return null
        } else {
            bitmap
        }

        return try {
            val visionText = Tasks.await(
                client.process(InputImage.fromBitmap(work, 0)),
                TIMEOUT_SEC,
                TimeUnit.SECONDS
            )
            convertVisionText(visionText, work.width.toFloat(), work.height.toFloat())
        } catch (_: Throwable) {
            null
        } finally {
            if (work !== bitmap && !work.isRecycled) {
                work.recycle()
            }
        }
    }

    private fun convertVisionText(visionText: Text, width: Float, height: Float): TextDetectionResult {
        val invW = (width - 1f).coerceAtLeast(1f)
        val invH = (height - 1f).coerceAtLeast(1f)

        val lines = ArrayList<DetectedTextLine>()
        val fullLines = ArrayList<String>()
        var wordCount = 0
        var totalLineArea = 0f

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val txt = line.text.trim()
                if (txt.isEmpty()) continue
                val pts = line.cornerPoints
                if (pts == null || pts.size != 4) continue

                val tl = normPt(pts[0], invW, invH)
                val tr = normPt(pts[1], invW, invH)
                val br = normPt(pts[2], invW, invH)
                val bl = normPt(pts[3], invW, invH)

                val angleDeg = Math.toDegrees(
                    atan2((tr.y - tl.y).toDouble(), (tr.x - tl.x).toDouble())
                ).toFloat()

                val words = ArrayList<DetectedTextBox>(line.elements.size)
                for (el in line.elements) {
                    val wt = el.text.trim()
                    if (wt.isEmpty()) continue
                    val wp = el.cornerPoints
                    if (wp != null && wp.size == 4) {
                        words.add(
                            DetectedTextBox(
                                text = wt,
                                topLeft = normPt(wp[0], invW, invH),
                                topRight = normPt(wp[1], invW, invH),
                                bottomRight = normPt(wp[2], invW, invH),
                                bottomLeft = normPt(wp[3], invW, invH),
                                confidence = runCatching { el.confidence }.getOrDefault(1f)
                            )
                        )
                    }
                    wordCount++
                }

                totalLineArea += quadArea(tl, tr, br, bl)
                lines.add(
                    DetectedTextLine(
                        text = txt,
                        topLeft = tl,
                        topRight = tr,
                        bottomRight = br,
                        bottomLeft = bl,
                        angleDeg = angleDeg,
                        words = words
                    )
                )
                fullLines.add(txt)
            }
        }

        val suggestedRot = TextOrientationAnalyzer.detectCardinalRotation90(lines)
        return TextDetectionResult(
            lines = lines,
            fullText = fullLines.joinToString("\n"),
            wordCount = wordCount,
            textAreaRatio = totalLineArea.coerceIn(0f, 1f),
            suggestedRotation90 = suggestedRot,
            engineTag = "AI Neural OCR"
        )
    }

    private fun normPt(p: Point, invW: Float, invH: Float): PointF2D {
        return PointF2D(
            (p.x.toFloat() / invW).coerceIn(0f, 1f),
            (p.y.toFloat() / invH).coerceIn(0f, 1f)
        )
    }

    private fun quadArea(a: PointF2D, b: PointF2D, c: PointF2D, d: PointF2D): Float {
        val twice = (a.x * b.y - b.x * a.y) +
            (b.x * c.y - c.x * b.y) +
            (c.x * d.y - d.x * c.y) +
            (d.x * a.y - a.x * d.y)
        return abs(twice) * 0.5f
    }
}

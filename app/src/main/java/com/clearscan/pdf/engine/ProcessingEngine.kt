package com.clearscan.pdf.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.clearscan.pdf.io.AndroidBitmapAdapter.toBitmap
import com.clearscan.pdf.io.AndroidBitmapAdapter.toImageBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified processing facade routing to native C++ [OpenCvEngine] when selected
 * and available, with transparent safe fallback to the pure-Kotlin ClearScan engine.
 */
object ProcessingEngine {

    fun isOpenCvAvailable(): Boolean = OpenCvEngine.ensureInitialized()

    fun initNeuralDetector(context: android.content.Context): Boolean =
        OpenCvEngine.initNeuralDetector(context)

    fun isNeuralDetectorReady(): Boolean = OpenCvEngine.isNeuralDetectorReady()

    fun detectDocumentQuad(
        bitmap: Bitmap,
        mode: EngineMode = EngineMode.OPENCV_AI_HD,
        isLivePreview: Boolean = false
    ): CropQuad {
        if (mode == EngineMode.OPENCV_AI_HD && OpenCvEngine.ensureInitialized()) {
            if (OpenCvEngine.isNeuralDetectorReady()) {
                val neural = OpenCvEngine.detectDocumentQuadNeural(bitmap, allowPaddedRetry = true)
                if (neural != null) return neural.quad
                if (isLivePreview) return CropQuad.FULL
            }
            val cvQuad = OpenCvEngine.detectDocumentQuad(bitmap)
            if (cvQuad != null) return cvQuad
        }
        val buf = bitmap.toImageBuffer()
        return DocumentEdgeDetector.detect(buf)
    }

    fun rotate90Bitmap(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val m = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
    }

    fun detectResidualBorderCrop(bitmap: Bitmap): CropQuad {
        val longest = max(bitmap.width, bitmap.height)
        val scale = if (longest > 300) 300f / longest.toFloat() else 1f
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).roundToInt()),
                max(1, (bitmap.height * scale).roundToInt()),
                true
            )
        } else bitmap
        return try {
            PerspectiveWarper.detectResidualBorderCrop(small.toImageBuffer())
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    fun processGeometry(
        source: Bitmap,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        mode: EngineMode = EngineMode.OPENCV_AI_HD,
        maxOutDim: Int = 0,
        rectifyQuad: CropQuad? = null,
        documentAspect: DocumentAspect = DocumentAspect.ORIGINAL
    ): Bitmap {
        val rotated = rotate90Bitmap(source, rotation90)
        val shouldRecycleRotated = rotated !== source

        return try {
            if (mode == EngineMode.OPENCV_AI_HD && OpenCvEngine.ensureInitialized()) {
                val warped = OpenCvEngine.warpCompositeCubic(
                    rotated, cropQuad, rectifyQuad, deskewAngle, maxOutDim, documentAspect
                )
                if (warped != null) return warped
            }

            // Pure-Kotlin fallback
            val srcBuf = rotated.toImageBuffer()
            val geom = DocumentPipeline.processGeometry(srcBuf, 0, cropQuad, deskewAngle, rectifyQuad, documentAspect)
            val scaled = if (maxOutDim > 0 && max(geom.width, geom.height) > maxOutDim) {
                ImageOps.downsample(geom, maxOutDim)
            } else {
                geom
            }
            scaled.toBitmap()
        } finally {
            if (shouldRecycleRotated) rotated.recycle()
        }
    }

    fun enhance(
        geometryBitmap: Bitmap,
        params: EnhanceParams,
        mode: EngineMode = EngineMode.OPENCV_AI_HD
    ): Bitmap {
        if (mode == EngineMode.OPENCV_AI_HD && OpenCvEngine.ensureInitialized()) {
            val cvRes = OpenCvEngine.enhance(geometryBitmap, params)
            if (cvRes != null) return cvRes
        }
        val buf = geometryBitmap.toImageBuffer()
        return MagicColorProcessor.enhance(buf, params).toBitmap()
    }

    /**
     * Applies optional auto black-mark cleanup and manual white-out brush strokes
     * onto a mutable copy of [enhancedBitmap]. Returns [enhancedBitmap] untouched
     * when [cleanParams] is inactive.
     */
    fun applyClean(enhancedBitmap: Bitmap, cleanParams: CleanParams): Bitmap {
        if (!cleanParams.isActive) return enhancedBitmap
        val w = enhancedBitmap.width
        val h = enhancedBitmap.height
        val out = enhancedBitmap.copy(Bitmap.Config.ARGB_8888, true)

        if (cleanParams.autoRemoveBlackMarks) {
            val longest = max(w, h)
            val small = if (longest > 860) {
                val ratio = 860f / longest.toFloat()
                Bitmap.createScaledBitmap(
                    enhancedBitmap,
                    max(1, (w * ratio).roundToInt()),
                    max(1, (h * ratio).roundToInt()),
                    true
                )
            } else {
                enhancedBitmap
            }
            val mask = try {
                BlackMarkCleaner.computeAutoMask(small.toImageBuffer(), cleanParams.autoStrength)
            } finally {
                if (small !== enhancedBitmap) small.recycle()
            }

            val mw = mask.width
            val mh = mask.height
            val alphaData = mask.alpha
            val rowBuf = IntArray(w)
            val sxScale = if (w > 1) (mw - 1).toFloat() / (w - 1).toFloat() else 0f
            val syScale = if (h > 1) (mh - 1).toFloat() / (h - 1).toFloat() else 0f

            for (y in 0 until h) {
                out.getPixels(rowBuf, 0, w, 0, y, w, 1)
                val fyTotal = y * syScale
                val y0 = floor(fyTotal).toInt().coerceIn(0, mh - 1)
                val y1 = min(y0 + 1, mh - 1)
                val fy = fyTotal - y0
                val ify = 1f - fy
                val r0 = y0 * mw
                val r1 = y1 * mw
                var modified = false
                for (x in 0 until w) {
                    val fxTotal = x * sxScale
                    val x0 = floor(fxTotal).toInt().coerceIn(0, mw - 1)
                    val x1 = min(x0 + 1, mw - 1)
                    val fx = fxTotal - x0
                    val ifx = 1f - fx
                    val a = ifx * ify * alphaData[r0 + x0] +
                        fx * ify * alphaData[r0 + x1] +
                        ifx * fy * alphaData[r1 + x0] +
                        fx * fy * alphaData[r1 + x1]
                    if (a <= 0.004f) continue
                    modified = true
                    if (a >= 0.996f) {
                        rowBuf[x] = Color.WHITE
                    } else {
                        val c = rowBuf[x]
                        val r = (c ushr 16) and 0xFF
                        val g = (c ushr 8) and 0xFF
                        val b = c and 0xFF
                        val nr = (r + (255 - r) * a).roundToInt().coerceIn(0, 255)
                        val ng = (g + (255 - g) * a).roundToInt().coerceIn(0, 255)
                        val nb = (b + (255 - b) * a).roundToInt().coerceIn(0, 255)
                        rowBuf[x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
                if (modified) {
                    out.setPixels(rowBuf, 0, w, 0, y, w, 1)
                }
            }
        }

        if (cleanParams.eraseStrokes.isNotEmpty()) {
            drawEraseStrokesOnBitmap(out, cleanParams.eraseStrokes)
        }
        return out
    }

    /**
     * Stamps a single new manual white-out brush stroke onto a copy of [sourceBitmap]
     * for instant zero-flicker Editor feedback.
     */
    fun stampSingleStroke(sourceBitmap: Bitmap, stroke: EraseStroke): Bitmap {
        val out = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
        drawEraseStrokesOnBitmap(out, listOf(stroke))
        return out
    }

    private fun drawEraseStrokesOnBitmap(target: Bitmap, strokes: List<EraseStroke>) {
        val w = target.width
        val h = target.height
        val minDim = min(w, h).toFloat()
        val canvas = Canvas(target)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val rad = (stroke.radiusNorm * minDim).coerceAtLeast(1f)
            if (stroke.points.size == 1) {
                val p = stroke.points[0]
                canvas.drawCircle(p.x * (w - 1), p.y * (h - 1), rad, fillPaint)
            } else {
                strokePaint.strokeWidth = rad * 2f
                val path = android.graphics.Path()
                val p0 = stroke.points[0]
                path.moveTo(p0.x * (w - 1), p0.y * (h - 1))
                for (i in 1 until stroke.points.size) {
                    val p = stroke.points[i]
                    path.lineTo(p.x * (w - 1), p.y * (h - 1))
                }
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    fun enhanceAndClean(
        geometryBitmap: Bitmap,
        params: EnhanceParams,
        cleanParams: CleanParams = CleanParams(),
        mode: EngineMode = EngineMode.OPENCV_AI_HD
    ): Bitmap {
        val enhanced = enhance(geometryBitmap, params, mode)
        if (!cleanParams.isActive) return enhanced
        val cleaned = applyClean(enhanced, cleanParams)
        if (cleaned !== enhanced) enhanced.recycle()
        return cleaned
    }

    fun processFull(
        source: Bitmap,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        enhanceParams: EnhanceParams,
        mode: EngineMode = EngineMode.OPENCV_AI_HD,
        maxOutDim: Int = 0,
        rectifyQuad: CropQuad? = null,
        cleanParams: CleanParams = CleanParams(),
        documentAspect: DocumentAspect = DocumentAspect.ORIGINAL
    ): Bitmap {
        val geom = processGeometry(
            source, rotation90, cropQuad, deskewAngle, mode, maxOutDim, rectifyQuad, documentAspect
        )
        return try {
            enhanceAndClean(geom, enhanceParams, cleanParams, mode)
        } finally {
            if (geom !== source) geom.recycle()
        }
    }

    fun detectSkewAngle(croppedBitmap: Bitmap): DeskewResult {
        val buf = croppedBitmap.toImageBuffer()
        return AutoDeskewer.detectSkewAngle(buf)
    }

    fun detectTextAi(bitmap: Bitmap): TextDetectionResult? = MlKitTextDetector.detect(bitmap)

    fun analyzeRectification(
        croppedBitmap: Bitmap,
        externalText: TextDetectionResult? = null
    ): RectificationResult {
        val buf = croppedBitmap.toImageBuffer()
        return TextGridRectifier.analyze(buf, externalText)
    }

    /**
     * Classifies page content to automatically choose the best preset:
     * CAMSCAN_PRO (colorful/illustrated), MAGIC_COLOR (yellowed paper), or AI_CLARITY (white text).
     */
    fun chooseRecommendedPreset(
        bitmap: Bitmap,
        textInfo: TextDetectionResult? = null
    ): FilterPreset {
        val scale = if (max(bitmap.width, bitmap.height) > 200) {
            200f / max(bitmap.width, bitmap.height).toFloat()
        } else 1f
        val sw = max(1, (bitmap.width * scale).roundToInt())
        val sh = max(1, (bitmap.height * scale).roundToInt())
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, sw, sh, true) else bitmap
        return try {
            MagicColorProcessor.chooseRecommendedPreset(small.toImageBuffer(), textInfo)
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    /**
     * Checks 85th-percentile R-B on a downsampled copy to detect aged yellow paper cast.
     */
    fun hasYellowPaperCast(bitmap: Bitmap): Boolean {
        val scale = if (max(bitmap.width, bitmap.height) > 200) {
            200f / max(bitmap.width, bitmap.height).toFloat()
        } else 1f
        val sw = max(1, (bitmap.width * scale).roundToInt())
        val sh = max(1, (bitmap.height * scale).roundToInt())
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, sw, sh, true) else bitmap
        try {
            val pixels = IntArray(sw * sh)
            small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
            val histR = IntArray(256)
            val histB = IntArray(256)
            for (c in pixels) {
                histR[(c ushr 16) and 0xFF]++
                histB[c and 0xFF]++
            }
            val p85R = ImageOps.histogramPercentile(histR, pixels.size, 0.85f)
            val p85B = ImageOps.histogramPercentile(histB, pixels.size, 0.85f)
            return (p85R - p85B) > 16
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }
}

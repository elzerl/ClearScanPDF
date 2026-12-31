package com.clearscan.pdf.engine

import android.graphics.Bitmap
import android.graphics.Matrix
import com.clearscan.pdf.io.AndroidBitmapAdapter.toBitmap
import com.clearscan.pdf.io.AndroidBitmapAdapter.toImageBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Unified processing facade routing to native C++ [OpenCvEngine] when selected
 * and available, with transparent safe fallback to the pure-Kotlin ClearScan engine.
 */
object ProcessingEngine {

    fun isOpenCvAvailable(): Boolean = OpenCvEngine.ensureInitialized()

    fun detectDocumentQuad(bitmap: Bitmap, mode: EngineMode = EngineMode.OPENCV_AI_HD): CropQuad {
        if (mode == EngineMode.OPENCV_AI_HD && OpenCvEngine.ensureInitialized()) {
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

    fun processGeometry(
        source: Bitmap,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        mode: EngineMode = EngineMode.OPENCV_AI_HD,
        maxOutDim: Int = 0
    ): Bitmap {
        val rotated = rotate90Bitmap(source, rotation90)
        val shouldRecycleRotated = rotated !== source

        return try {
            if (mode == EngineMode.OPENCV_AI_HD && OpenCvEngine.ensureInitialized()) {
                val warped = OpenCvEngine.warpPerspectiveCubic(rotated, cropQuad, maxOutDim)
                if (warped != null) {
                    return if (abs(deskewAngle) >= 0.1f) {
                        val deskewed = OpenCvEngine.rotateDeskewCubic(warped, deskewAngle)
                        if (deskewed != null && deskewed !== warped) {
                            warped.recycle()
                            deskewed
                        } else {
                            warped
                        }
                    } else {
                        warped
                    }
                }
            }

            // Pure-Kotlin fallback
            val srcBuf = rotated.toImageBuffer()
            val geom = DocumentPipeline.processGeometry(srcBuf, 0, cropQuad, deskewAngle)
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

    fun processFull(
        source: Bitmap,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        enhanceParams: EnhanceParams,
        mode: EngineMode = EngineMode.OPENCV_AI_HD,
        maxOutDim: Int = 0
    ): Bitmap {
        val geom = processGeometry(source, rotation90, cropQuad, deskewAngle, mode, maxOutDim)
        return try {
            enhance(geom, enhanceParams, mode)
        } finally {
            if (geom !== source) geom.recycle()
        }
    }

    fun detectSkewAngle(croppedBitmap: Bitmap): DeskewResult {
        val buf = croppedBitmap.toImageBuffer()
        return AutoDeskewer.detectSkewAngle(buf)
    }

    /**
     * Checks 85th-percentile R-B on a downsampled copy to detect aged yellow paper cast.
     * Used on ML Kit AI imports to automatically pick MAGIC_COLOR vs AI_CLARITY.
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

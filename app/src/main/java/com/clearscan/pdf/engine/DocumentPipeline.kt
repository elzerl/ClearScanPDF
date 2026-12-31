package com.clearscan.pdf.engine

import kotlin.math.abs

/**
 * Orchestrates the complete document scanning pipeline:
 * 90-degree rotation -> 4-point perspective crop -> fine deskew -> Magic Color enhancement.
 */
object DocumentPipeline {

    fun processGeometry(
        source: ImageBuffer,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        rectifyQuad: CropQuad? = null
    ): ImageBuffer {
        val rotated = ImageOps.rotate90(source, rotation90)
        val cropped = PerspectiveWarper.warp(rotated, cropQuad)
        val rectified = if (rectifyQuad != null) {
            PerspectiveWarper.warpRectify(cropped, rectifyQuad)
        } else {
            cropped
        }
        return if (abs(deskewAngle) >= 0.1f) {
            ImageOps.rotateWithEdgeClamp(rectified, deskewAngle)
        } else {
            rectified
        }
    }

    fun processFull(
        source: ImageBuffer,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        enhanceParams: EnhanceParams,
        rectifyQuad: CropQuad? = null,
        cleanParams: CleanParams = CleanParams()
    ): ImageBuffer {
        val geometry = processGeometry(source, rotation90, cropQuad, deskewAngle, rectifyQuad)
        val enhanced = MagicColorProcessor.enhance(geometry, enhanceParams)
        return BlackMarkCleaner.apply(enhanced, cleanParams)
    }
}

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
        deskewAngle: Float
    ): ImageBuffer {
        val rotated = ImageOps.rotate90(source, rotation90)
        val cropped = PerspectiveWarper.warp(rotated, cropQuad)
        return if (abs(deskewAngle) >= 0.1f) {
            val fillColor = ImageOps.estimatePaperFillColor(cropped)
            ImageOps.rotateWithFill(cropped, deskewAngle, fillColor)
        } else {
            cropped
        }
    }

    fun processFull(
        source: ImageBuffer,
        rotation90: Int,
        cropQuad: CropQuad,
        deskewAngle: Float,
        enhanceParams: EnhanceParams
    ): ImageBuffer {
        val geometry = processGeometry(source, rotation90, cropQuad, deskewAngle)
        return MagicColorProcessor.enhance(geometry, enhanceParams)
    }
}

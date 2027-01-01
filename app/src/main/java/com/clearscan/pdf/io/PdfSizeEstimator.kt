package com.clearscan.pdf.io

import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.state.ScannedPage
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin estimator for per-page and batch PDF export sizes as well as
 * on-disk source document sizes (zero android.* imports for direct JVM unit testing).
 */
object PdfSizeEstimator {

    fun estimatePageExportBytes(
        sourceWidth: Int,
        sourceHeight: Int,
        thumbBytes: Long,
        rawBytes: Long,
        quality: PdfQuality,
        preset: FilterPreset
    ): Long {
        val maxSrc = max(sourceWidth, sourceHeight).takeIf { it > 0 } ?: 2400
        val targetMaxDim = min(maxSrc, quality.maxDimPx)
        val qMul = when (quality) {
            PdfQuality.ULTRA_HD -> 1.65
            PdfQuality.HIGH -> 1.20
            PdfQuality.MEDIUM -> 0.82
            PdfQuality.COMPACT -> 0.50
        }
        val presetMul = when (preset) {
            FilterPreset.BW_DOCUMENT, FilterPreset.BW_CRISP -> 0.58
            FilterPreset.ECO_PRINT -> 0.68
            FilterPreset.GRAYSCALE -> 0.82
            FilterPreset.CAMSCAN_PRO, FilterPreset.ORIGINAL -> 1.12
            else -> 1.0
        }

        if (thumbBytes > 0L) {
            val areaScale = (targetMaxDim / 480.0).coerceAtLeast(0.5).pow(1.45)
            val est = (thumbBytes * areaScale * qMul * presetMul).toLong()
            val capped = if (rawBytes > 0L) est.coerceAtMost(max(rawBytes * 2L, 120_000L)) else est
            return capped.coerceAtLeast(12_000L)
        }

        if (rawBytes > 0L) {
            val resRatio = (targetMaxDim.toDouble() / maxSrc.toDouble()).coerceIn(0.25, 1.0).pow(1.5)
            val rawQ = when (quality) {
                PdfQuality.ULTRA_HD -> 0.95
                PdfQuality.HIGH -> 0.68
                PdfQuality.MEDIUM -> 0.46
                PdfQuality.COMPACT -> 0.28
            }
            return (rawBytes * resRatio * rawQ * presetMul).toLong().coerceAtLeast(12_000L)
        }

        val baseDimFactor = (targetMaxDim / 2400.0).pow(1.5)
        return (420_000.0 * baseDimFactor * qMul * presetMul).toLong().coerceAtLeast(12_000L)
    }

    fun estimatePagesExportBytes(
        pages: List<ScannedPage>,
        quality: PdfQuality,
        @Suppress("UNUSED_PARAMETER") pageSize: PdfPageSize
    ): Long {
        if (pages.isEmpty()) return 0L
        var total = 4_096L // PDF header & xref overhead
        for (page in pages) {
            val thumbBytes = runCatching {
                val f = File(page.thumbnailPath)
                if (f.exists()) f.length() else 0L
            }.getOrDefault(0L)
            val rawBytes = runCatching {
                val f = File(page.sourceFilePath)
                if (f.exists()) f.length() else 0L
            }.getOrDefault(0L)
            total += estimatePageExportBytes(
                sourceWidth = page.sourceWidth,
                sourceHeight = page.sourceHeight,
                thumbBytes = thumbBytes,
                rawBytes = rawBytes,
                quality = quality,
                preset = page.enhanceParams.preset
            ) + 6_144L
        }
        return total
    }

    fun computeDocumentStorageBytes(pages: List<ScannedPage>): Long {
        var total = 0L
        for (page in pages) {
            total += runCatching {
                val f = File(page.sourceFilePath)
                if (f.exists()) f.length() else 0L
            }.getOrDefault(0L)
        }
        return total
    }
}

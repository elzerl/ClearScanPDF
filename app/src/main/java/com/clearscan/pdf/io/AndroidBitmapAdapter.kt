package com.clearscan.pdf.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.clearscan.pdf.engine.ImageBuffer
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object AndroidBitmapAdapter {

    const val MAX_RAW_DIM = 4200

    fun Bitmap.toImageBuffer(): ImageBuffer {
        val argb = if (config == Bitmap.Config.ARGB_8888) {
            this
        } else {
            copy(Bitmap.Config.ARGB_8888, false)
        }
        val pixels = IntArray(argb.width * argb.height)
        argb.getPixels(pixels, 0, argb.width, 0, 0, argb.width, argb.height)
        if (argb !== this) argb.recycle()
        return ImageBuffer(width, height, pixels)
    }

    fun ImageBuffer.toBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }

    fun readImageDimensions(file: File): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val swap = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        return if (swap) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    }

    /**
     * Preserves the raw captured photo byte-for-byte when already upright and within [maxDim],
     * eliminating any unnecessary JPEG recompression loss. Otherwise normalizes EXIF and saves
     * at JPEG quality 98.
     */
    fun preserveRawOrNormalizeToFile(
        srcFile: File,
        destFile: File,
        maxDim: Int = MAX_RAW_DIM
    ): Pair<Int, Int> {
        destFile.parentFile?.mkdirs()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(srcFile.absolutePath, bounds)
        val orientation = runCatching {
            ExifInterface(srcFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val isUpright = orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (isUpright && longest in 1..maxDim) {
            srcFile.copyTo(destFile, overwrite = true)
            return bounds.outWidth to bounds.outHeight
        }

        val normalized = decodeNormalizedBitmap(srcFile, maxDim)
        return try {
            saveJpeg(normalized, destFile, quality = 98)
            normalized.width to normalized.height
        } finally {
            normalized.recycle()
        }
    }

    /**
     * Copies raw bytes directly from a content [uri] into [destFile], then normalizes EXIF
     * orientation or caps extreme resolutions (> [maxDim]) only when needed.
     */
    fun preserveRawOrNormalizeUri(
        context: Context,
        uri: Uri,
        destFile: File,
        maxDim: Int = MAX_RAW_DIM
    ): Pair<Int, Int> {
        val tempFile = File(context.cacheDir, "raw_import_${System.nanoTime()}.img")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Tidak dapat membuka gambar.")
            preserveRawOrNormalizeToFile(tempFile, destFile, maxDim)
        } finally {
            tempFile.delete()
        }
    }

    fun decodeNormalizedBitmap(file: File, maxDim: Int = MAX_RAW_DIM): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: throw IllegalStateException("Gagal membaca gambar: ${file.name}")

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        return applyExifAndScale(raw, orientation, maxDim)
    }

    fun decodeNormalizedBitmap(context: Context, uri: Uri, maxDim: Int = MAX_RAW_DIM): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: throw IllegalStateException("Tidak dapat membuka gambar dari galeri.")

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: throw IllegalStateException("Gagal mendekode gambar dari galeri.")

        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        return applyExifAndScale(raw, orientation, maxDim)
    }

    fun saveJpeg(bitmap: Bitmap, dest: File, quality: Int = 95) {
        dest.parentFile?.mkdirs()
        FileOutputStream(dest).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 100), out)
        }
    }

    private fun calculateInSampleSize(rawW: Int, rawH: Int, maxDim: Int): Int {
        if (rawW <= 0 || rawH <= 0) return 1
        var sample = 1
        var longest = max(rawW, rawH)
        while (longest / 2 >= maxDim) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    private fun applyExifAndScale(raw: Bitmap, orientation: Int, maxDim: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }

        val oriented = if (!matrix.isIdentity) {
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated !== raw) raw.recycle()
            rotated
        } else {
            raw
        }

        val longest = max(oriented.width, oriented.height)
        val scaled = if (longest > maxDim) {
            val ratio = maxDim.toFloat() / longest.toFloat()
            val nw = max(1, (oriented.width * ratio).roundToInt())
            val nh = max(1, (oriented.height * ratio).roundToInt())
            val res = Bitmap.createScaledBitmap(oriented, nw, nh, true)
            if (res !== oriented) oriented.recycle()
            res
        } else {
            oriented
        }

        return if (scaled.config == Bitmap.Config.ARGB_8888) {
            scaled
        } else {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, false)
            scaled.recycle()
            copy
        }
    }
}

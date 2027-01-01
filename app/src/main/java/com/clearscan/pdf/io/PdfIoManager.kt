package com.clearscan.pdf.io

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.state.ScannedPage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class PdfPageSize(val label: String, val widthPt: Int, val heightPt: Int) {
    A4("A4", 595, 842),
    FOLIO("Folio (F4)", 610, 935),
    AUTO_FIT("Sesuai Asli", 0, 0),
    LETTER("Letter", 612, 792),
    LEGAL("Legal", 612, 1008)
}

enum class PdfQuality(val label: String, val maxDimPx: Int, val jpegQuality: Int) {
    ULTRA_HD("Ultra HD", 3600, 95),
    HIGH("Tinggi", 2400, 90),
    MEDIUM("Sedang", 1800, 82),
    COMPACT("Hemat", 1200, 70)
}

data class PdfExportOptions(
    val fileName: String,
    val pageSize: PdfPageSize = PdfPageSize.A4,
    val quality: PdfQuality = PdfQuality.ULTRA_HD
)

data class ExportedPdfInfo(
    val file: File,
    val displayName: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val savedToDownloads: Boolean,
    val createdAtMillis: Long
)

object PdfIoManager {

    private const val EXPORTS_DIR = "exports"
    private const val DOWNLOADS_SUBFOLDER = "ClearScanPDF"

    fun exportsDir(context: Context): File = File(context.filesDir, EXPORTS_DIR).apply { mkdirs() }

    /**
     * Renders every page of [pdfUri] sequentially onto a pure-white background bitmap
     * at high resolution (max 2800px) and saves each as a high-quality JPEG inside [destDir].
     */
    fun importPdfPages(
        context: Context,
        pdfUri: Uri,
        destDir: File,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): List<File> {
        destDir.mkdirs()
        val tempPdf = File(context.cacheDir, "import_${UUID.randomUUID()}.pdf")
        try {
            context.contentResolver.openInputStream(pdfUri)?.use { input ->
                FileOutputStream(tempPdf).use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Tidak dapat membuka file PDF.")
            return renderPdfFileToJpegs(tempPdf, destDir, onProgress)
        } finally {
            tempPdf.delete()
        }
    }

    fun importPdfFilePages(
        pdfFile: File,
        destDir: File,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): List<File> {
        destDir.mkdirs()
        return renderPdfFileToJpegs(pdfFile, destDir, onProgress)
    }

    private fun renderPdfFileToJpegs(
        pdfFile: File,
        destDir: File,
        onProgress: (current: Int, total: Int) -> Unit
    ): List<File> {
        val result = ArrayList<File>()
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount
                if (count <= 0) throw IllegalStateException("File PDF tidak memiliki halaman.")

                val maxDim = 2800
                for (i in 0 until count) {
                    onProgress(i + 1, count)
                    renderer.openPage(i).use { page ->
                        val longest = max(page.width, page.height).coerceAtLeast(1)
                        val scale = maxDim.toFloat() / longest.toFloat()
                        val bmpW = max(1, (page.width * scale).roundToInt())
                        val bmpH = max(1, (page.height * scale).roundToInt())

                        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = Canvas(bitmap)
                            canvas.drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                            val outFile = File(destDir, "page_${UUID.randomUUID()}.jpg")
                            AndroidBitmapAdapter.saveJpeg(bitmap, outFile, quality = 96)
                            result.add(outFile)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
        return result
    }

    /**
     * Exports [pages] one by one from full raw source resolution via [ProcessingEngine]
     * (native OpenCV INTER_CUBIC when enabled), writes to internal exports dir, and copies
     * to public Downloads/ClearScanPDF on Android 10+.
     */
    fun exportPdf(
        context: Context,
        pages: List<ScannedPage>,
        options: PdfExportOptions,
        engineMode: EngineMode = EngineMode.OPENCV_AI_HD,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): ExportedPdfInfo {
        require(pages.isNotEmpty()) { "Belum ada halaman untuk diekspor." }

        val safeBase = sanitizeFileName(options.fileName)
        val finalName = if (safeBase.endsWith(".pdf", ignoreCase = true)) safeBase else "$safeBase.pdf"
        val outFile = uniqueFile(exportsDir(context), finalName)

        val document = PdfDocument()
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        try {
            pages.forEachIndexed { index, page ->
                onProgress(index + 1, pages.size)

                val sourceFile = File(page.sourceFilePath)
                val sourceBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(
                    sourceFile,
                    maxDim = max(AndroidBitmapAdapter.MAX_RAW_DIM, options.quality.maxDimPx)
                )

                val processedBmp = try {
                    ProcessingEngine.processFull(
                        source = sourceBmp,
                        rotation90 = page.rotation90,
                        cropQuad = page.cropQuad,
                        deskewAngle = page.deskewAngle,
                        enhanceParams = page.enhanceParams,
                        mode = engineMode,
                        maxOutDim = options.quality.maxDimPx,
                        rectifyQuad = page.rectifyQuad,
                        cleanParams = page.cleanParams,
                        documentAspect = page.documentAspect
                    )
                } finally {
                    sourceBmp.recycle()
                }

                val baos = ByteArrayOutputStream()
                processedBmp.compress(Bitmap.CompressFormat.JPEG, options.quality.jpegQuality, baos)
                processedBmp.recycle()
                val jpegBytes = baos.toByteArray()

                val compactBmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                    ?: throw IllegalStateException("Gagal mengompres halaman ${index + 1}.")

                try {
                    val imgW = compactBmp.width
                    val imgH = compactBmp.height

                    val (pageW, pageH) = when (options.pageSize) {
                        PdfPageSize.AUTO_FIT -> {
                            val longSide = 842f
                            val scale = longSide / max(imgW, imgH).toFloat()
                            max(200, (imgW * scale).roundToInt()) to max(200, (imgH * scale).roundToInt())
                        }
                        else -> {
                            if (imgW > imgH) {
                                options.pageSize.heightPt to options.pageSize.widthPt
                            } else {
                                options.pageSize.widthPt to options.pageSize.heightPt
                            }
                        }
                    }

                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, index + 1).create()
                    val pdfPage = document.startPage(pageInfo)
                    val canvas = pdfPage.canvas
                    canvas.drawColor(Color.WHITE)

                    val margin = if (options.pageSize == PdfPageSize.AUTO_FIT) 0f else 18f
                    val availW = (pageW - margin * 2f).coerceAtLeast(1f)
                    val availH = (pageH - margin * 2f).coerceAtLeast(1f)
                    val fitScale = min(availW / imgW.toFloat(), availH / imgH.toFloat())
                    val drawW = imgW * fitScale
                    val drawH = imgH * fitScale
                    val left = (pageW - drawW) * 0.5f
                    val top = (pageH - drawH) * 0.5f

                    canvas.drawBitmap(compactBmp, null, RectF(left, top, left + drawW, top + drawH), drawPaint)

                    if (page.ocrLines.isNotEmpty()) {
                        runCatching {
                            val ocrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.argb(1, 0, 0, 0)
                            }
                            for (line in page.ocrLines) {
                                val text = line.text.trim()
                                if (text.isEmpty()) continue
                                val lineW = kotlin.math.hypot(
                                    (line.bottomRight.x - line.bottomLeft.x) * drawW,
                                    (line.bottomRight.y - line.bottomLeft.y) * drawH
                                ).coerceAtLeast(1f)
                                val lineH = kotlin.math.hypot(
                                    (line.bottomLeft.x - line.topLeft.x) * drawW,
                                    (line.bottomLeft.y - line.topLeft.y) * drawH
                                ).coerceAtLeast(4f)
                                ocrPaint.textSize = (lineH * 0.85f).coerceIn(4f, 48f)
                                ocrPaint.textScaleX = 1f
                                val measured = ocrPaint.measureText(text).coerceAtLeast(1f)
                                ocrPaint.textScaleX = (lineW / measured).coerceIn(0.35f, 3.0f)
                                val bx = left + line.bottomLeft.x * drawW
                                val by = top + line.bottomLeft.y * drawH
                                canvas.drawText(text, bx, by, ocrPaint)
                            }
                        }
                    }

                    document.finishPage(pdfPage)
                } finally {
                    compactBmp.recycle()
                }
            }

            FileOutputStream(outFile).use { fos -> document.writeTo(fos) }
        } finally {
            document.close()
        }

        val savedToDownloads = copyToPublicDownloads(context, outFile, outFile.name)

        return ExportedPdfInfo(
            file = outFile,
            displayName = outFile.name,
            pageCount = pages.size,
            sizeBytes = outFile.length(),
            savedToDownloads = savedToDownloads,
            createdAtMillis = outFile.lastModified()
        )
    }

    fun renameExportedPdf(context: Context, info: ExportedPdfInfo, rawNewName: String): ExportedPdfInfo? {
        if (!info.file.exists()) return null
        val safeBase = sanitizeFileName(rawNewName)
        val finalName = if (safeBase.endsWith(".pdf", ignoreCase = true)) safeBase else "$safeBase.pdf"
        if (info.file.name.equals(finalName, ignoreCase = false)) return info
        val target = uniqueFile(exportsDir(context), finalName)
        val moved = info.file.renameTo(target)
        if (!moved) {
            val copied = runCatching { info.file.copyTo(target, overwrite = true); info.file.delete() }.isSuccess
            if (!copied) return null
        }
        val savedToDownloads = copyToPublicDownloads(context, target, target.name)
        return ExportedPdfInfo(
            file = target,
            displayName = target.name,
            pageCount = readPageCount(target),
            sizeBytes = target.length(),
            savedToDownloads = savedToDownloads,
            createdAtMillis = target.lastModified()
        )
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        name?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotEmpty() }
                    } else null
                } else null
            }
        }.getOrNull()
    }

    fun listExportedPdfs(context: Context): List<ExportedPdfInfo> {
        val dir = exportsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("pdf", ignoreCase = true) }
            ?: return emptyList()
        return files
            .sortedByDescending { it.lastModified() }
            .map { file ->
                ExportedPdfInfo(
                    file = file,
                    displayName = file.name,
                    pageCount = readPageCount(file),
                    sizeBytes = file.length(),
                    savedToDownloads = true,
                    createdAtMillis = file.lastModified()
                )
            }
    }

    private fun readPageCount(file: File): Int {
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { it.pageCount }
            }
        }.getOrDefault(0)
    }

    fun sharePdf(context: Context, file: File) {
        if (!file.exists()) {
            Toast.makeText(context, "File PDF tidak ditemukan.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Bagikan PDF")
        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Tidak ada aplikasi untuk membagikan PDF.", Toast.LENGTH_SHORT).show()
        }
    }

    fun sharePdfs(context: Context, files: List<File>) {
        val existing = files.filter { it.exists() }
        if (existing.isEmpty()) {
            Toast.makeText(context, "File PDF tidak ditemukan.", Toast.LENGTH_SHORT).show()
            return
        }
        if (existing.size == 1) {
            sharePdf(context, existing.first())
            return
        }
        val uris = ArrayList<Uri>(existing.map {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
        })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "${existing.size} File PDF ClearScan")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Bagikan ${existing.size} PDF")
        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Tidak ada aplikasi untuk membagikan PDF.", Toast.LENGTH_SHORT).show()
        }
    }

    fun openPdf(context: Context, file: File) {
        if (!file.exists()) {
            Toast.makeText(context, "File PDF tidak ditemukan.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Pasang aplikasi pembaca PDF untuk membuka file ini.", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyToPublicDownloads(context: Context, src: File, displayName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(src).use { input -> input.copyTo(out) }
                } ?: return false
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } else {
                @Suppress("DEPRECATION")
                val targetDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    DOWNLOADS_SUBFOLDER
                ).apply { mkdirs() }
                val target = uniqueFile(targetDir, displayName)
                src.copyTo(target, overwrite = true)
                true
            }
        }.getOrDefault(false)
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), "_")
            .trim('_')
        return cleaned.ifEmpty { "ClearScan_${System.currentTimeMillis()}" }
    }

    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (true) {
            val next = File(dir, "${base}_$counter$ext")
            if (!next.exists()) return next
            counter++
        }
    }
}

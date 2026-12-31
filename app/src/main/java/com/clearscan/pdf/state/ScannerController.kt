package com.clearscan.pdf.state

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.clearscan.pdf.engine.AutoDeskewer
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.DocumentEdgeDetector
import com.clearscan.pdf.engine.DocumentPipeline
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.ImageBuffer
import com.clearscan.pdf.engine.ImageOps
import com.clearscan.pdf.engine.MagicColorProcessor
import com.clearscan.pdf.engine.PerspectiveWarper
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.AndroidBitmapAdapter
import com.clearscan.pdf.io.AndroidBitmapAdapter.toBitmap
import com.clearscan.pdf.io.AndroidBitmapAdapter.toImageBuffer
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfExportOptions
import com.clearscan.pdf.io.PdfIoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

class ScannerController(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val pagesDir = File(appContext.filesDir, "pages").apply { mkdirs() }
    private val thumbsDir = File(appContext.filesDir, "thumbs").apply { mkdirs() }

    // Single cached preview-resolution buffers for the active page in Editor
    private var cachedPageId: String? = null
    private var cachedGeometryKey: String? = null
    private var cachedRawKey: String? = null
    private var cachedPreviewSource: ImageBuffer? = null
    private var cachedRawRotated: ImageBuffer? = null
    private var cachedGeometryBuffer: ImageBuffer? = null

    private var previewRenderJob: Job? = null
    private var enhanceJob: Job? = null

    init {
        refreshExportedPdfs()
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(toastMessage = message) }
    }

    fun refreshExportedPdfs() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { PdfIoManager.listExportedPdfs(appContext) }
            _uiState.update { it.copy(exportedPdfs = list) }
        }
    }

    fun openCamera() {
        _uiState.update { it.copy(screen = Screen.Camera) }
    }

    fun navigateHome() {
        val prevEditorId = (_uiState.value.screen as? Screen.Editor)?.pageId
        if (prevEditorId != null) {
            flushThumbnail(prevEditorId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Home,
                editor = it.editor.copy(compareOriginal = false)
            )
        }
    }

    fun openEditor(pageId: String) {
        val page = _uiState.value.pages.find { it.id == pageId } ?: return
        val prevEditorId = (_uiState.value.screen as? Screen.Editor)?.pageId
        if (prevEditorId != null && prevEditorId != pageId) {
            flushThumbnail(prevEditorId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Editor(pageId),
                editor = EditorPreviewState(
                    pageId = pageId,
                    isRendering = true,
                    compareOriginal = false,
                    activeTab = EditorTab.MAGIC_COLOR,
                    cropDraft = page.cropQuad
                )
            )
        }
        loadEditorPreview(page, forceReloadSource = (cachedPageId != page.id))
    }

    fun openAdjacentPage(delta: Int) {
        val curId = (_uiState.value.screen as? Screen.Editor)?.pageId ?: return
        val pages = _uiState.value.pages
        val idx = pages.indexOfFirst { it.id == curId }
        if (idx == -1) return
        val targetIdx = idx + delta
        if (targetIdx !in pages.indices) return
        openEditor(pages[targetIdx].id)
    }

    fun setEditorTab(tab: EditorTab) {
        val curId = (_uiState.value.screen as? Screen.Editor)?.pageId
        val curPage = curId?.let { id -> _uiState.value.pages.find { it.id == id } }
        _uiState.update {
            it.copy(
                editor = it.editor.copy(
                    activeTab = tab,
                    cropDraft = if (tab == EditorTab.CROP && curPage != null) curPage.cropQuad else it.editor.cropDraft,
                    compareOriginal = if (tab == EditorTab.CROP) false else it.editor.compareOriginal
                )
            )
        }
    }

    fun toggleCompareOriginal() {
        _uiState.update {
            it.copy(editor = it.editor.copy(compareOriginal = !it.editor.compareOriginal))
        }
    }

    fun setCompareOriginal(showOriginal: Boolean) {
        _uiState.update {
            it.copy(editor = it.editor.copy(compareOriginal = showOriginal))
        }
    }

    fun addCameraCaptureFile(tempFile: File) {
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Memproses hasil kamera...")) }
            try {
                val page = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(tempFile, maxDim = 2400)
                    val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                    AndroidBitmapAdapter.saveJpeg(bmp, destFile, quality = 94)
                    val buf = bmp.toImageBuffer()
                    bmp.recycle()
                    tempFile.delete()
                    buildInitialPage(destFile, buf, detectEdges = true)
                }
                _uiState.update {
                    val skewNote = if (abs(page.detectedDeskewAngle) >= 0.2f) {
                        " • Auto Deskew ${formatAngle(page.detectedDeskewAngle)}"
                    } else ""
                    it.copy(
                        pages = it.pages + page,
                        busy = null,
                        toastMessage = "Halaman ditambahkan (Magic Color)$skewNote"
                    )
                }
            } catch (e: Exception) {
                tempFile.delete()
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal memproses foto: ${e.message}")
                }
            }
        }
    }

    fun importGalleryImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Mengimpor gambar...", 0, uris.size)) }
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
                for ((i, uri) in uris.withIndex()) {
                    _uiState.update {
                        it.copy(busy = BusyState("Memproses gambar ${i + 1}/${uris.size}...", i + 1, uris.size))
                    }
                    val page = withContext(Dispatchers.Default) {
                        val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(appContext, uri, maxDim = 2400)
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        AndroidBitmapAdapter.saveJpeg(bmp, destFile, quality = 94)
                        val buf = bmp.toImageBuffer()
                        bmp.recycle()
                        buildInitialPage(destFile, buf, detectEdges = true)
                    }
                    imported.add(page)
                }
                _uiState.update {
                    it.copy(
                        pages = it.pages + imported,
                        busy = null,
                        toastMessage = "${imported.size} gambar siap diedit"
                    )
                }
                if (imported.size == 1) {
                    openEditor(imported.first().id)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal mengimpor gambar: ${e.message}")
                }
            }
        }
    }

    fun importPdfUri(uri: Uri) {
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Membuka file PDF...")) }
            try {
                val files = withContext(Dispatchers.IO) {
                    PdfIoManager.importPdfPages(appContext, uri, pagesDir) { cur, total ->
                        _uiState.update {
                            it.copy(busy = BusyState("Membaca halaman PDF $cur/$total...", cur, total))
                        }
                    }
                }
                importRenderedPdfFiles(files)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal mengimpor PDF: ${e.message}")
                }
            }
        }
    }

    fun reimportExportedPdf(file: File) {
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Membuka ulang PDF...")) }
            try {
                val files = withContext(Dispatchers.IO) {
                    PdfIoManager.importPdfFilePages(file, pagesDir) { cur, total ->
                        _uiState.update {
                            it.copy(busy = BusyState("Membaca halaman PDF $cur/$total...", cur, total))
                        }
                    }
                }
                importRenderedPdfFiles(files)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal membuka PDF: ${e.message}")
                }
            }
        }
    }

    private suspend fun importRenderedPdfFiles(files: List<File>) {
        val imported = ArrayList<ScannedPage>(files.size)
        for ((i, f) in files.withIndex()) {
            _uiState.update {
                it.copy(busy = BusyState("Auto Deskew & Magic Color ${i + 1}/${files.size}...", i + 1, files.size))
            }
            val page = withContext(Dispatchers.Default) {
                val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(f, maxDim = 2200)
                val buf = bmp.toImageBuffer()
                bmp.recycle()
                buildInitialPage(f, buf, detectEdges = false)
            }
            imported.add(page)
        }
        _uiState.update {
            it.copy(
                pages = it.pages + imported,
                busy = null,
                toastMessage = "${imported.size} halaman PDF diimpor"
            )
        }
        if (imported.size == 1) {
            openEditor(imported.first().id)
        }
    }

    private fun buildInitialPage(sourceFile: File, sourceBuffer: ImageBuffer, detectEdges: Boolean): ScannedPage {
        val cropQuad = if (detectEdges) {
            DocumentEdgeDetector.detect(sourceBuffer)
        } else {
            CropQuad.FULL
        }

        val croppedForSkew = PerspectiveWarper.warp(sourceBuffer, cropQuad)
        val skew = AutoDeskewer.detectSkewAngle(croppedForSkew)
        val params = FilterPreset.MAGIC_COLOR.defaultParams()

        val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
        val previewSrc = ImageOps.downsample(sourceBuffer, 440)
        val thumbBuf = DocumentPipeline.processFull(
            source = previewSrc,
            rotation90 = 0,
            cropQuad = cropQuad,
            deskewAngle = skew.angleDegrees,
            enhanceParams = params
        )
        val thumbBmp = thumbBuf.toBitmap()
        AndroidBitmapAdapter.saveJpeg(thumbBmp, thumbFile, quality = 82)
        thumbBmp.recycle()

        return ScannedPage(
            sourceFilePath = sourceFile.absolutePath,
            thumbnailPath = thumbFile.absolutePath,
            rotation90 = 0,
            cropQuad = cropQuad,
            autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
            deskewAngle = skew.angleDegrees,
            detectedDeskewAngle = skew.angleDegrees,
            detectedDeskewConfidence = skew.confidence,
            enhanceParams = params
        )
    }

    fun applyPreset(preset: FilterPreset) {
        val page = currentEditorPage() ?: return
        val newParams = preset.defaultParams()
        updateCurrentPage(page.copy(enhanceParams = newParams, revision = page.revision + 1))
        rerenderEnhanceOnly(page.id, newParams)
    }

    fun updateEnhanceParams(params: EnhanceParams) {
        val page = currentEditorPage() ?: return
        updateCurrentPage(page.copy(enhanceParams = params, revision = page.revision + 1))
        rerenderEnhanceOnly(page.id, params)
    }

    fun resetCurrentEnhanceParams() {
        val page = currentEditorPage() ?: return
        val defaults = page.enhanceParams.preset.defaultParams()
        updateEnhanceParams(defaults)
    }

    fun runAutoDeskewCurrent() {
        val page = currentEditorPage() ?: return
        scope.launch {
            _uiState.update { it.copy(editor = it.editor.copy(isRendering = true)) }
            try {
                val skew = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 1400)
                    val src = bmp.toImageBuffer()
                    bmp.recycle()
                    val rotated = ImageOps.rotate90(src, page.rotation90)
                    val cropped = PerspectiveWarper.warp(rotated, page.cropQuad)
                    AutoDeskewer.detectSkewAngle(cropped)
                }
                val updated = page.copy(
                    autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
                    deskewAngle = skew.angleDegrees,
                    detectedDeskewAngle = skew.angleDegrees,
                    detectedDeskewConfidence = skew.confidence,
                    revision = page.revision + 1
                )
                updateCurrentPage(updated)
                loadEditorPreview(updated, forceReloadSource = false)
                val msg = if (abs(skew.angleDegrees) < 0.1f) {
                    "Dokumen sudah lurus (0,0°)"
                } else {
                    "Auto Deskew selesai: ${formatAngle(skew.angleDegrees)}"
                }
                showToast(msg)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        editor = it.editor.copy(isRendering = false),
                        toastMessage = "Gagal Auto Deskew: ${e.message}"
                    )
                }
            }
        }
    }

    fun setManualDeskewAngle(angleDeg: Float) {
        val page = currentEditorPage() ?: return
        val rounded = (angleDeg.coerceIn(-20f, 20f) * 10f).roundToInt() / 10f
        val updated = page.copy(
            deskewAngle = rounded,
            autoDeskewEnabled = false,
            revision = page.revision + 1
        )
        updateCurrentPage(updated)
        loadEditorPreview(updated, forceReloadSource = false)
    }

    fun rotate90(deltaDeg: Int) {
        val page = currentEditorPage() ?: return
        val nextRot = ((page.rotation90 + deltaDeg) % 360 + 360) % 360
        // Reset crop quad to FULL on 90° rotation so normalized corners stay aligned cleanly
        val updated = page.copy(
            rotation90 = nextRot,
            cropQuad = CropQuad.FULL,
            revision = page.revision + 1
        )
        updateCurrentPage(updated)
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = CropQuad.FULL)) }
        loadEditorPreview(updated, forceReloadSource = false)
    }

    fun updateCropDraft(quad: CropQuad) {
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = quad.clamped())) }
    }

    fun autoDetectCropDraft() {
        val raw = cachedRawRotated
        if (raw != null) {
            scope.launch {
                val detected = withContext(Dispatchers.Default) { DocumentEdgeDetector.detect(raw) }
                _uiState.update { it.copy(editor = it.editor.copy(cropDraft = detected)) }
                val msg = if (detected.isFull()) "Batas penuh dipilih (dokumen memenuhi frame)" else "Batas kertas terdeteksi"
                showToast(msg)
            }
        } else {
            val page = currentEditorPage() ?: return
            scope.launch {
                val detected = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 900)
                    val src = bmp.toImageBuffer()
                    bmp.recycle()
                    DocumentEdgeDetector.detect(ImageOps.rotate90(src, page.rotation90))
                }
                _uiState.update { it.copy(editor = it.editor.copy(cropDraft = detected)) }
            }
        }
    }

    fun setFullCropDraft() {
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = CropQuad.FULL)) }
    }

    fun applyCropDraft() {
        val page = currentEditorPage() ?: return
        val draft = _uiState.value.editor.cropDraft.clamped().ordered()
        val updated = page.copy(
            cropQuad = draft,
            revision = page.revision + 1
        )
        updateCurrentPage(updated)
        _uiState.update { it.copy(editor = it.editor.copy(activeTab = EditorTab.MAGIC_COLOR, cropDraft = draft)) }
        loadEditorPreview(updated, forceReloadSource = false)
        showToast("Potongan diterapkan")
    }

    fun applyEnhanceToAllPages() {
        val current = currentEditorPage() ?: return
        val params = current.enhanceParams
        scope.launch {
            val pages = _uiState.value.pages
            _uiState.update { it.copy(busy = BusyState("Menerapkan filter ke semua halaman...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Menerapkan ${params.preset.label} ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = p.copy(enhanceParams = params, revision = p.revision + 1)
                withContext(Dispatchers.Default) {
                    regenerateThumbnailSync(next)
                }
                updatedList.add(next)
            }
            _uiState.update {
                it.copy(
                    pages = updatedList,
                    busy = null,
                    toastMessage = "${params.preset.label} diterapkan ke ${updatedList.size} halaman"
                )
            }
        }
    }

    fun autoDeskewAllPages() {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Auto Deskew semua halaman...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            var straightenedCount = 0
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Meluruskan halaman ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(p.sourceFilePath), maxDim = 1400)
                    val src = bmp.toImageBuffer()
                    bmp.recycle()
                    val rotated = ImageOps.rotate90(src, p.rotation90)
                    val cropped = PerspectiveWarper.warp(rotated, p.cropQuad)
                    val skew = AutoDeskewer.detectSkewAngle(cropped)
                    if (abs(skew.angleDegrees) >= 0.2f) straightenedCount++
                    val updated = p.copy(
                        autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
                        deskewAngle = skew.angleDegrees,
                        detectedDeskewAngle = skew.angleDegrees,
                        detectedDeskewConfidence = skew.confidence,
                        revision = p.revision + 1
                    )
                    regenerateThumbnailSync(updated)
                    updated
                }
                updatedList.add(next)
            }
            _uiState.update {
                it.copy(
                    pages = updatedList,
                    busy = null,
                    toastMessage = "Auto Deskew selesai ($straightenedCount/${updatedList.size} halaman diluruskan)"
                )
            }
        }
    }

    fun applyMagicColorAllPages() {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return
        val magic = FilterPreset.MAGIC_COLOR.defaultParams()
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Menerapkan Magic Color...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Memutihkan halaman ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = p.copy(enhanceParams = magic, revision = p.revision + 1)
                withContext(Dispatchers.Default) { regenerateThumbnailSync(next) }
                updatedList.add(next)
            }
            _uiState.update {
                it.copy(
                    pages = updatedList,
                    busy = null,
                    toastMessage = "Magic Color diterapkan ke semua halaman"
                )
            }
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        val cur = _uiState.value.pages
        if (fromIndex !in cur.indices || toIndex !in cur.indices || fromIndex == toIndex) return
        val mutable = cur.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        _uiState.update { it.copy(pages = mutable) }
    }

    fun deletePage(pageId: String) {
        val target = _uiState.value.pages.find { it.id == pageId } ?: return
        runCatching { File(target.sourceFilePath).delete() }
        runCatching { File(target.thumbnailPath).delete() }
        if (cachedPageId == pageId) {
            clearPreviewCache()
        }
        _uiState.update {
            it.copy(
                pages = it.pages.filterNot { p -> p.id == pageId },
                screen = if ((it.screen as? Screen.Editor)?.pageId == pageId) Screen.Home else it.screen
            )
        }
    }

    fun clearAllPages() {
        _uiState.value.pages.forEach { p ->
            runCatching { File(p.sourceFilePath).delete() }
            runCatching { File(p.thumbnailPath).delete() }
        }
        clearPreviewCache()
        _uiState.update { it.copy(pages = emptyList(), toastMessage = "Semua halaman dihapus") }
    }

    fun openExportDialog() {
        if (_uiState.value.pages.isEmpty()) {
            showToast("Tambahkan minimal 1 halaman terlebih dahulu.")
            return
        }
        _uiState.update {
            it.copy(exportDialog = ExportDialogState(visible = true))
        }
    }

    fun dismissExportDialog() {
        if (_uiState.value.exportDialog.exporting) return
        _uiState.update { it.copy(exportDialog = ExportDialogState(visible = false)) }
    }

    fun exportPdf(options: PdfExportOptions) {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return
        scope.launch {
            _uiState.update {
                it.copy(
                    exportDialog = it.exportDialog.copy(
                        exporting = true,
                        progressCurrent = 0,
                        progressTotal = pages.size,
                        error = null,
                        result = null
                    )
                )
            }
            try {
                val info = withContext(Dispatchers.Default) {
                    PdfIoManager.exportPdf(appContext, pages, options) { cur, total ->
                        _uiState.update { st ->
                            st.copy(
                                exportDialog = st.exportDialog.copy(
                                    progressCurrent = cur,
                                    progressTotal = total
                                )
                            )
                        }
                    }
                }
                val list = withContext(Dispatchers.IO) { PdfIoManager.listExportedPdfs(appContext) }
                _uiState.update {
                    it.copy(
                        exportedPdfs = list,
                        exportDialog = it.exportDialog.copy(
                            exporting = false,
                            result = info
                        )
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        exportDialog = it.exportDialog.copy(
                            exporting = false,
                            error = e.message ?: "Terjadi kesalahan saat membuat PDF."
                        )
                    )
                }
            }
        }
    }

    fun deleteExportedPdf(info: ExportedPdfInfo) {
        scope.launch {
            withContext(Dispatchers.IO) { info.file.delete() }
            refreshExportedPdfs()
            showToast("PDF dihapus dari riwayat")
        }
    }

    private fun currentEditorPage(): ScannedPage? {
        val id = (_uiState.value.screen as? Screen.Editor)?.pageId ?: return null
        return _uiState.value.pages.find { it.id == id }
    }

    private fun updateCurrentPage(updated: ScannedPage) {
        _uiState.update { state ->
            state.copy(pages = state.pages.map { if (it.id == updated.id) updated else it })
        }
    }

    private fun loadEditorPreview(page: ScannedPage, forceReloadSource: Boolean) {
        previewRenderJob?.cancel()
        enhanceJob?.cancel()

        previewRenderJob = scope.launch {
            _uiState.update {
                if (it.editor.pageId == page.id) {
                    it.copy(editor = it.editor.copy(isRendering = true))
                } else it
            }
            try {
                val rawKey = "${page.id}|rot=${page.rotation90}"
                val geomKey = "$rawKey|crop=${page.cropQuad}|skew=${page.deskewAngle}"

                val (rawBmp, origBmp, procBmp) = withContext(Dispatchers.Default) {
                    if (forceReloadSource || cachedPageId != page.id || cachedPreviewSource == null) {
                        val decoded = AndroidBitmapAdapter.decodeNormalizedBitmap(
                            File(page.sourceFilePath),
                            maxDim = 1080
                        )
                        cachedPreviewSource = decoded.toImageBuffer()
                        decoded.recycle()
                        cachedPageId = page.id
                        cachedRawKey = null
                        cachedGeometryKey = null
                    }
                    val srcBuf = cachedPreviewSource!!

                    if (cachedRawKey != rawKey || cachedRawRotated == null) {
                        cachedRawRotated = ImageOps.rotate90(srcBuf, page.rotation90)
                        cachedRawKey = rawKey
                    }
                    val rawRotated = cachedRawRotated!!

                    if (cachedGeometryKey != geomKey || cachedGeometryBuffer == null) {
                        val cropped = PerspectiveWarper.warp(rawRotated, page.cropQuad)
                        cachedGeometryBuffer = if (abs(page.deskewAngle) >= 0.1f) {
                            ImageOps.rotateWithFill(
                                cropped,
                                page.deskewAngle,
                                ImageOps.estimatePaperFillColor(cropped)
                            )
                        } else {
                            cropped
                        }
                        cachedGeometryKey = geomKey
                    }
                    val geom = cachedGeometryBuffer!!
                    val enhanced = MagicColorProcessor.enhance(geom, page.enhanceParams)

                    Triple(rawRotated.toBitmap(), geom.toBitmap(), enhanced.toBitmap())
                }

                _uiState.update { st ->
                    if (st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                rawRotatedBitmap = rawBmp,
                                originalBitmap = origBmp,
                                processedBitmap = procBmp,
                                isRendering = false
                            )
                        )
                    } else st
                }
            } catch (_: CancellationException) {
                // Superseded by newer edit
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        editor = it.editor.copy(isRendering = false),
                        toastMessage = "Gagal memuat pratinjau: ${e.message}"
                    )
                }
            }
        }
    }

    private fun rerenderEnhanceOnly(pageId: String, params: EnhanceParams) {
        val geom = cachedGeometryBuffer
        if (cachedPageId != pageId || geom == null) {
            val page = _uiState.value.pages.find { it.id == pageId } ?: return
            loadEditorPreview(page, forceReloadSource = true)
            return
        }

        enhanceJob?.cancel()
        enhanceJob = scope.launch {
            try {
                val enhancedBmp = withContext(Dispatchers.Default) {
                    MagicColorProcessor.enhance(geom, params).toBitmap()
                }
                _uiState.update { st ->
                    if (st.editor.pageId == pageId) {
                        st.copy(
                            editor = st.editor.copy(
                                processedBitmap = enhancedBmp,
                                isRendering = false
                            )
                        )
                    } else st
                }
            } catch (_: CancellationException) {
                // Latest slider drag wins
            }
        }
    }

    private fun flushThumbnail(pageId: String) {
        val page = _uiState.value.pages.find { it.id == pageId } ?: return
        scope.launch(Dispatchers.Default) {
            runCatching { regenerateThumbnailSync(page) }
            // Bump revision slightly so Home grid re-reads updated thumbnail
            _uiState.update { st ->
                st.copy(pages = st.pages.map { if (it.id == pageId) it.copy(revision = it.revision + 1) else it })
            }
        }
    }

    private fun regenerateThumbnailSync(page: ScannedPage) {
        val sourceFile = File(page.sourceFilePath)
        if (!sourceFile.exists()) return
        val decoded = AndroidBitmapAdapter.decodeNormalizedBitmap(sourceFile, maxDim = 440)
        val src = decoded.toImageBuffer()
        decoded.recycle()
        val processed = DocumentPipeline.processFull(
            source = src,
            rotation90 = page.rotation90,
            cropQuad = page.cropQuad,
            deskewAngle = page.deskewAngle,
            enhanceParams = page.enhanceParams
        )
        val bmp = processed.toBitmap()
        AndroidBitmapAdapter.saveJpeg(bmp, File(page.thumbnailPath), quality = 82)
        bmp.recycle()
    }

    private fun clearPreviewCache() {
        previewRenderJob?.cancel()
        enhanceJob?.cancel()
        cachedPageId = null
        cachedGeometryKey = null
        cachedRawKey = null
        cachedPreviewSource = null
        cachedRawRotated = null
        cachedGeometryBuffer = null
    }

    fun dispose() {
        clearPreviewCache()
        scope.cancel()
    }

    companion object {
        fun formatAngle(angle: Float): String {
            val formatted = String.format(java.util.Locale.US, "%+.1f°", angle).replace('.', ',')
            return if (abs(angle) < 0.05f) "0,0°" else formatted
        }
    }
}

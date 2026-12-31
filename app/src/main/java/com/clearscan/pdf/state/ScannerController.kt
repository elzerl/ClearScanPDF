package com.clearscan.pdf.state

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.AndroidBitmapAdapter
import com.clearscan.pdf.io.DocumentRepository
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfExportOptions
import com.clearscan.pdf.io.PdfIoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class ScannerController(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val pagesDir = File(appContext.filesDir, "pages").apply { mkdirs() }
    private val thumbsDir = File(appContext.filesDir, "thumbs").apply { mkdirs() }

    // Two-tier preview cache for the active Editor page (post-crop HD 2200px + fast 1000px for slider scrub)
    private var cachedPageId: String? = null
    private var cachedEngineMode: EngineMode? = null
    private var cachedGeometryKey: String? = null
    private var cachedRawKey: String? = null
    private var cachedRawRotated: Bitmap? = null
    private var cachedHdGeometry: Bitmap? = null
    private var cachedFastGeometry: Bitmap? = null

    private var previewRenderJob: Job? = null
    private var enhanceFastJob: Job? = null
    private var enhanceHdJob: Job? = null
    private var persistJob: Job? = null

    init {
        val cvOk = ProcessingEngine.isOpenCvAvailable()
        _uiState.update {
            it.copy(
                openCvReady = cvOk,
                engineMode = if (cvOk) EngineMode.OPENCV_AI_HD else EngineMode.CLEARSCAN_CLASSIC
            )
        }
        scope.launch {
            val (docs, pdfs) = withContext(Dispatchers.IO) {
                DocumentRepository.load(appContext) to PdfIoManager.listExportedPdfs(appContext)
            }
            _uiState.update { it.copy(documents = docs, exportedPdfs = pdfs) }
        }
    }

    private fun persistDocuments() {
        val snapshot = _uiState.value.documents
        persistJob?.cancel()
        persistJob = scope.launch(Dispatchers.IO) {
            runCatching { DocumentRepository.save(appContext, snapshot) }
        }
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(toastMessage = message) }
    }

    fun setHomeTab(tab: HomeTab) {
        _uiState.update { it.copy(homeTab = tab) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleEngineMode() {
        val state = _uiState.value
        val next = if (state.engineMode == EngineMode.OPENCV_AI_HD) {
            EngineMode.CLEARSCAN_CLASSIC
        } else {
            if (!state.openCvReady) {
                showToast("OpenCV native tidak tersedia pada perangkat ini.")
                return
            }
            EngineMode.OPENCV_AI_HD
        }
        setEngineMode(next)
    }

    fun setEngineMode(mode: EngineMode) {
        val resolved = if (mode == EngineMode.OPENCV_AI_HD && !_uiState.value.openCvReady) {
            EngineMode.CLEARSCAN_CLASSIC
        } else mode
        _uiState.update { it.copy(engineMode = resolved) }
        showToast("Engine: ${resolved.label}")

        val curPage = currentEditorPage()
        if (curPage != null) {
            loadEditorPreview(curPage.first, curPage.second, forceReloadSource = false)
        }
    }

    fun refreshExportedPdfs() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { PdfIoManager.listExportedPdfs(appContext) }
            _uiState.update { it.copy(exportedPdfs = list) }
        }
    }

    private fun defaultDocTitle(prefix: String = "Scan"): String {
        val stamp = SimpleDateFormat("dd MMM HH.mm", Locale("id", "ID")).format(Date())
        return "$prefix $stamp"
    }

    private fun ensureTargetDocument(targetDocId: String?, defaultTitle: String): String {
        val existing = _uiState.value.findDocument(targetDocId)
        if (existing != null) return existing.id
        val now = System.currentTimeMillis()
        val newDoc = ScanDocument(
            title = defaultTitle.trim().ifEmpty { defaultDocTitle() },
            createdAtMillis = now,
            updatedAtMillis = now
        )
        _uiState.update { st -> st.copy(documents = listOf(newDoc) + st.documents) }
        persistDocuments()
        return newDoc.id
    }

    private fun appendPagesToDocument(docId: String, newPages: List<ScannedPage>) {
        if (newPages.isEmpty()) return
        val now = System.currentTimeMillis()
        _uiState.update { st ->
            val updated = st.documents.map { doc ->
                if (doc.id == docId) {
                    doc.copy(pages = doc.pages + newPages, updatedAtMillis = now)
                } else doc
            }.sortedByDescending { it.updatedAtMillis }
            st.copy(documents = updated)
        }
        persistDocuments()
    }

    private fun updatePageInDocument(docId: String, updatedPage: ScannedPage) {
        val now = System.currentTimeMillis()
        _uiState.update { st ->
            val updated = st.documents.map { doc ->
                if (doc.id == docId) {
                    doc.copy(
                        pages = doc.pages.map { if (it.id == updatedPage.id) updatedPage else it },
                        updatedAtMillis = now
                    )
                } else doc
            }.sortedByDescending { it.updatedAtMillis }
            st.copy(documents = updated)
        }
        persistDocuments()
    }

    fun createDocument(title: String, openCameraAfter: Boolean = false): String {
        val cleanTitle = title.trim().ifEmpty { defaultDocTitle("Dokumen") }
        val now = System.currentTimeMillis()
        val doc = ScanDocument(
            title = cleanTitle,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        _uiState.update { st ->
            st.copy(
                documents = listOf(doc) + st.documents,
                homeTab = HomeTab.DOCUMENTS,
                screen = if (openCameraAfter) Screen.Camera(doc.id) else Screen.DocumentDetail(doc.id),
                toastMessage = "Dokumen \"${doc.title}\" dibuat"
            )
        }
        persistDocuments()
        return doc.id
    }

    fun openDocument(docId: String) {
        if (_uiState.value.findDocument(docId) == null) return
        _uiState.update {
            it.copy(
                screen = Screen.DocumentDetail(docId),
                editor = it.editor.copy(compareOriginal = false),
                cropConfirm = CropConfirmState()
            )
        }
    }

    fun renameDocument(docId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) {
            showToast("Nama dokumen tidak boleh kosong.")
            return
        }
        val now = System.currentTimeMillis()
        _uiState.update { st ->
            val updated = st.documents.map { doc ->
                if (doc.id == docId) doc.copy(title = clean, updatedAtMillis = now) else doc
            }.sortedByDescending { it.updatedAtMillis }
            st.copy(documents = updated, toastMessage = "Nama diubah menjadi \"$clean\"")
        }
        persistDocuments()
    }

    fun deleteDocument(docId: String) {
        val target = _uiState.value.findDocument(docId) ?: return
        target.pages.forEach { p ->
            runCatching { File(p.sourceFilePath).delete() }
            runCatching { File(p.thumbnailPath).delete() }
        }
        if (target.pages.any { it.id == cachedPageId }) {
            clearPreviewCache()
        }
        _uiState.update { st ->
            val stays = when (val s = st.screen) {
                is Screen.DocumentDetail -> s.docId != docId
                is Screen.Camera -> s.targetDocId != docId
                is Screen.CropConfirm -> s.docId != docId
                is Screen.Editor -> s.docId != docId
                Screen.Home -> true
            }
            st.copy(
                documents = st.documents.filterNot { it.id == docId },
                screen = if (stays) st.screen else Screen.Home,
                toastMessage = "Dokumen \"${target.title}\" dihapus"
            )
        }
        persistDocuments()
    }

    fun openCamera(targetDocId: String? = null) {
        _uiState.update { it.copy(screen = Screen.Camera(targetDocId)) }
    }

    fun navigateHome() {
        val ed = _uiState.value.screen as? Screen.Editor
        if (ed != null) {
            flushThumbnail(ed.docId, ed.pageId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Home,
                editor = it.editor.copy(compareOriginal = false),
                cropConfirm = CropConfirmState()
            )
        }
    }

    fun navigateBackFromEditor() {
        val ed = _uiState.value.screen as? Screen.Editor
        if (ed != null) {
            flushThumbnail(ed.docId, ed.pageId)
            if (_uiState.value.findDocument(ed.docId) != null) {
                _uiState.update {
                    it.copy(
                        screen = Screen.DocumentDetail(ed.docId),
                        editor = it.editor.copy(compareOriginal = false),
                        cropConfirm = CropConfirmState()
                    )
                }
                return
            }
        }
        navigateHome()
    }

    fun navigateBackFromCamera(targetDocId: String?) {
        if (targetDocId != null && _uiState.value.findDocument(targetDocId) != null) {
            openDocument(targetDocId)
        } else {
            navigateHome()
        }
    }

    fun openEditor(docId: String, pageId: String) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val page = doc.pages.find { it.id == pageId } ?: return
        val prevEd = _uiState.value.screen as? Screen.Editor
        if (prevEd != null && prevEd.pageId != pageId) {
            flushThumbnail(prevEd.docId, prevEd.pageId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Editor(docId, pageId),
                cropConfirm = CropConfirmState(),
                editor = EditorPreviewState(
                    docId = docId,
                    pageId = pageId,
                    isRendering = true,
                    isHdReady = false,
                    compareOriginal = false,
                    activeTab = EditorTab.MAGIC_COLOR,
                    cropDraft = page.cropQuad
                )
            )
        }
        loadEditorPreview(docId, page, forceReloadSource = (cachedPageId != page.id))
    }

    fun openAdjacentPage(delta: Int) {
        val ed = _uiState.value.screen as? Screen.Editor ?: return
        val pages = _uiState.value.findDocument(ed.docId)?.pages ?: return
        val idx = pages.indexOfFirst { it.id == ed.pageId }
        if (idx == -1) return
        val targetIdx = idx + delta
        if (targetIdx !in pages.indices) return
        openEditor(ed.docId, pages[targetIdx].id)
    }

    fun setEditorTab(tab: EditorTab) {
        val cur = currentEditorPage()?.second
        _uiState.update {
            it.copy(
                editor = it.editor.copy(
                    activeTab = tab,
                    cropDraft = if (tab == EditorTab.CROP && cur != null) cur.cropQuad else it.editor.cropDraft,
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

    fun addCameraCaptureFile(
        tempFile: File,
        initialLiveQuad: CropQuad? = null,
        singlePageMode: Boolean = true,
        targetDocId: String? = null
    ) {
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Menyimpan foto resolusi maksimal...")) }
            try {
                val resolvedDocId = ensureTargetDocument(targetDocId, defaultDocTitle("Scan"))
                if (singlePageMode) {
                    val (page, cropPreviewBmp) = withContext(Dispatchers.Default) {
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val (rawW, rawH) = AndroidBitmapAdapter.preserveRawOrNormalizeToFile(
                            tempFile, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        tempFile.delete()

                        val previewBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(destFile, maxDim = 1800)
                        val detectedHigh = ProcessingEngine.detectDocumentQuad(previewBmp, engine)
                        val quad = if (!detectedHigh.isFull()) {
                            detectedHigh
                        } else if (initialLiveQuad != null && !initialLiveQuad.isFull()) {
                            initialLiveQuad
                        } else {
                            CropQuad.FULL
                        }

                        val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                        val thumbSmall = scaleDownIfNeeded(previewBmp, 440)
                        AndroidBitmapAdapter.saveJpeg(thumbSmall, thumbFile, quality = 85)
                        if (thumbSmall !== previewBmp) thumbSmall.recycle()

                        val p = ScannedPage(
                            sourceFilePath = destFile.absolutePath,
                            thumbnailPath = thumbFile.absolutePath,
                            sourceWidth = rawW,
                            sourceHeight = rawH,
                            cropQuad = quad,
                            enhanceParams = FilterPreset.AI_CLARITY.defaultParams()
                        )
                        p to previewBmp
                    }

                    appendPagesToDocument(resolvedDocId, listOf(page))

                    _uiState.update {
                        it.copy(
                            busy = null,
                            screen = Screen.CropConfirm(resolvedDocId, page.id),
                            cropConfirm = CropConfirmState(
                                docId = resolvedDocId,
                                pageId = page.id,
                                rawBitmap = cropPreviewBmp,
                                cropDraft = page.cropQuad,
                                rotation90 = 0,
                                rawWidth = page.sourceWidth,
                                rawHeight = page.sourceHeight,
                                isLoading = false
                            ),
                            toastMessage = if (!page.cropQuad.isFull()) {
                                "Kertas terdeteksi otomatis — geser jika perlu"
                            } else {
                                "Atur 4 sudut atau 4 sisi kertas lalu ketuk Lanjut"
                            }
                        )
                    }
                } else {
                    val page = withContext(Dispatchers.Default) {
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val (rawW, rawH) = AndroidBitmapAdapter.preserveRawOrNormalizeToFile(
                            tempFile, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        tempFile.delete()
                        buildInitialPage(destFile, rawW, rawH, detectEdges = true, fallbackQuad = initialLiveQuad, engine = engine)
                    }
                    appendPagesToDocument(resolvedDocId, listOf(page))
                    _uiState.update { st ->
                        val nextScreen = if (st.screen is Screen.Camera && st.screen.targetDocId == null) {
                            Screen.Camera(resolvedDocId)
                        } else st.screen
                        val cropNote = if (!page.cropQuad.isFull()) "Auto-crop • " else ""
                        val rectNote = if (page.deskewSummary.isNotEmpty()) " • ${page.deskewSummary}" else ""
                        st.copy(
                            screen = nextScreen,
                            busy = null,
                            toastMessage = "${cropNote}${page.enhanceParams.preset.label}$rectNote"
                        )
                    }
                }
            } catch (e: Exception) {
                tempFile.delete()
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal memproses foto: ${e.message}")
                }
            }
        }
    }

    fun updateCropConfirmDraft(quad: CropQuad) {
        _uiState.update { it.copy(cropConfirm = it.cropConfirm.copy(cropDraft = quad.clamped())) }
    }

    fun rotateCropConfirm90() {
        val cc = _uiState.value.cropConfirm
        val bmp = cc.rawBitmap ?: return
        val nextRot = (cc.rotation90 + 90) % 360
        scope.launch {
            val rotated = withContext(Dispatchers.Default) {
                ProcessingEngine.rotate90Bitmap(bmp, 90)
            }
            _uiState.update {
                it.copy(
                    cropConfirm = it.cropConfirm.copy(
                        rawBitmap = rotated,
                        rotation90 = nextRot,
                        cropDraft = CropQuad.FULL
                    )
                )
            }
        }
    }

    fun autoDetectCropConfirm() {
        val bmp = _uiState.value.cropConfirm.rawBitmap ?: return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(cropConfirm = it.cropConfirm.copy(isLoading = true)) }
            val detected = withContext(Dispatchers.Default) {
                ProcessingEngine.detectDocumentQuad(bmp, engine)
            }
            _uiState.update {
                it.copy(
                    cropConfirm = it.cropConfirm.copy(cropDraft = detected, isLoading = false),
                    toastMessage = if (detected.isFull()) "Batas penuh dipilih" else "Batas kertas terdeteksi"
                )
            }
        }
    }

    fun setFullCropConfirm() {
        _uiState.update { it.copy(cropConfirm = it.cropConfirm.copy(cropDraft = CropQuad.FULL)) }
    }

    fun confirmCropAndOpenEditor() {
        val cc = _uiState.value.cropConfirm
        val docId = cc.docId ?: return
        val pageId = cc.pageId ?: return
        val page = _uiState.value.findDocument(docId)?.pages?.find { it.id == pageId } ?: return
        val engine = _uiState.value.engineMode
        val quad = cc.cropDraft.clamped().ordered()
        val rot = cc.rotation90

        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Rata cetak & proses HD ${engine.label}...")) }
            try {
                val updated = withContext(Dispatchers.Default) {
                    val srcBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(
                        File(page.sourceFilePath), AndroidBitmapAdapter.MAX_RAW_DIM
                    )
                    val cropped = try {
                        ProcessingEngine.processGeometry(srcBmp, rot, quad, 0f, engine, maxOutDim = 2200)
                    } finally {
                        srcBmp.recycle()
                    }
                    try {
                        val rect = ProcessingEngine.analyzeRectification(cropped)
                        val preset = if (ProcessingEngine.hasYellowPaperCast(cropped)) {
                            FilterPreset.MAGIC_COLOR
                        } else {
                            FilterPreset.AI_CLARITY
                        }
                        val next = page.copy(
                            rotation90 = rot,
                            cropQuad = quad,
                            rectifyQuad = rect.rectifyQuad,
                            autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                            deskewAngle = rect.deskewAngleDeg,
                            detectedDeskewAngle = rect.deskewAngleDeg,
                            detectedDeskewConfidence = rect.confidence,
                            deskewSummary = rect.summary,
                            enhanceParams = preset.defaultParams(),
                            revision = page.revision + 1
                        )
                        regenerateThumbnailSync(next, engine)
                        next
                    } finally {
                        cropped.recycle()
                    }
                }
                updatePageInDocument(docId, updated)
                _uiState.update { st -> st.copy(busy = null, cropConfirm = CropConfirmState()) }
                openEditor(docId, updated.id)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal memproses potongan: ${e.message}")
                }
            }
        }
    }

    fun cancelCropConfirm() {
        val cc = _uiState.value.cropConfirm
        val docId = cc.docId
        val pageId = cc.pageId
        if (docId != null && pageId != null) {
            deletePage(docId, pageId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Camera(docId),
                cropConfirm = CropConfirmState()
            )
        }
    }

    fun importMlKitPages(uris: List<Uri>, targetDocId: String? = null) {
        if (uris.isEmpty()) return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Mengimpor hasil AI lokal...", 0, uris.size)) }
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
                val resolvedDocId = ensureTargetDocument(targetDocId, defaultDocTitle("Scan AI"))
                for ((i, uri) in uris.withIndex()) {
                    _uiState.update {
                        it.copy(busy = BusyState("Menyimpan halaman AI ${i + 1}/${uris.size}...", i + 1, uris.size))
                    }
                    val page = withContext(Dispatchers.Default) {
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val (rawW, rawH) = AndroidBitmapAdapter.preserveRawOrNormalizeUri(
                            appContext, uri, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        buildInitialPage(destFile, rawW, rawH, detectEdges = false, fallbackQuad = null, engine = engine)
                    }
                    imported.add(page)
                }
                appendPagesToDocument(resolvedDocId, imported)
                _uiState.update {
                    it.copy(
                        busy = null,
                        toastMessage = "${imported.size} halaman AI lokal siap diedit"
                    )
                }
                if (imported.size == 1) {
                    openEditor(resolvedDocId, imported.first().id)
                } else {
                    openDocument(resolvedDocId)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal mengimpor hasil AI: ${e.message}")
                }
            }
        }
    }

    fun importGalleryImages(uris: List<Uri>, targetDocId: String? = null) {
        if (uris.isEmpty()) return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Mengimpor foto resolusi penuh...", 0, uris.size)) }
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
                val resolvedDocId = ensureTargetDocument(targetDocId, defaultDocTitle("Galeri"))
                for ((i, uri) in uris.withIndex()) {
                    _uiState.update {
                        it.copy(busy = BusyState("Memproses foto ${i + 1}/${uris.size}...", i + 1, uris.size))
                    }
                    val page = withContext(Dispatchers.Default) {
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val (rawW, rawH) = AndroidBitmapAdapter.preserveRawOrNormalizeUri(
                            appContext, uri, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        buildInitialPage(destFile, rawW, rawH, detectEdges = true, fallbackQuad = null, engine = engine)
                    }
                    imported.add(page)
                }
                appendPagesToDocument(resolvedDocId, imported)
                _uiState.update {
                    it.copy(
                        busy = null,
                        toastMessage = "${imported.size} gambar siap diedit"
                    )
                }
                if (imported.size == 1) {
                    openEditor(resolvedDocId, imported.first().id)
                } else {
                    openDocument(resolvedDocId)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal mengimpor gambar: ${e.message}")
                }
            }
        }
    }

    fun importPdfUri(uri: Uri, targetDocId: String? = null) {
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Membuka file PDF...")) }
            try {
                val displayName = withContext(Dispatchers.IO) {
                    PdfIoManager.queryDisplayName(appContext, uri)
                } ?: defaultDocTitle("PDF")
                val files = withContext(Dispatchers.IO) {
                    PdfIoManager.importPdfPages(appContext, uri, pagesDir) { cur, total ->
                        _uiState.update {
                            it.copy(busy = BusyState("Membaca halaman PDF $cur/$total...", cur, total))
                        }
                    }
                }
                val resolvedDocId = ensureTargetDocument(targetDocId, displayName)
                importRenderedPdfFiles(resolvedDocId, files)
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
                val docId = ensureTargetDocument(null, file.nameWithoutExtension)
                importRenderedPdfFiles(docId, files)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal membuka PDF: ${e.message}")
                }
            }
        }
    }

    private suspend fun importRenderedPdfFiles(docId: String, files: List<File>) {
        val engine = _uiState.value.engineMode
        val imported = ArrayList<ScannedPage>(files.size)
        for ((i, f) in files.withIndex()) {
            _uiState.update {
                it.copy(busy = BusyState("Rata Cetak & Enhancer ${i + 1}/${files.size}...", i + 1, files.size))
            }
            val page = withContext(Dispatchers.Default) {
                val (rw, rh) = AndroidBitmapAdapter.readImageDimensions(f)
                buildInitialPage(f, rw, rh, detectEdges = false, fallbackQuad = null, engine = engine)
            }
            imported.add(page)
        }
        appendPagesToDocument(docId, imported)
        _uiState.update {
            it.copy(
                busy = null,
                toastMessage = "${imported.size} halaman PDF diimpor"
            )
        }
        if (imported.size == 1) {
            openEditor(docId, imported.first().id)
        } else {
            openDocument(docId)
        }
    }

    private fun buildInitialPage(
        sourceFile: File,
        rawW: Int,
        rawH: Int,
        detectEdges: Boolean,
        fallbackQuad: CropQuad?,
        engine: EngineMode
    ): ScannedPage {
        val workBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(sourceFile, maxDim = 2200)
        return try {
            val cropQuad = if (detectEdges) {
                val det = ProcessingEngine.detectDocumentQuad(workBmp, engine)
                if (!det.isFull()) det else fallbackQuad ?: CropQuad.FULL
            } else {
                CropQuad.FULL
            }

            val cropped = ProcessingEngine.processGeometry(workBmp, 0, cropQuad, 0f, engine, maxOutDim = 1800)
            try {
                val rect = ProcessingEngine.analyzeRectification(cropped)
                val preset = if (ProcessingEngine.hasYellowPaperCast(cropped)) {
                    FilterPreset.MAGIC_COLOR
                } else {
                    FilterPreset.AI_CLARITY
                }
                val params = preset.defaultParams()

                val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                val smallSrc = scaleDownIfNeeded(workBmp, 520)
                val thumbBmp = try {
                    ProcessingEngine.processFull(
                        source = smallSrc,
                        rotation90 = 0,
                        cropQuad = cropQuad,
                        deskewAngle = rect.deskewAngleDeg,
                        enhanceParams = params,
                        mode = engine,
                        maxOutDim = 480,
                        rectifyQuad = rect.rectifyQuad
                    )
                } finally {
                    if (smallSrc !== workBmp) smallSrc.recycle()
                }
                AndroidBitmapAdapter.saveJpeg(thumbBmp, thumbFile, quality = 85)
                thumbBmp.recycle()

                ScannedPage(
                    sourceFilePath = sourceFile.absolutePath,
                    thumbnailPath = thumbFile.absolutePath,
                    sourceWidth = rawW,
                    sourceHeight = rawH,
                    rotation90 = 0,
                    cropQuad = cropQuad,
                    rectifyQuad = rect.rectifyQuad,
                    autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                    deskewAngle = rect.deskewAngleDeg,
                    detectedDeskewAngle = rect.deskewAngleDeg,
                    detectedDeskewConfidence = rect.confidence,
                    deskewSummary = rect.summary,
                    enhanceParams = params
                )
            } finally {
                if (cropped !== workBmp) cropped.recycle()
            }
        } finally {
            workBmp.recycle()
        }
    }

    fun applyPreset(preset: FilterPreset) {
        val (docId, page) = currentEditorPage() ?: return
        val newParams = preset.defaultParams()
        updatePageInDocument(docId, page.copy(enhanceParams = newParams, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, newParams)
    }

    fun updateEnhanceParams(params: EnhanceParams) {
        val (docId, page) = currentEditorPage() ?: return
        updatePageInDocument(docId, page.copy(enhanceParams = params, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, params)
    }

    fun resetCurrentEnhanceParams() {
        val (_, page) = currentEditorPage() ?: return
        updateEnhanceParams(page.enhanceParams.preset.defaultParams())
    }

    fun runAutoDeskewCurrent() {
        val (docId, page) = currentEditorPage() ?: return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(editor = it.editor.copy(isRendering = true)) }
            try {
                val rect = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 2000)
                    val cropped = try {
                        ProcessingEngine.processGeometry(bmp, page.rotation90, page.cropQuad, 0f, engine, maxOutDim = 1800)
                    } finally {
                        bmp.recycle()
                    }
                    try {
                        ProcessingEngine.analyzeRectification(cropped)
                    } finally {
                        cropped.recycle()
                    }
                }
                val updated = page.copy(
                    rectifyQuad = rect.rectifyQuad,
                    autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                    deskewAngle = rect.deskewAngleDeg,
                    detectedDeskewAngle = rect.deskewAngleDeg,
                    detectedDeskewConfidence = rect.confidence,
                    deskewSummary = rect.summary,
                    revision = page.revision + 1
                )
                updatePageInDocument(docId, updated)
                loadEditorPreview(docId, updated, forceReloadSource = false)
                showToast(rect.summary)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        editor = it.editor.copy(isRendering = false),
                        toastMessage = "Gagal Rata Cetak: ${e.message}"
                    )
                }
            }
        }
    }

    fun resetRectify2D() {
        val (docId, page) = currentEditorPage() ?: return
        val updated = page.copy(
            rectifyQuad = null,
            deskewAngle = 0f,
            autoDeskewEnabled = false,
            deskewSummary = "Manual",
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        loadEditorPreview(docId, updated, forceReloadSource = false)
        showToast("Rata 2D direset")
    }

    fun setManualDeskewAngle(angleDeg: Float) {
        val (docId, page) = currentEditorPage() ?: return
        val rounded = (angleDeg.coerceIn(-20f, 20f) * 10f).roundToInt() / 10f
        val updated = page.copy(
            deskewAngle = rounded,
            autoDeskewEnabled = false,
            deskewSummary = if (page.rectifyQuad != null) "Rata 2D + Manual ${formatAngle(rounded)}" else "Manual ${formatAngle(rounded)}",
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        loadEditorPreview(docId, updated, forceReloadSource = false)
    }

    fun rotate90(deltaDeg: Int) {
        val (docId, page) = currentEditorPage() ?: return
        val nextRot = ((page.rotation90 + deltaDeg) % 360 + 360) % 360
        val updated = page.copy(
            rotation90 = nextRot,
            cropQuad = CropQuad.FULL,
            rectifyQuad = null,
            deskewAngle = 0f,
            deskewSummary = "",
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = CropQuad.FULL)) }
        loadEditorPreview(docId, updated, forceReloadSource = false)
    }

    fun updateCropDraft(quad: CropQuad) {
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = quad.clamped())) }
    }

    fun autoDetectCropDraft() {
        val raw = cachedRawRotated
        val engine = _uiState.value.engineMode
        if (raw != null && !raw.isRecycled) {
            scope.launch {
                val detected = withContext(Dispatchers.Default) {
                    ProcessingEngine.detectDocumentQuad(raw, engine)
                }
                _uiState.update { it.copy(editor = it.editor.copy(cropDraft = detected)) }
                showToast(if (detected.isFull()) "Batas penuh dipilih" else "Batas kertas terdeteksi")
            }
        } else {
            val (_, page) = currentEditorPage() ?: return
            scope.launch {
                val detected = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 1400)
                    val rot = ProcessingEngine.rotate90Bitmap(bmp, page.rotation90)
                    try {
                        ProcessingEngine.detectDocumentQuad(rot, engine)
                    } finally {
                        if (rot !== bmp) rot.recycle()
                        bmp.recycle()
                    }
                }
                _uiState.update { it.copy(editor = it.editor.copy(cropDraft = detected)) }
            }
        }
    }

    fun setFullCropDraft() {
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = CropQuad.FULL)) }
    }

    fun applyCropDraft() {
        val (docId, page) = currentEditorPage() ?: return
        val draft = _uiState.value.editor.cropDraft.clamped().ordered()
        val updated = page.copy(
            cropQuad = draft,
            rectifyQuad = null,
            deskewAngle = 0f,
            deskewSummary = "",
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(activeTab = EditorTab.MAGIC_COLOR, cropDraft = draft)) }
        loadEditorPreview(docId, updated, forceReloadSource = false)
        showToast("Potongan diterapkan")
    }

    fun applyEnhanceToAllPages() {
        val (docId, current) = currentEditorPage() ?: return
        val doc = _uiState.value.findDocument(docId) ?: return
        val params = current.enhanceParams
        val engine = _uiState.value.engineMode
        scope.launch {
            val pages = doc.pages
            _uiState.update { it.copy(busy = BusyState("Menerapkan filter ke semua halaman...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Menerapkan ${params.preset.label} ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = p.copy(enhanceParams = params, revision = p.revision + 1)
                withContext(Dispatchers.Default) { regenerateThumbnailSync(next, engine) }
                updatedList.add(next)
            }
            val now = System.currentTimeMillis()
            _uiState.update { st ->
                st.copy(
                    documents = st.documents.map { d ->
                        if (d.id == docId) d.copy(pages = updatedList, updatedAtMillis = now) else d
                    }.sortedByDescending { it.updatedAtMillis },
                    busy = null,
                    toastMessage = "${params.preset.label} diterapkan ke ${updatedList.size} halaman"
                )
            }
            persistDocuments()
        }
    }

    fun autoDeskewAllPages(docId: String) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val pages = doc.pages
        if (pages.isEmpty()) return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Rata Cetak semua halaman...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            var straightenedCount = 0
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Meratakan halaman ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(p.sourceFilePath), maxDim = 2000)
                    val cropped = try {
                        ProcessingEngine.processGeometry(bmp, p.rotation90, p.cropQuad, 0f, engine, maxOutDim = 1800)
                    } finally {
                        bmp.recycle()
                    }
                    val rect = try {
                        ProcessingEngine.analyzeRectification(cropped)
                    } finally {
                        cropped.recycle()
                    }
                    if (rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.2f) straightenedCount++
                    val updated = p.copy(
                        rectifyQuad = rect.rectifyQuad,
                        autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                        deskewAngle = rect.deskewAngleDeg,
                        detectedDeskewAngle = rect.deskewAngleDeg,
                        detectedDeskewConfidence = rect.confidence,
                        deskewSummary = rect.summary,
                        revision = p.revision + 1
                    )
                    regenerateThumbnailSync(updated, engine)
                    updated
                }
                updatedList.add(next)
            }
            val now = System.currentTimeMillis()
            _uiState.update { st ->
                st.copy(
                    documents = st.documents.map { d ->
                        if (d.id == docId) d.copy(pages = updatedList, updatedAtMillis = now) else d
                    }.sortedByDescending { it.updatedAtMillis },
                    busy = null,
                    toastMessage = "Rata Cetak selesai ($straightenedCount/${updatedList.size} halaman diratakan)"
                )
            }
            persistDocuments()
        }
    }

    fun applyMagicColorAllPages(docId: String) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val pages = doc.pages
        if (pages.isEmpty()) return
        val magic = FilterPreset.MAGIC_COLOR.defaultParams()
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Menerapkan Magic Color...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Memutihkan halaman ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = p.copy(enhanceParams = magic, revision = p.revision + 1)
                withContext(Dispatchers.Default) { regenerateThumbnailSync(next, engine) }
                updatedList.add(next)
            }
            val now = System.currentTimeMillis()
            _uiState.update { st ->
                st.copy(
                    documents = st.documents.map { d ->
                        if (d.id == docId) d.copy(pages = updatedList, updatedAtMillis = now) else d
                    }.sortedByDescending { it.updatedAtMillis },
                    busy = null,
                    toastMessage = "Magic Color diterapkan ke semua halaman"
                )
            }
            persistDocuments()
        }
    }

    fun movePage(docId: String, fromIndex: Int, toIndex: Int) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val cur = doc.pages
        if (fromIndex !in cur.indices || toIndex !in cur.indices || fromIndex == toIndex) return
        val mutable = cur.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        val now = System.currentTimeMillis()
        _uiState.update { st ->
            st.copy(
                documents = st.documents.map { d ->
                    if (d.id == docId) d.copy(pages = mutable, updatedAtMillis = now) else d
                }.sortedByDescending { it.updatedAtMillis }
            )
        }
        persistDocuments()
    }

    fun deletePage(docId: String, pageId: String) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val target = doc.pages.find { it.id == pageId } ?: return
        runCatching { File(target.sourceFilePath).delete() }
        runCatching { File(target.thumbnailPath).delete() }
        if (cachedPageId == pageId) {
            clearPreviewCache()
        }
        val now = System.currentTimeMillis()
        _uiState.update { st ->
            st.copy(
                documents = st.documents.map { d ->
                    if (d.id == docId) d.copy(pages = d.pages.filterNot { p -> p.id == pageId }, updatedAtMillis = now) else d
                }.sortedByDescending { it.updatedAtMillis },
                screen = if ((st.screen as? Screen.Editor)?.pageId == pageId) Screen.DocumentDetail(docId) else st.screen
            )
        }
        persistDocuments()
    }

    fun openExportDialog(docId: String) {
        val doc = _uiState.value.findDocument(docId) ?: return
        if (doc.pages.isEmpty()) {
            showToast("Tambahkan minimal 1 halaman terlebih dahulu.")
            return
        }
        _uiState.update {
            it.copy(
                exportDialog = ExportDialogState(
                    visible = true,
                    targetDocId = docId,
                    suggestedFileName = doc.title
                )
            )
        }
    }

    fun dismissExportDialog() {
        if (_uiState.value.exportDialog.exporting) return
        _uiState.update { it.copy(exportDialog = ExportDialogState(visible = false)) }
    }

    fun exportPdf(options: PdfExportOptions) {
        val docId = _uiState.value.exportDialog.targetDocId ?: return
        val doc = _uiState.value.findDocument(docId) ?: return
        val pages = doc.pages
        if (pages.isEmpty()) return
        val engine = _uiState.value.engineMode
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
                    PdfIoManager.exportPdf(appContext, pages, options, engineMode = engine) { cur, total ->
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
                val now = System.currentTimeMillis()
                _uiState.update { st ->
                    st.copy(
                        documents = st.documents.map { d ->
                            if (d.id == docId) d.copy(lastExportedPdfName = info.displayName, updatedAtMillis = now) else d
                        }.sortedByDescending { it.updatedAtMillis },
                        exportedPdfs = list,
                        exportDialog = st.exportDialog.copy(exporting = false, result = info)
                    )
                }
                persistDocuments()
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

    fun renameExportedPdf(info: ExportedPdfInfo, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) {
            showToast("Nama file PDF tidak boleh kosong.")
            return
        }
        scope.launch {
            val renamed = withContext(Dispatchers.IO) {
                PdfIoManager.renameExportedPdf(appContext, info, clean)
            }
            if (renamed != null) {
                refreshExportedPdfs()
                showToast("PDF diubah menjadi \"${renamed.displayName}\"")
            } else {
                showToast("Gagal mengubah nama file PDF")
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

    private fun currentEditorPage(): Pair<String, ScannedPage>? {
        val ed = _uiState.value.screen as? Screen.Editor ?: return null
        val page = _uiState.value.findDocument(ed.docId)?.pages?.find { it.id == ed.pageId } ?: return null
        return ed.docId to page
    }

    private fun loadEditorPreview(docId: String, page: ScannedPage, forceReloadSource: Boolean) {
        previewRenderJob?.cancel()
        enhanceFastJob?.cancel()
        enhanceHdJob?.cancel()
        val engine = _uiState.value.engineMode

        previewRenderJob = scope.launch {
            _uiState.update {
                if (it.editor.pageId == page.id) {
                    it.copy(editor = it.editor.copy(isRendering = true, isHdReady = false))
                } else it
            }
            try {
                val rawKey = "${page.id}|rot=${page.rotation90}"
                val geomKey = "$rawKey|crop=${page.cropQuad}|rect=${page.rectifyQuad}|skew=${page.deskewAngle}|eng=$engine"

                val (rawBmp, hdGeom, hdEnhanced) = withContext(Dispatchers.Default) {
                    val needGeom = forceReloadSource ||
                        cachedPageId != page.id ||
                        cachedGeometryKey != geomKey ||
                        cachedEngineMode != engine ||
                        cachedHdGeometry == null

                    if (needGeom) {
                        val fullRaw = AndroidBitmapAdapter.decodeNormalizedBitmap(
                            File(page.sourceFilePath),
                            maxDim = AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        try {
                            val rawRotated = ProcessingEngine.rotate90Bitmap(fullRaw, page.rotation90)
                            val uiRaw = scaleDownIfNeeded(rawRotated, 1600)
                            val hd = ProcessingEngine.processGeometry(
                                source = fullRaw,
                                rotation90 = page.rotation90,
                                cropQuad = page.cropQuad,
                                deskewAngle = page.deskewAngle,
                                mode = engine,
                                maxOutDim = 2200,
                                rectifyQuad = page.rectifyQuad
                            )
                            val fast = scaleDownIfNeeded(hd, 1000)

                            if (rawRotated !== fullRaw && rawRotated !== uiRaw) rawRotated.recycle()
                            cachedRawRotated = uiRaw
                            cachedHdGeometry = hd
                            cachedFastGeometry = fast
                            cachedPageId = page.id
                            cachedRawKey = rawKey
                            cachedGeometryKey = geomKey
                            cachedEngineMode = engine
                        } finally {
                            fullRaw.recycle()
                        }
                    }

                    val rawOut = cachedRawRotated!!
                    val geomOut = cachedHdGeometry!!
                    val enhanced = ProcessingEngine.enhance(geomOut, page.enhanceParams, engine)
                    Triple(rawOut, geomOut, enhanced)
                }

                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                rawRotatedBitmap = rawBmp,
                                originalBitmap = hdGeom,
                                processedBitmap = hdEnhanced,
                                isRendering = false,
                                isHdReady = true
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

    private fun rerenderTwoTierEnhance(docId: String, pageId: String, params: EnhanceParams) {
        val fastGeom = cachedFastGeometry
        val hdGeom = cachedHdGeometry
        val engine = _uiState.value.engineMode
        if (cachedPageId != pageId || fastGeom == null || hdGeom == null) {
            val page = _uiState.value.findDocument(docId)?.pages?.find { it.id == pageId } ?: return
            loadEditorPreview(docId, page, forceReloadSource = true)
            return
        }

        enhanceFastJob?.cancel()
        enhanceHdJob?.cancel()

        enhanceFastJob = scope.launch {
            try {
                val fastBmp = withContext(Dispatchers.Default) {
                    ProcessingEngine.enhance(fastGeom, params, engine)
                }
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == pageId) {
                        st.copy(
                            editor = st.editor.copy(
                                processedBitmap = fastBmp,
                                isRendering = false,
                                isHdReady = false
                            )
                        )
                    } else st
                }
            } catch (_: CancellationException) {
                // Superseded
            }
        }

        enhanceHdJob = scope.launch {
            delay(180)
            try {
                val hdBmp = withContext(Dispatchers.Default) {
                    ProcessingEngine.enhance(hdGeom, params, engine)
                }
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == pageId) {
                        st.copy(
                            editor = st.editor.copy(
                                processedBitmap = hdBmp,
                                isRendering = false,
                                isHdReady = true
                            )
                        )
                    } else st
                }
            } catch (_: CancellationException) {
                // Superseded
            }
        }
    }

    private fun flushThumbnail(docId: String, pageId: String) {
        val page = _uiState.value.findDocument(docId)?.pages?.find { it.id == pageId } ?: return
        val engine = _uiState.value.engineMode
        scope.launch(Dispatchers.Default) {
            runCatching { regenerateThumbnailSync(page, engine) }
            _uiState.update { st ->
                st.copy(
                    documents = st.documents.map { d ->
                        if (d.id == docId) {
                            d.copy(pages = d.pages.map { if (it.id == pageId) it.copy(revision = it.revision + 1) else it })
                        } else d
                    }
                )
            }
        }
    }

    private fun regenerateThumbnailSync(page: ScannedPage, engine: EngineMode) {
        val sourceFile = File(page.sourceFilePath)
        if (!sourceFile.exists()) return
        val decoded = AndroidBitmapAdapter.decodeNormalizedBitmap(sourceFile, maxDim = 900)
        val processed = try {
            ProcessingEngine.processFull(
                source = decoded,
                rotation90 = page.rotation90,
                cropQuad = page.cropQuad,
                deskewAngle = page.deskewAngle,
                enhanceParams = page.enhanceParams,
                mode = engine,
                maxOutDim = 480,
                rectifyQuad = page.rectifyQuad
            )
        } finally {
            decoded.recycle()
        }
        AndroidBitmapAdapter.saveJpeg(processed, File(page.thumbnailPath), quality = 85)
        processed.recycle()
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = max(1, (src.width * ratio).roundToInt())
        val nh = max(1, (src.height * ratio).roundToInt())
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun clearPreviewCache() {
        previewRenderJob?.cancel()
        enhanceFastJob?.cancel()
        enhanceHdJob?.cancel()
        cachedPageId = null
        cachedEngineMode = null
        cachedGeometryKey = null
        cachedRawKey = null
        cachedRawRotated = null
        cachedHdGeometry = null
        cachedFastGeometry = null
    }

    fun dispose() {
        clearPreviewCache()
        scope.cancel()
    }

    companion object {
        fun formatAngle(angle: Float): String {
            val formatted = String.format(Locale.US, "%+.1f°", angle).replace('.', ',')
            return if (abs(angle) < 0.05f) "0,0°" else formatted
        }
    }
}

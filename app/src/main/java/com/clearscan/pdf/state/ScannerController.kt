package com.clearscan.pdf.state

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.clearscan.pdf.engine.CleanParams
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.DocumentAspect
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.EraseStroke
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.PaperCornerSnapper
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.AndroidBitmapAdapter
import com.clearscan.pdf.io.AndroidBitmapAdapter.toImageBuffer
import com.clearscan.pdf.io.DocumentRepository
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfExportOptions
import com.clearscan.pdf.io.PdfIoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
    private var deskewAnimJob: Job? = null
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
        if (cvOk) {
            scope.launch(Dispatchers.IO) {
                val neuralReady = ProcessingEngine.initNeuralDetector(appContext)
                _uiState.update { it.copy(neuralDetectorReady = neuralReady) }
            }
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
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val ed = _uiState.value.screen as? Screen.Editor
        if (ed != null) {
            flushThumbnail(ed.docId, ed.pageId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Home,
                editor = it.editor.copy(compareOriginal = false, deskewAnim = null),
                cropConfirm = CropConfirmState()
            )
        }
    }

    fun navigateBackFromEditor() {
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val ed = _uiState.value.screen as? Screen.Editor
        if (ed != null) {
            flushThumbnail(ed.docId, ed.pageId)
            if (_uiState.value.findDocument(ed.docId) != null) {
                _uiState.update {
                    it.copy(
                        screen = Screen.DocumentDetail(ed.docId),
                        editor = it.editor.copy(compareOriginal = false, deskewAnim = null),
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

    fun openEditor(docId: String, pageId: String, autoAnimateDeskew: Boolean = false) {
        val doc = _uiState.value.findDocument(docId) ?: return
        val page = doc.pages.find { it.id == pageId } ?: return
        deskewAnimJob?.cancel()
        deskewAnimJob = null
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
                    cropDraft = page.cropQuad,
                    deskewAnim = null
                )
            )
        }
        if (autoAnimateDeskew) {
            runAutoDeskewCurrent()
        } else {
            loadEditorPreview(docId, page, forceReloadSource = (cachedPageId != page.id))
        }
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
        autoProcessMode: Boolean = true,
        targetDocId: String? = null
    ) {
        val engine = _uiState.value.engineMode
        scope.launch {
            if (!autoProcessMode) {
                _uiState.update { it.copy(busy = BusyState("Menyimpan foto resolusi maksimal...")) }
            }
            try {
                val resolvedDocId = ensureTargetDocument(targetDocId, defaultDocTitle("Scan"))
                if (!autoProcessMode) {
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
                        if (thumbSmall !== previewBmp && !thumbSmall.isRecycled) thumbSmall.recycle()

                        val p = ScannedPage(
                            sourceFilePath = destFile.absolutePath,
                            thumbnailPath = thumbFile.absolutePath,
                            sourceWidth = rawW,
                            sourceHeight = rawH,
                            cropQuad = quad,
                            documentAspect = DocumentAspect.AUTO_DOCUMENT,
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
                    val existingCount = _uiState.value.findDocument(resolvedDocId)?.pages?.size ?: 0
                    val pageNum = existingCount + 1
                    _uiState.update {
                        it.copy(
                            busy = null,
                            scanProcessing = ScanProcessingState(
                                currentIndex = pageNum,
                                totalCount = pageNum,
                                stageIndex = 1,
                                stageTitle = "Deteksi batas & potong otomatis...",
                                stageDetail = "Menyimpan foto RAW resolusi maksimal",
                                isEnhancedReady = false
                            )
                        )
                    }

                    val (destFile, rawDims) = withContext(Dispatchers.Default) {
                        val dest = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val dims = AndroidBitmapAdapter.preserveRawOrNormalizeToFile(
                            tempFile, dest, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        tempFile.delete()
                        dest to dims
                    }
                    val (rawW, rawH) = rawDims
                    val workBmp = withContext(Dispatchers.Default) {
                        AndroidBitmapAdapter.decodeNormalizedBitmap(destFile, maxDim = 2200)
                    }
                    val uiRawPreview = withContext(Dispatchers.Default) {
                        val s = scaleDownIfNeeded(workBmp, 1200)
                        if (s === workBmp) workBmp.copy(Bitmap.Config.ARGB_8888, false) else s
                    }

                    var cropped: Bitmap? = null
                    var hdGeom: Bitmap? = null
                    try {
                        // Stage 1/4: Auto-detect paper quad & crop
                        val detectedQuad = withContext(Dispatchers.Default) {
                            val det = ProcessingEngine.detectDocumentQuad(workBmp, engine)
                            when {
                                !det.isFull() -> det
                                initialLiveQuad != null && !initialLiveQuad.isFull() -> initialLiveQuad
                                else -> ProcessingEngine.detectResidualBorderCrop(workBmp)
                            }
                        }

                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = pageNum,
                                    stageIndex = 1,
                                    stageTitle = "Deteksi batas & potong otomatis...",
                                    stageDetail = if (!detectedQuad.isFull()) "4 sudut kertas ditemukan • Menyesuaikan rasio A4" else "Batas penuh • Menyesuaikan rasio A4",
                                    previewBitmap = uiRawPreview,
                                    detectedCropQuad = detectedQuad,
                                    isEnhancedReady = false
                                )
                            )
                        }
                        delay(300L)

                        var finalRot = 0
                        var finalQuad = detectedQuad
                        cropped = withContext(Dispatchers.Default) {
                            ProcessingEngine.processGeometry(
                                source = workBmp,
                                rotation90 = 0,
                                cropQuad = detectedQuad,
                                deskewAngle = 0f,
                                mode = engine,
                                maxOutDim = 2000,
                                documentAspect = DocumentAspect.AUTO_DOCUMENT
                            )
                        }

                        // Stage 2/4: On-device Neural Text Detection + auto cardinal rotation + structural rectifier
                        var textRes = withContext(Dispatchers.Default) {
                            ProcessingEngine.detectTextAi(cropped!!)
                        }
                        val autoRot = textRes?.suggestedRotation90 ?: 0
                        if (autoRot != 0) {
                            finalRot = autoRot
                            finalQuad = detectedQuad.rotated90Cw(autoRot)
                            val prevCropped = cropped
                            cropped = withContext(Dispatchers.Default) {
                                ProcessingEngine.processGeometry(
                                    source = workBmp,
                                    rotation90 = finalRot,
                                    cropQuad = finalQuad,
                                    deskewAngle = 0f,
                                    mode = engine,
                                    maxOutDim = 2000,
                                    documentAspect = DocumentAspect.AUTO_DOCUMENT
                                )
                            }
                            if (prevCropped !== cropped && prevCropped !== workBmp && !prevCropped.isRecycled) {
                                prevCropped.recycle()
                            }
                            textRes = withContext(Dispatchers.Default) {
                                ProcessingEngine.detectTextAi(cropped!!)
                            } ?: textRes
                        }

                        val croppedUiPreview = withContext(Dispatchers.Default) {
                            val s = scaleDownIfNeeded(cropped!!, 1200)
                            if (s === cropped) cropped!!.copy(Bitmap.Config.ARGB_8888, false) else s
                        }
                        val rect = withContext(Dispatchers.Default) {
                            ProcessingEngine.analyzeRectification(cropped!!, textRes)
                        }
                        val lineCount = textRes?.lines?.size ?: rect.textLineCount
                        val wordCount = textRes?.wordCount ?: rect.detectedWordCount

                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = pageNum,
                                    stageIndex = 2,
                                    stageTitle = "Pendeteksian teks AI & struktur...",
                                    stageDetail = if (lineCount > 0) {
                                        "${rect.ocrEngineTag} • $lineCount baris • ${rect.summary}"
                                    } else {
                                        "${rect.ocrEngineTag} • ${rect.summary}"
                                    },
                                    previewBitmap = croppedUiPreview,
                                    detectedTextBoxes = rect.textBoxes,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    detectedWordCount = wordCount,
                                    detectedLineCount = lineCount,
                                    isEnhancedReady = false
                                )
                            )
                        }
                        delay(480L)

                        // Stage 3/4: Smart text-aware color classification, full HD warp & enhance
                        val preset = withContext(Dispatchers.Default) {
                            ProcessingEngine.chooseRecommendedPreset(cropped!!, textRes)
                        }
                        val params = preset.defaultParams()
                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = pageNum,
                                    stageIndex = 3,
                                    stageTitle = "Rata cetak & pemrosesan warna AI HD...",
                                    stageDetail = "${preset.label} • ${rect.summary}",
                                    previewBitmap = croppedUiPreview,
                                    detectedTextBoxes = rect.textBoxes,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    detectedWordCount = wordCount,
                                    detectedLineCount = lineCount,
                                    activePresetLabel = preset.label,
                                    isEnhancedReady = false
                                )
                            )
                        }

                        val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                        val (enhancedBmp, finalTextRes) = withContext(Dispatchers.Default) {
                            hdGeom = ProcessingEngine.processGeometry(
                                source = workBmp,
                                rotation90 = finalRot,
                                cropQuad = finalQuad,
                                deskewAngle = rect.deskewAngleDeg,
                                mode = engine,
                                maxOutDim = 2200,
                                rectifyQuad = rect.rectifyQuad,
                                documentAspect = DocumentAspect.AUTO_DOCUMENT
                            )
                            val postText = if (rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.5f) {
                                ProcessingEngine.detectTextAi(hdGeom!!) ?: textRes
                            } else {
                                textRes
                            }
                            val enhanced = ProcessingEngine.enhanceAndClean(
                                hdGeom!!, params, CleanParams(), engine
                            )
                            val thumbSmall = scaleDownIfNeeded(enhanced, 480)
                            AndroidBitmapAdapter.saveJpeg(thumbSmall, thumbFile, quality = 85)
                            if (thumbSmall !== enhanced && !thumbSmall.isRecycled) thumbSmall.recycle()
                            enhanced to postText
                        }

                        val finalLines = finalTextRes?.lines.orEmpty().take(150)
                        val finalWordCount = finalTextRes?.wordCount ?: 0
                        val finalText = finalTextRes?.fullText.orEmpty()

                        val page = ScannedPage(
                            sourceFilePath = destFile.absolutePath,
                            thumbnailPath = thumbFile.absolutePath,
                            sourceWidth = rawW,
                            sourceHeight = rawH,
                            rotation90 = finalRot,
                            cropQuad = finalQuad,
                            rectifyQuad = rect.rectifyQuad,
                            documentAspect = DocumentAspect.AUTO_DOCUMENT,
                            autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                            deskewAngle = rect.deskewAngleDeg,
                            detectedDeskewAngle = rect.deskewAngleDeg,
                            detectedDeskewConfidence = rect.confidence,
                            deskewSummary = rect.summary,
                            enhanceParams = params,
                            extractedText = finalText,
                            ocrWordCount = finalWordCount,
                            ocrLines = finalLines
                        )
                        appendPagesToDocument(resolvedDocId, listOf(page))

                        _uiState.update { st ->
                            val nextScreen = if (st.screen is Screen.Camera && st.screen.targetDocId == null) {
                                Screen.Camera(resolvedDocId)
                            } else st.screen
                            st.copy(
                                screen = nextScreen,
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = pageNum,
                                    stageIndex = 4,
                                    stageTitle = "Halaman #$pageNum Selesai • HD Siap",
                                    stageDetail = buildString {
                                        append(preset.label)
                                        if (finalWordCount > 0) append(" • $finalWordCount kata terdeteksi")
                                        if (rect.deskewSummaryOrEmpty().isNotEmpty()) append(" • ${rect.summary}")
                                    },
                                    previewBitmap = enhancedBmp,
                                    detectedWordCount = finalWordCount,
                                    detectedLineCount = finalLines.size,
                                    activePresetLabel = preset.label,
                                    isEnhancedReady = true
                                )
                            )
                        }
                        delay(850L)

                        _uiState.update { st ->
                            st.copy(
                                scanProcessing = null,
                                toastMessage = "Hal #$pageNum siap (${preset.label}) — lanjut scan berikutnya"
                            )
                        }
                    } finally {
                        if (hdGeom != null && hdGeom !== workBmp && !hdGeom!!.isRecycled) hdGeom!!.recycle()
                        if (cropped != null && cropped !== workBmp && !cropped!!.isRecycled) cropped!!.recycle()
                        if (!workBmp.isRecycled) workBmp.recycle()
                    }
                }
            } catch (e: Exception) {
                tempFile.delete()
                _uiState.update {
                    it.copy(
                        busy = null,
                        scanProcessing = null,
                        toastMessage = "Gagal memproses foto: ${e.message}"
                    )
                }
            }
        }
    }

    private fun com.clearscan.pdf.engine.RectificationResult.deskewSummaryOrEmpty(): String = summary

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
            _uiState.update { it.copy(busy = BusyState("Menyiapkan potongan ${engine.label}...")) }
            try {
                val updated = withContext(Dispatchers.Default) {
                    val srcBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(
                        File(page.sourceFilePath), AndroidBitmapAdapter.MAX_RAW_DIM
                    )
                    val cropped = try {
                        ProcessingEngine.processGeometry(
                            srcBmp, rot, quad, 0f, engine, maxOutDim = 1400,
                            documentAspect = DocumentAspect.AUTO_DOCUMENT
                        )
                    } finally {
                        if (!srcBmp.isRecycled) srcBmp.recycle()
                    }
                    try {
                        val textRes = ProcessingEngine.detectTextAi(cropped)
                        val preset = ProcessingEngine.chooseRecommendedPreset(cropped, textRes)
                        val next = page.copy(
                            rotation90 = rot,
                            cropQuad = quad,
                            rectifyQuad = null,
                            documentAspect = DocumentAspect.AUTO_DOCUMENT,
                            autoDeskewEnabled = true,
                            deskewAngle = 0f,
                            detectedDeskewAngle = 0f,
                            detectedDeskewConfidence = 0f,
                            deskewSummary = "Menyiapkan Rata Cetak...",
                            enhanceParams = preset.defaultParams(),
                            cleanParams = page.cleanParams.copy(eraseStrokes = emptyList()),
                            extractedText = textRes?.fullText.orEmpty(),
                            ocrWordCount = textRes?.wordCount ?: 0,
                            ocrLines = textRes?.lines.orEmpty().take(150),
                            revision = page.revision + 1
                        )
                        regenerateThumbnailSync(next, engine)
                        next
                    } finally {
                        if (!cropped.isRecycled) cropped.recycle()
                    }
                }
                updatePageInDocument(docId, updated)
                _uiState.update { st -> st.copy(busy = null, cropConfirm = CropConfirmState()) }
                openEditor(docId, updated.id, autoAnimateDeskew = true)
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
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
                val resolvedDocId = ensureTargetDocument(targetDocId, defaultDocTitle("Scan"))
                for ((i, uri) in uris.withIndex()) {
                    val pageNum = i + 1
                    val total = uris.size
                    _uiState.update {
                        it.copy(
                            busy = null,
                            scanProcessing = ScanProcessingState(
                                currentIndex = pageNum,
                                totalCount = total,
                                stageIndex = 1,
                                stageTitle = "Memuat hasil scan...",
                                stageDetail = "Menyimpan gambar resolusi maksimal",
                                previewBitmap = it.scanProcessing?.previewBitmap,
                                isEnhancedReady = false
                            )
                        )
                    }

                    val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                    val (rawW, rawH) = withContext(Dispatchers.Default) {
                        AndroidBitmapAdapter.preserveRawOrNormalizeUri(
                            appContext, uri, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                    }

                    val workBmp = withContext(Dispatchers.Default) {
                        AndroidBitmapAdapter.decodeNormalizedBitmap(destFile, maxDim = 2200)
                    }

                    // Keep a dedicated UI preview copy separate from workBmp so Compose never draws a recycled bitmap.
                    val uiRawPreview = withContext(Dispatchers.Default) {
                        val s = scaleDownIfNeeded(workBmp, 1200)
                        if (s === workBmp) workBmp.copy(Bitmap.Config.ARGB_8888, false) else s
                    }

                    var cropped: Bitmap? = null
                    var hdGeom: Bitmap? = null
                    try {
                        val trimQuad = withContext(Dispatchers.Default) {
                            ProcessingEngine.detectResidualBorderCrop(workBmp)
                        }
                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = total,
                                    stageIndex = 1,
                                    stageTitle = "Memotong tepi & proporsi dokumen...",
                                    stageDetail = "Menghapus pinggiran meja & menyesuaikan rasio A4",
                                    previewBitmap = uiRawPreview,
                                    detectedCropQuad = if (!trimQuad.isFull()) trimQuad else null,
                                    isEnhancedReady = false
                                )
                            )
                        }
                        delay(260L)

                        var finalRot = 0
                        var finalQuad = trimQuad
                        cropped = withContext(Dispatchers.Default) {
                            ProcessingEngine.processGeometry(
                                source = workBmp,
                                rotation90 = 0,
                                cropQuad = trimQuad,
                                deskewAngle = 0f,
                                mode = engine,
                                maxOutDim = 2000,
                                documentAspect = DocumentAspect.AUTO_DOCUMENT
                            )
                        }

                        var textRes = withContext(Dispatchers.Default) {
                            ProcessingEngine.detectTextAi(cropped!!)
                        }
                        val autoRot = textRes?.suggestedRotation90 ?: 0
                        if (autoRot != 0) {
                            finalRot = autoRot
                            finalQuad = trimQuad.rotated90Cw(autoRot)
                            val prevCropped = cropped
                            cropped = withContext(Dispatchers.Default) {
                                ProcessingEngine.processGeometry(
                                    source = workBmp,
                                    rotation90 = finalRot,
                                    cropQuad = finalQuad,
                                    deskewAngle = 0f,
                                    mode = engine,
                                    maxOutDim = 2000,
                                    documentAspect = DocumentAspect.AUTO_DOCUMENT
                                )
                            }
                            if (prevCropped !== cropped && prevCropped !== workBmp && !prevCropped.isRecycled) {
                                prevCropped.recycle()
                            }
                            textRes = withContext(Dispatchers.Default) {
                                ProcessingEngine.detectTextAi(cropped!!)
                            } ?: textRes
                        }

                        val croppedUiPreview = withContext(Dispatchers.Default) {
                            val s = scaleDownIfNeeded(cropped!!, 1200)
                            if (s === cropped) cropped!!.copy(Bitmap.Config.ARGB_8888, false) else s
                        }
                        val rect = withContext(Dispatchers.Default) {
                            ProcessingEngine.analyzeRectification(cropped!!, textRes)
                        }
                        val lineCount = textRes?.lines?.size ?: rect.textLineCount
                        val wordCount = textRes?.wordCount ?: rect.detectedWordCount

                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = total,
                                    stageIndex = 2,
                                    stageTitle = "Pendeteksian teks AI & struktur...",
                                    stageDetail = if (lineCount > 0) {
                                        "${rect.ocrEngineTag} • $lineCount baris • ${rect.summary}"
                                    } else {
                                        "${rect.ocrEngineTag} • ${rect.summary}"
                                    },
                                    previewBitmap = croppedUiPreview,
                                    detectedTextBoxes = rect.textBoxes,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    detectedWordCount = wordCount,
                                    detectedLineCount = lineCount,
                                    isEnhancedReady = false
                                )
                            )
                        }
                        delay(420L)

                        val preset = withContext(Dispatchers.Default) {
                            ProcessingEngine.chooseRecommendedPreset(cropped!!, textRes)
                        }
                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = total,
                                    stageIndex = 3,
                                    stageTitle = "Meratakan & meningkatkan AI HD...",
                                    stageDetail = "${preset.label} • ${rect.summary}",
                                    previewBitmap = croppedUiPreview,
                                    detectedTextBoxes = rect.textBoxes,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    detectedWordCount = wordCount,
                                    detectedLineCount = lineCount,
                                    activePresetLabel = preset.label,
                                    isEnhancedReady = false
                                )
                            )
                        }

                        val params = preset.defaultParams()
                        val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                        val (enhancedBmp, finalTextRes) = withContext(Dispatchers.Default) {
                            hdGeom = ProcessingEngine.processGeometry(
                                source = workBmp,
                                rotation90 = finalRot,
                                cropQuad = finalQuad,
                                deskewAngle = rect.deskewAngleDeg,
                                mode = engine,
                                maxOutDim = 2200,
                                rectifyQuad = rect.rectifyQuad,
                                documentAspect = DocumentAspect.AUTO_DOCUMENT
                            )
                            val postText = if (rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.5f) {
                                ProcessingEngine.detectTextAi(hdGeom!!) ?: textRes
                            } else {
                                textRes
                            }
                            val enhanced = ProcessingEngine.enhanceAndClean(
                                hdGeom!!, params, CleanParams(), engine
                            )
                            val thumbSmall = scaleDownIfNeeded(enhanced, 480)
                            AndroidBitmapAdapter.saveJpeg(thumbSmall, thumbFile, quality = 85)
                            if (thumbSmall !== enhanced && !thumbSmall.isRecycled) {
                                thumbSmall.recycle()
                            }
                            enhanced to postText
                        }

                        val finalLines = finalTextRes?.lines.orEmpty().take(150)
                        val finalWordCount = finalTextRes?.wordCount ?: 0
                        val finalText = finalTextRes?.fullText.orEmpty()

                        val page = ScannedPage(
                            sourceFilePath = destFile.absolutePath,
                            thumbnailPath = thumbFile.absolutePath,
                            sourceWidth = rawW,
                            sourceHeight = rawH,
                            rotation90 = finalRot,
                            cropQuad = finalQuad,
                            rectifyQuad = rect.rectifyQuad,
                            documentAspect = DocumentAspect.AUTO_DOCUMENT,
                            autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                            deskewAngle = rect.deskewAngleDeg,
                            detectedDeskewAngle = rect.deskewAngleDeg,
                            detectedDeskewConfidence = rect.confidence,
                            deskewSummary = rect.summary,
                            enhanceParams = params,
                            extractedText = finalText,
                            ocrWordCount = finalWordCount,
                            ocrLines = finalLines
                        )
                        imported.add(page)

                        _uiState.update {
                            it.copy(
                                scanProcessing = ScanProcessingState(
                                    currentIndex = pageNum,
                                    totalCount = total,
                                    stageIndex = 4,
                                    stageTitle = "Halaman siap kualitas maksimal",
                                    stageDetail = buildString {
                                        append(preset.label)
                                        if (finalWordCount > 0) append(" • $finalWordCount kata")
                                        append(" • ${DocumentAspect.AUTO_DOCUMENT.label}")
                                    },
                                    previewBitmap = enhancedBmp,
                                    detectedWordCount = finalWordCount,
                                    detectedLineCount = finalLines.size,
                                    activePresetLabel = preset.label,
                                    isEnhancedReady = true
                                )
                            )
                        }
                        delay(650L)
                    } finally {
                        if (hdGeom != null && hdGeom !== workBmp && !hdGeom!!.isRecycled) {
                            hdGeom!!.recycle()
                        }
                        if (cropped != null && cropped !== workBmp && !cropped!!.isRecycled) {
                            cropped!!.recycle()
                        }
                        if (!workBmp.isRecycled) {
                            workBmp.recycle()
                        }
                    }
                }

                appendPagesToDocument(resolvedDocId, imported)
                _uiState.update {
                    it.copy(
                        busy = null,
                        scanProcessing = null,
                        toastMessage = "${imported.size} halaman selesai diproses HD"
                    )
                }
                openEditor(resolvedDocId, imported.first().id, autoAnimateDeskew = false)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        busy = null,
                        scanProcessing = null,
                        toastMessage = "Gagal memproses hasil scan: ${e.message}"
                    )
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

            val croppedInitial = ProcessingEngine.processGeometry(
                workBmp, 0, cropQuad, 0f, engine, maxOutDim = 1800,
                documentAspect = DocumentAspect.AUTO_DOCUMENT
            )
            var cropped = croppedInitial
            try {
                var finalRot = 0
                var finalQuad = cropQuad
                var textRes = ProcessingEngine.detectTextAi(cropped)
                val autoRot = textRes?.suggestedRotation90 ?: 0
                if (autoRot != 0) {
                    finalRot = autoRot
                    finalQuad = cropQuad.rotated90Cw(autoRot)
                    val prev = cropped
                    cropped = ProcessingEngine.processGeometry(
                        workBmp, finalRot, finalQuad, 0f, engine, maxOutDim = 1800,
                        documentAspect = DocumentAspect.AUTO_DOCUMENT
                    )
                    if (prev !== cropped && prev !== workBmp && !prev.isRecycled) prev.recycle()
                    textRes = ProcessingEngine.detectTextAi(cropped) ?: textRes
                }
                val rect = ProcessingEngine.analyzeRectification(cropped, textRes)
                val preset = ProcessingEngine.chooseRecommendedPreset(cropped, textRes)
                val params = preset.defaultParams()

                val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                val smallSrc = scaleDownIfNeeded(workBmp, 520)
                val thumbBmp = try {
                    ProcessingEngine.processFull(
                        source = smallSrc,
                        rotation90 = finalRot,
                        cropQuad = finalQuad,
                        deskewAngle = rect.deskewAngleDeg,
                        enhanceParams = params,
                        mode = engine,
                        maxOutDim = 480,
                        rectifyQuad = rect.rectifyQuad,
                        documentAspect = DocumentAspect.AUTO_DOCUMENT
                    )
                } finally {
                    if (smallSrc !== workBmp && !smallSrc.isRecycled) smallSrc.recycle()
                }
                AndroidBitmapAdapter.saveJpeg(thumbBmp, thumbFile, quality = 85)
                if (!thumbBmp.isRecycled) thumbBmp.recycle()

                ScannedPage(
                    sourceFilePath = sourceFile.absolutePath,
                    thumbnailPath = thumbFile.absolutePath,
                    sourceWidth = rawW,
                    sourceHeight = rawH,
                    rotation90 = finalRot,
                    cropQuad = finalQuad,
                    rectifyQuad = rect.rectifyQuad,
                    documentAspect = DocumentAspect.AUTO_DOCUMENT,
                    autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                    deskewAngle = rect.deskewAngleDeg,
                    detectedDeskewAngle = rect.deskewAngleDeg,
                    detectedDeskewConfidence = rect.confidence,
                    deskewSummary = rect.summary,
                    enhanceParams = params,
                    extractedText = textRes?.fullText.orEmpty(),
                    ocrWordCount = textRes?.wordCount ?: 0,
                    ocrLines = textRes?.lines.orEmpty().take(150)
                )
            } finally {
                if (cropped !== workBmp && !cropped.isRecycled) cropped.recycle()
            }
        } finally {
            workBmp.recycle()
        }
    }

    fun applyPreset(preset: FilterPreset) {
        val (docId, page) = currentEditorPage() ?: return
        val newParams = preset.defaultParams()
        updatePageInDocument(docId, page.copy(enhanceParams = newParams, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, newParams, page.cleanParams)
    }

    fun updateEnhanceParams(params: EnhanceParams) {
        val (docId, page) = currentEditorPage() ?: return
        updatePageInDocument(docId, page.copy(enhanceParams = params, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, params, page.cleanParams)
    }

    fun resetCurrentEnhanceParams() {
        val (_, page) = currentEditorPage() ?: return
        updateEnhanceParams(page.enhanceParams.preset.defaultParams())
    }

    fun setAutoCleanBlackMarks(enabled: Boolean) {
        val (docId, page) = currentEditorPage() ?: return
        val nextClean = page.cleanParams.copy(autoRemoveBlackMarks = enabled)
        updatePageInDocument(docId, page.copy(cleanParams = nextClean, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, page.enhanceParams, nextClean)
    }

    fun setAutoCleanStrength(strength: Float) {
        val (docId, page) = currentEditorPage() ?: return
        val nextClean = page.cleanParams.copy(autoStrength = strength.coerceIn(0.25f, 1.0f))
        updatePageInDocument(docId, page.copy(cleanParams = nextClean, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, page.enhanceParams, nextClean)
    }

    fun addEraseStroke(stroke: EraseStroke) {
        if (stroke.points.isEmpty()) return
        val (docId, page) = currentEditorPage() ?: return
        val nextClean = page.cleanParams.copy(eraseStrokes = page.cleanParams.eraseStrokes + stroke)
        updatePageInDocument(docId, page.copy(cleanParams = nextClean, revision = page.revision + 1))

        val curBmp = _uiState.value.editor.processedBitmap
        if (curBmp != null && !curBmp.isRecycled && _uiState.value.editor.pageId == page.id) {
            enhanceFastJob?.cancel()
            enhanceHdJob?.cancel()
            scope.launch {
                val stamped = withContext(Dispatchers.Default) {
                    ProcessingEngine.stampSingleStroke(curBmp, stroke)
                }
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(editor = st.editor.copy(processedBitmap = stamped, isRendering = false))
                    } else st
                }
            }
        } else {
            rerenderTwoTierEnhance(docId, page.id, page.enhanceParams, nextClean)
        }
    }

    fun undoEraseStroke() {
        val (docId, page) = currentEditorPage() ?: return
        if (page.cleanParams.eraseStrokes.isEmpty()) return
        val nextClean = page.cleanParams.copy(eraseStrokes = page.cleanParams.eraseStrokes.dropLast(1))
        updatePageInDocument(docId, page.copy(cleanParams = nextClean, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, page.enhanceParams, nextClean)
    }

    fun clearEraseStrokes() {
        val (docId, page) = currentEditorPage() ?: return
        if (page.cleanParams.eraseStrokes.isEmpty()) return
        val nextClean = page.cleanParams.copy(eraseStrokes = emptyList())
        updatePageInDocument(docId, page.copy(cleanParams = nextClean, revision = page.revision + 1))
        rerenderTwoTierEnhance(docId, page.id, page.enhanceParams, nextClean)
        showToast("Coretan kuas dihapus")
    }

    fun runAutoDeskewCurrent() {
        if (_uiState.value.editor.deskewAnim != null) return
        val (docId, page) = currentEditorPage() ?: return
        val engine = _uiState.value.engineMode
        previewRenderJob?.cancel()
        enhanceFastJob?.cancel()
        enhanceHdJob?.cancel()
        deskewAnimJob?.cancel()

        deskewAnimJob = scope.launch {
            try {
                // Phase 1: Decode pre-deskew crop and start scanning sweep
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                isRendering = false,
                                compareOriginal = false,
                                deskewAnim = DeskewAnimationState(
                                    phase = DeskewAnimPhase.SCANNING,
                                    statusText = "1/3 Memindai baris huruf & garis kolom...",
                                    detailText = "Menganalisis awal–akhir huruf & batas tabel",
                                    beforeBitmap = st.editor.processedBitmap
                                )
                            )
                        )
                    } else st
                }

                val tScanStart = System.currentTimeMillis()
                val rawScanData = withContext(Dispatchers.Default) {
                    val fullRaw = AndroidBitmapAdapter.decodeNormalizedBitmap(
                        File(page.sourceFilePath), AndroidBitmapAdapter.MAX_RAW_DIM
                    )
                    try {
                        val rawRotated = ProcessingEngine.rotate90Bitmap(fullRaw, page.rotation90)
                        val uiRaw = makeSafeUiRaw(rawRotated, fullRaw, 1600)
                        if (rawRotated !== fullRaw && rawRotated !== uiRaw && !rawRotated.isRecycled) rawRotated.recycle()

                        val preCrop = ProcessingEngine.processGeometry(
                            source = fullRaw,
                            rotation90 = page.rotation90,
                            cropQuad = page.cropQuad,
                            deskewAngle = 0f,
                            mode = engine,
                            maxOutDim = 1600,
                            rectifyQuad = null,
                            documentAspect = page.documentAspect
                        )
                        val beforeBmp = ProcessingEngine.enhanceAndClean(
                            preCrop, page.enhanceParams, page.cleanParams, engine
                        )
                        Triple(uiRaw, preCrop, beforeBmp)
                    } finally {
                        if (!fullRaw.isRecycled) fullRaw.recycle()
                    }
                }
                val (uiRaw, preCrop, beforeBmp) = rawScanData

                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                rawRotatedBitmap = uiRaw,
                                processedBitmap = st.editor.processedBitmap ?: beforeBmp,
                                originalBitmap = st.editor.originalBitmap ?: preCrop,
                                deskewAnim = DeskewAnimationState(
                                    phase = DeskewAnimPhase.SCANNING,
                                    statusText = "1/3 Memindai baris huruf & garis kolom...",
                                    detailText = "Menganalisis awal–akhir huruf & batas tabel",
                                    beforeBitmap = beforeBmp
                                )
                            )
                        )
                    } else st
                }

                val (textRes, rect) = withContext(Dispatchers.Default) {
                    val tr = ProcessingEngine.detectTextAi(preCrop)
                    val r = ProcessingEngine.analyzeRectification(preCrop, tr)
                    tr to r
                }
                val elapsed1 = System.currentTimeMillis() - tScanStart
                if (elapsed1 < 720L) delay(720L - elapsed1)

                // Phase 2: Reveal detected character baselines & column guides while computing HD warp concurrently
                val tGuideStart = System.currentTimeMillis()
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                deskewAnim = DeskewAnimationState(
                                    phase = DeskewAnimPhase.GUIDES_DETECTED,
                                    statusText = "2/3 Garis teks & kolom terdeteksi",
                                    detailText = if ((textRes?.wordCount ?: 0) > 0) {
                                        "${rect.ocrEngineTag} (${textRes?.wordCount} kata) • ${rect.summary}"
                                    } else rect.summary,
                                    beforeBitmap = beforeBmp,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    targetAngleDeg = rect.deskewAngleDeg,
                                    is2DRectify = rect.rectifyQuad != null
                                )
                            )
                        )
                    } else st
                }

                val hdWarpDeferred = async(Dispatchers.Default) {
                    val fullRaw = AndroidBitmapAdapter.decodeNormalizedBitmap(
                        File(page.sourceFilePath), AndroidBitmapAdapter.MAX_RAW_DIM
                    )
                    try {
                        val hdGeom = ProcessingEngine.processGeometry(
                            source = fullRaw,
                            rotation90 = page.rotation90,
                            cropQuad = page.cropQuad,
                            deskewAngle = rect.deskewAngleDeg,
                            mode = engine,
                            maxOutDim = 2400,
                            rectifyQuad = rect.rectifyQuad,
                            documentAspect = page.documentAspect
                        )
                        val fastGeom = scaleDownIfNeeded(hdGeom, 1000)
                        val finalTr = if (rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.5f) {
                            ProcessingEngine.detectTextAi(hdGeom) ?: textRes
                        } else {
                            textRes
                        }
                        val afterBmp = ProcessingEngine.enhanceAndClean(
                            hdGeom, page.enhanceParams, page.cleanParams, engine
                        )
                        listOf(hdGeom, fastGeom, afterBmp) to finalTr
                    } finally {
                        if (!fullRaw.isRecycled) fullRaw.recycle()
                    }
                }

                val (bmps, finalTr) = hdWarpDeferred.await()
                val hdGeom = bmps[0]
                val fastGeom = bmps[1]
                val afterBmp = bmps[2]
                val elapsed2 = System.currentTimeMillis() - tGuideStart
                if (elapsed2 < 880L) delay(880L - elapsed2)

                // Persist updated page & refresh two-tier geometry cache
                val updated = page.copy(
                    rectifyQuad = rect.rectifyQuad,
                    autoDeskewEnabled = rect.rectifyQuad != null || abs(rect.deskewAngleDeg) >= 0.1f,
                    deskewAngle = rect.deskewAngleDeg,
                    detectedDeskewAngle = rect.deskewAngleDeg,
                    detectedDeskewConfidence = rect.confidence,
                    deskewSummary = rect.summary,
                    extractedText = finalTr?.fullText ?: page.extractedText,
                    ocrWordCount = finalTr?.wordCount ?: page.ocrWordCount,
                    ocrLines = finalTr?.lines?.take(150) ?: page.ocrLines,
                    revision = page.revision + 1
                )
                val rawKey = "${updated.id}|rot=${updated.rotation90}"
                val geomKey = "$rawKey|crop=${updated.cropQuad}|rect=${updated.rectifyQuad}|skew=${updated.deskewAngle}|asp=${updated.documentAspect.name}|eng=$engine"
                cachedRawRotated = uiRaw
                cachedHdGeometry = hdGeom
                cachedFastGeometry = fastGeom
                cachedPageId = updated.id
                cachedRawKey = rawKey
                cachedGeometryKey = geomKey
                cachedEngineMode = engine

                updatePageInDocument(docId, updated)

                // Phase 3: Smoothly align beforeBitmap -> afterBitmap
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                rawRotatedBitmap = uiRaw,
                                originalBitmap = hdGeom,
                                processedBitmap = afterBmp,
                                isRendering = false,
                                isHdReady = true,
                                deskewAnim = DeskewAnimationState(
                                    phase = DeskewAnimPhase.ALIGNING,
                                    statusText = "3/3 Menyejajarkan ke bidang rata cetak...",
                                    detailText = if (rect.rectifyQuad != null) {
                                        "Koreksi perspektif 2D (tanpa potong teks)"
                                    } else {
                                        "Meluruskan sudut ${formatAngle(rect.deskewAngleDeg)}"
                                    },
                                    beforeBitmap = beforeBmp,
                                    afterBitmap = afterBmp,
                                    horizontalGuides = rect.horizontalGuides,
                                    verticalGuides = rect.verticalGuides,
                                    targetAngleDeg = rect.deskewAngleDeg,
                                    is2DRectify = rect.rectifyQuad != null
                                )
                            )
                        )
                    } else st
                }
                delay(820L)

                // Phase 4: Completed confirmation pulse
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(
                            editor = st.editor.copy(
                                deskewAnim = st.editor.deskewAnim?.copy(
                                    phase = DeskewAnimPhase.COMPLETED,
                                    statusText = "Rata Cetak Selesai",
                                    detailText = rect.summary
                                )
                            )
                        )
                    } else st
                }
                delay(650L)

                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == page.id) {
                        st.copy(editor = st.editor.copy(deskewAnim = null))
                    } else st
                }
                showToast(rect.summary)
            } catch (_: CancellationException) {
                // Superseded by navigation or another edit
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        editor = it.editor.copy(isRendering = false, deskewAnim = null),
                        toastMessage = "Gagal Rata Cetak: ${e.message}"
                    )
                }
            } finally {
                deskewAnimJob = null
            }
        }
    }

    fun runOcrOnCurrentEditorPage(forceRefresh: Boolean = false, onDone: (String) -> Unit) {
        val (docId, page) = currentEditorPage() ?: run {
            onDone("")
            return
        }
        if (!forceRefresh && page.extractedText.isNotBlank()) {
            onDone(page.extractedText)
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.Default) {
                val src = _uiState.value.editor.originalBitmap?.takeUnless { it.isRecycled }
                    ?: _uiState.value.editor.processedBitmap?.takeUnless { it.isRecycled }
                if (src != null) {
                    ProcessingEngine.detectTextAi(src)
                } else {
                    val raw = AndroidBitmapAdapter.decodeNormalizedBitmap(
                        File(page.sourceFilePath), maxDim = 2000
                    )
                    try {
                        val geom = ProcessingEngine.processGeometry(
                            raw, page.rotation90, page.cropQuad, page.deskewAngle,
                            _uiState.value.engineMode, maxOutDim = 2000,
                            rectifyQuad = page.rectifyQuad, documentAspect = page.documentAspect
                        )
                        try {
                            ProcessingEngine.detectTextAi(geom)
                        } finally {
                            if (geom !== raw && !geom.isRecycled) geom.recycle()
                        }
                    } finally {
                        if (!raw.isRecycled) raw.recycle()
                    }
                }
            }
            val text = res?.fullText.orEmpty()
            if (res != null) {
                val updated = page.copy(
                    extractedText = text,
                    ocrWordCount = res.wordCount,
                    ocrLines = res.lines.take(150),
                    revision = page.revision + 1
                )
                updatePageInDocument(docId, updated)
            }
            if (text.isNotBlank()) {
                showToast("${res?.wordCount ?: 0} kata terdeteksi")
            }
            onDone(text)
        }
    }

    fun resetRectify2D() {
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val (docId, page) = currentEditorPage() ?: return
        val updated = page.copy(
            rectifyQuad = null,
            deskewAngle = 0f,
            autoDeskewEnabled = false,
            deskewSummary = "Manual",
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(deskewAnim = null)) }
        loadEditorPreview(docId, updated, forceReloadSource = false)
        showToast("Rata 2D direset")
    }

    fun setDocumentAspect(aspect: DocumentAspect) {
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val (docId, page) = currentEditorPage() ?: return
        if (page.documentAspect == aspect) return
        val updated = page.copy(
            documentAspect = aspect,
            rectifyQuad = null,
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(deskewAnim = null)) }
        loadEditorPreview(docId, updated, forceReloadSource = false)
        showToast("Proporsi: ${aspect.label}")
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
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val (docId, page) = currentEditorPage() ?: return
        val nextRot = ((page.rotation90 + deltaDeg) % 360 + 360) % 360
        val updated = page.copy(
            rotation90 = nextRot,
            cropQuad = CropQuad.FULL,
            rectifyQuad = null,
            deskewAngle = 0f,
            deskewSummary = "",
            cleanParams = page.cleanParams.copy(eraseStrokes = emptyList()),
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = CropQuad.FULL, deskewAnim = null)) }
        loadEditorPreview(docId, updated, forceReloadSource = false)
    }

    fun updateCropDraft(quad: CropQuad) {
        _uiState.update { it.copy(editor = it.editor.copy(cropDraft = quad.clamped())) }
    }

    fun snapCropDraftWithMagnet() {
        val currentDraft = _uiState.value.editor.cropDraft
        val engine = _uiState.value.engineMode
        val raw = cachedRawRotated
        val (_, page) = currentEditorPage() ?: return

        scope.launch {
            val (snapped, lockedCount) = withContext(Dispatchers.Default) {
                val ownsBmp: Boolean
                val bmp = if (raw != null && !raw.isRecycled) {
                    ownsBmp = false
                    raw
                } else {
                    ownsBmp = true
                    val decoded = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 1400)
                    val rot = ProcessingEngine.rotate90Bitmap(decoded, page.rotation90)
                    if (rot !== decoded) decoded.recycle()
                    rot
                }
                try {
                    val det = ProcessingEngine.detectDocumentQuad(bmp, engine)
                    val ext = if (!det.isFull()) det.asList() else emptyList()
                    val snapper = PaperCornerSnapper.build(bmp.toImageBuffer(), externalCorners = ext)
                    snapper.snapQuad(currentDraft)
                } finally {
                    if (ownsBmp && !bmp.isRecycled) bmp.recycle()
                }
            }
            _uiState.update { it.copy(editor = it.editor.copy(cropDraft = snapped.clamped())) }
            showToast(
                if (lockedCount > 0) "Magnet mengunci $lockedCount sudut kertas"
                else "Magnet tidak menemukan tepi baru — geser manual"
            )
        }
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
        deskewAnimJob?.cancel()
        deskewAnimJob = null
        val (docId, page) = currentEditorPage() ?: return
        val draft = _uiState.value.editor.cropDraft.clamped().ordered()
        val pts = draft.asList()
        var signedArea = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            signedArea += a.x * b.y - b.x * a.y
        }
        if (abs(signedArea * 0.5f) < 0.015f) {
            showToast("Area potongan terlalu kecil")
            return
        }
        val updated = page.copy(
            cropQuad = draft,
            rectifyQuad = null,
            deskewAngle = 0f,
            deskewSummary = "",
            cleanParams = page.cleanParams.copy(eraseStrokes = emptyList()),
            revision = page.revision + 1
        )
        updatePageInDocument(docId, updated)
        _uiState.update { it.copy(editor = it.editor.copy(activeTab = EditorTab.MAGIC_COLOR, cropDraft = draft, deskewAnim = null)) }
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
                        ProcessingEngine.processGeometry(
                            bmp, p.rotation90, p.cropQuad, 0f, engine, maxOutDim = 1800,
                            documentAspect = p.documentAspect
                        )
                    } finally {
                        bmp.recycle()
                    }
                    val (textRes, rect) = try {
                        val tr = ProcessingEngine.detectTextAi(cropped)
                        tr to ProcessingEngine.analyzeRectification(cropped, tr)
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
                        extractedText = textRes?.fullText ?: p.extractedText,
                        ocrWordCount = textRes?.wordCount ?: p.ocrWordCount,
                        ocrLines = textRes?.lines?.take(150) ?: p.ocrLines,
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

    fun deleteDocuments(docIds: Set<String>) {
        if (docIds.isEmpty()) return
        val targets = _uiState.value.documents.filter { it.id in docIds }
        if (targets.isEmpty()) return
        targets.forEach { target ->
            target.pages.forEach { p ->
                runCatching { File(p.sourceFilePath).delete() }
                runCatching { File(p.thumbnailPath).delete() }
            }
            if (target.pages.any { it.id == cachedPageId }) {
                clearPreviewCache()
            }
        }
        _uiState.update { st ->
            val stays = when (val s = st.screen) {
                is Screen.DocumentDetail -> s.docId !in docIds
                is Screen.Camera -> s.targetDocId !in docIds
                is Screen.CropConfirm -> s.docId !in docIds
                is Screen.Editor -> s.docId !in docIds
                Screen.Home -> true
            }
            st.copy(
                documents = st.documents.filterNot { it.id in docIds },
                screen = if (stays) st.screen else Screen.Home,
                toastMessage = if (targets.size == 1) {
                    "Dokumen \"${targets.first().title}\" dihapus"
                } else {
                    "${targets.size} dokumen dihapus"
                }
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
                    targetDocIds = listOf(docId),
                    suggestedFileName = doc.title,
                    batchMode = BatchExportMode.SEPARATE_PDFS
                )
            )
        }
    }

    fun openBatchExportDialog(docIds: List<String>) {
        val docs = docIds.mapNotNull { _uiState.value.findDocument(it) }.filter { it.pages.isNotEmpty() }
        if (docs.isEmpty()) {
            showToast("Pilih dokumen yang memiliki minimal 1 halaman.")
            return
        }
        if (docs.size == 1) {
            openExportDialog(docs.first().id)
            return
        }
        _uiState.update {
            it.copy(
                exportDialog = ExportDialogState(
                    visible = true,
                    targetDocIds = docs.map { d -> d.id },
                    suggestedFileName = "Batch_${docs.size}_Dokumen",
                    batchMode = BatchExportMode.SEPARATE_PDFS
                )
            )
        }
    }

    fun dismissExportDialog() {
        if (_uiState.value.exportDialog.exporting) return
        _uiState.update { it.copy(exportDialog = ExportDialogState(visible = false)) }
    }

    fun exportPdf(options: PdfExportOptions, batchMode: BatchExportMode = BatchExportMode.SEPARATE_PDFS) {
        val targetDocIds = _uiState.value.exportDialog.targetDocIds
        val targetDocs = targetDocIds.mapNotNull { _uiState.value.findDocument(it) }.filter { it.pages.isNotEmpty() }
        if (targetDocs.isEmpty()) return
        val totalPages = targetDocs.sumOf { it.pages.size }
        if (totalPages == 0) return
        val engine = _uiState.value.engineMode
        val isBatchSeparate = targetDocs.size > 1 && batchMode == BatchExportMode.SEPARATE_PDFS

        scope.launch {
            _uiState.update {
                it.copy(
                    exportDialog = it.exportDialog.copy(
                        batchMode = batchMode,
                        exporting = true,
                        progressCurrent = 0,
                        progressTotal = totalPages,
                        progressLabel = if (targetDocs.size > 1) {
                            if (isBatchSeparate) "Menyiapkan ${targetDocs.size} PDF..." else "Menggabungkan ${targetDocs.size} dokumen..."
                        } else "",
                        error = null,
                        results = emptyList()
                    )
                )
            }
            try {
                if (isBatchSeparate) {
                    val exportedList = ArrayList<ExportedPdfInfo>(targetDocs.size)
                    val exportedMap = HashMap<String, String>(targetDocs.size)
                    var donePages = 0
                    for ((idx, doc) in targetDocs.withIndex()) {
                        val docLabel = "Dokumen ${idx + 1}/${targetDocs.size}: ${doc.title}"
                        _uiState.update { st ->
                            st.copy(exportDialog = st.exportDialog.copy(progressLabel = docLabel))
                        }
                        val info = withContext(Dispatchers.Default) {
                            PdfIoManager.exportPdf(
                                context = appContext,
                                pages = doc.pages,
                                options = options.copy(fileName = doc.title),
                                engineMode = engine
                            ) { cur, _ ->
                                _uiState.update { st ->
                                    st.copy(
                                        exportDialog = st.exportDialog.copy(
                                            progressCurrent = donePages + cur,
                                            progressTotal = totalPages,
                                            progressLabel = docLabel
                                        )
                                    )
                                }
                            }
                        }
                        donePages += doc.pages.size
                        exportedList.add(info)
                        exportedMap[doc.id] = info.displayName
                    }
                    val list = withContext(Dispatchers.IO) { PdfIoManager.listExportedPdfs(appContext) }
                    val now = System.currentTimeMillis()
                    _uiState.update { st ->
                        st.copy(
                            documents = st.documents.map { d ->
                                val pdfName = exportedMap[d.id]
                                if (pdfName != null) d.copy(lastExportedPdfName = pdfName, updatedAtMillis = now) else d
                            }.sortedByDescending { it.updatedAtMillis },
                            exportedPdfs = list,
                            exportDialog = st.exportDialog.copy(
                                exporting = false,
                                progressLabel = "",
                                results = exportedList
                            )
                        )
                    }
                    persistDocuments()
                } else {
                    val mergedPages = targetDocs.flatMap { it.pages }
                    val info = withContext(Dispatchers.Default) {
                        PdfIoManager.exportPdf(appContext, mergedPages, options, engineMode = engine) { cur, total ->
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
                    val singleDocId = targetDocs.singleOrNull()?.id
                    _uiState.update { st ->
                        st.copy(
                            documents = if (singleDocId != null) {
                                st.documents.map { d ->
                                    if (d.id == singleDocId) d.copy(lastExportedPdfName = info.displayName, updatedAtMillis = now) else d
                                }.sortedByDescending { it.updatedAtMillis }
                            } else st.documents,
                            exportedPdfs = list,
                            exportDialog = st.exportDialog.copy(
                                exporting = false,
                                progressLabel = "",
                                results = listOf(info)
                            )
                        )
                    }
                    if (singleDocId != null) persistDocuments()
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        exportDialog = it.exportDialog.copy(
                            exporting = false,
                            progressLabel = "",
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

    fun deleteExportedPdfs(pdfs: List<ExportedPdfInfo>) {
        if (pdfs.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) {
                pdfs.forEach { runCatching { it.file.delete() } }
            }
            refreshExportedPdfs()
            showToast(if (pdfs.size == 1) "PDF dihapus dari riwayat" else "${pdfs.size} file PDF dihapus")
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
                val geomKey = "$rawKey|crop=${page.cropQuad}|rect=${page.rectifyQuad}|skew=${page.deskewAngle}|asp=${page.documentAspect.name}|eng=$engine"

                val (rawBmp, hdGeom, hdEnhanced) = withContext(Dispatchers.Default) {
                    val needGeom = forceReloadSource ||
                        cachedPageId != page.id ||
                        cachedGeometryKey != geomKey ||
                        cachedEngineMode != engine ||
                        cachedHdGeometry == null ||
                        cachedRawRotated?.isRecycled != false

                    if (needGeom) {
                        val fullRaw = AndroidBitmapAdapter.decodeNormalizedBitmap(
                            File(page.sourceFilePath),
                            maxDim = AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        var uiRaw: Bitmap? = null
                        var hd: Bitmap? = null
                        try {
                            val rawRotated = ProcessingEngine.rotate90Bitmap(fullRaw, page.rotation90)
                            uiRaw = makeSafeUiRaw(rawRotated, fullRaw, 1600)
                            hd = ProcessingEngine.processGeometry(
                                source = fullRaw,
                                rotation90 = page.rotation90,
                                cropQuad = page.cropQuad,
                                deskewAngle = page.deskewAngle,
                                mode = engine,
                                maxOutDim = 2400,
                                rectifyQuad = page.rectifyQuad,
                                documentAspect = page.documentAspect
                            )
                            val fast = scaleDownIfNeeded(hd!!, 1000)

                            if (rawRotated !== fullRaw && rawRotated !== uiRaw && !rawRotated.isRecycled) {
                                rawRotated.recycle()
                            }
                            cachedRawRotated = uiRaw
                            cachedHdGeometry = hd
                            cachedFastGeometry = fast
                            cachedPageId = page.id
                            cachedRawKey = rawKey
                            cachedGeometryKey = geomKey
                            cachedEngineMode = engine
                        } finally {
                            if (fullRaw !== uiRaw && fullRaw !== hd && !fullRaw.isRecycled) {
                                fullRaw.recycle()
                            }
                        }
                    }

                    val rawOut = cachedRawRotated!!
                    val geomOut = cachedHdGeometry!!
                    val enhanced = ProcessingEngine.enhanceAndClean(
                        geomOut, page.enhanceParams, page.cleanParams, engine
                    )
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

    private fun rerenderTwoTierEnhance(
        docId: String,
        pageId: String,
        params: EnhanceParams,
        cleanParams: CleanParams = CleanParams()
    ) {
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
                    ProcessingEngine.enhanceAndClean(fastGeom, params, cleanParams, engine)
                }
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == pageId && st.editor.deskewAnim == null) {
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
                    ProcessingEngine.enhanceAndClean(hdGeom, params, cleanParams, engine)
                }
                _uiState.update { st ->
                    if (st.editor.docId == docId && st.editor.pageId == pageId && st.editor.deskewAnim == null) {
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
                rectifyQuad = page.rectifyQuad,
                cleanParams = page.cleanParams,
                documentAspect = page.documentAspect
            )
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
        AndroidBitmapAdapter.saveJpeg(processed, File(page.thumbnailPath), quality = 85)
        if (!processed.isRecycled) processed.recycle()
    }

    private fun makeSafeUiRaw(rawRotated: Bitmap, fullRaw: Bitmap, maxDim: Int = 1600): Bitmap {
        val scaled = scaleDownIfNeeded(rawRotated, maxDim)
        return if (scaled === fullRaw) {
            fullRaw.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            scaled
        }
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
        deskewAnimJob?.cancel()
        deskewAnimJob = null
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

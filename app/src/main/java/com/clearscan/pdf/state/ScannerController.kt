package com.clearscan.pdf.state

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.clearscan.pdf.engine.AutoDeskewer
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.AndroidBitmapAdapter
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

    init {
        val cvOk = ProcessingEngine.isOpenCvAvailable()
        _uiState.update {
            it.copy(
                openCvReady = cvOk,
                engineMode = if (cvOk) EngineMode.OPENCV_AI_HD else EngineMode.CLEARSCAN_CLASSIC
            )
        }
        refreshExportedPdfs()
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(toastMessage = message) }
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
            loadEditorPreview(curPage, forceReloadSource = false)
        }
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
                editor = it.editor.copy(compareOriginal = false),
                cropConfirm = CropConfirmState()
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
                cropConfirm = CropConfirmState(),
                editor = EditorPreviewState(
                    pageId = pageId,
                    isRendering = true,
                    isHdReady = false,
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

    /**
     * Handles a raw full-resolution photo captured by CameraX.
     * - [singlePageMode] = true (`Satu Halaman`): opens [Screen.CropConfirm] right away so user
     *   can inspect or drag any of the 8 handles with the live 2.5x zoom loupe before enhancing.
     * - [singlePageMode] = false (`Beberapa Halaman`): runs auto-crop + auto-deskew + enhancement
     *   directly so batch scanning remains rapid.
     */
    fun addCameraCaptureFile(
        tempFile: File,
        initialLiveQuad: CropQuad? = null,
        singlePageMode: Boolean = true
    ) {
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Menyimpan foto resolusi maksimal...")) }
            try {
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

                    _uiState.update {
                        it.copy(
                            pages = it.pages + page,
                            busy = null,
                            screen = Screen.CropConfirm(page.id),
                            cropConfirm = CropConfirmState(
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
                    _uiState.update {
                        val cropNote = if (!page.cropQuad.isFull()) "Auto-crop • " else ""
                        val skewNote = if (abs(page.detectedDeskewAngle) >= 0.2f) {
                            " • Deskew ${formatAngle(page.detectedDeskewAngle)}"
                        } else ""
                        it.copy(
                            pages = it.pages + page,
                            busy = null,
                            toastMessage = "${cropNote}${page.enhanceParams.preset.label}$skewNote"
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
        val pageId = cc.pageId ?: return
        val page = _uiState.value.pages.find { it.id == pageId } ?: return
        val engine = _uiState.value.engineMode
        val quad = cc.cropDraft.clamped().ordered()
        val rot = cc.rotation90

        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Memproses HD ${engine.label}...")) }
            try {
                val updated = withContext(Dispatchers.Default) {
                    val srcBmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), AndroidBitmapAdapter.MAX_RAW_DIM)
                    val cropped = try {
                        ProcessingEngine.processGeometry(srcBmp, rot, quad, 0f, engine, maxOutDim = 2200)
                    } finally {
                        srcBmp.recycle()
                    }
                    try {
                        val skew = ProcessingEngine.detectSkewAngle(cropped)
                        val preset = if (ProcessingEngine.hasYellowPaperCast(cropped)) {
                            FilterPreset.MAGIC_COLOR
                        } else {
                            FilterPreset.AI_CLARITY
                        }
                        val next = page.copy(
                            rotation90 = rot,
                            cropQuad = quad,
                            autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
                            deskewAngle = skew.angleDegrees,
                            detectedDeskewAngle = skew.angleDegrees,
                            detectedDeskewConfidence = skew.confidence,
                            enhanceParams = preset.defaultParams(),
                            revision = page.revision + 1
                        )
                        regenerateThumbnailSync(next, engine)
                        next
                    } finally {
                        cropped.recycle()
                    }
                }
                _uiState.update { st ->
                    st.copy(
                        pages = st.pages.map { if (it.id == updated.id) updated else it },
                        busy = null,
                        cropConfirm = CropConfirmState()
                    )
                }
                openEditor(updated.id)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal memproses potongan: ${e.message}")
                }
            }
        }
    }

    fun cancelCropConfirm() {
        val pageId = _uiState.value.cropConfirm.pageId
        if (pageId != null) {
            deletePage(pageId)
        }
        _uiState.update {
            it.copy(
                screen = Screen.Camera,
                cropConfirm = CropConfirmState()
            )
        }
    }

    /**
     * Imports full-resolution AI-cleaned pages returned by Google ML Kit Document Scanner.
     * Automatically selects MAGIC_COLOR if yellow paper cast remains, else AI_CLARITY.
     */
    fun importMlKitPages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Mengimpor hasil AI lokal...", 0, uris.size)) }
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
                for ((i, uri) in uris.withIndex()) {
                    _uiState.update {
                        it.copy(busy = BusyState("Menyimpan halaman AI ${i + 1}/${uris.size}...", i + 1, uris.size))
                    }
                    val page = withContext(Dispatchers.Default) {
                        val destFile = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
                        val (rawW, rawH) = AndroidBitmapAdapter.preserveRawOrNormalizeUri(
                            appContext, uri, destFile, AndroidBitmapAdapter.MAX_RAW_DIM
                        )
                        // ML Kit already perspective-crops & dewarps via on-device AI
                        buildInitialPage(destFile, rawW, rawH, detectEdges = false, fallbackQuad = null, engine = engine)
                    }
                    imported.add(page)
                }
                _uiState.update {
                    it.copy(
                        pages = it.pages + imported,
                        busy = null,
                        toastMessage = "${imported.size} halaman AI lokal siap diedit"
                    )
                }
                if (imported.size == 1) {
                    openEditor(imported.first().id)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(busy = null, toastMessage = "Gagal mengimpor hasil AI: ${e.message}")
                }
            }
        }
    }

    fun importGalleryImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Mengimpor foto resolusi penuh...", 0, uris.size)) }
            val imported = ArrayList<ScannedPage>(uris.size)
            try {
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
        val engine = _uiState.value.engineMode
        val imported = ArrayList<ScannedPage>(files.size)
        for ((i, f) in files.withIndex()) {
            _uiState.update {
                it.copy(busy = BusyState("Auto Deskew & Enhancer ${i + 1}/${files.size}...", i + 1, files.size))
            }
            val page = withContext(Dispatchers.Default) {
                val (rw, rh) = AndroidBitmapAdapter.readImageDimensions(f)
                buildInitialPage(f, rw, rh, detectEdges = false, fallbackQuad = null, engine = engine)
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
                val skew = ProcessingEngine.detectSkewAngle(cropped)
                val preset = if (ProcessingEngine.hasYellowPaperCast(cropped)) {
                    FilterPreset.MAGIC_COLOR
                } else {
                    FilterPreset.AI_CLARITY
                }
                val params = preset.defaultParams()

                val thumbFile = File(thumbsDir, "thumb_${UUID.randomUUID()}.jpg")
                val smallSrc = scaleDownIfNeeded(workBmp, 520)
                val thumbBmp = try {
                    ProcessingEngine.processFull(smallSrc, 0, cropQuad, skew.angleDegrees, params, engine, maxOutDim = 480)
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
                    autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
                    deskewAngle = skew.angleDegrees,
                    detectedDeskewAngle = skew.angleDegrees,
                    detectedDeskewConfidence = skew.confidence,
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
        val page = currentEditorPage() ?: return
        val newParams = preset.defaultParams()
        updateCurrentPage(page.copy(enhanceParams = newParams, revision = page.revision + 1))
        rerenderTwoTierEnhance(page.id, newParams)
    }

    fun updateEnhanceParams(params: EnhanceParams) {
        val page = currentEditorPage() ?: return
        updateCurrentPage(page.copy(enhanceParams = params, revision = page.revision + 1))
        rerenderTwoTierEnhance(page.id, params)
    }

    fun resetCurrentEnhanceParams() {
        val page = currentEditorPage() ?: return
        updateEnhanceParams(page.enhanceParams.preset.defaultParams())
    }

    fun runAutoDeskewCurrent() {
        val page = currentEditorPage() ?: return
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(editor = it.editor.copy(isRendering = true)) }
            try {
                val skew = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(page.sourceFilePath), maxDim = 2000)
                    val cropped = try {
                        ProcessingEngine.processGeometry(bmp, page.rotation90, page.cropQuad, 0f, engine, maxOutDim = 1600)
                    } finally {
                        bmp.recycle()
                    }
                    try {
                        ProcessingEngine.detectSkewAngle(cropped)
                    } finally {
                        cropped.recycle()
                    }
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
            val page = currentEditorPage() ?: return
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
        val page = currentEditorPage() ?: return
        val draft = _uiState.value.editor.cropDraft.clamped().ordered()
        val updated = page.copy(cropQuad = draft, revision = page.revision + 1)
        updateCurrentPage(updated)
        _uiState.update { it.copy(editor = it.editor.copy(activeTab = EditorTab.MAGIC_COLOR, cropDraft = draft)) }
        loadEditorPreview(updated, forceReloadSource = false)
        showToast("Potongan diterapkan")
    }

    fun applyEnhanceToAllPages() {
        val current = currentEditorPage() ?: return
        val params = current.enhanceParams
        val engine = _uiState.value.engineMode
        scope.launch {
            val pages = _uiState.value.pages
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
        val engine = _uiState.value.engineMode
        scope.launch {
            _uiState.update { it.copy(busy = BusyState("Auto Deskew semua halaman...", 0, pages.size)) }
            val updatedList = ArrayList<ScannedPage>(pages.size)
            var straightenedCount = 0
            for ((i, p) in pages.withIndex()) {
                _uiState.update {
                    it.copy(busy = BusyState("Meluruskan halaman ${i + 1}/${pages.size}...", i + 1, pages.size))
                }
                val next = withContext(Dispatchers.Default) {
                    val bmp = AndroidBitmapAdapter.decodeNormalizedBitmap(File(p.sourceFilePath), maxDim = 2000)
                    val cropped = try {
                        ProcessingEngine.processGeometry(bmp, p.rotation90, p.cropQuad, 0f, engine, maxOutDim = 1600)
                    } finally {
                        bmp.recycle()
                    }
                    val skew = try {
                        ProcessingEngine.detectSkewAngle(cropped)
                    } finally {
                        cropped.recycle()
                    }
                    if (abs(skew.angleDegrees) >= 0.2f) straightenedCount++
                    val updated = p.copy(
                        autoDeskewEnabled = abs(skew.angleDegrees) >= 0.1f,
                        deskewAngle = skew.angleDegrees,
                        detectedDeskewAngle = skew.angleDegrees,
                        detectedDeskewConfidence = skew.confidence,
                        revision = p.revision + 1
                    )
                    regenerateThumbnailSync(updated, engine)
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
        _uiState.update { it.copy(exportDialog = ExportDialogState(visible = true)) }
    }

    fun dismissExportDialog() {
        if (_uiState.value.exportDialog.exporting) return
        _uiState.update { it.copy(exportDialog = ExportDialogState(visible = false)) }
    }

    fun exportPdf(options: PdfExportOptions) {
        val pages = _uiState.value.pages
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
                _uiState.update {
                    it.copy(
                        exportedPdfs = list,
                        exportDialog = it.exportDialog.copy(exporting = false, result = info)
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

    /**
     * Two-tier HD Editor preview loader:
     * Decodes from full raw resolution (up to 4200px), produces a razor-sharp 2200px HD
     * post-crop geometry bitmap AND a fast 1000px geometry bitmap for smooth live slider dragging.
     */
    private fun loadEditorPreview(page: ScannedPage, forceReloadSource: Boolean) {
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
                val geomKey = "$rawKey|crop=${page.cropQuad}|skew=${page.deskewAngle}|eng=$engine"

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
                                fullRaw, page.rotation90, page.cropQuad, page.deskewAngle, engine, maxOutDim = 2200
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
                    if (st.editor.pageId == page.id) {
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

    /**
     * Immediate fast 1000px preview during slider drag, followed by a debounced
     * 180ms full 2200px HD render so text snaps razor-sharp when the drag pauses.
     */
    private fun rerenderTwoTierEnhance(pageId: String, params: EnhanceParams) {
        val fastGeom = cachedFastGeometry
        val hdGeom = cachedHdGeometry
        val engine = _uiState.value.engineMode
        if (cachedPageId != pageId || fastGeom == null || hdGeom == null) {
            val page = _uiState.value.pages.find { it.id == pageId } ?: return
            loadEditorPreview(page, forceReloadSource = true)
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
                    if (st.editor.pageId == pageId) {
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
                    if (st.editor.pageId == pageId) {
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

    private fun flushThumbnail(pageId: String) {
        val page = _uiState.value.pages.find { it.id == pageId } ?: return
        val engine = _uiState.value.engineMode
        scope.launch(Dispatchers.Default) {
            runCatching { regenerateThumbnailSync(page, engine) }
            _uiState.update { st ->
                st.copy(pages = st.pages.map { if (it.id == pageId) it.copy(revision = it.revision + 1) else it })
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
                maxOutDim = 480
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
            val formatted = String.format(java.util.Locale.US, "%+.1f°", angle).replace('.', ',')
            return if (abs(angle) < 0.05f) "0,0°" else formatted
        }
    }
}

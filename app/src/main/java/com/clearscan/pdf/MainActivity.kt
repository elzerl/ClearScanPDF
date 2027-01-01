package com.clearscan.pdf

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.clearscan.pdf.io.PdfIoManager
import com.clearscan.pdf.state.ScannerController
import com.clearscan.pdf.state.Screen
import com.clearscan.pdf.ui.CameraScreen
import com.clearscan.pdf.ui.CropConfirmScreen
import com.clearscan.pdf.ui.DocumentDetailScreen
import com.clearscan.pdf.ui.EditorScreen
import com.clearscan.pdf.ui.ExportPdfDialog
import com.clearscan.pdf.ui.HomeScreen
import com.clearscan.pdf.ui.ScanProcessingOverlay
import com.clearscan.pdf.ui.theme.ClearScanTheme
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

class MainActivity : ComponentActivity() {

    private lateinit var controller: ScannerController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = ScannerController(applicationContext)

        setContent {
            ClearScanTheme {
                val state by controller.uiState.collectAsState()
                var pendingMlKitTargetDocId by remember { mutableStateOf<String?>(null) }

                val activeTargetDocId: String? = when (val s = state.screen) {
                    is Screen.DocumentDetail -> s.docId
                    is Screen.Camera -> s.targetDocId
                    else -> null
                }

                val pdfPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        controller.importPdfUri(uri, targetDocId = activeTargetDocId)
                    }
                }

                val galleryPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetMultipleContents()
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        controller.importGalleryImages(uris, targetDocId = activeTargetDocId)
                    }
                }

                val mlKitLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult()
                ) { result ->
                    val target = pendingMlKitTargetDocId
                    pendingMlKitTargetDocId = null
                    if (result.resultCode == Activity.RESULT_OK) {
                        val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                        val uris = scanResult?.pages?.mapNotNull { it.imageUri }.orEmpty()
                        if (uris.isNotEmpty()) {
                            controller.importMlKitPages(uris, targetDocId = target)
                        }
                    }
                }

                fun launchMlKitScanner(targetDocId: String? = activeTargetDocId) {
                    pendingMlKitTargetDocId = targetDocId
                    val options = GmsDocumentScannerOptions.Builder()
                        .setGalleryImportAllowed(true)
                        .setPageLimit(20)
                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE)
                        .build()
                    val scanner = GmsDocumentScanning.getClient(options)
                    scanner.getStartScanIntent(this@MainActivity)
                        .addOnSuccessListener { intentSender ->
                            mlKitLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                        }
                        .addOnFailureListener {
                            pendingMlKitTargetDocId = null
                            controller.showToast("AI Scan Lokal belum tersedia — membuka Kamera HD")
                            controller.openCamera(targetDocId = targetDocId)
                        }
                }

                LaunchedEffect(state.toastMessage) {
                    val msg = state.toastMessage
                    if (msg != null) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        controller.consumeToast()
                    }
                }

                when (val screen = state.screen) {
                    Screen.Home -> {
                        HomeScreen(
                            documents = state.documents,
                            exportedPdfs = state.exportedPdfs,
                            activeTab = state.homeTab,
                            searchQuery = state.searchQuery,
                            engineMode = state.engineMode,
                            busy = state.busy,
                            onSelectTab = { controller.setHomeTab(it) },
                            onSearchQueryChange = { controller.setSearchQuery(it) },
                            onToggleEngine = { controller.toggleEngineMode() },
                            onOpenCamera = { controller.openCamera(targetDocId = null) },
                            onLaunchMlKit = { launchMlKitScanner(targetDocId = null) },
                            onImportPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                            onImportGallery = { galleryPicker.launch("image/*") },
                            onCreateDocument = { title, scanAfter ->
                                val id = controller.createDocument(title, openCameraAfter = false)
                                if (scanAfter) {
                                    launchMlKitScanner(targetDocId = id)
                                }
                            },
                            onOpenDocument = { controller.openDocument(it) },
                            onScanIntoDocument = { docId -> launchMlKitScanner(targetDocId = docId) },
                            onRenameDocument = { id, title -> controller.renameDocument(id, title) },
                            onDeleteDocument = { controller.deleteDocument(it) },
                            onDeleteDocuments = { controller.deleteDocuments(it) },
                            onExportDocument = { controller.openExportDialog(it) },
                            onBatchExportDocuments = { controller.openBatchExportDialog(it) },
                            onOpenExportedPdf = { PdfIoManager.openPdf(this@MainActivity, it.file) },
                            onShareExportedPdf = { PdfIoManager.sharePdf(this@MainActivity, it.file) },
                            onShareExportedPdfs = { PdfIoManager.sharePdfs(this@MainActivity, it.map { p -> p.file }) },
                            onReimportExportedPdf = { controller.reimportExportedPdf(it.file) },
                            onRenameExportedPdf = { info, name -> controller.renameExportedPdf(info, name) },
                            onDeleteExportedPdf = { controller.deleteExportedPdf(it) },
                            onDeleteExportedPdfs = { controller.deleteExportedPdfs(it) }
                        )
                    }

                    is Screen.DocumentDetail -> {
                        BackHandler { controller.navigateHome() }
                        val doc = state.findDocument(screen.docId)
                        if (doc == null) {
                            LaunchedEffect(Unit) { controller.navigateHome() }
                        } else {
                            DocumentDetailScreen(
                                document = doc,
                                engineMode = state.engineMode,
                                busy = state.busy,
                                onBack = { controller.navigateHome() },
                                onToggleEngine = { controller.toggleEngineMode() },
                                onRenameDocument = { controller.renameDocument(doc.id, it) },
                                onExportPdf = { controller.openExportDialog(doc.id) },
                                onOpenCamera = { controller.openCamera(targetDocId = doc.id) },
                                onLaunchMlKit = { launchMlKitScanner(targetDocId = doc.id) },
                                onImportGallery = { galleryPicker.launch("image/*") },
                                onImportPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                                onAutoDeskewAll = { controller.autoDeskewAllPages(doc.id) },
                                onMagicColorAll = { controller.applyMagicColorAllPages(doc.id) },
                                onOpenPage = { pageId -> controller.openEditor(doc.id, pageId) },
                                onMovePage = { from, to -> controller.movePage(doc.id, from, to) },
                                onDeletePage = { pageId -> controller.deletePage(doc.id, pageId) }
                            )
                        }
                    }

                    is Screen.Camera -> {
                        BackHandler { controller.navigateBackFromCamera(screen.targetDocId) }
                        val targetDoc = state.findDocument(screen.targetDocId)
                        CameraScreen(
                            pages = targetDoc?.pages.orEmpty(),
                            engineMode = state.engineMode,
                            neuralDetectorReady = state.neuralDetectorReady,
                            targetDocumentTitle = targetDoc?.title,
                            processingActive = state.scanProcessing != null,
                            onCapture = { file, liveQuad, autoProcessMode ->
                                controller.addCameraCaptureFile(
                                    file, liveQuad, autoProcessMode, targetDocId = screen.targetDocId
                                )
                            },
                            onLaunchMlKit = { launchMlKitScanner(targetDocId = screen.targetDocId) },
                            onPickGallery = { galleryPicker.launch("image/*") },
                            onDone = {
                                if (targetDoc != null) {
                                    if (targetDoc.pages.size == 1) {
                                        controller.openEditor(targetDoc.id, targetDoc.pages.first().id)
                                    } else {
                                        controller.openDocument(targetDoc.id)
                                    }
                                } else {
                                    controller.navigateHome()
                                }
                            },
                            onClose = { controller.navigateBackFromCamera(screen.targetDocId) },
                            onError = { controller.showToast(it) }
                        )
                    }

                    is Screen.CropConfirm -> {
                        BackHandler { controller.cancelCropConfirm() }
                        CropConfirmScreen(
                            state = state.cropConfirm,
                            onBack = { controller.cancelCropConfirm() },
                            onQuadChange = { controller.updateCropConfirmDraft(it) },
                            onRotate90 = { controller.rotateCropConfirm90() },
                            onAutoDetect = { controller.autoDetectCropConfirm() },
                            onFullCrop = { controller.setFullCropConfirm() },
                            onConfirm = { controller.confirmCropAndOpenEditor() }
                        )
                    }

                    is Screen.Editor -> {
                        BackHandler { controller.navigateBackFromEditor() }
                        val doc = state.findDocument(screen.docId)
                        val idx = doc?.pages?.indexOfFirst { it.id == screen.pageId } ?: -1
                        val page = doc?.pages?.getOrNull(idx)
                        if (doc == null || page == null) {
                            LaunchedEffect(Unit) { controller.navigateHome() }
                        } else {
                            EditorScreen(
                                page = page,
                                pageIndex = idx,
                                pageCount = doc.pages.size,
                                preview = state.editor,
                                engineMode = state.engineMode,
                                openCvReady = state.openCvReady,
                                onToggleEngine = { controller.toggleEngineMode() },
                                onBack = { controller.navigateBackFromEditor() },
                                onPrevPage = { controller.openAdjacentPage(-1) },
                                onNextPage = { controller.openAdjacentPage(1) },
                                onToggleCompare = { controller.toggleCompareOriginal() },
                                onApplyAllPages = { controller.applyEnhanceToAllPages() },
                                onSelectTab = { controller.setEditorTab(it) },
                                onSelectPreset = { controller.applyPreset(it) },
                                onUpdateParams = { controller.updateEnhanceParams(it) },
                                onResetParams = { controller.resetCurrentEnhanceParams() },
                                onRunAutoDeskew = { controller.runAutoDeskewCurrent() },
                                onResetRectify2D = { controller.resetRectify2D() },
                                onSetDocumentAspect = { controller.setDocumentAspect(it) },
                                onSetManualDeskew = { controller.setManualDeskewAngle(it) },
                                onRotate90 = { controller.rotate90(it) },
                                onToggleAutoClean = { controller.setAutoCleanBlackMarks(it) },
                                onAutoCleanStrength = { controller.setAutoCleanStrength(it) },
                                onCommitEraseStroke = { controller.addEraseStroke(it) },
                                onUndoEraseStroke = { controller.undoEraseStroke() },
                                onClearEraseStrokes = { controller.clearEraseStrokes() },
                                onUpdateCropDraft = { controller.updateCropDraft(it) },
                                onSnapMagnetCrop = { controller.snapCropDraftWithMagnet() },
                                onAutoDetectCrop = { controller.autoDetectCropDraft() },
                                onSetFullCrop = { controller.setFullCropDraft() },
                                onApplyCrop = { controller.applyCropDraft() },
                                onExtractText = { forceRefresh, onDone ->
                                    controller.runOcrOnCurrentEditorPage(forceRefresh, onDone)
                                }
                            )
                        }
                    }
                }

                val targetDocs = state.exportDialog.targetDocIds.mapNotNull { state.findDocument(it) }
                val targetPages = targetDocs.flatMap { it.pages }
                ExportPdfDialog(
                    state = state.exportDialog,
                    targetPages = targetPages,
                    docCount = targetDocs.size,
                    onDismiss = { controller.dismissExportDialog() },
                    onExport = { opts, mode -> controller.exportPdf(opts, mode) },
                    onOpenResult = { PdfIoManager.openPdf(this@MainActivity, it.file) },
                    onShareResult = { PdfIoManager.sharePdf(this@MainActivity, it.file) },
                    onShareResults = { PdfIoManager.sharePdfs(this@MainActivity, it.map { f -> f.file }) }
                )

                state.scanProcessing?.let { processingState ->
                    ScanProcessingOverlay(state = processingState)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::controller.isInitialized) {
            controller.dispose()
        }
    }
}

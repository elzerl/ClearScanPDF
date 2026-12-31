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
import com.clearscan.pdf.io.PdfIoManager
import com.clearscan.pdf.state.ScannerController
import com.clearscan.pdf.state.Screen
import com.clearscan.pdf.ui.CameraScreen
import com.clearscan.pdf.ui.CropConfirmScreen
import com.clearscan.pdf.ui.EditorScreen
import com.clearscan.pdf.ui.ExportPdfDialog
import com.clearscan.pdf.ui.HomeScreen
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

                val pdfPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        controller.importPdfUri(uri)
                    }
                }

                val galleryPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetMultipleContents()
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        controller.importGalleryImages(uris)
                    }
                }

                val mlKitLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult()
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK) {
                        val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                        val uris = scanResult?.pages?.mapNotNull { it.imageUri }.orEmpty()
                        if (uris.isNotEmpty()) {
                            controller.importMlKitPages(uris)
                        }
                    }
                }

                fun launchMlKitScanner() {
                    val options = GmsDocumentScannerOptions.Builder()
                        .setGalleryImportAllowed(true)
                        .setPageLimit(20)
                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                        .build()
                    val scanner = GmsDocumentScanning.getClient(options)
                    scanner.getStartScanIntent(this@MainActivity)
                        .addOnSuccessListener { intentSender ->
                            mlKitLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                        }
                        .addOnFailureListener { err ->
                            controller.showToast(
                                "Scanner AI ML Kit belum tersedia: ${err.message ?: "periksa Google Play Services"}"
                            )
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
                            pages = state.pages,
                            exportedPdfs = state.exportedPdfs,
                            engineMode = state.engineMode,
                            busy = state.busy,
                            onToggleEngine = { controller.toggleEngineMode() },
                            onOpenCamera = { controller.openCamera() },
                            onLaunchMlKit = { launchMlKitScanner() },
                            onImportPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                            onImportGallery = { galleryPicker.launch("image/*") },
                            onOpenPage = { controller.openEditor(it) },
                            onMovePage = { from, to -> controller.movePage(from, to) },
                            onDeletePage = { controller.deletePage(it) },
                            onClearAllPages = { controller.clearAllPages() },
                            onAutoDeskewAll = { controller.autoDeskewAllPages() },
                            onMagicColorAll = { controller.applyMagicColorAllPages() },
                            onExportPdf = { controller.openExportDialog() },
                            onOpenExportedPdf = { PdfIoManager.openPdf(this@MainActivity, it.file) },
                            onShareExportedPdf = { PdfIoManager.sharePdf(this@MainActivity, it.file) },
                            onReimportExportedPdf = { controller.reimportExportedPdf(it.file) },
                            onDeleteExportedPdf = { controller.deleteExportedPdf(it) }
                        )
                    }

                    Screen.Camera -> {
                        BackHandler { controller.navigateHome() }
                        CameraScreen(
                            pages = state.pages,
                            engineMode = state.engineMode,
                            onCapture = { file, liveQuad, singlePageMode ->
                                controller.addCameraCaptureFile(file, liveQuad, singlePageMode)
                            },
                            onLaunchMlKit = { launchMlKitScanner() },
                            onPickGallery = { galleryPicker.launch("image/*") },
                            onDone = {
                                if (state.pages.size == 1) {
                                    controller.openEditor(state.pages.first().id)
                                } else {
                                    controller.navigateHome()
                                }
                            },
                            onClose = { controller.navigateHome() },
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
                        BackHandler { controller.navigateHome() }
                        val idx = state.pages.indexOfFirst { it.id == screen.pageId }
                        val page = state.pages.getOrNull(idx)
                        if (page == null) {
                            LaunchedEffect(Unit) { controller.navigateHome() }
                        } else {
                            EditorScreen(
                                page = page,
                                pageIndex = idx,
                                pageCount = state.pages.size,
                                preview = state.editor,
                                engineMode = state.engineMode,
                                openCvReady = state.openCvReady,
                                onToggleEngine = { controller.toggleEngineMode() },
                                onBack = { controller.navigateHome() },
                                onPrevPage = { controller.openAdjacentPage(-1) },
                                onNextPage = { controller.openAdjacentPage(1) },
                                onToggleCompare = { controller.toggleCompareOriginal() },
                                onApplyAllPages = { controller.applyEnhanceToAllPages() },
                                onSelectTab = { controller.setEditorTab(it) },
                                onSelectPreset = { controller.applyPreset(it) },
                                onUpdateParams = { controller.updateEnhanceParams(it) },
                                onResetParams = { controller.resetCurrentEnhanceParams() },
                                onRunAutoDeskew = { controller.runAutoDeskewCurrent() },
                                onSetManualDeskew = { controller.setManualDeskewAngle(it) },
                                onRotate90 = { controller.rotate90(it) },
                                onUpdateCropDraft = { controller.updateCropDraft(it) },
                                onAutoDetectCrop = { controller.autoDetectCropDraft() },
                                onSetFullCrop = { controller.setFullCropDraft() },
                                onApplyCrop = { controller.applyCropDraft() }
                            )
                        }
                    }
                }

                ExportPdfDialog(
                    state = state.exportDialog,
                    pageCount = state.pages.size,
                    onDismiss = { controller.dismissExportDialog() },
                    onExport = { controller.exportPdf(it) },
                    onOpenResult = { PdfIoManager.openPdf(this@MainActivity, it.file) },
                    onShareResult = { PdfIoManager.sharePdf(this@MainActivity, it.file) }
                )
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

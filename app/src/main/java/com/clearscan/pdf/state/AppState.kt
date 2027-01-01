package com.clearscan.pdf.state

import android.graphics.Bitmap
import com.clearscan.pdf.engine.CleanParams
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.DeskewGuideLine
import com.clearscan.pdf.engine.DetectedTextBox
import com.clearscan.pdf.engine.DetectedTextLine
import com.clearscan.pdf.engine.DocumentAspect
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.ExportedPdfInfo
import java.util.UUID

data class ScannedPage(
    val id: String = UUID.randomUUID().toString(),
    val sourceFilePath: String,
    val thumbnailPath: String,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val rotation90: Int = 0,
    val cropQuad: CropQuad = CropQuad.FULL,
    val rectifyQuad: CropQuad? = null,
    val documentAspect: DocumentAspect = DocumentAspect.AUTO_DOCUMENT,
    val autoDeskewEnabled: Boolean = true,
    val deskewAngle: Float = 0f,
    val detectedDeskewAngle: Float = 0f,
    val detectedDeskewConfidence: Float = 0f,
    val deskewSummary: String = "",
    val enhanceParams: EnhanceParams = FilterPreset.AI_CLARITY.defaultParams(),
    val cleanParams: CleanParams = CleanParams(),
    val extractedText: String = "",
    val ocrWordCount: Int = 0,
    val ocrLines: List<DetectedTextLine> = emptyList(),
    val revision: Int = 0
)

data class ScanDocument(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val pages: List<ScannedPage> = emptyList(),
    val lastExportedPdfName: String? = null
)

enum class HomeTab(val label: String) {
    DOCUMENTS("Dokumen Scan"),
    PDF_FILES("File PDF")
}

sealed interface Screen {
    data object Home : Screen
    data class DocumentDetail(val docId: String) : Screen
    data class Camera(val targetDocId: String? = null) : Screen
    data class CropConfirm(val docId: String, val pageId: String) : Screen
    data class Editor(val docId: String, val pageId: String) : Screen
}

enum class EditorTab(val label: String) {
    MAGIC_COLOR("Filter"),
    DESKEW("Rata"),
    CLEAN("Bersih"),
    CROP("Potong")
}

enum class DeskewAnimPhase {
    SCANNING,
    GUIDES_DETECTED,
    ALIGNING,
    COMPLETED
}

data class DeskewAnimationState(
    val phase: DeskewAnimPhase,
    val statusText: String,
    val detailText: String = "",
    val beforeBitmap: Bitmap? = null,
    val afterBitmap: Bitmap? = null,
    val horizontalGuides: List<DeskewGuideLine> = emptyList(),
    val verticalGuides: List<DeskewGuideLine> = emptyList(),
    val targetAngleDeg: Float = 0f,
    val is2DRectify: Boolean = false
)

data class ScanProcessingState(
    val currentIndex: Int,
    val totalCount: Int,
    val stageIndex: Int,
    val stageTitle: String,
    val stageDetail: String,
    val previewBitmap: Bitmap? = null,
    val isEnhancedReady: Boolean = false,
    val detectedCropQuad: CropQuad? = null,
    val detectedTextBoxes: List<DetectedTextBox> = emptyList(),
    val horizontalGuides: List<DeskewGuideLine> = emptyList(),
    val verticalGuides: List<DeskewGuideLine> = emptyList(),
    val detectedWordCount: Int = 0,
    val detectedLineCount: Int = 0,
    val activePresetLabel: String = ""
)

data class BusyState(
    val message: String,
    val current: Int = 0,
    val total: Int = 0
)

enum class BatchExportMode(val label: String) {
    SEPARATE_PDFS("PDF Terpisah"),
    MERGE_SINGLE_PDF("Gabung 1 PDF")
}

data class ExportDialogState(
    val visible: Boolean = false,
    val targetDocIds: List<String> = emptyList(),
    val suggestedFileName: String = "",
    val batchMode: BatchExportMode = BatchExportMode.SEPARATE_PDFS,
    val exporting: Boolean = false,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val progressLabel: String = "",
    val results: List<ExportedPdfInfo> = emptyList(),
    val error: String? = null
) {
    val isBatch: Boolean get() = targetDocIds.size > 1
    val result: ExportedPdfInfo? get() = results.singleOrNull()
}

data class CropConfirmState(
    val docId: String? = null,
    val pageId: String? = null,
    val rawBitmap: Bitmap? = null,
    val cropDraft: CropQuad = CropQuad.FULL,
    val rotation90: Int = 0,
    val rawWidth: Int = 0,
    val rawHeight: Int = 0,
    val isLoading: Boolean = false
)

data class EditorPreviewState(
    val docId: String? = null,
    val pageId: String? = null,
    val processedBitmap: Bitmap? = null,
    val originalBitmap: Bitmap? = null,
    val rawRotatedBitmap: Bitmap? = null,
    val isRendering: Boolean = false,
    val isHdReady: Boolean = false,
    val compareOriginal: Boolean = false,
    val activeTab: EditorTab = EditorTab.MAGIC_COLOR,
    val cropDraft: CropQuad = CropQuad.FULL,
    val deskewAnim: DeskewAnimationState? = null
)

data class ScannerUiState(
    val screen: Screen = Screen.Home,
    val documents: List<ScanDocument> = emptyList(),
    val homeTab: HomeTab = HomeTab.DOCUMENTS,
    val searchQuery: String = "",
    val exportedPdfs: List<ExportedPdfInfo> = emptyList(),
    val engineMode: EngineMode = EngineMode.OPENCV_AI_HD,
    val openCvReady: Boolean = false,
    val neuralDetectorReady: Boolean = false,
    val busy: BusyState? = null,
    val scanProcessing: ScanProcessingState? = null,
    val toastMessage: String? = null,
    val cropConfirm: CropConfirmState = CropConfirmState(),
    val editor: EditorPreviewState = EditorPreviewState(),
    val exportDialog: ExportDialogState = ExportDialogState()
) {
    fun findDocument(docId: String?): ScanDocument? = documents.find { it.id == docId }
}

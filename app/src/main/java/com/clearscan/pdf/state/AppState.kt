package com.clearscan.pdf.state

import android.graphics.Bitmap
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.defaultParams
import com.clearscan.pdf.io.ExportedPdfInfo
import java.util.UUID

data class ScannedPage(
    val id: String = UUID.randomUUID().toString(),
    val sourceFilePath: String,
    val thumbnailPath: String,
    val rotation90: Int = 0,
    val cropQuad: CropQuad = CropQuad.FULL,
    val autoDeskewEnabled: Boolean = true,
    val deskewAngle: Float = 0f,
    val detectedDeskewAngle: Float = 0f,
    val detectedDeskewConfidence: Float = 0f,
    val enhanceParams: EnhanceParams = FilterPreset.MAGIC_COLOR.defaultParams(),
    val revision: Int = 0
)

sealed interface Screen {
    data object Home : Screen
    data object Camera : Screen
    data class Editor(val pageId: String) : Screen
}

enum class EditorTab(val label: String) {
    MAGIC_COLOR("Magic Color"),
    DESKEW("Auto Deskew"),
    CROP("Potong")
}

data class BusyState(
    val message: String,
    val current: Int = 0,
    val total: Int = 0
)

data class ExportDialogState(
    val visible: Boolean = false,
    val exporting: Boolean = false,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val result: ExportedPdfInfo? = null,
    val error: String? = null
)

data class EditorPreviewState(
    val pageId: String? = null,
    val processedBitmap: Bitmap? = null,
    val originalBitmap: Bitmap? = null,
    val rawRotatedBitmap: Bitmap? = null,
    val isRendering: Boolean = false,
    val compareOriginal: Boolean = false,
    val activeTab: EditorTab = EditorTab.MAGIC_COLOR,
    val cropDraft: CropQuad = CropQuad.FULL
)

data class ScannerUiState(
    val screen: Screen = Screen.Home,
    val pages: List<ScannedPage> = emptyList(),
    val exportedPdfs: List<ExportedPdfInfo> = emptyList(),
    val busy: BusyState? = null,
    val toastMessage: String? = null,
    val editor: EditorPreviewState = EditorPreviewState(),
    val exportDialog: ExportDialogState = ExportDialogState()
)

package com.clearscan.pdf.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pinch
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.engine.CleanParams
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.DocumentAspect
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.EraseStroke
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.state.EditorPreviewState
import com.clearscan.pdf.state.EditorTab
import com.clearscan.pdf.state.ScannedPage
import com.clearscan.pdf.state.ScannerController
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.SlateBorder
import com.clearscan.pdf.ui.theme.SlateInk
import com.clearscan.pdf.ui.theme.SlateSubtle
import com.clearscan.pdf.ui.theme.SurfaceMuted
import com.clearscan.pdf.ui.theme.SurfaceWhite
import com.clearscan.pdf.ui.theme.TealContainer
import com.clearscan.pdf.ui.theme.TealDark
import com.clearscan.pdf.ui.theme.TealOnContainer
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    page: ScannedPage,
    pageIndex: Int,
    pageCount: Int,
    preview: EditorPreviewState,
    engineMode: EngineMode,
    openCvReady: Boolean,
    onToggleEngine: () -> Unit,
    onBack: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleCompare: () -> Unit,
    onApplyAllPages: () -> Unit,
    onSelectTab: (EditorTab) -> Unit,
    onSelectPreset: (FilterPreset) -> Unit,
    onUpdateParams: (EnhanceParams) -> Unit,
    onResetParams: () -> Unit,
    onRunAutoDeskew: () -> Unit,
    onResetRectify2D: () -> Unit,
    onSetDocumentAspect: (DocumentAspect) -> Unit,
    onSetManualDeskew: (Float) -> Unit,
    onRotate90: (Int) -> Unit,
    onToggleAutoClean: (Boolean) -> Unit,
    onAutoCleanStrength: (Float) -> Unit,
    onCommitEraseStroke: (EraseStroke) -> Unit,
    onUndoEraseStroke: () -> Unit,
    onClearEraseStrokes: () -> Unit,
    onUpdateCropDraft: (CropQuad) -> Unit,
    onSnapMagnetCrop: () -> Unit,
    onAutoDetectCrop: () -> Unit,
    onSetFullCrop: () -> Unit,
    onApplyCrop: () -> Unit,
    onExtractText: (forceRefresh: Boolean, onDone: (String) -> Unit) -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    // Start minimized so the user gets an unobstructed PDF reading view immediately
    var controlsExpanded by remember(page.id) { mutableStateOf(false) }
    var magneticSnap by remember { mutableStateOf(true) }
    var eraseBrushMode by remember(page.id) { mutableStateOf(true) }
    var eraseBrushRadius by remember(page.id) { mutableFloatStateOf(0.032f) }
    var showOcrDialog by remember(page.id) { mutableStateOf(false) }
    var ocrLoading by remember(page.id) { mutableStateOf(false) }
    var ocrTextDraft by remember(page.id, page.extractedText) { mutableStateOf(page.extractedText) }
    val showExpandedPanel = controlsExpanded ||
        preview.activeTab == EditorTab.CROP ||
        preview.activeTab == EditorTab.CLEAN

    Scaffold(
        containerColor = Color(0xFF0F172A),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TealPrimary,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali")
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onPrevPage,
                            enabled = pageIndex > 0,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronLeft,
                                contentDescription = "Halaman sebelumnya",
                                tint = if (pageIndex > 0) Color.White else Color.White.copy(alpha = 0.35f)
                            )
                        }
                        Text(
                            text = "Hal ${pageIndex + 1}/$pageCount",
                            style = MaterialTheme.typography.titleMedium.copy(color = Color.White)
                        )
                        IconButton(
                            onClick = onNextPage,
                            enabled = pageIndex < pageCount - 1,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = "Halaman berikutnya",
                                tint = if (pageIndex < pageCount - 1) Color.White else Color.White.copy(alpha = 0.35f)
                            )
                        }
                    }
                },
                actions = {
                    if (preview.activeTab != EditorTab.CROP) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.18f),
                            modifier = Modifier
                                .padding(end = 5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    showOcrDialog = true
                                    if (page.extractedText.isBlank()) {
                                        ocrLoading = true
                                        onExtractText(false) { res ->
                                            ocrTextDraft = res
                                            ocrLoading = false
                                        }
                                    } else {
                                        ocrTextDraft = page.extractedText
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Description,
                                    contentDescription = "Lihat Teks OCR",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Teks",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (preview.compareOriginal) Color.White else Color.White.copy(alpha = 0.18f),
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .clickable(onClick = onToggleCompare)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Compare,
                                    contentDescription = null,
                                    tint = if (preview.compareOriginal) TealPrimary else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (preview.compareOriginal) "Asli" else "Hasil",
                                    color = if (preview.compareOriginal) TealPrimary else Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }
                    if (pageCount > 1) {
                        TextButton(onClick = onApplyAllPages) {
                            Icon(
                                imageVector = Icons.Rounded.DoneAll,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Semua",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Preview viewport
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF1E293B)),
                contentAlignment = Alignment.Center
            ) {
                if (preview.deskewAnim != null) {
                    DeskewProcessOverlay(
                        anim = preview.deskewAnim,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (preview.activeTab == EditorTab.CROP) {
                    val cropBitmap = preview.rawRotatedBitmap?.takeUnless { it.isRecycled }
                        ?: preview.originalBitmap?.takeUnless { it.isRecycled }
                    if (cropBitmap != null) {
                        CropOverlayCanvas(
                            bitmap = cropBitmap,
                            quad = preview.cropDraft,
                            onQuadChange = onUpdateCropDraft,
                            magneticSnapEnabled = magneticSnap,
                            onToggleMagneticSnap = { magneticSnap = !magneticSnap },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp)
                        )
                    } else {
                        CircularProgressIndicator(color = EmeraldAccent)
                    }
                } else if (preview.activeTab == EditorTab.CLEAN && !preview.compareOriginal) {
                    ManualEraseOverlayCanvas(
                        bitmap = preview.processedBitmap,
                        pageKey = page.id,
                        brushMode = eraseBrushMode,
                        brushRadiusNorm = eraseBrushRadius,
                        onCommitStroke = onCommitEraseStroke,
                        modifier = Modifier.fillMaxSize()
                    )

                    val cleanPill = buildString {
                        append(page.enhanceParams.preset.label)
                        if (page.cleanParams.autoRemoveBlackMarks) append(" • Auto Bersih")
                        val count = page.cleanParams.eraseStrokes.size
                        if (count > 0) append(" • $count kuas")
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.56f),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp)
                    ) {
                        Text(
                            text = cleanPill,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                } else {
                    val activeBitmap = if (preview.compareOriginal) {
                        preview.originalBitmap
                    } else {
                        preview.processedBitmap
                    }

                    ZoomablePreview(
                        bitmap = activeBitmap,
                        pageKey = page.id,
                        canPrevPage = pageIndex > 0,
                        canNextPage = pageIndex < pageCount - 1,
                        controlsExpanded = controlsExpanded,
                        onPrevPage = onPrevPage,
                        onNextPage = onNextPage,
                        onExpandControls = { controlsExpanded = true },
                        onCollapseControls = {
                            if (preview.activeTab == EditorTab.CROP || preview.activeTab == EditorTab.CLEAN) {
                                onSelectTab(EditorTab.MAGIC_COLOR)
                            }
                            controlsExpanded = false
                        },
                        onTapToggleControls = { controlsExpanded = !controlsExpanded },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Status pill overlay (tucked gently at top when reading)
                    val pillText = if (preview.compareOriginal) {
                        "Asli (Sebelum)"
                    } else {
                        val anglePart = when {
                            page.rectifyQuad != null -> " • Rata 2D"
                            abs(page.deskewAngle) >= 0.1f -> " • ${ScannerController.formatAngle(page.deskewAngle)}"
                            else -> ""
                        }
                        val cleanPart = if (page.cleanParams.isActive) " • Bersih" else ""
                        "${page.enhanceParams.preset.label}$anglePart$cleanPart"
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.56f),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp)
                    ) {
                        Text(
                            text = if (!preview.compareOriginal && preview.isHdReady) "$pillText • HD" else pillText,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }

                    // Subtle reading hint pill when minimized
                    if (!showExpandedPanel) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.42f),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                        ) {
                            Text(
                                text = if (pageCount > 1) {
                                    "Geser kiri/kanan: ganti hal • Geser atas: pengaturan"
                                } else {
                                    "Geser ke atas atau ketuk untuk pengaturan"
                                },
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                if (preview.isRendering && preview.deskewAnim == null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = if (showExpandedPanel) 12.dp else 36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = EmeraldAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Memproses HD...",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            // Collapsible Bottom Panel vs Sleek Minimized Bar
            Surface(
                color = SurfaceWhite,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (!showExpandedPanel) {
                        // Compact minimized bar with grab handle + swipe-up gesture to open settings
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pointerInput(Unit) {
                                    var totalDy = 0f
                                    detectVerticalDragGestures(
                                        onDragStart = { totalDy = 0f },
                                        onDragEnd = {
                                            if (totalDy < -28.dp.toPx()) {
                                                controlsExpanded = true
                                            }
                                            totalDy = 0f
                                        },
                                        onDragCancel = { totalDy = 0f },
                                        onVerticalDrag = { _, dragAmount ->
                                            totalDy += dragAmount
                                        }
                                    )
                                },
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .width(32.dp)
                                    .height(3.5.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(SlateBorder)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = { controlsExpanded = true },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TealPrimary,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier.height(44.dp)
                                ) {
                                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Ubah", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
                                }

                                MinimizedTabChip(
                                    icon = Icons.Rounded.AutoFixHigh,
                                    label = "Filter",
                                    selected = preview.activeTab == EditorTab.MAGIC_COLOR,
                                    onClick = {
                                        onSelectTab(EditorTab.MAGIC_COLOR)
                                        controlsExpanded = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                MinimizedTabChip(
                                    icon = Icons.Rounded.Straighten,
                                    label = "Rata",
                                    selected = preview.activeTab == EditorTab.DESKEW,
                                    onClick = {
                                        onSelectTab(EditorTab.DESKEW)
                                        controlsExpanded = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                MinimizedTabChip(
                                    icon = Icons.Rounded.CleaningServices,
                                    label = "Bersih",
                                    selected = preview.activeTab == EditorTab.CLEAN || page.cleanParams.isActive,
                                    onClick = {
                                        onSelectTab(EditorTab.CLEAN)
                                        controlsExpanded = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                MinimizedTabChip(
                                    icon = Icons.Rounded.Crop,
                                    label = "Potong",
                                    selected = false,
                                    onClick = {
                                        onSelectTab(EditorTab.CROP)
                                        controlsExpanded = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else {
                        AnimatedVisibility(
                            visible = true,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                // Collapse header bar (supports tap and swipe-down to minimize)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerInput(preview.activeTab) {
                                            var totalDy = 0f
                                            detectVerticalDragGestures(
                                                onDragStart = { totalDy = 0f },
                                                onDragEnd = {
                                                    if (totalDy > 28.dp.toPx()) {
                                                        if (preview.activeTab == EditorTab.CROP || preview.activeTab == EditorTab.CLEAN) {
                                                            onSelectTab(EditorTab.MAGIC_COLOR)
                                                        }
                                                        controlsExpanded = false
                                                    }
                                                    totalDy = 0f
                                                },
                                                onDragCancel = { totalDy = 0f },
                                                onVerticalDrag = { _, dragAmount ->
                                                    totalDy += dragAmount
                                                }
                                            )
                                        }
                                        .clickable {
                                            if (preview.activeTab == EditorTab.CROP || preview.activeTab == EditorTab.CLEAN) {
                                                onSelectTab(EditorTab.MAGIC_COLOR)
                                            }
                                            controlsExpanded = false
                                        }
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Spacer(Modifier.width(64.dp))
                                    Box(
                                        modifier = Modifier
                                            .width(36.dp)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(SlateBorder)
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "Tutup",
                                            style = MaterialTheme.typography.labelSmall.copy(color = SlateSubtle)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = "Minimalkan pengaturan",
                                            tint = SlateSubtle,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                TabRow(
                                    selectedTabIndex = preview.activeTab.ordinal,
                                    containerColor = SurfaceWhite,
                                    contentColor = TealPrimary,
                                    indicator = { tabPositions ->
                                        TabRowDefaults.SecondaryIndicator(
                                            modifier = Modifier.tabIndicatorOffset(tabPositions[preview.activeTab.ordinal]),
                                            color = TealPrimary
                                        )
                                    }
                                ) {
                                    EditorTab.entries.forEach { tab ->
                                        val icon = when (tab) {
                                            EditorTab.MAGIC_COLOR -> Icons.Rounded.AutoFixHigh
                                            EditorTab.DESKEW -> Icons.Rounded.Straighten
                                            EditorTab.CLEAN -> Icons.Rounded.CleaningServices
                                            EditorTab.CROP -> Icons.Rounded.Crop
                                        }
                                        Tab(
                                            selected = preview.activeTab == tab,
                                            onClick = { onSelectTab(tab) },
                                            text = {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Text(
                                                        text = tab.label,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }

                                when (preview.activeTab) {
                                    EditorTab.MAGIC_COLOR -> MagicColorPanel(
                                        params = page.enhanceParams,
                                        engineMode = engineMode,
                                        openCvReady = openCvReady,
                                        onToggleEngine = onToggleEngine,
                                        onSelectPreset = onSelectPreset,
                                        onUpdateParams = onUpdateParams,
                                        onReset = onResetParams
                                    )

                                    EditorTab.DESKEW -> DeskewPanel(
                                        page = page,
                                        isAnimating = preview.deskewAnim != null,
                                        onRunAutoDeskew = onRunAutoDeskew,
                                        onResetRectify2D = onResetRectify2D,
                                        onSetDocumentAspect = onSetDocumentAspect,
                                        onSetManualDeskew = onSetManualDeskew,
                                        onRotate90 = onRotate90
                                    )

                                    EditorTab.CLEAN -> CleanPanel(
                                        cleanParams = page.cleanParams,
                                        brushMode = eraseBrushMode,
                                        brushRadiusNorm = eraseBrushRadius,
                                        onToggleAutoClean = onToggleAutoClean,
                                        onAutoCleanStrength = onAutoCleanStrength,
                                        onSetBrushMode = { eraseBrushMode = it },
                                        onBrushRadiusChange = { eraseBrushRadius = it },
                                        onUndoStroke = onUndoEraseStroke,
                                        onClearStrokes = onClearEraseStrokes
                                    )

                                    EditorTab.CROP -> CropPanel(
                                        magneticSnap = magneticSnap,
                                        onToggleMagneticSnap = { magneticSnap = !magneticSnap },
                                        onSnapMagnet = onSnapMagnetCrop,
                                        onAutoDetect = onAutoDetectCrop,
                                        onFullCrop = onSetFullCrop,
                                        onApplyCrop = onApplyCrop
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showOcrDialog) {
        val displayText = ocrTextDraft.ifBlank { page.extractedText }
        val wordCount = if (displayText.isBlank()) 0 else displayText.trim().split(Regex("\\s+")).size
        val lineCount = if (displayText.isBlank()) 0 else displayText.lines().count { it.isNotBlank() }
        AlertDialog(
            onDismissRequest = { showOcrDialog = false },
            containerColor = SurfaceWhite,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Teks Terdeteksi (AI)",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    if (!ocrLoading && wordCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TealContainer
                        ) {
                            Text(
                                text = "$lineCount baris • $wordCount kata",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = TealOnContainer,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            },
            text = {
                if (ocrLoading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = TealPrimary,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Membaca teks dengan AI Neural...",
                            style = MaterialTheme.typography.bodyMedium.copy(color = SlateInk)
                        )
                    }
                } else if (displayText.isBlank()) {
                    Text(
                        text = "Tidak ada teks terbaca pada halaman ini (misalnya gambar ilustrasi murni atau foto polos).",
                        style = MaterialTheme.typography.bodySmall.copy(color = SlateSubtle)
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SurfaceMuted,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = displayText,
                                style = MaterialTheme.typography.bodySmall.copy(color = SlateInk),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !ocrLoading && displayText.isNotBlank(),
                    onClick = {
                        clipboardManager.setText(AnnotatedString(displayText))
                        showOcrDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Salin Semua")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !ocrLoading,
                        onClick = {
                            ocrLoading = true
                            onExtractText(true) { res ->
                                ocrTextDraft = res
                                ocrLoading = false
                            }
                        }
                    ) {
                        Text("Deteksi Ulang", color = TealDark)
                    }
                    TextButton(onClick = { showOcrDialog = false }) {
                        Text("Tutup", color = SlateSubtle)
                    }
                }
            }
        )
    }
}

@Composable
private fun MinimizedTabChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) TealContainer else SurfaceMuted,
        border = BorderStroke(1.dp, if (selected) TealPrimary.copy(alpha = 0.35f) else SlateBorder),
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) TealDark else SlateInk,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (selected) TealOnContainer else SlateInk,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ZoomablePreview(
    bitmap: Bitmap?,
    pageKey: String,
    canPrevPage: Boolean,
    canNextPage: Boolean,
    controlsExpanded: Boolean,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onExpandControls: () -> Unit,
    onCollapseControls: () -> Unit,
    onTapToggleControls: () -> Unit,
    modifier: Modifier = Modifier
) {
    var scale by remember(pageKey) { mutableFloatStateOf(1f) }
    var offset by remember(pageKey) { mutableStateOf(Offset.Zero) }
    var swipeOffsetX by remember(pageKey) { mutableFloatStateOf(0f) }

    val curCanPrev by rememberUpdatedState(canPrevPage)
    val curCanNext by rememberUpdatedState(canNextPage)
    val curExpanded by rememberUpdatedState(controlsExpanded)
    val curOnPrev by rememberUpdatedState(onPrevPage)
    val curOnNext by rememberUpdatedState(onNextPage)
    val curOnExpand by rememberUpdatedState(onExpandControls)
    val curOnCollapse by rememberUpdatedState(onCollapseControls)
    val curOnTapToggle by rememberUpdatedState(onTapToggleControls)

    Box(
        modifier = modifier
            .pointerInput(pageKey) {
                detectTapGestures(
                    onTap = { curOnTapToggle() },
                    onDoubleTap = {
                        scale = 1f
                        offset = Offset.Zero
                        swipeOffsetX = 0f
                    }
                )
            }
            .pointerInput(pageKey) {
                val touchSlop = viewConfiguration.touchSlop
                val horizThresh = 72.dp.toPx()
                val vertThresh = 54.dp.toPx()
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var totalDragX = 0f
                    var totalDragY = 0f
                    var hadMultiTouch = false
                    var gestureLocked: String? = null

                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) hadMultiTouch = true

                        if (pressedCount >= 2 || scale > 1.04f) {
                            gestureLocked = "ZOOM_PAN"
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = nextScale
                            offset = if (nextScale > 1.02f) offset + pan else Offset.Zero
                            swipeOffsetX = 0f
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (!hadMultiTouch && pressedCount == 1) {
                            val change = event.changes.first()
                            val delta = change.positionChange()
                            if (delta != Offset.Zero) {
                                totalDragX += delta.x
                                totalDragY += delta.y
                                if (gestureLocked == null && hypot(totalDragX, totalDragY) > touchSlop) {
                                    gestureLocked = if (abs(totalDragX) >= abs(totalDragY) * 1.15f) {
                                        "SWIPE_H"
                                    } else {
                                        "SWIPE_V"
                                    }
                                }
                                if (gestureLocked != null) {
                                    change.consume()
                                    if (gestureLocked == "SWIPE_H") {
                                        val movingToNext = totalDragX < 0f
                                        val allowed = if (movingToNext) curCanNext else curCanPrev
                                        swipeOffsetX = if (allowed) {
                                            (totalDragX * 0.45f).coerceIn(-140f, 140f)
                                        } else {
                                            (totalDragX * 0.14f).coerceIn(-36f, 36f)
                                        }
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (!hadMultiTouch && scale <= 1.04f) {
                        when (gestureLocked) {
                            "SWIPE_H" -> {
                                if (totalDragX <= -horizThresh && curCanNext) {
                                    curOnNext()
                                } else if (totalDragX >= horizThresh && curCanPrev) {
                                    curOnPrev()
                                }
                            }
                            "SWIPE_V" -> {
                                if (totalDragY <= -vertThresh && !curExpanded) {
                                    curOnExpand()
                                } else if (totalDragY >= vertThresh && curExpanded) {
                                    curOnCollapse()
                                }
                            }
                        }
                    }
                    swipeOffsetX = 0f
                }
            }
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Pratinjau dokumen",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x + swipeOffsetX,
                        translationY = offset.y
                    )
            )
        } else {
            CircularProgressIndicator(color = EmeraldAccent)
        }
    }
}

@Composable
private fun MagicColorPanel(
    params: EnhanceParams,
    engineMode: EngineMode,
    openCvReady: Boolean,
    onToggleEngine: () -> Unit,
    onSelectPreset: (FilterPreset) -> Unit,
    onUpdateParams: (EnhanceParams) -> Unit,
    onReset: () -> Unit
) {
    val isColorMode = params.preset != FilterPreset.BW_DOCUMENT &&
        params.preset != FilterPreset.BW_CRISP &&
        params.preset != FilterPreset.GRAYSCALE &&
        params.preset != FilterPreset.ECO_PRINT

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(292.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Rich visual template cards row (11 templates)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterPreset.entries.forEach { preset ->
                FilterTemplateCard(
                    preset = preset,
                    selected = params.preset == preset,
                    onClick = { onSelectPreset(preset) }
                )
            }
        }

        // Header + engine switcher + reset button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Pengaturan Halus",
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = SlateSubtle,
                        fontWeight = FontWeight.SemiBold
                    )
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (engineMode == EngineMode.OPENCV_AI_HD) TealContainer else SurfaceMuted,
                    border = BorderStroke(
                        1.dp,
                        if (engineMode == EngineMode.OPENCV_AI_HD) TealPrimary.copy(alpha = 0.4f) else SlateBorder
                    ),
                    modifier = Modifier.clickable(enabled = openCvReady, onClick = onToggleEngine)
                ) {
                    Text(
                        text = if (engineMode == EngineMode.OPENCV_AI_HD) "OpenCV HD" else "Klasik",
                        color = if (engineMode == EngineMode.OPENCV_AI_HD) TealOnContainer else SlateSubtle,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            TextButton(
                onClick = onReset,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp), tint = TealPrimary)
                Spacer(Modifier.width(4.dp))
                Text("Reset", color = TealPrimary, style = MaterialTheme.typography.labelSmall)
            }
        }

        EnhanceSliderRow(
            icon = Icons.Rounded.AutoAwesome,
            label = "Pemutih Kertas",
            value = params.paperWhiten,
            valueRange = 0f..1f,
            valueText = "${(params.paperWhiten * 100).roundToInt()}%",
            onValueChange = { onUpdateParams(params.copy(paperWhiten = it)) }
        )

        EnhanceSliderRow(
            icon = Icons.Rounded.Brightness6,
            label = "Kecerahan",
            value = params.brightness,
            valueRange = -0.5f..0.5f,
            valueText = formatSignedInt((params.brightness * 100).roundToInt()),
            onValueChange = { onUpdateParams(params.copy(brightness = it)) }
        )

        EnhanceSliderRow(
            icon = Icons.Rounded.Contrast,
            label = "Kontras",
            value = params.contrast,
            valueRange = -0.5f..0.5f,
            valueText = formatSignedInt((params.contrast * 100).roundToInt()),
            onValueChange = { onUpdateParams(params.copy(contrast = it)) }
        )

        EnhanceSliderRow(
            icon = Icons.Rounded.Tune,
            label = "Ketajaman Tinta",
            value = params.inkDetail,
            valueRange = 0f..1f,
            valueText = "${(params.inkDetail * 100).roundToInt()}%",
            onValueChange = { onUpdateParams(params.copy(inkDetail = it)) }
        )

        if (isColorMode) {
            EnhanceSliderRow(
                icon = Icons.Rounded.Palette,
                label = "Vibransi Warna",
                value = params.colorVibrance,
                valueRange = 0f..1f,
                valueText = "${(params.colorVibrance * 100).roundToInt()}%",
                onValueChange = { onUpdateParams(params.copy(colorVibrance = it)) }
            )
        }
    }
}

@Composable
private fun FilterTemplateCard(
    preset: FilterPreset,
    selected: Boolean,
    onClick: () -> Unit
) {
    val (bg, line, accent) = when (preset) {
        FilterPreset.ORIGINAL -> Triple(Color(0xFFEDE4CE), Color(0xFF78716C), Color(0xFF3B82F6))
        FilterPreset.CAMSCAN_PRO -> Triple(Color(0xFFFDF2F8), Color(0xFF0F172A), Color(0xFFEC4899))
        FilterPreset.AI_CLARITY -> Triple(Color(0xFFFFFFFF), Color(0xFF0F172A), Color(0xFF0D9488))
        FilterPreset.MAGIC_COLOR -> Triple(Color(0xFFFEFEFE), Color(0xFF1E293B), Color(0xFF2563EB))
        FilterPreset.SHARPEN -> Triple(Color(0xFFFFFFFF), Color(0xFF020617), Color(0xFF059669))
        FilterPreset.WHITE_PAPER -> Triple(Color(0xFFFFFFFF), Color(0xFF334155), Color(0xFF64748B))
        FilterPreset.NO_SHADOW -> Triple(Color(0xFFFAFBFD), Color(0xFF475569), Color(0xFF0284C7))
        FilterPreset.LIGHTEN -> Triple(Color(0xFFFDFBF6), Color(0xFF64748B), Color(0xFFD97706))
        FilterPreset.BW_DOCUMENT -> Triple(Color(0xFFFFFFFF), Color(0xFF111827), Color(0xFF111827))
        FilterPreset.BW_CRISP -> Triple(Color(0xFFFFFFFF), Color(0xFF000000), Color(0xFF000000))
        FilterPreset.GRAYSCALE -> Triple(Color(0xFFF3F4F6), Color(0xFF374151), Color(0xFF6B7280))
        FilterPreset.ECO_PRINT -> Triple(Color(0xFFFFFFFF), Color(0xFF6B7280), Color(0xFF9CA3AF))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) TealContainer else SurfaceMuted,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) TealPrimary else SlateBorder),
        modifier = Modifier
            .width(78.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Mini document preview swatch
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = bg,
                border = BorderStroke(0.75.dp, Color(0xFFCBD5E1)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth(0.75f).height(3.dp).background(line, RoundedCornerShape(2.dp)))
                    Box(modifier = Modifier.fillMaxWidth(0.95f).height(2.dp).background(line.copy(alpha = 0.72f), RoundedCornerShape(2.dp)))
                    Box(modifier = Modifier.fillMaxWidth(0.85f).height(2.dp).background(line.copy(alpha = 0.72f), RoundedCornerShape(2.dp)))
                    Spacer(Modifier.height(1.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.width(18.dp).height(2.5.dp).background(accent, RoundedCornerShape(2.dp)))
                        Box(modifier = Modifier.size(7.dp).background(accent.copy(alpha = 0.85f), RoundedCornerShape(999.dp)))
                    }
                }
            }
            Text(
                text = preset.label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (selected) TealOnContainer else SlateInk,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun EnhanceSliderRow(
    icon: ImageVector,
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = TealPrimary
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = SlateInk,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = TealDark,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = TealPrimary,
                activeTrackColor = TealPrimary,
                inactiveTrackColor = SlateBorder
            )
        )
    }
}

@Composable
private fun DeskewPanel(
    page: ScannedPage,
    isAnimating: Boolean,
    onRunAutoDeskew: () -> Unit,
    onResetRectify2D: () -> Unit,
    onSetDocumentAspect: (DocumentAspect) -> Unit,
    onSetManualDeskew: (Float) -> Unit,
    onRotate90: (Int) -> Unit
) {
    var localAngle by remember(page.id, page.deskewAngle) { mutableFloatStateOf(page.deskewAngle) }
    LaunchedEffect(page.deskewAngle) { localAngle = page.deskewAngle }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onRunAutoDeskew,
            enabled = !isAnimating,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary, contentColor = Color.White)
        ) {
            if (isAnimating) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Sedang Menyejajarkan...", fontWeight = FontWeight.SemiBold, maxLines = 1)
            } else {
                Icon(Icons.Rounded.Straighten, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Rata Cetak Otomatis (Teks & Tabel)", fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SurfaceMuted,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = page.deskewSummary.ifEmpty {
                        "Sudut terdeteksi: ${ScannerController.formatAngle(page.detectedDeskewAngle)}"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(color = SlateInk),
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (page.rectifyQuad != null) {
                        TextButton(
                            onClick = onResetRectify2D,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(24.dp)
                        ) {
                            Text("Reset 2D", color = TealPrimary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text(
                        text = when {
                            page.rectifyQuad != null -> "Rata 2D Aktif"
                            page.autoDeskewEnabled -> "Otomatis Aktif"
                            else -> "Manual"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TealDark,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = "Proporsi Dokumen",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = SlateInk,
                    fontWeight = FontWeight.Medium
                )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DocumentAspect.entries.forEach { aspect ->
                    val selected = page.documentAspect == aspect
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) TealContainer else SurfaceMuted,
                        border = BorderStroke(
                            1.dp,
                            if (selected) TealPrimary else SlateBorder
                        ),
                        modifier = Modifier
                            .height(34.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSetDocumentAspect(aspect) }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) {
                            Text(
                                text = aspect.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) TealOnContainer else SlateInk,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Rotasi Halus: ${ScannerController.formatAngle(localAngle)}",
                    style = MaterialTheme.typography.labelMedium.copy(color = SlateInk)
                )
                TextButton(
                    onClick = {
                        localAngle = 0f
                        onSetManualDeskew(0f)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = TealPrimary
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("0,0°", color = TealPrimary, style = MaterialTheme.typography.labelSmall)
                }
            }
            Slider(
                value = localAngle,
                onValueChange = { localAngle = (it * 10f).roundToInt() / 10f },
                onValueChangeFinished = { onSetManualDeskew(localAngle) },
                valueRange = -20f..20f,
                modifier = Modifier.height(30.dp),
                colors = SliderDefaults.colors(
                    thumbColor = TealPrimary,
                    activeTrackColor = TealPrimary,
                    inactiveTrackColor = SlateBorder
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { onRotate90(-90) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.AutoMirrored.Rounded.RotateLeft, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Putar -90°")
            }
            OutlinedButton(
                onClick = { onRotate90(90) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Putar +90°")
            }
        }
    }
}

@Composable
private fun CleanPanel(
    cleanParams: CleanParams,
    brushMode: Boolean,
    brushRadiusNorm: Float,
    onToggleAutoClean: (Boolean) -> Unit,
    onAutoCleanStrength: (Float) -> Unit,
    onSetBrushMode: (Boolean) -> Unit,
    onBrushRadiusChange: (Float) -> Unit,
    onUndoStroke: () -> Unit,
    onClearStrokes: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(292.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Section 1: Optional Automatic Black-Mark Removal (OFF by default)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (cleanParams.autoRemoveBlackMarks) TealContainer.copy(alpha = 0.55f) else SurfaceMuted,
            border = BorderStroke(
                1.dp,
                if (cleanParams.autoRemoveBlackMarks) TealPrimary.copy(alpha = 0.35f) else SlateBorder
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Hapus Hitam Otomatis (Opsional)",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = SlateInk,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = Color(0xFFB45309),
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Matikan jika ada teks pinggir ikut terhapus.",
                                style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF92400E))
                            )
                        }
                    }
                    Switch(
                        checked = cleanParams.autoRemoveBlackMarks,
                        onCheckedChange = onToggleAutoClean,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = TealPrimary
                        )
                    )
                }

                if (cleanParams.autoRemoveBlackMarks) {
                    EnhanceSliderRow(
                        icon = Icons.Rounded.CleaningServices,
                        label = "Jangkauan Bersih",
                        value = cleanParams.autoStrength,
                        valueRange = 0.25f..1.0f,
                        valueText = "${(cleanParams.autoStrength * 100).roundToInt()}%",
                        onValueChange = onAutoCleanStrength
                    )
                }
            }
        }

        HorizontalDivider(color = SlateBorder)

        // Section 2: Manual White-Out Brush (Zoom-preserving)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Kuas Hapus Manual",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = SlateInk,
                    fontWeight = FontWeight.SemiBold
                )
            )
            if (cleanParams.eraseStrokes.isNotEmpty()) {
                Text(
                    text = "${cleanParams.eraseStrokes.size} coretan",
                    style = MaterialTheme.typography.labelSmall.copy(color = TealDark, fontWeight = FontWeight.Medium)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeToggleChip(
                icon = Icons.Rounded.Brush,
                label = "Kuas Hapus",
                selected = brushMode,
                onClick = { onSetBrushMode(true) },
                modifier = Modifier.weight(1f)
            )
            ModeToggleChip(
                icon = Icons.Rounded.Pinch,
                label = "Zoom / Geser",
                selected = !brushMode,
                onClick = { onSetBrushMode(false) },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrushSizeChip("Kecil", 6.dp, abs(brushRadiusNorm - 0.018f) < 0.006f, { onBrushRadiusChange(0.018f) }, Modifier.weight(1f))
            BrushSizeChip("Sedang", 10.dp, abs(brushRadiusNorm - 0.032f) < 0.008f, { onBrushRadiusChange(0.032f) }, Modifier.weight(1f))
            BrushSizeChip("Besar", 14.dp, abs(brushRadiusNorm - 0.056f) < 0.012f, { onBrushRadiusChange(0.056f) }, Modifier.weight(1f))
        }

        EnhanceSliderRow(
            icon = Icons.Rounded.Brush,
            label = "Ukuran Kuas",
            value = brushRadiusNorm,
            valueRange = 0.010f..0.085f,
            valueText = "${(brushRadiusNorm * 1000).roundToInt()}",
            onValueChange = onBrushRadiusChange
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onUndoStroke,
                enabled = cleanParams.eraseStrokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (cleanParams.eraseStrokes.isEmpty()) "Undo" else "Undo (${cleanParams.eraseStrokes.size})",
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            OutlinedButton(
                onClick = onClearStrokes,
                enabled = cleanParams.eraseStrokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Reset Kuas", maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ModeToggleChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) TealPrimary else SurfaceMuted,
        border = BorderStroke(1.dp, if (selected) TealPrimary else SlateBorder),
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color.White else SlateInk,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (selected) Color.White else SlateInk,
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun BrushSizeChip(
    label: String,
    dotSize: androidx.compose.ui.unit.Dp,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) TealContainer else SurfaceMuted,
        border = BorderStroke(1.dp, if (selected) TealPrimary else SlateBorder),
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .background(if (selected) TealPrimary else SlateSubtle, CircleShape)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (selected) TealOnContainer else SlateInk,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CropPanel(
    magneticSnap: Boolean,
    onToggleMagneticSnap: () -> Unit,
    onSnapMagnet: () -> Unit,
    onAutoDetect: () -> Unit,
    onFullCrop: () -> Unit,
    onApplyCrop: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Seret sudut/sisi untuk merapikan kertas.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (magneticSnap) Color(0xFFFEF3C7) else SurfaceMuted,
                border = BorderStroke(1.dp, if (magneticSnap) Color(0xFFF59E0B) else SlateBorder),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onToggleMagneticSnap)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (magneticSnap) Color(0xFFB45309) else SlateSubtle,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (magneticSnap) "Magnet ON" else "Magnet OFF",
                        color = if (magneticSnap) Color(0xFF92400E) else SlateSubtle,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onSnapMagnet,
                modifier = Modifier.weight(1.15f),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xFFFEF3C7),
                    contentColor = Color(0xFF92400E)
                )
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Kunci Magnet", maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
            }
            FilledTonalButton(
                onClick = onAutoDetect,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = TealContainer,
                    contentColor = TealOnContainer
                )
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Deteksi", maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
            }
            OutlinedButton(
                onClick = onFullCrop,
                modifier = Modifier.weight(0.85f),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Penuh", maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
            }
        }
        Button(
            onClick = onApplyCrop,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary, contentColor = Color.White)
        ) {
            Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Terapkan Potongan", fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun formatSignedInt(value: Int): String = if (value > 0) "+$value" else "$value"

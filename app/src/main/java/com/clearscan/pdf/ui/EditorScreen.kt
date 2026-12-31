package com.clearscan.pdf.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.FilterBAndW
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.PointF2D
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
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    page: ScannedPage,
    pageIndex: Int,
    pageCount: Int,
    preview: EditorPreviewState,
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
    onSetManualDeskew: (Float) -> Unit,
    onRotate90: (Int) -> Unit,
    onUpdateCropDraft: (CropQuad) -> Unit,
    onAutoDetectCrop: () -> Unit,
    onSetFullCrop: () -> Unit,
    onApplyCrop: () -> Unit
) {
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
                if (preview.activeTab == EditorTab.CROP && preview.rawRotatedBitmap != null) {
                    CropOverlayCanvas(
                        bitmap = preview.rawRotatedBitmap,
                        quad = preview.cropDraft,
                        onQuadChange = onUpdateCropDraft,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                    )
                } else {
                    val activeBitmap = if (preview.compareOriginal) {
                        preview.originalBitmap
                    } else {
                        preview.processedBitmap
                    }

                    ZoomablePreview(
                        bitmap = activeBitmap,
                        pageKey = page.id,
                        modifier = Modifier.fillMaxSize()
                    )

                    // Status pill overlay
                    val pillText = if (preview.compareOriginal) {
                        "Asli (Sebelum)"
                    } else {
                        val anglePart = if (abs(page.deskewAngle) >= 0.1f) {
                            " • ${ScannerController.formatAngle(page.deskewAngle)}"
                        } else ""
                        "${page.enhanceParams.preset.label}$anglePart"
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.62f),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                    ) {
                        Text(
                            text = pillText,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                if (preview.isRendering) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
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
                                text = "Memproses...",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            // Bottom 3-tab editor panel
            Surface(
                color = SurfaceWhite,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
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
                                EditorTab.CROP -> Icons.Rounded.Crop
                            }
                            Tab(
                                selected = preview.activeTab == tab,
                                onClick = { onSelectTab(tab) },
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            )
                        }
                    }

                    when (preview.activeTab) {
                        EditorTab.MAGIC_COLOR -> MagicColorPanel(
                            params = page.enhanceParams,
                            onSelectPreset = onSelectPreset,
                            onUpdateParams = onUpdateParams,
                            onReset = onResetParams
                        )

                        EditorTab.DESKEW -> DeskewPanel(
                            page = page,
                            onRunAutoDeskew = onRunAutoDeskew,
                            onSetManualDeskew = onSetManualDeskew,
                            onRotate90 = onRotate90
                        )

                        EditorTab.CROP -> CropPanel(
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

@Composable
private fun ZoomablePreview(
    bitmap: Bitmap?,
    pageKey: String,
    modifier: Modifier = Modifier
) {
    var scale by remember(pageKey) { mutableFloatStateOf(1f) }
    var offset by remember(pageKey) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .pointerInput(pageKey) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = 1f
                        offset = Offset.Zero
                    }
                )
            }
            .pointerInput(pageKey) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    offset = if (nextScale > 1.02f) {
                        offset + pan
                    } else {
                        Offset.Zero
                    }
                }
            }
            .padding(12.dp),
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
                        translationX = offset.x,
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
    onSelectPreset: (FilterPreset) -> Unit,
    onUpdateParams: (EnhanceParams) -> Unit,
    onReset: () -> Unit
) {
    val isColorMode = params.preset != FilterPreset.BW_DOCUMENT && params.preset != FilterPreset.GRAYSCALE

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(275.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Preset chips row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterPreset.entries.forEach { preset ->
                val selected = params.preset == preset
                val presetIcon = when (preset) {
                    FilterPreset.ORIGINAL -> Icons.Rounded.Image
                    FilterPreset.MAGIC_COLOR -> Icons.Rounded.AutoFixHigh
                    FilterPreset.WHITE_PAPER -> Icons.Rounded.BrightnessHigh
                    FilterPreset.LIGHTEN -> Icons.Rounded.WbSunny
                    FilterPreset.BW_DOCUMENT -> Icons.Rounded.Contrast
                    FilterPreset.GRAYSCALE -> Icons.Rounded.FilterBAndW
                }
                FilterChip(
                    selected = selected,
                    onClick = { onSelectPreset(preset) },
                    leadingIcon = {
                        Icon(
                            imageVector = presetIcon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (selected) Color.White else TealDark
                        )
                    },
                    label = {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = TealPrimary,
                        selectedLabelColor = Color.White,
                        selectedLeadingIconColor = Color.White,
                        containerColor = SurfaceMuted,
                        labelColor = SlateInk
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = SlateBorder,
                        selectedBorderColor = TealPrimary
                    )
                )
            }
        }

        // Header + reset button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Pengaturan Halus",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = SlateSubtle,
                    fontWeight = FontWeight.SemiBold
                )
            )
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
    onRunAutoDeskew: () -> Unit,
    onSetManualDeskew: (Float) -> Unit,
    onRotate90: (Int) -> Unit
) {
    var localAngle by remember(page.id, page.deskewAngle) { mutableFloatStateOf(page.deskewAngle) }
    LaunchedEffect(page.deskewAngle) { localAngle = page.deskewAngle }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(
            onClick = onRunAutoDeskew,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary, contentColor = Color.White)
        ) {
            Icon(Icons.Rounded.Straighten, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Jalankan Auto Deskew", fontWeight = FontWeight.SemiBold)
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
                    text = "Sudut terdeteksi: ${ScannerController.formatAngle(page.detectedDeskewAngle)}",
                    style = MaterialTheme.typography.bodySmall.copy(color = SlateInk)
                )
                Text(
                    text = if (page.autoDeskewEnabled) "Otomatis Aktif" else "Manual",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = TealDark,
                        fontWeight = FontWeight.SemiBold
                    )
                )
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
private fun CropPanel(
    onAutoDetect: () -> Unit,
    onFullCrop: () -> Unit,
    onApplyCrop: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Seret 4 titik sudut untuk meluruskan perspektif kertas yang miring.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = onAutoDetect,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = TealContainer,
                    contentColor = TealOnContainer
                )
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Deteksi Otomatis", maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onFullCrop,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, SlateBorder)
            ) {
                Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Penuh", maxLines = 1, style = MaterialTheme.typography.labelMedium)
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

@Composable
private fun CropOverlayCanvas(
    bitmap: Bitmap,
    quad: CropQuad,
    onQuadChange: (CropQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val handleRadiusPx = with(density) { 12.dp.toPx() }
    val hitRadiusPx = with(density) { 38.dp.toPx() }

    val currentQuad by rememberUpdatedState(quad)
    val currentOnChange by rememberUpdatedState(onQuadChange)
    var activeCorner by remember { mutableIntStateOf(-1) }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val scale = min(boxW / bitmap.width.toFloat(), boxH / bitmap.height.toFloat())
        val imgW = bitmap.width * scale
        val imgH = bitmap.height * scale
        val offsetX = (boxW - imgW) * 0.5f
        val offsetY = (boxH - imgH) * 0.5f

        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Potong dokumen",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(imgW, imgH, offsetX, offsetY) {
                        detectDragGestures(
                            onDragStart = { pos ->
                                val corners = currentQuad.asList().map {
                                    Offset(offsetX + it.x * imgW, offsetY + it.y * imgH)
                                }
                                var bestIdx = -1
                                var bestDist = hitRadiusPx
                                corners.forEachIndexed { idx, pt ->
                                    val d = hypot(pos.x - pt.x, pos.y - pt.y)
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestIdx = idx
                                    }
                                }
                                activeCorner = bestIdx
                            },
                            onDragEnd = { activeCorner = -1 },
                            onDragCancel = { activeCorner = -1 },
                            onDrag = { change, dragAmount ->
                                val idx = activeCorner
                                if (idx !in 0..3) return@detectDragGestures
                                change.consume()
                                val pts = currentQuad.asList().toMutableList()
                                val nx = ((pts[idx].x * imgW + dragAmount.x) / imgW).coerceIn(0f, 1f)
                                val ny = ((pts[idx].y * imgH + dragAmount.y) / imgH).coerceIn(0f, 1f)
                                pts[idx] = PointF2D(nx, ny)
                                currentOnChange(CropQuad(pts[0], pts[1], pts[2], pts[3]))
                            }
                        )
                    }
            ) {
                val tl = Offset(offsetX + quad.topLeft.x * imgW, offsetY + quad.topLeft.y * imgH)
                val tr = Offset(offsetX + quad.topRight.x * imgW, offsetY + quad.topRight.y * imgH)
                val br = Offset(offsetX + quad.bottomRight.x * imgW, offsetY + quad.bottomRight.y * imgH)
                val bl = Offset(offsetX + quad.bottomLeft.x * imgW, offsetY + quad.bottomLeft.y * imgH)

                // Dimmed exterior mask using EvenOdd fill
                val maskPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    moveTo(offsetX, offsetY)
                    lineTo(offsetX + imgW, offsetY)
                    lineTo(offsetX + imgW, offsetY + imgH)
                    lineTo(offsetX, offsetY + imgH)
                    close()
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(maskPath, color = Color.Black.copy(alpha = 0.50f))

                // Polygon border
                val borderPath = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(borderPath, color = EmeraldAccent, style = Stroke(width = 4.5f))

                // Corner handles
                listOf(tl, tr, br, bl).forEachIndexed { i, pt ->
                    val isDragging = activeCorner == i
                    drawCircle(
                        color = if (isDragging) Color.White else TealPrimary,
                        radius = if (isDragging) handleRadiusPx * 1.25f else handleRadiusPx,
                        center = pt
                    )
                    drawCircle(
                        color = EmeraldAccent,
                        radius = if (isDragging) handleRadiusPx * 1.25f else handleRadiusPx,
                        center = pt,
                        style = Stroke(width = 4f)
                    )
                }
            }
        }
    }
}

private fun formatSignedInt(value: Int): String = when {
    value > 0 -> "+$value"
    else -> "$value"
}

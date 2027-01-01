package com.clearscan.pdf.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.engine.PointF2D
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.state.ScannedPage
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CameraFlashState(val label: String) {
    AUTO("Auto"),
    ON("Nyala"),
    OFF("Mati"),
    TORCH("Senter")
}

@Composable
fun CameraScreen(
    pages: List<ScannedPage>,
    engineMode: EngineMode,
    neuralDetectorReady: Boolean = false,
    targetDocumentTitle: String? = null,
    processingActive: Boolean = false,
    onCapture: (file: File, liveQuad: CropQuad?, autoProcessMode: Boolean) -> Unit,
    onLaunchMlKit: () -> Unit,
    onPickGallery: () -> Unit,
    onDone: () -> Unit,
    onClose: () -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    var flashState by remember { mutableStateOf(CameraFlashState.OFF) }
    var showGrid by remember { mutableStateOf(false) }
    var autoProcessMode by remember { mutableStateOf(true) }
    var isCapturing by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }

    // Real-time detected document quad + analyzed frame aspect ratio (width/height)
    var liveQuad by remember { mutableStateOf<CropQuad?>(null) }
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    // Apply flash & torch changes cleanly
    LaunchedEffect(flashState, camera, imageCapture) {
        val cam = camera
        val cap = imageCapture
        when (flashState) {
            CameraFlashState.AUTO -> {
                cam?.cameraControl?.enableTorch(false)
                cap?.flashMode = ImageCapture.FLASH_MODE_AUTO
            }
            CameraFlashState.ON -> {
                cam?.cameraControl?.enableTorch(false)
                cap?.flashMode = ImageCapture.FLASH_MODE_ON
            }
            CameraFlashState.OFF -> {
                cam?.cameraControl?.enableTorch(false)
                cap?.flashMode = ImageCapture.FLASH_MODE_OFF
            }
            CameraFlashState.TORCH -> {
                cap?.flashMode = ImageCapture.FLASH_MODE_OFF
                cam?.cameraControl?.enableTorch(true)
            }
        }
    }

    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1100)
            focusPoint = null
        }
    }

    val processingActiveState by rememberUpdatedState(processingActive)

    if (hasPermission) {
        DisposableEffect(lifecycleOwner, engineMode) {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            val mainExecutor = ContextCompat.getMainExecutor(context)
            var boundProvider: ProcessCameraProvider? = null
            var lastAnalyzeMs = 0L
            var smoothedQuad: CropQuad? = null
            var missCount = 0

            providerFuture.addListener({
                runCatching {
                    val provider = providerFuture.get()
                    boundProvider = provider

                    // Request full 4:3 sensor aspect ratio & maximum available resolution
                    val maxResSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                        .build()

                    val analysisResSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                android.util.Size(640, 480),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val preview = Preview.Builder()
                        .setResolutionSelector(maxResSelector)
                        .build()
                        .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                    val capture = ImageCapture.Builder()
                        .setResolutionSelector(maxResSelector)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setJpegQuality(100)
                        .build()

                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(analysisResSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()

                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            if (processingActiveState) return@setAnalyzer
                            val now = System.currentTimeMillis()
                            if (now - lastAnalyzeMs < 130L) return@setAnalyzer
                            lastAnalyzeMs = now

                            val rawBmp = imageProxy.toBitmap()
                            val rotDeg = imageProxy.imageInfo.rotationDegrees
                            val upright = if (rotDeg != 0) {
                                val m = Matrix().apply { postRotate(rotDeg.toFloat()) }
                                val r = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, false)
                                rawBmp.recycle()
                                r
                            } else {
                                rawBmp
                            }

                            val scale = if (max(upright.width, upright.height) > 360) {
                                360f / max(upright.width, upright.height).toFloat()
                            } else 1f
                            val small = if (scale < 1f) {
                                val s = Bitmap.createScaledBitmap(
                                    upright,
                                    max(1, (upright.width * scale).roundToInt()),
                                    max(1, (upright.height * scale).roundToInt()),
                                    true
                                )
                                upright.recycle()
                                s
                            } else upright

                            val aspect = small.width.toFloat() / small.height.toFloat()
                            val detected = ProcessingEngine.detectDocumentQuad(
                                small, engineMode, isLivePreview = true
                            )
                            small.recycle()

                            val nextSmooth = if (detected.isFull()) {
                                missCount++
                                if (missCount >= 3) null else smoothedQuad
                            } else {
                                missCount = 0
                                val prev = smoothedQuad
                                if (prev == null) {
                                    detected
                                } else {
                                    val delta = maxOf(
                                        abs(prev.topLeft.x - detected.topLeft.x),
                                        abs(prev.topLeft.y - detected.topLeft.y),
                                        abs(prev.topRight.x - detected.topRight.x),
                                        abs(prev.topRight.y - detected.topRight.y),
                                        abs(prev.bottomRight.x - detected.bottomRight.x),
                                        abs(prev.bottomRight.y - detected.bottomRight.y),
                                        abs(prev.bottomLeft.x - detected.bottomLeft.x),
                                        abs(prev.bottomLeft.y - detected.bottomLeft.y)
                                    )
                                    val alpha = when {
                                        delta > 0.08f -> 0.62f
                                        delta > 0.025f -> 0.40f
                                        else -> 0.22f
                                    }
                                    lerpQuad(prev, detected, alpha)
                                }
                            }
                            smoothedQuad = nextSmooth

                            mainExecutor.execute {
                                frameAspect = aspect
                                liveQuad = nextSmooth
                            }
                        } catch (_: Throwable) {
                            // Ignore transient frame errors
                        } finally {
                            imageProxy.close()
                        }
                    }

                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        capture,
                        analysis
                    )
                    // Gentle negative EV stops bright paper on darker desks from blowing out
                    val expState = cam.cameraInfo.exposureState
                    if (expState.isExposureCompensationSupported) {
                        val step = expState.exposureCompensationStep.toFloat()
                        if (step > 0f) {
                            val range = expState.exposureCompensationRange
                            val targetIdx = (-0.30f / step).roundToInt().coerceIn(range.lower, range.upper)
                            cam.cameraControl.setExposureCompensationIndex(targetIdx)
                        }
                    }
                    camera = cam
                    imageCapture = capture
                }.onFailure { err ->
                    onError("Kamera gagal dibuka: ${err.message}")
                }
            }, mainExecutor)

            onDispose {
                camera?.cameraControl?.enableTorch(false)
                boundProvider?.unbindAll()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdown() }
    }

    val lastPage = pages.lastOrNull()
    var lastThumb by remember(lastPage?.thumbnailPath, lastPage?.revision) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(lastPage?.thumbnailPath, lastPage?.revision) {
        lastThumb = if (lastPage != null) {
            withContext(Dispatchers.IO) {
                val f = File(lastPage.thumbnailPath)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            }
        } else null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!hasPermission) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = TealPrimary.copy(alpha = 0.2f),
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = "Izin Kamera Diperlukan",
                    style = MaterialTheme.typography.titleLarge.copy(color = Color.White),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Izinkan ClearScan PDF mengakses kamera untuk memindai dokumen secara langsung.",
                    style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.78f)),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                    Text("Berikan Izin Kamera")
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Kembali",
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier
                        .clickable(onClick = onClose)
                        .padding(12.dp)
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top bar (CamScanner-inspired clean dark strip)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Tutup", tint = Color.White)
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Flash toggle
                        IconButton(
                            onClick = {
                                val entries = CameraFlashState.entries
                                flashState = entries[(flashState.ordinal + 1) % entries.size]
                            }
                        ) {
                            val icon = when (flashState) {
                                CameraFlashState.AUTO -> Icons.Rounded.FlashAuto
                                CameraFlashState.ON -> Icons.Rounded.FlashOn
                                CameraFlashState.OFF -> Icons.Rounded.FlashOff
                                CameraFlashState.TORCH -> Icons.Rounded.Highlight
                            }
                            Icon(icon, contentDescription = "Flash ${flashState.label}", tint = Color.White)
                        }

                        // Grid toggle
                        IconButton(onClick = { showGrid = !showGrid }) {
                            Icon(
                                imageVector = if (showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                                contentDescription = "Grid",
                                tint = Color.White
                            )
                        }

                        // HD MAX badge
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Transparent,
                            border = BorderStroke(1.3.dp, Color.White.copy(alpha = 0.9f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(Icons.Rounded.Hd, contentDescription = null, tint = EmeraldAccent, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "MAX",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }

                        // AI ML Kit switch button
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TealPrimary.copy(alpha = 0.9f),
                            modifier = Modifier.clickable(onClick = onLaunchMlKit)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "Scan",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }
                }

                // Center viewfinder with live glowing cyan document polygon
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(camera) {
                                detectTapGestures { offset ->
                                    val cam = camera ?: return@detectTapGestures
                                    val point = previewView.meteringPointFactory.createPoint(offset.x, offset.y)
                                    val action = FocusMeteringAction.Builder(
                                        point,
                                        FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                    )
                                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                        .build()
                                    cam.cameraControl.startFocusAndMetering(action)
                                    focusPoint = offset
                                }
                            }
                    )

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val vw = size.width
                        val vh = size.height
                        // Compute exact FIT_CENTER rectangle of the analyzed 4:3 frame
                        val viewAspect = vw / vh.coerceAtLeast(1f)
                        val drawW: Float
                        val drawH: Float
                        if (viewAspect > frameAspect) {
                            drawH = vh
                            drawW = vh * frameAspect
                        } else {
                            drawW = vw
                            drawH = vw / frameAspect.coerceAtLeast(0.1f)
                        }
                        val ox = (vw - drawW) * 0.5f
                        val oy = (vh - drawH) * 0.5f

                        if (showGrid) {
                            val gc = Color.White.copy(alpha = 0.25f)
                            drawLine(gc, Offset(ox + drawW / 3f, oy), Offset(ox + drawW / 3f, oy + drawH), 1.2f)
                            drawLine(gc, Offset(ox + drawW * 2f / 3f, oy), Offset(ox + drawW * 2f / 3f, oy + drawH), 1.2f)
                            drawLine(gc, Offset(ox, oy + drawH / 3f), Offset(ox + drawW, oy + drawH / 3f), 1.2f)
                            drawLine(gc, Offset(ox, oy + drawH * 2f / 3f), Offset(ox + drawW, oy + drawH * 2f / 3f), 1.2f)
                        }

                        // Real-time glowing cyan polygon (matching CamScanner look)
                        val quad = liveQuad
                        if (quad != null) {
                            val tl = Offset(ox + quad.topLeft.x * drawW, oy + quad.topLeft.y * drawH)
                            val tr = Offset(ox + quad.topRight.x * drawW, oy + quad.topRight.y * drawH)
                            val br = Offset(ox + quad.bottomRight.x * drawW, oy + quad.bottomRight.y * drawH)
                            val bl = Offset(ox + quad.bottomLeft.x * drawW, oy + quad.bottomLeft.y * drawH)

                            val path = Path().apply {
                                moveTo(tl.x, tl.y)
                                lineTo(tr.x, tr.y)
                                lineTo(br.x, br.y)
                                lineTo(bl.x, bl.y)
                                close()
                            }
                            drawPath(path, color = Color(0xFF2DD4BF).copy(alpha = 0.14f))
                            drawPath(path, color = Color(0xFF2DD4BF).copy(alpha = 0.35f), style = Stroke(width = 10f))
                            drawPath(path, color = Color(0xFF2DD4BF), style = Stroke(width = 4.5f))
                            listOf(tl, tr, br, bl).forEach { pt ->
                                drawCircle(color = Color(0xFF2DD4BF), radius = 7f, center = pt)
                            }
                        }

                        focusPoint?.let { pt ->
                            drawCircle(color = EmeraldAccent, radius = 44f, center = pt, style = Stroke(width = 3f))
                            drawCircle(color = Color.White.copy(alpha = 0.85f), radius = 6f, center = pt)
                        }
                    }

                    // Live detection status pill & target document badge
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TealPrimary.copy(alpha = 0.85f)
                        ) {
                            Text(
                                text = if (!targetDocumentTitle.isNullOrBlank()) "Ke: $targetDocumentTitle" else "Dokumen Baru",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.58f)
                        ) {
                            Text(
                                text = when {
                                    processingActive -> "Memproses halaman sebelumnya..."
                                    liveQuad != null && autoProcessMode && neuralDetectorReady && engineMode == EngineMode.OPENCV_AI_HD ->
                                        "AI Deteksi Kertas • Ketuk rana (Auto Proses)"
                                    liveQuad != null && autoProcessMode ->
                                        "Kertas terdeteksi • Ketuk rana (Auto Proses)"
                                    liveQuad != null && neuralDetectorReady && engineMode == EngineMode.OPENCV_AI_HD ->
                                        "AI Deteksi Kertas • Ketuk rana"
                                    liveQuad != null -> "Kertas terdeteksi • Ketuk rana"
                                    else -> "Arahkan ke dokumen penuh"
                                },
                                color = if (liveQuad != null && !processingActive) Color(0xFF5EEAD4) else Color.White.copy(alpha = 0.82f),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Bottom controls (Auto Proses / Atur Potong switcher + CamScanner shutter)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Auto-process vs manual crop mode pill switcher
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF1F2937)
                    ) {
                        Row(modifier = Modifier.padding(3.dp)) {
                            ModePill(
                                label = "Auto Proses",
                                selected = autoProcessMode,
                                onClick = { if (!processingActive) autoProcessMode = true }
                            )
                            ModePill(
                                label = "Atur Potong",
                                selected = !autoProcessMode,
                                onClick = { if (!processingActive) autoProcessMode = false }
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Left: gallery shortcut (if 0 pages) or stacked thumbnail counter
                        if (pages.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .width(88.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !processingActive, onClick = onPickGallery)
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Impor Gambar", tint = Color.White, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.height(2.dp))
                                Text("Galeri", color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .width(88.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.14f))
                                        .border(1.5.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                        .clickable(enabled = !processingActive, onClick = onDone),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (lastThumb != null) {
                                        Image(
                                            bitmap = lastThumb!!.asImageBitmap(),
                                            contentDescription = "Halaman terakhir",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = TealPrimary,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(2.dp)
                                    ) {
                                        Text(
                                            text = "${pages.size}",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Center: Tactile CamScanner-style teal-ringed shutter button
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .border(BorderStroke(4.dp, Color(0xFF2DD4BF)), CircleShape)
                                .clickable(enabled = !isCapturing && !processingActive && imageCapture != null) {
                                    val cap = imageCapture ?: return@clickable
                                    isCapturing = true
                                    val snapQuad = liveQuad
                                    val isAuto = autoProcessMode
                                    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                                    val outFile = File(dir, "cap_${UUID.randomUUID()}.jpg")
                                    val opts = ImageCapture.OutputFileOptions.Builder(outFile).build()
                                    cap.takePicture(
                                        opts,
                                        ContextCompat.getMainExecutor(context),
                                        object : ImageCapture.OnImageSavedCallback {
                                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                                isCapturing = false
                                                onCapture(outFile, snapQuad, isAuto)
                                            }

                                            override fun onError(exception: ImageCaptureException) {
                                                isCapturing = false
                                                outFile.delete()
                                                onError("Gagal mengambil foto: ${exception.message}")
                                            }
                                        }
                                    )
                                }
                                .padding(6.dp)
                                .clip(CircleShape)
                                .background(if (isCapturing || processingActive) EmeraldAccent.copy(alpha = 0.7f) else Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isCapturing) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        // Right: Done button
                        Box(
                            modifier = Modifier.width(88.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Button(
                                onClick = onDone,
                                enabled = pages.isNotEmpty(),
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TealPrimary,
                                    contentColor = Color.White,
                                    disabledContainerColor = Color.White.copy(alpha = 0.16f),
                                    disabledContentColor = Color.White.copy(alpha = 0.45f)
                                )
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = if (pages.isEmpty()) "Ok" else "${pages.size}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) Color(0xFF4B5563) else Color.Transparent,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
        )
    }
}

private fun lerpQuad(a: CropQuad, b: CropQuad, t: Float): CropQuad {
    fun lp(p1: PointF2D, p2: PointF2D) = PointF2D(
        p1.x + (p2.x - p1.x) * t,
        p1.y + (p2.y - p1.y) * t
    )
    return CropQuad(
        topLeft = lp(a.topLeft, b.topLeft),
        topRight = lp(a.topRight, b.topRight),
        bottomRight = lp(a.bottomRight, b.bottomRight),
        bottomLeft = lp(a.bottomLeft, b.bottomLeft)
    )
}

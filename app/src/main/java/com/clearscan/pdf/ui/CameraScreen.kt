package com.clearscan.pdf.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Highlight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import com.clearscan.pdf.state.ScannedPage
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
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
    onCapture: (File) -> Unit,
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
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var flashState by remember { mutableStateOf(CameraFlashState.AUTO) }
    var showGrid by remember { mutableStateOf(true) }
    var isCapturing by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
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

    // Auto-clear focus reticle
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1100)
            focusPoint = null
        }
    }

    if (hasPermission) {
        DisposableEffect(lifecycleOwner) {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            val executor = ContextCompat.getMainExecutor(context)
            var boundProvider: ProcessCameraProvider? = null

            providerFuture.addListener({
                runCatching {
                    val provider = providerFuture.get()
                    boundProvider = provider

                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .build()

                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        capture
                    )
                    // Slight negative EV prevents bright paper on dark desks from blowing out
                    val expState = cam.cameraInfo.exposureState
                    if (expState.isExposureCompensationSupported) {
                        val step = expState.exposureCompensationStep.toFloat()
                        if (step > 0f) {
                            val range = expState.exposureCompensationRange
                            val targetIdx = (-0.35f / step).roundToInt().coerceIn(range.lower, range.upper)
                            cam.cameraControl.setExposureCompensationIndex(targetIdx)
                        }
                    }
                    camera = cam
                    imageCapture = capture
                }.onFailure { err ->
                    onError("Kamera gagal dibuka: ${err.message}")
                }
            }, executor)

            onDispose {
                camera?.cameraControl?.enableTorch(false)
                boundProvider?.unbindAll()
            }
        }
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
            // Permission request UI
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
            // Camera preview with tap-to-focus & AE metering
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

            // Alignment grid, framing brackets & focus reticle overlay
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                if (showGrid) {
                    val gridColor = Color.White.copy(alpha = 0.24f)
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), strokeWidth = 1.2f)
                }

                // Subtle corner framing brackets encourage slight desk margin for clean auto-crop
                val fx0 = w * 0.08f
                val fx1 = w * 0.92f
                val fy0 = h * 0.14f
                val fy1 = h * 0.77f
                val bracketLen = w * 0.08f
                val bracketColor = EmeraldAccent.copy(alpha = 0.85f)
                val sw = 5f
                drawLine(bracketColor, Offset(fx0, fy0), Offset(fx0 + bracketLen, fy0), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx0, fy0), Offset(fx0, fy0 + bracketLen), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx1, fy0), Offset(fx1 - bracketLen, fy0), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx1, fy0), Offset(fx1, fy0 + bracketLen), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx0, fy1), Offset(fx0 + bracketLen, fy1), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx0, fy1), Offset(fx0, fy1 - bracketLen), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx1, fy1), Offset(fx1 - bracketLen, fy1), strokeWidth = sw)
                drawLine(bracketColor, Offset(fx1, fy1), Offset(fx1, fy1 - bracketLen), strokeWidth = sw)

                focusPoint?.let { pt ->
                    drawCircle(
                        color = EmeraldAccent,
                        radius = 44f,
                        center = pt,
                        style = Stroke(width = 3f)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = 6f,
                        center = pt
                    )
                }
            }

            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup", tint = Color.White)
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = TealPrimary.copy(alpha = 0.85f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Magic Color + Auto Deskew",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                    }
                }

                Row {
                    IconButton(onClick = { showGrid = !showGrid }) {
                        Icon(
                            imageVector = if (showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                            contentDescription = "Grid",
                            tint = Color.White
                        )
                    }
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
                }
            }

            // Bottom capture bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Arahkan dokumen ke dalam bingkai & ketuk layar untuk fokus",
                    style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.8f)),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Counter thumbnail
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .clickable(enabled = pages.isNotEmpty(), onClick = onDone),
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
                        if (pages.isNotEmpty()) {
                            Surface(
                                shape = CircleShape,
                                color = TealPrimary,
                                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp)
                            ) {
                                Text(
                                    text = "${pages.size}",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        } else {
                            Text(
                                text = "0",
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    // Shutter button
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .border(BorderStroke(4.dp, Color.White), CircleShape)
                            .clickable(enabled = !isCapturing && imageCapture != null) {
                                val cap = imageCapture ?: return@clickable
                                isCapturing = true
                                val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                                val outFile = File(dir, "cap_${UUID.randomUUID()}.jpg")
                                val opts = ImageCapture.OutputFileOptions.Builder(outFile).build()
                                cap.takePicture(
                                    opts,
                                    ContextCompat.getMainExecutor(context),
                                    object : ImageCapture.OnImageSavedCallback {
                                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                            isCapturing = false
                                            onCapture(outFile)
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
                            .background(if (isCapturing) EmeraldAccent else Color.White),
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

                    // Done button
                    Button(
                        onClick = onDone,
                        enabled = pages.isNotEmpty(),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TealPrimary,
                            contentColor = Color.White,
                            disabledContainerColor = Color.White.copy(alpha = 0.18f),
                            disabledContentColor = Color.White.copy(alpha = 0.5f)
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (pages.isEmpty()) "Selesai" else "Selesai (${pages.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

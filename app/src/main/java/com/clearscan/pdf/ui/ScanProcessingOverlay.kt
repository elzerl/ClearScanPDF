package com.clearscan.pdf.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.state.ScanProcessingState
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlin.math.min

/**
 * Full-screen sequential AI HD processing overlay shown right after scanning so each page
 * is visibly auto-cropped, text-detected, rectified, and enhanced 1-by-1 at maximum quality.
 */
@Composable
fun ScanProcessingOverlay(
    state: ScanProcessingState,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val infinite = rememberInfiniteTransition(label = "scan_sweep")
    val sweepY by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sweep_pos"
    )

    val overallProgress = if (state.totalCount > 0) {
        ((state.currentIndex - 1) + (state.stageIndex / 4f)).coerceIn(0f, state.totalCount.toFloat()) / state.totalCount.toFloat()
    } else 0f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xF20F172A))
            .clickable(enabled = false) {}
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top page queue header + overall progress bar
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = TealPrimary.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (state.totalCount > 1) {
                                "Memproses Halaman ${state.currentIndex} dari ${state.totalCount}"
                            } else {
                                "Memproses Halaman ${state.currentIndex} • AI HD"
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
                LinearProgressIndicator(
                    progress = { overallProgress.coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = EmeraldAccent,
                    trackColor = Color.White.copy(alpha = 0.16f)
                )
            }

            // Center live page preview with auto-crop quad, AI text boxes, baselines & HD confirmation
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(
                    1.5.dp,
                    if (state.isEnhancedReady) EmeraldAccent else Color.White.copy(alpha = 0.14f)
                ),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 18.dp)
            ) {
                val bmp = state.previewBitmap?.takeUnless { it.isRecycled }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val containerHeight = maxHeight
                    val boxW = with(density) { maxWidth.toPx() }
                    val boxH = with(density) { maxHeight.toPx() }

                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Pratinjau pemrosesan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(12.dp))
                        )

                        if (!state.isEnhancedReady && boxW > 1f && boxH > 1f && bmp.width > 1 && bmp.height > 1) {
                            val scale = min(boxW / bmp.width.toFloat(), boxH / bmp.height.toFloat())
                            val drawW = bmp.width * scale
                            val drawH = bmp.height * scale
                            val ox = (boxW - drawW) * 0.5f
                            val oy = (boxH - drawH) * 0.5f
                            val borderPx = with(density) { 1.5.dp.toPx() }

                            Canvas(modifier = Modifier.fillMaxSize()) {
                                // Auto-detected paper crop polygon
                                state.detectedCropQuad?.let { q ->
                                    val tl = Offset(ox + q.topLeft.x * drawW, oy + q.topLeft.y * drawH)
                                    val tr = Offset(ox + q.topRight.x * drawW, oy + q.topRight.y * drawH)
                                    val br = Offset(ox + q.bottomRight.x * drawW, oy + q.bottomRight.y * drawH)
                                    val bl = Offset(ox + q.bottomLeft.x * drawW, oy + q.bottomLeft.y * drawH)
                                    val path = Path().apply {
                                        moveTo(tl.x, tl.y)
                                        lineTo(tr.x, tr.y)
                                        lineTo(br.x, br.y)
                                        lineTo(bl.x, bl.y)
                                        close()
                                    }
                                    drawPath(path, color = Color(0xFF2DD4BF).copy(alpha = 0.14f))
                                    drawPath(path, color = Color(0xFF2DD4BF).copy(alpha = 0.38f), style = Stroke(width = 8f))
                                    drawPath(path, color = Color(0xFF2DD4BF), style = Stroke(width = 4f))
                                    listOf(tl, tr, br, bl).forEach { pt ->
                                        drawCircle(color = Color(0xFF2DD4BF), radius = 7f, center = pt)
                                    }
                                }

                                // Detected Neural/Structural text boxes
                                val fillCol = Color(0xFF34D399).copy(alpha = 0.14f)
                                val strokeCol = Color(0xFF34D399).copy(alpha = 0.85f)
                                for (tb in state.detectedTextBoxes) {
                                    val tl = Offset(ox + tb.topLeft.x * drawW, oy + tb.topLeft.y * drawH)
                                    val tr = Offset(ox + tb.topRight.x * drawW, oy + tb.topRight.y * drawH)
                                    val br = Offset(ox + tb.bottomRight.x * drawW, oy + tb.bottomRight.y * drawH)
                                    val bl = Offset(ox + tb.bottomLeft.x * drawW, oy + tb.bottomLeft.y * drawH)
                                    val path = Path().apply {
                                        moveTo(tl.x, tl.y)
                                        lineTo(tr.x, tr.y)
                                        lineTo(br.x, br.y)
                                        lineTo(bl.x, bl.y)
                                        close()
                                    }
                                    drawPath(path, color = fillCol)
                                    drawPath(path, color = strokeCol, style = Stroke(width = borderPx))
                                }

                                // Horizontal character/table baselines (cyan)
                                val hCol = Color(0xFF22D3EE).copy(alpha = 0.90f)
                                for (g in state.horizontalGuides) {
                                    drawLine(
                                        color = hCol,
                                        start = Offset(ox + g.x1 * drawW, oy + g.y1 * drawH),
                                        end = Offset(ox + g.x2 * drawW, oy + g.y2 * drawH),
                                        strokeWidth = 2.5f
                                    )
                                }

                                // Vertical margin/column guides (amber)
                                val vCol = Color(0xFFFBBF24).copy(alpha = 0.88f)
                                for (g in state.verticalGuides) {
                                    drawLine(
                                        color = vCol,
                                        start = Offset(ox + g.x1 * drawW, oy + g.y1 * drawH),
                                        end = Offset(ox + g.x2 * drawW, oy + g.y2 * drawH),
                                        strokeWidth = 2.5f
                                    )
                                }
                            }
                        }
                    } else {
                        CircularProgressIndicator(color = EmeraldAccent)
                    }

                    if (state.detectedLineCount > 0 && !state.isEnhancedReady) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xDD065F46),
                            border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp)
                        ) {
                            Text(
                                text = if (state.detectedWordCount > 0) {
                                    "AI Teks • ${state.detectedLineCount} baris • ${state.detectedWordCount} kata"
                                } else {
                                    "AI Teks • ${state.detectedLineCount} baris terdeteksi"
                                },
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }

                    if (!state.isEnhancedReady) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = containerHeight * (sweepY * 0.90f))
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            EmeraldAccent.copy(alpha = 0.92f),
                                            Color.White,
                                            EmeraldAccent.copy(alpha = 0.92f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xE6065F46),
                            border = BorderStroke(1.dp, EmeraldAccent),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = Color(0xFFA7F3D0),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = buildString {
                                        append("HD Siap")
                                        if (state.activePresetLabel.isNotEmpty()) {
                                            append(" • ")
                                            append(state.activePresetLabel)
                                        }
                                    },
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }
                }
            }

            // Bottom stage status card with 4-dot progress indicator
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = state.stageTitle,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = state.stageDetail,
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (s in 1..4) {
                            val active = s <= state.stageIndex
                            Box(
                                modifier = Modifier
                                    .width(if (s == state.stageIndex) 22.dp else 8.dp)
                                    .height(8.dp)
                                    .clip(CircleShape)
                                    .background(if (active) EmeraldAccent else Color.White.copy(alpha = 0.22f))
                            )
                        }
                    }
                }
            }
        }
    }
}

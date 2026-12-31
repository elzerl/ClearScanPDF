package com.clearscan.pdf.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.state.DeskewAnimPhase
import com.clearscan.pdf.state.DeskewAnimationState
import com.clearscan.pdf.ui.theme.EmeraldAccent
import kotlin.math.min

private val TealGuide = Color(0xFF2DD4BF)
private val GoldGuide = Color(0xFFFBBF24)
private val CyanSweep = Color(0xFF22D3EE)

/**
 * Full-viewport live visual alignment overlay showing the step-by-step
 * "Rata Cetak" deskew process:
 *  1. SCANNING: laser scan sweep detecting rows, start/end glyphs, and borders
 *  2. GUIDES_DETECTED: progressive reveal of teal character baselines & gold column/margin guides
 *  3. ALIGNING: smooth animated cross-fade & settling transition into the straightened result
 *  4. COMPLETED: emerald confirmation pulse framing the aligned page
 */
@Composable
fun DeskewProcessOverlay(
    anim: DeskewAnimationState,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val activeBitmap = when (anim.phase) {
        DeskewAnimPhase.SCANNING, DeskewAnimPhase.GUIDES_DETECTED -> anim.beforeBitmap ?: anim.afterBitmap
        DeskewAnimPhase.ALIGNING, DeskewAnimPhase.COMPLETED -> anim.afterBitmap ?: anim.beforeBitmap
    }
    val beforeImg = remember(anim.beforeBitmap) { anim.beforeBitmap?.asImageBitmap() }
    val afterImg = remember(anim.afterBitmap) { anim.afterBitmap?.asImageBitmap() }

    val infiniteTransition = rememberInfiniteTransition(label = "deskew_scan")
    val sweepFrac by infiniteTransition.animateFloat(
        initialValue = 0.04f,
        targetValue = 0.96f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sweep_y"
    )

    val guideReveal = remember { Animatable(0f) }
    val alignProgress = remember { Animatable(0f) }
    val donePulse = remember { Animatable(1f) }

    LaunchedEffect(anim.phase) {
        when (anim.phase) {
            DeskewAnimPhase.SCANNING -> {
                guideReveal.snapTo(0f)
                alignProgress.snapTo(0f)
            }
            DeskewAnimPhase.GUIDES_DETECTED -> {
                guideReveal.snapTo(0f)
                guideReveal.animateTo(1f, tween(durationMillis = 420, easing = FastOutSlowInEasing))
            }
            DeskewAnimPhase.ALIGNING -> {
                alignProgress.snapTo(0f)
                alignProgress.animateTo(1f, tween(durationMillis = 760, easing = FastOutSlowInEasing))
            }
            DeskewAnimPhase.COMPLETED -> {
                donePulse.snapTo(1f)
                donePulse.animateTo(0.25f, tween(durationMillis = 600, easing = FastOutSlowInEasing))
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }

        val bmpW = (activeBitmap?.width ?: 1).coerceAtLeast(1)
        val bmpH = (activeBitmap?.height ?: 1).coerceAtLeast(1)
        val scale = min(boxW / bmpW.toFloat(), boxH / bmpH.toFloat())
        val imgW = bmpW * scale
        val imgH = bmpH * scale
        val offsetX = (boxW - imgW) * 0.5f
        val offsetY = (boxH - imgH) * 0.5f

        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (anim.phase) {
                DeskewAnimPhase.SCANNING, DeskewAnimPhase.GUIDES_DETECTED -> {
                    if (beforeImg != null) {
                        Image(
                            bitmap = beforeImg,
                            contentDescription = "Memindai kemiringan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (afterImg != null) {
                        Image(
                            bitmap = afterImg,
                            contentDescription = "Memindai kemiringan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                DeskewAnimPhase.ALIGNING -> {
                    val p = alignProgress.value
                    val hintRot = if (anim.is2DRectify) {
                        0f
                    } else {
                        (-anim.targetAngleDeg).coerceIn(-6f, 6f) * (1f - p)
                    }
                    if (beforeImg != null) {
                        Image(
                            bitmap = beforeImg,
                            contentDescription = "Sebelum diratakan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = (1f - p).coerceIn(0f, 1f)
                                    scaleX = 1f - 0.02f * p
                                    scaleY = 1f - 0.02f * p
                                }
                        )
                    }
                    if (afterImg != null) {
                        Image(
                            bitmap = afterImg,
                            contentDescription = "Sesudah diratakan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = p.coerceIn(0f, 1f)
                                    rotationZ = hintRot
                                    scaleX = 0.96f + 0.04f * p
                                    scaleY = 0.96f + 0.04f * p
                                }
                        )
                    }
                }

                DeskewAnimPhase.COMPLETED -> {
                    if (afterImg != null) {
                        Image(
                            bitmap = afterImg,
                            contentDescription = "Rata Cetak selesai",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Geometric vector overlay aligned pixel-exact to ContentScale.Fit document frame
            Canvas(modifier = Modifier.fillMaxSize()) {
                when (anim.phase) {
                    DeskewAnimPhase.SCANNING -> {
                        val sy = offsetY + imgH * sweepFrac
                        val bandH = imgH * 0.10f
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    CyanSweep.copy(alpha = 0.24f),
                                    CyanSweep.copy(alpha = 0.42f),
                                    Color.Transparent
                                ),
                                startY = sy - bandH * 0.5f,
                                endY = sy + bandH * 0.5f
                            ),
                            topLeft = Offset(offsetX, (sy - bandH * 0.5f).coerceAtLeast(offsetY)),
                            size = Size(imgW, bandH.coerceAtMost(offsetY + imgH - (sy - bandH * 0.5f).coerceAtLeast(offsetY)))
                        )
                        drawLine(
                            color = CyanSweep,
                            start = Offset(offsetX, sy),
                            end = Offset(offsetX + imgW, sy),
                            strokeWidth = 3.dp.toPx()
                        )
                        drawCornerBrackets(offsetX, offsetY, imgW, imgH, CyanSweep, 22.dp.toPx(), 3.dp.toPx())
                    }

                    DeskewAnimPhase.GUIDES_DETECTED -> {
                        val reveal = guideReveal.value
                        val hGuides = anim.horizontalGuides
                        val vGuides = anim.verticalGuides
                        val dotR = 3.5.dp.toPx()

                        hGuides.forEachIndexed { idx, g ->
                            val threshold = (idx.toFloat() / hGuides.size.coerceAtLeast(1)) * 0.55f
                            val local = ((reveal - threshold) / 0.45f).coerceIn(0f, 1f)
                            if (local > 0f) {
                                val sx = offsetX + g.x1 * imgW
                                val sy = offsetY + g.y1 * imgH
                                val ex = sx + (offsetX + g.x2 * imgW - sx) * local
                                val ey = sy + (offsetY + g.y2 * imgH - sy) * local
                                drawLine(
                                    color = TealGuide.copy(alpha = 0.92f),
                                    start = Offset(sx, sy),
                                    end = Offset(ex, ey),
                                    strokeWidth = 2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                drawCircle(TealGuide, radius = dotR, center = Offset(sx, sy))
                                if (local > 0.92f) {
                                    drawCircle(TealGuide, radius = dotR, center = Offset(offsetX + g.x2 * imgW, offsetY + g.y2 * imgH))
                                }
                            }
                        }

                        vGuides.forEachIndexed { idx, g ->
                            val threshold = (idx.toFloat() / vGuides.size.coerceAtLeast(1)) * 0.45f
                            val local = ((reveal - threshold) / 0.55f).coerceIn(0f, 1f)
                            if (local > 0f) {
                                val sx = offsetX + g.x1 * imgW
                                val sy = offsetY + g.y1 * imgH
                                val ex = sx + (offsetX + g.x2 * imgW - sx) * local
                                val ey = sy + (offsetY + g.y2 * imgH - sy) * local
                                drawLine(
                                    color = GoldGuide.copy(alpha = 0.94f),
                                    start = Offset(sx, sy),
                                    end = Offset(ex, ey),
                                    strokeWidth = 2.2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                drawCircle(GoldGuide, radius = dotR, center = Offset(sx, sy))
                            }
                        }
                        drawCornerBrackets(offsetX, offsetY, imgW, imgH, GoldGuide, 22.dp.toPx(), 2.8.dp.toPx())
                    }

                    DeskewAnimPhase.ALIGNING -> {
                        val p = alignProgress.value
                        val gridAlpha = (0.72f * (1f - 0.35f * p)).coerceIn(0f, 1f)
                        val gridColor = EmeraldAccent.copy(alpha = gridAlpha)
                        for (c in 1..2) {
                            val gx = offsetX + imgW * (c / 3f)
                            drawLine(gridColor, Offset(gx, offsetY), Offset(gx, offsetY + imgH), strokeWidth = 1.2.dp.toPx())
                        }
                        for (r in 1..3) {
                            val gy = offsetY + imgH * (r / 4f)
                            drawLine(gridColor, Offset(offsetX, gy), Offset(offsetX + imgW, gy), strokeWidth = 1.2.dp.toPx())
                        }
                        drawRect(
                            color = EmeraldAccent.copy(alpha = 0.9f),
                            topLeft = Offset(offsetX, offsetY),
                            size = Size(imgW, imgH),
                            style = Stroke(width = 2.2.dp.toPx())
                        )
                    }

                    DeskewAnimPhase.COMPLETED -> {
                        drawRect(
                            color = EmeraldAccent.copy(alpha = donePulse.value),
                            topLeft = Offset(offsetX, offsetY),
                            size = Size(imgW, imgH),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                }
            }

            // Floating step indicator card at bottom-center
            val stepIndex = when (anim.phase) {
                DeskewAnimPhase.SCANNING -> 0
                DeskewAnimPhase.GUIDES_DETECTED -> 1
                DeskewAnimPhase.ALIGNING -> 2
                DeskewAnimPhase.COMPLETED -> 3
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF0F172A).copy(alpha = 0.90f),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(0.78f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (i in 0 until 3) {
                            val active = i <= stepIndex
                            val barColor = when {
                                anim.phase == DeskewAnimPhase.COMPLETED -> EmeraldAccent
                                i == 1 && active -> GoldGuide
                                active -> TealGuide
                                else -> Color.White.copy(alpha = 0.22f)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(3.5.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(barColor)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (anim.phase == DeskewAnimPhase.COMPLETED) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            CircularProgressIndicator(
                                color = if (anim.phase == DeskewAnimPhase.GUIDES_DETECTED) GoldGuide else TealGuide,
                                strokeWidth = 2.4.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = anim.statusText,
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (anim.detailText.isNotEmpty()) {
                                Text(
                                    text = anim.detailText,
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawCornerBrackets(
    ox: Float,
    oy: Float,
    w: Float,
    h: Float,
    color: Color,
    len: Float,
    strokeW: Float
) {
    // Top-left
    drawLine(color, Offset(ox, oy), Offset(ox + len, oy), strokeW, StrokeCap.Round)
    drawLine(color, Offset(ox, oy), Offset(ox, oy + len), strokeW, StrokeCap.Round)
    // Top-right
    drawLine(color, Offset(ox + w, oy), Offset(ox + w - len, oy), strokeW, StrokeCap.Round)
    drawLine(color, Offset(ox + w, oy), Offset(ox + w, oy + len), strokeW, StrokeCap.Round)
    // Bottom-right
    drawLine(color, Offset(ox + w, oy + h), Offset(ox + w - len, oy + h), strokeW, StrokeCap.Round)
    drawLine(color, Offset(ox + w, oy + h), Offset(ox + w, oy + h - len), strokeW, StrokeCap.Round)
    // Bottom-left
    drawLine(color, Offset(ox, oy + h), Offset(ox + len, oy + h), strokeW, StrokeCap.Round)
    drawLine(color, Offset(ox, oy + h), Offset(ox, oy + h - len), strokeW, StrokeCap.Round)
}

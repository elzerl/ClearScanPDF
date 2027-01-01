package com.clearscan.pdf.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.PaperCornerSnapper
import com.clearscan.pdf.engine.PointF2D
import com.clearscan.pdf.engine.ProcessingEngine
import com.clearscan.pdf.io.AndroidBitmapAdapter.toImageBuffer
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable CamScanner-style 8-handle perspective crop overlay with:
 * - Live 2.5x circular magnifier loupe that auto-dodges the user's finger
 * - Optional magnetic auto-snap to detected paper corners, Harris peaks, edge ridges & 90° alignment
 * - Optional floating Magnet ON/OFF toggle pill directly on the editing preview
 *
 * Handles:
 *  - 0..3: 4 corner circles (TL, TR, BR, BL)
 *  - 4..7: 4 edge midpoint pills (top, right, bottom, left) -> moves entire edge
 */
@Composable
fun CropOverlayCanvas(
    bitmap: Bitmap,
    quad: CropQuad,
    onQuadChange: (CropQuad) -> Unit,
    modifier: Modifier = Modifier,
    magneticSnapEnabled: Boolean = true,
    onToggleMagneticSnap: (() -> Unit)? = null
) {
    if (bitmap.isRecycled || bitmap.width < 2 || bitmap.height < 2) return

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val cornerRadiusPx = with(density) { 11.dp.toPx() }
    val hitRadiusPx = with(density) { 36.dp.toPx() }
    val edgePillLenPx = with(density) { 26.dp.toPx() }
    val edgePillThickPx = with(density) { 7.dp.toPx() }
    val loupeRadiusPx = with(density) { 58.dp.toPx() }
    val loupeMarginPx = with(density) { 12.dp.toPx() }

    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val currentQuad by rememberUpdatedState(quad)
    val currentOnChange by rememberUpdatedState(onQuadChange)
    val currentSnapEnabled by rememberUpdatedState(magneticSnapEnabled)

    val snapper by produceState<PaperCornerSnapper?>(initialValue = null, key1 = bitmap) {
        value = withContext(Dispatchers.Default) {
            if (bitmap.isRecycled) return@withContext null
            runCatching {
                val det = ProcessingEngine.detectDocumentQuad(bitmap)
                val ext = if (!det.isFull()) det.asList() else emptyList()
                PaperCornerSnapper.build(bitmap.toImageBuffer(), externalCorners = ext)
            }.getOrNull()
        }
    }
    val currentSnapper by rememberUpdatedState(snapper)

    var activeHandle by remember { mutableIntStateOf(-1) }
    var loupeTargetNorm by remember { mutableStateOf<PointF2D?>(null) }
    var isSnapped by remember { mutableStateOf(false) }
    var snapLabel by remember { mutableStateOf("") }
    var rawDragQuad by remember { mutableStateOf<CropQuad?>(null) }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        if (boxW <= 1f || boxH <= 1f) return@BoxWithConstraints
        val scale = min(boxW / bitmap.width.toFloat(), boxH / bitmap.height.toFloat())
        val imgW = bitmap.width * scale
        val imgH = bitmap.height * scale
        if (!scale.isFinite() || imgW <= 1f || imgH <= 1f) return@BoxWithConstraints
        val offsetX = (boxW - imgW) * 0.5f
        val offsetY = (boxH - imgH) * 0.5f

        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                bitmap = imageBitmap,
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
                                val midpoints = listOf(
                                    Offset((corners[0].x + corners[1].x) * 0.5f, (corners[0].y + corners[1].y) * 0.5f),
                                    Offset((corners[1].x + corners[2].x) * 0.5f, (corners[1].y + corners[2].y) * 0.5f),
                                    Offset((corners[2].x + corners[3].x) * 0.5f, (corners[2].y + corners[3].y) * 0.5f),
                                    Offset((corners[3].x + corners[0].x) * 0.5f, (corners[3].y + corners[0].y) * 0.5f)
                                )
                                var bestIdx = -1
                                var bestDist = hitRadiusPx

                                // Corners take slight priority if overlapping
                                corners.forEachIndexed { idx, pt ->
                                    val d = hypot(pos.x - pt.x, pos.y - pt.y)
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestIdx = idx
                                    }
                                }
                                if (bestIdx == -1) {
                                    midpoints.forEachIndexed { idx, pt ->
                                        val d = hypot(pos.x - pt.x, pos.y - pt.y)
                                        if (d < bestDist) {
                                            bestDist = d
                                            bestIdx = 4 + idx
                                        }
                                    }
                                }

                                activeHandle = bestIdx
                                rawDragQuad = if (bestIdx in 0..7) currentQuad else null
                                isSnapped = false
                                snapLabel = ""
                                loupeTargetNorm = if (bestIdx in 0..3) {
                                    currentQuad.asList()[bestIdx]
                                } else if (bestIdx in 4..7) {
                                    val edge = bestIdx - 4
                                    val pts = currentQuad.asList()
                                    val a = pts[edge]
                                    val b = pts[(edge + 1) % 4]
                                    PointF2D((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                } else null
                            },
                            onDragEnd = {
                                activeHandle = -1
                                loupeTargetNorm = null
                                rawDragQuad = null
                                isSnapped = false
                                snapLabel = ""
                            },
                            onDragCancel = {
                                activeHandle = -1
                                loupeTargetNorm = null
                                rawDragQuad = null
                                isSnapped = false
                                snapLabel = ""
                            },
                            onDrag = { change, dragAmount ->
                                val idx = activeHandle
                                val rawBase = rawDragQuad
                                if (idx !in 0..7 || rawBase == null) return@detectDragGestures
                                change.consume()

                                val dx = dragAmount.x / imgW
                                val dy = dragAmount.y / imgH
                                val wasSnapped = isSnapped
                                val activeSnapper = if (currentSnapEnabled) currentSnapper else null

                                val nextQuad: CropQuad
                                if (idx in 0..3) {
                                    val rawPts = rawBase.asList().toMutableList()
                                    val rawPt = PointF2D(
                                        (rawPts[idx].x + dx).coerceIn(0f, 1f),
                                        (rawPts[idx].y + dy).coerceIn(0f, 1f)
                                    )
                                    rawPts[idx] = rawPt
                                    val updatedRaw = CropQuad(rawPts[0], rawPts[1], rawPts[2], rawPts[3])
                                    rawDragQuad = updatedRaw

                                    val snapRes = activeSnapper?.snapCornerInQuad(updatedRaw, idx)
                                    val finalPt = snapRes?.point ?: rawPt
                                    isSnapped = snapRes?.snapped == true
                                    snapLabel = if (isSnapped) snapRes!!.label else ""

                                    val dispPts = updatedRaw.asList().toMutableList()
                                    dispPts[idx] = finalPt
                                    loupeTargetNorm = finalPt
                                    nextQuad = CropQuad(dispPts[0], dispPts[1], dispPts[2], dispPts[3])
                                } else {
                                    val edge = idx - 4
                                    val updatedRaw = rawBase.moveEdgeMidpoint(edge, dx, dy)
                                    rawDragQuad = updatedRaw

                                    val snapPair = activeSnapper?.snapEdge(updatedRaw, edge)
                                    val finalQuad = snapPair?.first ?: updatedRaw
                                    isSnapped = snapPair?.second == true
                                    snapLabel = if (isSnapped) "Tepi Kertas" else ""

                                    val pts = finalQuad.asList()
                                    val a = pts[edge]
                                    val b = pts[(edge + 1) % 4]
                                    loupeTargetNorm = PointF2D((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                    nextQuad = finalQuad
                                }

                                if (isSnapped && !wasSnapped) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                currentOnChange(nextQuad)
                            }
                        )
                    }
            ) {
                val tl = Offset(offsetX + quad.topLeft.x * imgW, offsetY + quad.topLeft.y * imgH)
                val tr = Offset(offsetX + quad.topRight.x * imgW, offsetY + quad.topRight.y * imgH)
                val br = Offset(offsetX + quad.bottomRight.x * imgW, offsetY + quad.bottomRight.y * imgH)
                val bl = Offset(offsetX + quad.bottomLeft.x * imgW, offsetY + quad.bottomLeft.y * imgH)
                val corners = listOf(tl, tr, br, bl)

                val snapGold = Color(0xFFFBBF24)
                val borderCyan = Color(0xFF2DD4BF)
                val activeBorderColor = if (isSnapped) snapGold else borderCyan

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
                drawPath(maskPath, color = Color.Black.copy(alpha = 0.52f))

                // Subtle third-lines inside quad for alignment feedback
                val guideColor = Color.White.copy(alpha = 0.22f)
                for (f in listOf(1f / 3f, 2f / 3f)) {
                    drawLine(
                        guideColor,
                        Offset(tl.x + (tr.x - tl.x) * f, tl.y + (tr.y - tl.y) * f),
                        Offset(bl.x + (br.x - bl.x) * f, bl.y + (br.y - bl.y) * f),
                        strokeWidth = 1.2f
                    )
                    drawLine(
                        guideColor,
                        Offset(tl.x + (bl.x - tl.x) * f, tl.y + (bl.y - tl.y) * f),
                        Offset(tr.x + (br.x - tr.x) * f, tr.y + (br.y - tr.y) * f),
                        strokeWidth = 1.2f
                    )
                }

                // Glowing cyan/emerald border (shifts subtle gold glow when magnetically locked)
                val borderPath = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(borderPath, color = activeBorderColor.copy(alpha = 0.28f), style = Stroke(width = 10f))
                drawPath(borderPath, color = borderCyan, style = Stroke(width = 4f))

                // 4 edge midpoint pill handles
                for (edge in 0..3) {
                    val a = corners[edge]
                    val b = corners[(edge + 1) % 4]
                    val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                    val angleDeg = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
                    val isDragging = activeHandle == (4 + edge)
                    val strokeColor = if (isDragging && isSnapped) snapGold else borderCyan
                    rotate(degrees = angleDeg, pivot = mid) {
                        val len = if (isDragging) edgePillLenPx * 1.2f else edgePillLenPx
                        val thick = if (isDragging) edgePillThickPx * 1.2f else edgePillThickPx
                        val topLeftPill = Offset(mid.x - len * 0.5f, mid.y - thick * 0.5f)
                        drawRoundRect(
                            color = if (isDragging) Color.White else TealPrimary,
                            topLeft = topLeftPill,
                            size = Size(len, thick),
                            cornerRadius = CornerRadius(thick * 0.5f, thick * 0.5f)
                        )
                        drawRoundRect(
                            color = strokeColor,
                            topLeft = topLeftPill,
                            size = Size(len, thick),
                            cornerRadius = CornerRadius(thick * 0.5f, thick * 0.5f),
                            style = Stroke(width = if (isDragging && isSnapped) 4.5f else 3f)
                        )
                    }
                }

                // 4 corner circle handles
                corners.forEachIndexed { i, pt ->
                    val isDragging = activeHandle == i
                    val strokeColor = if (isDragging && isSnapped) snapGold else borderCyan
                    drawCircle(
                        color = if (isDragging) Color.White else TealPrimary,
                        radius = if (isDragging) cornerRadiusPx * 1.25f else cornerRadiusPx,
                        center = pt
                    )
                    drawCircle(
                        color = strokeColor,
                        radius = if (isDragging) cornerRadiusPx * 1.25f else cornerRadiusPx,
                        center = pt,
                        style = Stroke(width = if (isDragging && isSnapped) 5.5f else 4f)
                    )
                }

                // 2.5x Circular Magnifier Loupe when dragging any handle (auto-dodges finger side)
                val target = loupeTargetNorm
                if (target != null && activeHandle in 0..7) {
                    val loupeOnRight = target.x < 0.5f
                    val loupeCx = if (loupeOnRight) {
                        size.width - loupeRadiusPx - loupeMarginPx
                    } else {
                        loupeRadiusPx + loupeMarginPx
                    }
                    val loupeCy = loupeRadiusPx + loupeMarginPx
                    val loupeCenter = Offset(loupeCx, loupeCy)

                    val srcCenterX = target.x * (bitmap.width - 1f)
                    val srcCenterY = target.y * (bitmap.height - 1f)
                    val displayedSrcPxPerCanvasPx = 1f / scale
                    val srcHalf = (loupeRadiusPx * displayedSrcPxPerCanvasPx / 2.5f).coerceAtLeast(18f)

                    val sx0 = (srcCenterX - srcHalf).roundToInt().coerceIn(0, bitmap.width - 1)
                    val sy0 = (srcCenterY - srcHalf).roundToInt().coerceIn(0, bitmap.height - 1)
                    val sx1 = (srcCenterX + srcHalf).roundToInt().coerceIn(sx0 + 1, bitmap.width)
                    val sy1 = (srcCenterY + srcHalf).roundToInt().coerceIn(sy0 + 1, bitmap.height)

                    val clipCircle = Path().apply {
                        addOval(
                            androidx.compose.ui.geometry.Rect(
                                loupeCx - loupeRadiusPx,
                                loupeCy - loupeRadiusPx,
                                loupeCx + loupeRadiusPx,
                                loupeCy + loupeRadiusPx
                            )
                        )
                    }

                    drawCircle(
                        color = Color.Black.copy(alpha = 0.55f),
                        radius = loupeRadiusPx + 5f,
                        center = loupeCenter
                    )

                    val ringColor = if (isSnapped) snapGold else EmeraldAccent
                    clipPath(clipCircle) {
                        drawRect(
                            color = Color(0xFF0F172A),
                            topLeft = Offset(loupeCx - loupeRadiusPx, loupeCy - loupeRadiusPx),
                            size = Size(loupeRadiusPx * 2f, loupeRadiusPx * 2f)
                        )
                        drawImage(
                            image = imageBitmap,
                            srcOffset = IntOffset(sx0, sy0),
                            srcSize = IntSize(sx1 - sx0, sy1 - sy0),
                            dstOffset = IntOffset(
                                (loupeCx - loupeRadiusPx).roundToInt(),
                                (loupeCy - loupeRadiusPx).roundToInt()
                            ),
                            dstSize = IntSize(
                                (loupeRadiusPx * 2f).roundToInt(),
                                (loupeRadiusPx * 2f).roundToInt()
                            )
                        )
                        val chColor = if (isSnapped) snapGold else borderCyan
                        drawLine(chColor, Offset(loupeCx - 18f, loupeCy), Offset(loupeCx + 18f, loupeCy), strokeWidth = 2.5f)
                        drawLine(chColor, Offset(loupeCx, loupeCy - 18f), Offset(loupeCx, loupeCy + 18f), strokeWidth = 2.5f)
                        drawCircle(chColor, radius = 5f, center = loupeCenter, style = Stroke(width = 2f))
                    }

                    drawCircle(
                        color = ringColor,
                        radius = loupeRadiusPx,
                        center = loupeCenter,
                        style = Stroke(width = if (isSnapped) 5.5f else 4.5f)
                    )
                }

                // Visual magnetic anchor targets while actively dragging
                val targets = currentSnapper?.magneticTargets.orEmpty()
                if (activeHandle in 0..7 && currentSnapEnabled && targets.isNotEmpty()) {
                    for (mt in targets) {
                        val mc = Offset(offsetX + mt.x * imgW, offsetY + mt.y * imgH)
                        drawCircle(
                            color = snapGold.copy(alpha = 0.25f),
                            radius = 12.dp.toPx(),
                            center = mc
                        )
                        drawCircle(
                            color = snapGold.copy(alpha = 0.85f),
                            radius = 6.dp.toPx(),
                            center = mc,
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                }
            }

            if (onToggleMagneticSnap != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (magneticSnapEnabled) Color(0xE678350F) else Color(0xCC0F172A),
                    border = BorderStroke(
                        1.dp,
                        if (magneticSnapEnabled) Color(0xFFFBBF24) else Color.White.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onToggleMagneticSnap)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = if (magneticSnapEnabled) Color(0xFFFDE68A) else Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (magneticSnapEnabled) "Magnet ON" else "Magnet OFF",
                            color = if (magneticSnapEnabled) Color(0xFFFDE68A) else Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
            }

            if (isSnapped && snapLabel.isNotEmpty() && activeHandle in 0..7) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xE678350F),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                ) {
                    Text(
                        text = "Magnet: $snapLabel",
                        color = Color(0xFFFDE68A),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

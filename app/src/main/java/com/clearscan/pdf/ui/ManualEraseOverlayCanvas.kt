package com.clearscan.pdf.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.engine.EraseStroke
import com.clearscan.pdf.engine.PointF2D
import com.clearscan.pdf.ui.theme.EmeraldAccent
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlin.math.min

/**
 * Interactive manual white-out brush canvas paired with preserved pinch-zoom/pan.
 *
 * Users can zoom in (e.g. 3x) in Zoom/Pan mode, toggle to Brush mode (keeping the
 * exact zoom and pan position!), and erase black artifacts pixel-precisely right next
 * to printed text.
 */
@Composable
fun ManualEraseOverlayCanvas(
    bitmap: Bitmap?,
    pageKey: String,
    brushMode: Boolean,
    brushRadiusNorm: Float,
    onCommitStroke: (EraseStroke) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var scale by remember(pageKey) { mutableFloatStateOf(1f) }
    var panOffset by remember(pageKey) { mutableStateOf(Offset.Zero) }

    val activePoints = remember { mutableStateListOf<PointF2D>() }
    var cursorNorm by remember { mutableStateOf<PointF2D?>(null) }

    val currentBrushRadius by rememberUpdatedState(brushRadiusNorm)
    val currentOnCommit by rememberUpdatedState(onCommitStroke)
    val currentScale by rememberUpdatedState(scale)
    val currentPan by rememberUpdatedState(panOffset)

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val bmpW = (bitmap?.width ?: 1).coerceAtLeast(1)
        val bmpH = (bitmap?.height ?: 1).coerceAtLeast(1)
        val fitScale = min(boxW / bmpW.toFloat(), boxH / bmpH.toFloat())
        val imgW = bmpW * fitScale
        val imgH = bmpH * fitScale
        val offsetX = (boxW - imgW) * 0.5f
        val offsetY = (boxH - imgH) * 0.5f

        fun screenToNorm(pos: Offset): PointF2D {
            val s = currentScale.coerceAtLeast(1f)
            val p = currentPan
            val bx = (pos.x - boxW * 0.5f - p.x) / s + boxW * 0.5f
            val by = (pos.y - boxH * 0.5f - p.y) / s + boxH * 0.5f
            return PointF2D(
                x = ((bx - offsetX) / imgW).coerceIn(0f, 1f),
                y = ((by - offsetY) / imgH).coerceIn(0f, 1f)
            )
        }

        val gestureModifier = if (brushMode) {
            Modifier
                .pointerInput(pageKey, boxW, boxH, imgW, imgH, offsetX, offsetY) {
                    detectTapGestures { pos ->
                        val pt = screenToNorm(pos)
                        currentOnCommit(EraseStroke(listOf(pt), currentBrushRadius))
                    }
                }
                .pointerInput(pageKey, boxW, boxH, imgW, imgH, offsetX, offsetY) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val pt = screenToNorm(start)
                            activePoints.clear()
                            activePoints.add(pt)
                            cursorNorm = pt
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val pt = screenToNorm(change.position)
                            val last = activePoints.lastOrNull()
                            if (last == null ||
                                kotlin.math.hypot(pt.x - last.x, pt.y - last.y) >= 0.004f
                            ) {
                                activePoints.add(pt)
                            }
                            cursorNorm = pt
                        },
                        onDragEnd = {
                            if (activePoints.isNotEmpty()) {
                                currentOnCommit(EraseStroke(activePoints.toList(), currentBrushRadius))
                            }
                            activePoints.clear()
                            cursorNorm = null
                        },
                        onDragCancel = {
                            activePoints.clear()
                            cursorNorm = null
                        }
                    )
                }
        } else {
            Modifier
                .pointerInput(pageKey) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = 1f
                            panOffset = Offset.Zero
                        }
                    )
                }
                .pointerInput(pageKey) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        panOffset = if (nextScale > 1.02f) {
                            panOffset + pan
                        } else {
                            Offset.Zero
                        }
                    }
                }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier),
            contentAlignment = Alignment.Center
        ) {
            if (imageBitmap != null) {
                // Transformed image + live vector stroke layer share the exact same graphicsLayer
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                ) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "Hapus noda manual",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val radiusPx = (currentBrushRadius * min(imgW, imgH)).coerceAtLeast(2f)
                        if (activePoints.isNotEmpty()) {
                            if (activePoints.size == 1) {
                                val p = activePoints[0]
                                drawCircle(
                                    color = Color.White,
                                    radius = radiusPx,
                                    center = Offset(offsetX + p.x * imgW, offsetY + p.y * imgH)
                                )
                            } else {
                                val path = Path()
                                val p0 = activePoints[0]
                                path.moveTo(offsetX + p0.x * imgW, offsetY + p0.y * imgH)
                                for (i in 1 until activePoints.size) {
                                    val p = activePoints[i]
                                    path.lineTo(offsetX + p.x * imgW, offsetY + p.y * imgH)
                                }
                                drawPath(
                                    path = path,
                                    color = Color.White,
                                    style = Stroke(
                                        width = radiusPx * 2f,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }
                        }

                        cursorNorm?.let { c ->
                            val center = Offset(offsetX + c.x * imgW, offsetY + c.y * imgH)
                            drawCircle(
                                color = TealPrimary.copy(alpha = 0.20f),
                                radius = radiusPx,
                                center = center
                            )
                            drawCircle(
                                color = TealPrimary,
                                radius = radiusPx,
                                center = center,
                                style = Stroke(
                                    width = (2.dp.toPx() / scale).coerceAtLeast(0.8f),
                                    pathEffect = PathEffect.dashPathEffect(
                                        floatArrayOf(6f / scale, 5f / scale), 0f
                                    )
                                )
                            )
                        }
                    }
                }
            } else {
                CircularProgressIndicator(color = EmeraldAccent)
            }

            if (scale > 1.05f) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 34.dp, end = 4.dp)
                        .clickable {
                            scale = 1f
                            panOffset = Offset.Zero
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ZoomOutMap,
                            contentDescription = "Reset zoom",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Reset Zoom",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.Black.copy(alpha = 0.56f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 6.dp)
            ) {
                Text(
                    text = if (brushMode) {
                        "Usap jari pada noda hitam untuk memutihkan"
                    } else {
                        "Cubit untuk zoom • Geser untuk memindah"
                    },
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

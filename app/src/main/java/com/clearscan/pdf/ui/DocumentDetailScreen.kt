package com.clearscan.pdf.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.state.BusyState
import com.clearscan.pdf.state.ScanDocument
import com.clearscan.pdf.state.ScannedPage
import com.clearscan.pdf.state.ScannerController
import com.clearscan.pdf.ui.theme.RedDanger
import com.clearscan.pdf.ui.theme.SlateBorder
import com.clearscan.pdf.ui.theme.SlateInk
import com.clearscan.pdf.ui.theme.SlateSubtle
import com.clearscan.pdf.ui.theme.SurfaceBg
import com.clearscan.pdf.ui.theme.SurfaceMuted
import com.clearscan.pdf.ui.theme.SurfaceWhite
import com.clearscan.pdf.ui.theme.TealContainer
import com.clearscan.pdf.ui.theme.TealDark
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    document: ScanDocument,
    engineMode: EngineMode,
    busy: BusyState?,
    onBack: () -> Unit,
    onToggleEngine: () -> Unit,
    onRenameDocument: (String) -> Unit,
    onExportPdf: () -> Unit,
    onOpenCamera: () -> Unit,
    onLaunchMlKit: () -> Unit,
    onImportGallery: () -> Unit,
    onImportPdf: () -> Unit,
    onAutoDeskewAll: () -> Unit,
    onMagicColorAll: () -> Unit,
    onOpenPage: (String) -> Unit,
    onMovePage: (Int, Int) -> Unit,
    onDeletePage: (String) -> Unit
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var docSizeBytes by remember(document.id, document.pages.size, document.updatedAtMillis) {
        mutableStateOf(0L)
    }
    LaunchedEffect(document.id, document.pages.size, document.updatedAtMillis) {
        docSizeBytes = withContext(Dispatchers.IO) {
            com.clearscan.pdf.io.PdfSizeEstimator.computeDocumentStorageBytes(document.pages)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = SurfaceBg,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = TealPrimary,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali")
                        }
                    },
                    title = {
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showRenameDialog = true }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = document.title,
                                    style = MaterialTheme.typography.titleMedium.copy(color = Color.White),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(Modifier.width(5.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Ganti nama",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Text(
                                text = if (document.pages.isNotEmpty() && docSizeBytes > 0L) {
                                    "${document.pages.size} lembar • ${formatFileSize(docSizeBytes)}"
                                } else {
                                    "${document.pages.size} lembar"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.85f))
                            )
                        }
                    },
                    actions = {
                        if (document.pages.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.White,
                                modifier = Modifier
                                    .padding(end = 10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onExportPdf)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PictureAsPdf,
                                        contentDescription = null,
                                        tint = TealPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Ekspor PDF",
                                        color = TealPrimary,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                        }
                    }
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = onOpenCamera,
                    containerColor = TealPrimary,
                    contentColor = Color.White,
                    icon = { Icon(Icons.Rounded.CameraAlt, contentDescription = null) },
                    text = {
                        Text(
                            text = "Tambah Halaman",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                )
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Quick-add pages strip
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickAddChip(Icons.Rounded.AutoAwesome, "+ Scan", onLaunchMlKit, primary = true)
                        QuickAddChip(Icons.Rounded.CameraAlt, "+ Kamera HD", onOpenCamera)
                        QuickAddChip(Icons.Rounded.PhotoLibrary, "+ Galeri", onImportGallery)
                        QuickAddChip(Icons.Rounded.PictureAsPdf, "+ PDF", onImportPdf)
                    }
                }

                if (document.pages.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BatchActionChip(Icons.Rounded.Straighten, "Rata Cetak Semua", onAutoDeskewAll)
                            BatchActionChip(Icons.Rounded.AutoFixHigh, "Magic Color Semua", onMagicColorAll)
                            BatchActionChip(
                                Icons.Rounded.Tune,
                                if (engineMode == EngineMode.OPENCV_AI_HD) "OpenCV HD" else "Klasik",
                                onToggleEngine
                            )
                        }
                    }

                    val rows = document.pages.chunked(2)
                    items(rows.size) { rowIndex ->
                        val rowItems = rows[rowIndex]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowItems.forEachIndexed { colIndex, page ->
                                val globalIdx = rowIndex * 2 + colIndex
                                DocumentPageCard(
                                    page = page,
                                    pageNumber = globalIdx + 1,
                                    canMoveLeft = globalIdx > 0,
                                    canMoveRight = globalIdx < document.pages.lastIndex,
                                    onClick = { onOpenPage(page.id) },
                                    onMoveLeft = { onMovePage(globalIdx, globalIdx - 1) },
                                    onMoveRight = { onMovePage(globalIdx, globalIdx + 1) },
                                    onDelete = { onDeletePage(page.id) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = SurfaceWhite,
                            border = BorderStroke(1.dp, SlateBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Dokumen Masih Kosong",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Tambahkan lembar ke \"${document.title}\" lewat Scan, Kamera HD, Galeri, atau file PDF.",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center
                                )
                                Button(
                                    onClick = onLaunchMlKit,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Scan")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (busy != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SurfaceWhite,
                    tonalElevation = 8.dp,
                    modifier = Modifier
                        .padding(horizontal = 32.dp)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = TealPrimary)
                        Text(
                            text = busy.message,
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center
                        )
                        if (busy.total > 0) {
                            LinearProgressIndicator(
                                progress = { (busy.current.toFloat() / busy.total.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp)),
                                color = TealPrimary,
                                trackColor = TealContainer
                            )
                            Text(
                                text = "${busy.current} dari ${busy.total}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        RenameTextDialog(
            title = "Ganti Nama Dokumen",
            label = "Nama Dokumen",
            initialValue = document.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newName ->
                showRenameDialog = false
                onRenameDocument(newName)
            }
        )
    }
}

@Composable
private fun QuickAddChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (primary) TealPrimary else SurfaceWhite,
        border = if (primary) null else BorderStroke(1.dp, SlateBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, tint = if (primary) Color.White else TealDark, modifier = Modifier.size(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = if (primary) Color.White else SlateInk,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
    }
}

@Composable
private fun BatchActionChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, TealPrimary.copy(alpha = 0.35f)),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = TealPrimary, modifier = Modifier.size(15.dp))
            Text(text = label, style = MaterialTheme.typography.labelMedium.copy(color = TealDark))
        }
    }
}

@Composable
private fun DocumentPageCard(
    page: ScannedPage,
    pageNumber: Int,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    onClick: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var thumb by remember(page.thumbnailPath, page.revision) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page.thumbnailPath, page.revision) {
        thumb = withContext(Dispatchers.IO) {
            val f = File(page.thumbnailPath)
            if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        }
    }

    Card(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
        border = BorderStroke(1.dp, SlateBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(SurfaceMuted)
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb!!.asImageBitmap(),
                        contentDescription = "Halaman $pageNumber",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = TealPrimary
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = SlateInk.copy(alpha = 0.78f),
                    modifier = Modifier
                        .padding(8.dp)
                        .align(Alignment.TopStart)
                ) {
                    Text(
                        text = "$pageNumber",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                val badgeText = when {
                    page.rectifyQuad != null -> "2D"
                    abs(page.deskewAngle) >= 0.1f -> ScannerController.formatAngle(page.deskewAngle)
                    else -> null
                }
                if (badgeText != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = TealPrimary.copy(alpha = 0.92f),
                        modifier = Modifier
                            .padding(8.dp)
                            .align(Alignment.TopEnd)
                    ) {
                        Text(
                            text = badgeText,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .padding(8.dp)
                        .align(Alignment.BottomStart),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White.copy(alpha = 0.92f)
                    ) {
                        Text(
                            text = page.enhanceParams.preset.label,
                            color = TealDark,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    if (page.ocrWordCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = TealPrimary.copy(alpha = 0.90f)
                        ) {
                            Text(
                                text = "Teks",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row {
                    IconButton(onClick = onMoveLeft, enabled = canMoveLeft, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "Geser kiri",
                            modifier = Modifier.size(18.dp),
                            tint = if (canMoveLeft) SlateInk else SlateBorder
                        )
                    }
                    IconButton(onClick = onMoveRight, enabled = canMoveRight, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Geser kanan",
                            modifier = Modifier.size(18.dp),
                            tint = if (canMoveRight) SlateInk else SlateBorder
                        )
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Hapus halaman",
                        modifier = Modifier.size(18.dp),
                        tint = RedDanger.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

package com.clearscan.pdf.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.R
import com.clearscan.pdf.engine.EngineMode
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfSizeEstimator
import com.clearscan.pdf.state.BusyState
import com.clearscan.pdf.state.HomeTab
import com.clearscan.pdf.state.ScanDocument
import com.clearscan.pdf.ui.theme.RedDanger
import com.clearscan.pdf.ui.theme.SlateBorder
import com.clearscan.pdf.ui.theme.SlateInk
import com.clearscan.pdf.ui.theme.SlateSubtle
import com.clearscan.pdf.ui.theme.SurfaceBg
import com.clearscan.pdf.ui.theme.SurfaceMuted
import com.clearscan.pdf.ui.theme.SurfaceWhite
import com.clearscan.pdf.ui.theme.TealContainer
import com.clearscan.pdf.ui.theme.TealDark
import com.clearscan.pdf.ui.theme.TealOnContainer
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    documents: List<ScanDocument>,
    exportedPdfs: List<ExportedPdfInfo>,
    activeTab: HomeTab,
    searchQuery: String,
    engineMode: EngineMode,
    busy: BusyState?,
    onSelectTab: (HomeTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleEngine: () -> Unit,
    onOpenCamera: () -> Unit,
    onLaunchMlKit: () -> Unit,
    onImportPdf: () -> Unit,
    onImportGallery: () -> Unit,
    onCreateDocument: (String, Boolean) -> Unit,
    onOpenDocument: (String) -> Unit,
    onScanIntoDocument: (String) -> Unit,
    onRenameDocument: (String, String) -> Unit,
    onDeleteDocument: (String) -> Unit,
    onDeleteDocuments: (Set<String>) -> Unit,
    onExportDocument: (String) -> Unit,
    onBatchExportDocuments: (List<String>) -> Unit,
    onOpenExportedPdf: (ExportedPdfInfo) -> Unit,
    onShareExportedPdf: (ExportedPdfInfo) -> Unit,
    onShareExportedPdfs: (List<ExportedPdfInfo>) -> Unit,
    onReimportExportedPdf: (ExportedPdfInfo) -> Unit,
    onRenameExportedPdf: (ExportedPdfInfo, String) -> Unit,
    onDeleteExportedPdf: (ExportedPdfInfo) -> Unit,
    onDeleteExportedPdfs: (List<ExportedPdfInfo>) -> Unit
) {
    var showCreateDocDialog by remember { mutableStateOf(false) }
    var renameDocTarget by remember { mutableStateOf<ScanDocument?>(null) }
    var deleteDocTarget by remember { mutableStateOf<ScanDocument?>(null) }
    var renamePdfTarget by remember { mutableStateOf<ExportedPdfInfo?>(null) }
    var deletePdfTarget by remember { mutableStateOf<ExportedPdfInfo?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedDocIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedPdfPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteDocsDialog by remember { mutableStateOf(false) }
    var showBatchDeletePdfsDialog by remember { mutableStateOf(false) }

    fun exitSelection() {
        selectionMode = false
        selectedDocIds = emptySet()
        selectedPdfPaths = emptySet()
    }

    LaunchedEffect(activeTab) {
        if (selectionMode) exitSelection()
    }

    BackHandler(enabled = selectionMode) {
        exitSelection()
    }

    val q = searchQuery.trim()
    val filteredDocs = remember(documents, q) {
        if (q.isEmpty()) documents
        else documents.filter { it.title.contains(q, ignoreCase = true) || (it.lastExportedPdfName?.contains(q, ignoreCase = true) == true) }
    }
    val filteredPdfs = remember(exportedPdfs, q) {
        if (q.isEmpty()) exportedPdfs
        else exportedPdfs.filter { it.displayName.contains(q, ignoreCase = true) }
    }

    val pdfSizeByName = remember(exportedPdfs) {
        exportedPdfs.associateBy({ it.displayName }, { it.sizeBytes })
    }

    var docSizesMap by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(documents) {
        val sizes = withContext(Dispatchers.IO) {
            documents.associate { d -> d.id to PdfSizeEstimator.computeDocumentStorageBytes(d.pages) }
        }
        docSizesMap = sizes
    }

    val totalDocsSize = remember(filteredDocs, docSizesMap) {
        filteredDocs.sumOf { docSizesMap[it.id] ?: 0L }
    }
    val totalPdfsSize = remember(filteredPdfs) {
        filteredPdfs.sumOf { it.sizeBytes }
    }

    val activeSelectedCount = if (activeTab == HomeTab.DOCUMENTS) {
        filteredDocs.count { it.id in selectedDocIds }
    } else {
        filteredPdfs.count { it.file.absolutePath in selectedPdfPaths }
    }
    val allVisibleSelected = if (activeTab == HomeTab.DOCUMENTS) {
        filteredDocs.isNotEmpty() && filteredDocs.all { it.id in selectedDocIds }
    } else {
        filteredPdfs.isNotEmpty() && filteredPdfs.all { it.file.absolutePath in selectedPdfPaths }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = SurfaceBg,
            topBar = {
                if (selectionMode) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = TealDark,
                            titleContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                            actionIconContentColor = Color.White
                        ),
                        navigationIcon = {
                            IconButton(onClick = { exitSelection() }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Batal pilih")
                            }
                        },
                        title = {
                            Text(
                                text = "$activeSelectedCount dipilih",
                                style = MaterialTheme.typography.titleMedium.copy(color = Color.White)
                            )
                        },
                        actions = {
                            TextButton(
                                onClick = {
                                    if (activeTab == HomeTab.DOCUMENTS) {
                                        selectedDocIds = if (allVisibleSelected) {
                                            emptySet()
                                        } else {
                                            filteredDocs.map { it.id }.toSet()
                                        }
                                    } else {
                                        selectedPdfPaths = if (allVisibleSelected) {
                                            emptySet()
                                        } else {
                                            filteredPdfs.map { it.file.absolutePath }.toSet()
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SelectAll,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (allVisibleSelected) "Batal Semua" else "Pilih Semua",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = TealPrimary,
                            titleContentColor = Color.White
                        ),
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.White.copy(alpha = 0.16f),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_launcher_foreground),
                                            contentDescription = "ClearScan PDF",
                                            modifier = Modifier.size(44.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = "ClearScan PDF",
                                        style = MaterialTheme.typography.titleLarge.copy(color = Color.White)
                                    )
                                    Text(
                                        text = "Rata Cetak 2D • HD Raw",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = Color.White.copy(alpha = 0.85f)
                                        )
                                    )
                                }
                            }
                        },
                        actions = {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.White.copy(alpha = 0.18f),
                                modifier = Modifier
                                    .padding(end = 10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onToggleEngine)
                            ) {
                                Text(
                                    text = if (engineMode == EngineMode.OPENCV_AI_HD) "OpenCV HD" else "Klasik",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    )
                }
            },
            bottomBar = {
                if (selectionMode) {
                    val selectedDocsList = filteredDocs.filter { it.id in selectedDocIds }
                    val selectedPdfsList = filteredPdfs.filter { it.file.absolutePath in selectedPdfPaths }
                    val selectedDocsHavePages = selectedDocsList.any { it.pages.isNotEmpty() }

                    Surface(
                        color = SurfaceWhite,
                        shadowElevation = 10.dp,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activeTab == HomeTab.DOCUMENTS) {
                                Button(
                                    onClick = {
                                        val ids = selectedDocsList.map { it.id }
                                        exitSelection()
                                        onBatchExportDocuments(ids)
                                    },
                                    enabled = selectedDocsHavePages,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TealPrimary,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).height(44.dp)
                                ) {
                                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Ekspor Batch (${selectedDocsList.size})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { showBatchDeleteDocsDialog = true },
                                    enabled = selectedDocsList.isNotEmpty(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RedDanger,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(44.dp)
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Hapus (${selectedDocsList.size})", maxLines = 1)
                                }
                            } else {
                                Button(
                                    onClick = {
                                        val pdfs = selectedPdfsList
                                        exitSelection()
                                        onShareExportedPdfs(pdfs)
                                    },
                                    enabled = selectedPdfsList.isNotEmpty(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TealPrimary,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).height(44.dp)
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Bagikan (${selectedPdfsList.size})", maxLines = 1)
                                }
                                Button(
                                    onClick = { showBatchDeletePdfsDialog = true },
                                    enabled = selectedPdfsList.isNotEmpty(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RedDanger,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(44.dp)
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Hapus (${selectedPdfsList.size})", maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!selectionMode) {
                    item {
                        HeroActionCard(
                            onOpenCamera = onOpenCamera,
                            onLaunchMlKit = onLaunchMlKit,
                            onImportPdf = onImportPdf,
                            onImportGallery = onImportGallery,
                            onNewDocument = { showCreateDocDialog = true }
                        )
                    }
                }

                // Search bar + 2-tab manager
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SurfaceWhite,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = onSearchQueryChange,
                                placeholder = { Text("Cari nama dokumen atau PDF...", style = MaterialTheme.typography.bodyMedium) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Search, contentDescription = null, tint = SlateSubtle, modifier = Modifier.size(20.dp))
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { onSearchQueryChange("") }) {
                                            Icon(Icons.Rounded.Clear, contentDescription = "Hapus pencarian", tint = SlateSubtle, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            )

                            TabRow(
                                selectedTabIndex = activeTab.ordinal,
                                containerColor = SurfaceWhite,
                                contentColor = TealPrimary,
                                indicator = { positions ->
                                    TabRowDefaults.SecondaryIndicator(
                                        modifier = Modifier.tabIndicatorOffset(positions[activeTab.ordinal]),
                                        color = TealPrimary
                                    )
                                }
                            ) {
                                Tab(
                                    selected = activeTab == HomeTab.DOCUMENTS,
                                    onClick = { onSelectTab(HomeTab.DOCUMENTS) },
                                    text = {
                                        Text(
                                            text = "Dokumen Scan (${documents.size})",
                                            fontWeight = if (activeTab == HomeTab.DOCUMENTS) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                )
                                Tab(
                                    selected = activeTab == HomeTab.PDF_FILES,
                                    onClick = { onSelectTab(HomeTab.PDF_FILES) },
                                    text = {
                                        Text(
                                            text = "File PDF (${exportedPdfs.size})",
                                            fontWeight = if (activeTab == HomeTab.PDF_FILES) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                when (activeTab) {
                    HomeTab.DOCUMENTS -> {
                        if (filteredDocs.isEmpty()) {
                            item {
                                EmptyListCard(
                                    title = if (q.isNotEmpty()) "Dokumen tidak ditemukan" else "Belum Ada Dokumen Scan",
                                    desc = if (q.isNotEmpty()) {
                                        "Tidak ada dokumen scan yang cocok dengan \"$q\"."
                                    } else {
                                        "Ketuk \"Scan\" atau \"+ Dokumen Baru\" untuk mulai memisahkan berkas berdasarkan nama file dan jumlah lembar."
                                    },
                                    primaryLabel = if (q.isNotEmpty()) "Reset Pencarian" else "+ Dokumen Baru",
                                    onPrimary = {
                                        if (q.isNotEmpty()) onSearchQueryChange("") else showCreateDocDialog = true
                                    }
                                )
                            }
                        } else {
                            item {
                                ListSummaryHeader(
                                    summaryText = if (totalDocsSize > 0L) {
                                        "${filteredDocs.size} dokumen • ${formatFileSize(totalDocsSize)}"
                                    } else {
                                        "${filteredDocs.size} dokumen"
                                    },
                                    selectionMode = selectionMode,
                                    onToggleSelection = {
                                        if (selectionMode) exitSelection() else selectionMode = true
                                    }
                                )
                            }
                            items(filteredDocs, key = { it.id }) { doc ->
                                val isSelected = doc.id in selectedDocIds
                                val docSize = docSizesMap[doc.id] ?: 0L
                                val lastPdfSize = doc.lastExportedPdfName?.let { pdfSizeByName[it] }
                                ScanDocumentCard(
                                    doc = doc,
                                    docSizeBytes = docSize,
                                    lastPdfSizeBytes = lastPdfSize,
                                    selectionMode = selectionMode,
                                    selected = isSelected,
                                    onLongClick = {
                                        if (!selectionMode) {
                                            selectionMode = true
                                            selectedDocIds = setOf(doc.id)
                                        }
                                    },
                                    onToggleSelect = {
                                        selectedDocIds = if (isSelected) selectedDocIds - doc.id else selectedDocIds + doc.id
                                    },
                                    onOpen = {
                                        if (selectionMode) {
                                            selectedDocIds = if (isSelected) selectedDocIds - doc.id else selectedDocIds + doc.id
                                        } else {
                                            onOpenDocument(doc.id)
                                        }
                                    },
                                    onScanMore = { onScanIntoDocument(doc.id) },
                                    onExport = { onExportDocument(doc.id) },
                                    onRename = { renameDocTarget = doc },
                                    onDelete = { deleteDocTarget = doc }
                                )
                            }
                        }
                    }

                    HomeTab.PDF_FILES -> {
                        if (filteredPdfs.isEmpty()) {
                            item {
                                EmptyListCard(
                                    title = if (q.isNotEmpty()) "File PDF tidak ditemukan" else "Belum Ada File PDF Tersimpan",
                                    desc = if (q.isNotEmpty()) {
                                        "Tidak ada file PDF yang cocok dengan \"$q\"."
                                    } else {
                                        "Buka salah satu Dokumen Scan lalu ketuk \"Ekspor PDF\" agar file PDF tersimpan rapi di daftar ini dan folder Downloads/ClearScanPDF."
                                    },
                                    primaryLabel = if (q.isNotEmpty()) "Reset Pencarian" else "Lihat Dokumen Scan",
                                    onPrimary = {
                                        if (q.isNotEmpty()) onSearchQueryChange("") else onSelectTab(HomeTab.DOCUMENTS)
                                    }
                                )
                            }
                        } else {
                            item {
                                ListSummaryHeader(
                                    summaryText = "${filteredPdfs.size} file PDF • ${formatFileSize(totalPdfsSize)}",
                                    selectionMode = selectionMode,
                                    onToggleSelection = {
                                        if (selectionMode) exitSelection() else selectionMode = true
                                    }
                                )
                            }
                            items(filteredPdfs, key = { it.file.absolutePath }) { pdf ->
                                val key = pdf.file.absolutePath
                                val isSelected = key in selectedPdfPaths
                                ExportedPdfCard(
                                    info = pdf,
                                    selectionMode = selectionMode,
                                    selected = isSelected,
                                    onLongClick = {
                                        if (!selectionMode) {
                                            selectionMode = true
                                            selectedPdfPaths = setOf(key)
                                        }
                                    },
                                    onToggleSelect = {
                                        selectedPdfPaths = if (isSelected) selectedPdfPaths - key else selectedPdfPaths + key
                                    },
                                    onOpen = {
                                        if (selectionMode) {
                                            selectedPdfPaths = if (isSelected) selectedPdfPaths - key else selectedPdfPaths + key
                                        } else {
                                            onOpenExportedPdf(pdf)
                                        }
                                    },
                                    onShare = { onShareExportedPdf(pdf) },
                                    onReimport = { onReimportExportedPdf(pdf) },
                                    onRename = { renamePdfTarget = pdf },
                                    onDelete = { deletePdfTarget = pdf }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Global busy overlay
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

    if (showBatchDeleteDocsDialog) {
        val ids = selectedDocIds.filter { id -> filteredDocs.any { it.id == id } }.toSet()
        AlertDialog(
            onDismissRequest = { showBatchDeleteDocsDialog = false },
            containerColor = SurfaceWhite,
            title = { Text("Hapus ${ids.size} Dokumen?") },
            text = {
                Text("Semua dokumen terpilih beserta lembar pindaian di dalamnya akan dihapus permanen.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatchDeleteDocsDialog = false
                        exitSelection()
                        onDeleteDocuments(ids)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RedDanger)
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteDocsDialog = false }) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        )
    }

    if (showBatchDeletePdfsDialog) {
        val targets = filteredPdfs.filter { it.file.absolutePath in selectedPdfPaths }
        AlertDialog(
            onDismissRequest = { showBatchDeletePdfsDialog = false },
            containerColor = SurfaceWhite,
            title = { Text("Hapus ${targets.size} File PDF?") },
            text = {
                Text("Semua file PDF terpilih akan dihapus dari riwayat aplikasi.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatchDeletePdfsDialog = false
                        exitSelection()
                        onDeleteExportedPdfs(targets)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RedDanger)
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeletePdfsDialog = false }) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        )
    }

    if (showCreateDocDialog) {
        val suggested = remember {
            val stamp = SimpleDateFormat("dd MMM HH.mm", Locale("id", "ID")).format(Date())
            "Dokumen $stamp"
        }
        var titleField by remember {
            mutableStateOf(
                TextFieldValue(
                    text = suggested,
                    selection = TextRange(0, suggested.length)
                )
            )
        }
        val focusRequester = remember { FocusRequester() }
        var selectOnNextFocus by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            delay(60)
            runCatching { focusRequester.requestFocus() }
        }

        AlertDialog(
            onDismissRequest = { showCreateDocDialog = false },
            containerColor = SurfaceWhite,
            title = { Text("Dokumen Scan Baru") },
            text = {
                OutlinedTextField(
                    value = titleField,
                    onValueChange = { titleField = it },
                    label = { Text("Nama Dokumen") },
                    trailingIcon = {
                        if (titleField.text.isNotEmpty()) {
                            IconButton(onClick = { titleField = TextFieldValue("") }) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Hapus teks",
                                    tint = SlateSubtle,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged { fs ->
                            if (fs.isFocused && selectOnNextFocus) {
                                selectOnNextFocus = false
                                titleField = titleField.copy(selection = TextRange(0, titleField.text.length))
                            }
                        }
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        showCreateDocDialog = false
                        onCreateDocument(titleField.text, false)
                    }) {
                        Text("Simpan", color = TealDark)
                    }
                    Button(
                        onClick = {
                            showCreateDocDialog = false
                            onCreateDocument(titleField.text, true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                    ) {
                        Text("Scan Sekarang")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDocDialog = false }) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        )
    }

    renameDocTarget?.let { target ->
        RenameTextDialog(
            title = "Ganti Nama Dokumen",
            label = "Nama Dokumen",
            initialValue = target.title,
            onDismiss = { renameDocTarget = null },
            onConfirm = { newName ->
                renameDocTarget = null
                onRenameDocument(target.id, newName)
            }
        )
    }

    deleteDocTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteDocTarget = null },
            containerColor = SurfaceWhite,
            title = { Text("Hapus Dokumen?") },
            text = {
                Text("Dokumen \"${target.title}\" beserta ${target.pages.size} lembar pindaian di dalamnya akan dihapus.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteDocTarget = null
                        onDeleteDocument(target.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RedDanger)
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteDocTarget = null }) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        )
    }

    renamePdfTarget?.let { target ->
        RenameTextDialog(
            title = "Ganti Nama File PDF",
            label = "Nama File (tanpa .pdf)",
            initialValue = target.file.nameWithoutExtension,
            suffix = ".pdf",
            onDismiss = { renamePdfTarget = null },
            onConfirm = { newName ->
                renamePdfTarget = null
                onRenameExportedPdf(target, newName)
            }
        )
    }

    deletePdfTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletePdfTarget = null },
            containerColor = SurfaceWhite,
            title = { Text("Hapus File PDF?") },
            text = {
                Text("File \"${target.displayName}\" akan dihapus dari riwayat aplikasi.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        deletePdfTarget = null
                        onDeleteExportedPdf(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RedDanger)
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletePdfTarget = null }) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        )
    }
}

@Composable
fun RenameTextDialog(
    title: String,
    label: String,
    initialValue: String,
    suffix: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var textField by remember(initialValue) {
        mutableStateOf(
            TextFieldValue(
                text = initialValue,
                selection = TextRange(0, initialValue.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    var selectOnNextFocus by remember(initialValue) { mutableStateOf(true) }

    LaunchedEffect(initialValue) {
        delay(60)
        runCatching { focusRequester.requestFocus() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = textField,
                onValueChange = { textField = it },
                label = { Text(label) },
                suffix = suffix?.let { s -> { Text(s, color = SlateSubtle) } },
                trailingIcon = {
                    if (textField.text.isNotEmpty()) {
                        IconButton(onClick = { textField = TextFieldValue("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Clear,
                                contentDescription = "Hapus teks",
                                tint = SlateSubtle,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { fs ->
                        if (fs.isFocused && selectOnNextFocus) {
                            selectOnNextFocus = false
                            textField = textField.copy(selection = TextRange(0, textField.text.length))
                        }
                    }
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(textField.text) },
                enabled = textField.text.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
            ) {
                Text("Simpan")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = SlateSubtle)
            }
        }
    )
}

@Composable
private fun ListSummaryHeader(
    summaryText: String,
    selectionMode: Boolean,
    onToggleSelection: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = summaryText,
            style = MaterialTheme.typography.labelMedium.copy(
                color = SlateSubtle,
                fontWeight = FontWeight.Medium
            )
        )
        TextButton(
            onClick = onToggleSelection,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            modifier = Modifier.height(32.dp)
        ) {
            Icon(
                imageVector = if (selectionMode) Icons.Rounded.Close else Icons.Rounded.CheckBox,
                contentDescription = null,
                tint = TealPrimary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (selectionMode) "Batal" else "Pilih",
                color = TealPrimary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        }
    }
}

@Composable
private fun HeroActionCard(
    onOpenCamera: () -> Unit,
    onLaunchMlKit: () -> Unit,
    onImportPdf: () -> Unit,
    onImportGallery: () -> Unit,
    onNewDocument: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, SlateBorder),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFFF0FDFA), SurfaceWhite)
                    )
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Button(
                onClick = onLaunchMlKit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TealPrimary,
                    contentColor = Color.White
                )
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(9.dp))
                Text(
                    text = "Scan",
                    style = MaterialTheme.typography.titleMedium.copy(color = Color.White)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenCamera,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = TealContainer,
                        contentColor = TealOnContainer
                    )
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Kamera HD", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }

                OutlinedButton(
                    onClick = onNewDocument,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    border = BorderStroke(1.dp, TealPrimary.copy(alpha = 0.4f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TealDark)
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Dokumen Baru", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onImportPdf,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, SlateBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SlateInk)
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Impor PDF", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }

                OutlinedButton(
                    onClick = onImportGallery,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, SlateBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SlateInk)
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Galeri", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScanDocumentCard(
    doc: ScanDocument,
    docSizeBytes: Long,
    lastPdfSizeBytes: Long?,
    selectionMode: Boolean,
    selected: Boolean,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onScanMore: () -> Unit,
    onExport: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val coverPath = doc.pages.firstOrNull()?.thumbnailPath
    val lastRev = doc.pages.firstOrNull()?.revision ?: 0
    var thumb by remember(coverPath, lastRev) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(coverPath, lastRev) {
        thumb = withContext(Dispatchers.IO) {
            if (!coverPath.isNullOrEmpty()) {
                val f = File(coverPath)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            } else null
        }
    }

    val dateStr = remember(doc.updatedAtMillis) {
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale("id", "ID")).format(Date(doc.updatedAtMillis))
    }
    val metaText = remember(doc.pages.size, docSizeBytes, dateStr) {
        if (docSizeBytes > 0L) {
            "${doc.pages.size} lembar • ${formatFileSize(docSizeBytes)} • $dateStr"
        } else {
            "${doc.pages.size} lembar • $dateStr"
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) TealContainer.copy(alpha = 0.45f) else SurfaceWhite,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) TealPrimary else SlateBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(checkedColor = TealPrimary),
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .width(56.dp)
                        .height(74.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceMuted),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumb != null) {
                        Image(
                            bitmap = thumb!!.asImageBitmap(),
                            contentDescription = doc.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Description,
                            contentDescription = null,
                            tint = SlateSubtle,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = doc.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!doc.lastExportedPdfName.isNullOrEmpty()) {
                        val badgeText = if (lastPdfSizeBytes != null && lastPdfSizeBytes > 0L) {
                            "PDF: ${doc.lastExportedPdfName} (${formatFileSize(lastPdfSizeBytes)})"
                        } else {
                            "PDF: ${doc.lastExportedPdfName}"
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = TealContainer
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall.copy(color = TealOnContainer),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (!selectionMode) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = onRename, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Ganti nama dokumen",
                                tint = TealPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Hapus dokumen",
                                tint = SlateSubtle,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (!selectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpen,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = TealContainer,
                            contentColor = TealOnContainer
                        )
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Buka", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onScanMore,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                        border = BorderStroke(1.dp, SlateBorder)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("+ Scan", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onExport,
                        enabled = doc.pages.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                        border = BorderStroke(1.dp, SlateBorder)
                    ) {
                        Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Ekspor", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyListCard(
    title: String,
    desc: String,
    primaryLabel: String,
    onPrimary: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, SlateBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = TealContainer,
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = TealPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Text(text = title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(text = desc, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Button(
                onClick = onPrimary,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
            ) {
                Text(primaryLabel)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExportedPdfCard(
    info: ExportedPdfInfo,
    selectionMode: Boolean,
    selected: Boolean,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onReimport: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val dateStr = remember(info.createdAtMillis) {
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale("id", "ID")).format(Date(info.createdAtMillis))
    }
    val sizeStr = remember(info.sizeBytes) { formatFileSize(info.sizeBytes) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) TealContainer.copy(alpha = 0.45f) else SurfaceWhite,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) TealPrimary else SlateBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(checkedColor = TealPrimary),
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFEE2E2),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PictureAsPdf,
                            contentDescription = null,
                            tint = RedDanger,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = info.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${info.pageCount} halaman • $sizeStr • $dateStr",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (!selectionMode) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = onRename, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Ganti nama PDF",
                                tint = TealPrimary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Hapus PDF",
                                tint = SlateSubtle,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }

            if (!selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpen,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = TealContainer,
                            contentColor = TealOnContainer
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Buka", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, SlateBorder)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Bagikan", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onReimport,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, SlateBorder)
                    ) {
                        Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Edit Ulang", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0)).replace('.', ',')
    }
}

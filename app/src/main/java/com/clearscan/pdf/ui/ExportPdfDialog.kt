package com.clearscan.pdf.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfExportOptions
import com.clearscan.pdf.io.PdfPageSize
import com.clearscan.pdf.io.PdfQuality
import com.clearscan.pdf.io.PdfSizeEstimator
import com.clearscan.pdf.state.BatchExportMode
import com.clearscan.pdf.state.ExportDialogState
import com.clearscan.pdf.state.ScannedPage
import com.clearscan.pdf.ui.theme.RedDanger
import com.clearscan.pdf.ui.theme.SlateBorder
import com.clearscan.pdf.ui.theme.SlateSubtle
import com.clearscan.pdf.ui.theme.SurfaceMuted
import com.clearscan.pdf.ui.theme.SurfaceWhite
import com.clearscan.pdf.ui.theme.TealContainer
import com.clearscan.pdf.ui.theme.TealOnContainer
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportPdfDialog(
    state: ExportDialogState,
    targetPages: List<ScannedPage>,
    docCount: Int,
    onDismiss: () -> Unit,
    onExport: (PdfExportOptions, BatchExportMode) -> Unit,
    onOpenResult: (ExportedPdfInfo) -> Unit,
    onShareResult: (ExportedPdfInfo) -> Unit,
    onShareResults: (List<ExportedPdfInfo>) -> Unit
) {
    if (!state.visible) return

    val defaultName = remember(state.visible, state.suggestedFileName) {
        if (state.suggestedFileName.isNotBlank()) {
            state.suggestedFileName
        } else {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            "ClearScan_$stamp"
        }
    }
    var fileNameField by remember(state.visible, state.suggestedFileName) {
        mutableStateOf(
            TextFieldValue(
                text = defaultName,
                selection = TextRange(0, defaultName.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    var selectOnNextFocus by remember(state.visible, state.suggestedFileName) { mutableStateOf(true) }
    var selectedSize by remember(state.visible) { mutableStateOf(PdfPageSize.A4) }
    var selectedQuality by remember(state.visible) { mutableStateOf(PdfQuality.ULTRA_HD) }
    var selectedBatchMode by remember(state.visible, state.batchMode) { mutableStateOf(state.batchMode) }
    var sizeEstimates by remember(state.visible, targetPages) { mutableStateOf<Map<PdfQuality, Long>>(emptyMap()) }

    val results = state.results
    val singleResult = state.result
    val isMultiResult = results.size > 1
    val needFileNameInput = !state.isBatch || selectedBatchMode == BatchExportMode.MERGE_SINGLE_PDF

    LaunchedEffect(state.visible, targetPages, selectedSize) {
        if (!state.visible || targetPages.isEmpty()) return@LaunchedEffect
        val map = withContext(Dispatchers.IO) {
            PdfQuality.entries.associateWith { q ->
                PdfSizeEstimator.estimatePagesExportBytes(targetPages, q, selectedSize)
            }
        }
        sizeEstimates = map
    }

    LaunchedEffect(state.visible, results, state.exporting, needFileNameInput) {
        if (state.visible && results.isEmpty() && !state.exporting && needFileNameInput) {
            delay(60)
            runCatching { focusRequester.requestFocus() }
        }
    }

    val selectedEst = sizeEstimates[selectedQuality]
    val pageCount = targetPages.size

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        shape = RoundedCornerShape(22.dp),
        icon = {
            if (results.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = TealPrimary,
                    modifier = Modifier.size(36.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.PictureAsPdf,
                    contentDescription = null,
                    tint = TealPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
        },
        title = {
            Text(
                text = when {
                    isMultiResult -> "${results.size} PDF Berhasil Dibuat!"
                    singleResult != null -> "PDF Berhasil Dibuat!"
                    state.exporting -> "Menyimpan PDF..."
                    state.isBatch -> "Ekspor Batch ($docCount Dokumen)"
                    else -> "Ekspor ke PDF"
                },
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            when {
                isMultiResult -> {
                    val totalPages = results.sumOf { it.pageCount }
                    val totalBytes = results.sumOf { it.sizeBytes }
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "$totalPages halaman total • ${formatFileSize(totalBytes)}",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = TealOnContainer,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceMuted,
                            border = BorderStroke(1.dp, SlateBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                results.forEach { item ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = item.displayName,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = formatFileSize(item.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall.copy(color = SlateSubtle)
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = "Semua file tersimpan di folder Downloads/ClearScanPDF dan Riwayat aplikasi.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(2.dp))
                        Button(
                            onClick = { onShareResults(results) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Bagikan Semua (${results.size})")
                        }
                    }
                }

                singleResult != null -> {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = singleResult.displayName,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${singleResult.pageCount} halaman • ${formatFileSize(singleResult.sizeBytes)}",
                            style = MaterialTheme.typography.bodyMedium.copy(color = SlateSubtle)
                        )
                        Text(
                            text = if (singleResult.savedToDownloads) {
                                "Tersimpan di folder Downloads/ClearScanPDF dan Riwayat aplikasi."
                            } else {
                                "Tersimpan di Riwayat aplikasi."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onOpenResult(singleResult) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Buka")
                            }
                            Button(
                                onClick = { onShareResult(singleResult) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Bagikan")
                            }
                        }
                    }
                }

                state.exporting -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.progressLabel.isNotEmpty()) {
                            Text(
                                text = state.progressLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = TealOnContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                        Text(
                            text = "Memproses halaman ${state.progressCurrent} dari ${state.progressTotal}...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        LinearProgressIndicator(
                            progress = {
                                if (state.progressTotal > 0) {
                                    (state.progressCurrent.toFloat() / state.progressTotal.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp)),
                            color = TealPrimary,
                            trackColor = TealContainer
                        )
                    }
                }

                else -> {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.isBatch) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Mode Ekspor Batch", style = MaterialTheme.typography.labelMedium)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    BatchExportMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = selectedBatchMode == mode,
                                            onClick = { selectedBatchMode = mode },
                                            label = { Text(mode.label) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = TealContainer,
                                                selectedLabelColor = TealOnContainer
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        if (needFileNameInput) {
                            OutlinedTextField(
                                value = fileNameField,
                                onValueChange = { fileNameField = it },
                                label = { Text("Nama File PDF") },
                                suffix = { Text(".pdf", color = SlateSubtle) },
                                trailingIcon = {
                                    if (fileNameField.text.isNotEmpty()) {
                                        IconButton(onClick = { fileNameField = TextFieldValue("") }) {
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
                                            fileNameField = fileNameField.copy(
                                                selection = TextRange(0, fileNameField.text.length)
                                            )
                                        }
                                    }
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SurfaceMuted,
                                border = BorderStroke(1.dp, SlateBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Setiap dokumen otomatis memakai nama dokumen masing-masing (.pdf).",
                                    style = MaterialTheme.typography.bodySmall.copy(color = SlateSubtle),
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Ukuran Kertas", style = MaterialTheme.typography.labelMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                PdfPageSize.entries.forEach { size ->
                                    FilterChip(
                                        selected = selectedSize == size,
                                        onClick = { selectedSize = size },
                                        label = { Text(size.label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TealContainer,
                                            selectedLabelColor = TealOnContainer
                                        )
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Kualitas & Perkiraan Ukuran", style = MaterialTheme.typography.labelMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                PdfQuality.entries.forEach { q ->
                                    val est = sizeEstimates[q]
                                    val label = if (est != null && est > 0L) {
                                        "${q.label} (~${formatFileSize(est)})"
                                    } else {
                                        q.label
                                    }
                                    FilterChip(
                                        selected = selectedQuality == q,
                                        onClick = { selectedQuality = q },
                                        label = { Text(label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TealContainer,
                                            selectedLabelColor = TealOnContainer
                                        )
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = TealContainer.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val summaryText = buildString {
                                if (state.isBatch) {
                                    append("$docCount dokumen • $pageCount halaman")
                                    if (selectedEst != null && selectedEst > 0L) {
                                        append(" • Perkiraan total: ~${formatFileSize(selectedEst)}")
                                    }
                                } else {
                                    append("Total: $pageCount halaman")
                                    if (selectedEst != null && selectedEst > 0L) {
                                        append(" • Perkiraan: ~${formatFileSize(selectedEst)}")
                                    }
                                }
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TealOnContainer,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }

                        if (state.error != null) {
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = RedDanger,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                results.isNotEmpty() -> {
                    TextButton(onClick = onDismiss) {
                        Text("Selesai", color = TealPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
                state.exporting -> Unit
                else -> {
                    Button(
                        onClick = {
                            onExport(
                                PdfExportOptions(
                                    fileName = fileNameField.text,
                                    pageSize = selectedSize,
                                    quality = selectedQuality
                                ),
                                selectedBatchMode
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TealPrimary,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (state.isBatch && selectedBatchMode == BatchExportMode.SEPARATE_PDFS) {
                                "Simpan $docCount PDF"
                            } else {
                                "Simpan PDF"
                            }
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (results.isEmpty() && !state.exporting) {
                TextButton(onClick = onDismiss) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        }
    )
}

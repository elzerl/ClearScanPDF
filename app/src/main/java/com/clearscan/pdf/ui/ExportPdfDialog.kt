package com.clearscan.pdf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import com.clearscan.pdf.io.ExportedPdfInfo
import com.clearscan.pdf.io.PdfExportOptions
import com.clearscan.pdf.io.PdfPageSize
import com.clearscan.pdf.io.PdfQuality
import com.clearscan.pdf.state.ExportDialogState
import com.clearscan.pdf.ui.theme.RedDanger
import com.clearscan.pdf.ui.theme.SlateSubtle
import com.clearscan.pdf.ui.theme.SurfaceWhite
import com.clearscan.pdf.ui.theme.TealContainer
import com.clearscan.pdf.ui.theme.TealOnContainer
import com.clearscan.pdf.ui.theme.TealPrimary
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportPdfDialog(
    state: ExportDialogState,
    pageCount: Int,
    onDismiss: () -> Unit,
    onExport: (PdfExportOptions) -> Unit,
    onOpenResult: (ExportedPdfInfo) -> Unit,
    onShareResult: (ExportedPdfInfo) -> Unit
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

    val result = state.result

    LaunchedEffect(state.visible, result, state.exporting) {
        if (state.visible && result == null && !state.exporting) {
            delay(60)
            runCatching { focusRequester.requestFocus() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        shape = RoundedCornerShape(22.dp),
        icon = {
            if (result != null) {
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
                    result != null -> "PDF Berhasil Dibuat!"
                    state.exporting -> "Menyimpan PDF..."
                    else -> "Ekspor ke PDF"
                },
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            when {
                result != null -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = result.displayName,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${result.pageCount} halaman • ${formatFileSize(result.sizeBytes)}",
                            style = MaterialTheme.typography.bodyMedium.copy(color = SlateSubtle)
                        )
                        Text(
                            text = if (result.savedToDownloads) {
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
                                onClick = { onOpenResult(result) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Buka")
                            }
                            Button(
                                onClick = { onShareResult(result) },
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
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Memproses halaman ${state.progressCurrent} dari ${state.progressTotal} dengan Magic Color & Rata Cetak...",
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
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            Text("Kualitas & Ukuran File", style = MaterialTheme.typography.labelMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                PdfQuality.entries.forEach { q ->
                                    FilterChip(
                                        selected = selectedQuality == q,
                                        onClick = { selectedQuality = q },
                                        label = { Text(q.label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TealContainer,
                                            selectedLabelColor = TealOnContainer
                                        )
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Total: $pageCount halaman akan diekspor.",
                            style = MaterialTheme.typography.bodySmall
                        )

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
                result != null -> {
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
                                )
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TealPrimary,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Simpan PDF")
                    }
                }
            }
        },
        dismissButton = {
            if (result == null && !state.exporting) {
                TextButton(onClick = onDismiss) {
                    Text("Batal", color = SlateSubtle)
                }
            }
        }
    )
}

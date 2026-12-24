package com.kiktor.v2whitelist.desktop.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.kiktor.v2whitelist.core.model.diagnostics.AiPatchParseResult
import com.kiktor.v2whitelist.core.model.diagnostics.AiProvider
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.AccentMint
import com.kiktor.v2whitelist.desktop.ui.theme.AccentRed
import com.kiktor.v2whitelist.desktop.util.AiPatchDiffItem
import com.kiktor.v2whitelist.desktop.util.DesktopAiDiagnosticsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskAiDialog(
    state: DesktopAppState,
    strings: AppStrings,
    onDismiss: () -> Unit,
    onStatusMessage: (Boolean, String) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var reportText by remember { mutableStateOf("") }
    var isBuilding by remember { mutableStateOf(true) }
    var showPreview by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var savedFile by remember { mutableStateOf<File?>(null) }

    var pendingPatchResult by remember { mutableStateOf<AiPatchParseResult?>(null) }
    var pendingDiff by remember { mutableStateOf<List<AiPatchDiffItem>>(emptyList()) }

    LaunchedEffect(Unit) {
        reportText = withContext(Dispatchers.Default) {
            DesktopAiDiagnosticsHelper.buildReportText(state)
        }
        isBuilding = false
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.widthIn(min = 520.dp, max = 680.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Заголовок
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = strings.aiDiagTitle,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = null)
                    }
                }

                // Подсказка о приватности
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Shield,
                            contentDescription = null,
                            tint = AccentMint,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = strings.aiDiagPrivacyHint,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (isBuilding) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                } else {
                    Text(
                        text = strings.aiDiagPickProviderHint,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AiProvider.entries.forEach { provider ->
                            FilledTonalButton(
                                onClick = {
                                    coroutineScope.launch {
                                        val copied = DesktopAiDiagnosticsHelper.copyToClipboard(reportText)
                                        val saveRes = withContext(Dispatchers.IO) {
                                            DesktopAiDiagnosticsHelper.saveReportToLogsDir(reportText)
                                        }
                                        savedFile = saveRes.getOrNull()
                                        val opened = withContext(Dispatchers.IO) {
                                            DesktopAiDiagnosticsHelper.openUrlInBrowser(provider.webUrl)
                                        }
                                        val msg = buildString {
                                            append(if (copied) strings.aiDiagCopiedPasteHint else strings.aiDiagCopyFailedMsg)
                                            savedFile?.let { append(" (${it.name})") }
                                            if (!opened) append(" • ${provider.webUrl}")
                                        }
                                        feedback = (copied || savedFile != null) to msg
                                    }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(provider.displayName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                if (provider.worksInRuWithoutVpn) {
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .background(AccentMint.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            "RU",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = AccentMint
                                        )
                                    }
                                }
                            }
                        }
                    }

                    feedback?.let { (ok, msg) ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = (if (ok) AccentMint else AccentRed).copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = msg,
                                    fontSize = 12.sp,
                                    color = if (ok) AccentMint else AccentRed,
                                    modifier = Modifier.weight(1f)
                                )
                                savedFile?.let { file ->
                                    TextButton(onClick = { DesktopAiDiagnosticsHelper.openContainingFolder(file) }) {
                                        Text(strings.aiDiagOpenFolderBtn, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    // Вторичные действия
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = {
                                val ok = DesktopAiDiagnosticsHelper.copyToClipboard(reportText)
                                feedback = ok to if (ok) strings.aiDiagCopiedOnlyMsg else strings.aiDiagCopyFailedMsg
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.geekCopyLogs, fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    val chosenFile = withContext(Dispatchers.IO) {
                                        val dialog = FileDialog(null as Frame?, strings.aiDiagSaveTxtBtn, FileDialog.SAVE)
                                        dialog.file = DesktopAiDiagnosticsHelper.defaultAiFileName()
                                        dialog.isVisible = true
                                        val dir = dialog.directory
                                        val file = dialog.file
                                        if (dir != null && file != null) {
                                            val finalName = if (file.endsWith(".txt", ignoreCase = true)) file else "$file.txt"
                                            File(dir, finalName)
                                        } else {
                                            null
                                        }
                                    }
                                    if (chosenFile != null) {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                chosenFile.parentFile?.mkdirs()
                                                chosenFile.writeText(reportText, Charsets.UTF_8)
                                                chosenFile
                                            }
                                        }
                                        res.onSuccess { file ->
                                            savedFile = file
                                            feedback = true to "${strings.aiDiagSavedMsg}${file.absolutePath}"
                                        }.onFailure { err ->
                                            feedback = false to "${strings.geekLogsSaveFailedMsg}${err.message ?: "unknown"}"
                                        }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.aiDiagSaveTxtBtn, fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = { showPreview = !showPreview },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(
                                if (showPreview) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (showPreview) strings.aiDiagHideTextBtn else strings.aiDiagPreviewBtn, fontSize = 12.sp)
                        }
                    }

                    HorizontalDivider()

                    // Применение AI-патча из буфера обмена
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val clip = DesktopAiDiagnosticsHelper.readClipboardText()
                                val parsed = AiSettingsPatchParser.parse(clip)
                                parsed.onSuccess { result ->
                                    val diff = DesktopAiDiagnosticsHelper.computeDiff(state, result.patch)
                                    if (diff.isEmpty()) {
                                        feedback = true to strings.aiPatchNoChangesMsg
                                    } else {
                                        pendingPatchResult = result
                                        pendingDiff = diff
                                    }
                                }.onFailure { err ->
                                    feedback = false to "${strings.aiPatchParseErrorPrefix}${err.message ?: "unknown"}"
                                }
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Build, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.aiPatchApplyFromClipboardBtn, fontSize = 12.sp)
                        }

                        Text(
                            text = "${reportText.length} chars",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (showPreview) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth().height(240.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = reportText,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Вложенный Diff-диалог подтверждения патча
    val patchResult = pendingPatchResult
    if (patchResult != null && pendingDiff.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = {
                pendingPatchResult = null
                pendingDiff = emptyList()
            },
            title = {
                Text(strings.aiPatchConfirmTitle, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(strings.aiPatchConfirmSubtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    pendingDiff.forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(item.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${item.oldValue}  →  ${item.newValue}",
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    if (patchResult.rejectedUnsafeKeys.isNotEmpty()) {
                        Text(
                            "${strings.aiPatchRejectedUnsafePrefix}${patchResult.rejectedUnsafeKeys.joinToString(", ")}",
                            fontSize = 11.sp,
                            color = AccentRed
                        )
                    }
                    if (patchResult.ignoredUnknownKeys.isNotEmpty()) {
                        Text(
                            "${strings.aiPatchIgnoredUnknownPrefix}${patchResult.ignoredUnknownKeys.joinToString(", ")}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (patchResult.validationWarnings.isNotEmpty()) {
                        Text(
                            patchResult.validationWarnings.joinToString("\n"),
                            fontSize = 11.sp,
                            color = AccentRed
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingPatchResult = null
                        pendingDiff = emptyList()
                    }
                ) {
                    Text(strings.cancel)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val applied = DesktopAiDiagnosticsHelper.applyPatch(state, patchResult.patch)
                        pendingPatchResult = null
                        pendingDiff = emptyList()
                        val msg = "${strings.aiPatchAppliedMsg}$applied"
                        feedback = true to msg
                        onStatusMessage(true, msg)
                    }
                ) {
                    Text("${strings.aiPatchApplyBtn} (${pendingDiff.size})")
                }
            }
        )
    }
}

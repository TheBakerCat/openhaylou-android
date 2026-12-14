/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.openhaylou.android.BuildConfig
import org.openhaylou.android.core.UpdateAvailabilityState
import org.openhaylou.android.core.UpdateInstallTarget
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.OtaUiState
import org.openhaylou.android.domain.PhonCrashSlot
import org.openhaylou.android.domain.PhonDiagnosticsState
import org.openhaylou.android.ui.theme.OpenHaylouIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun UpdateAvailableBanner(
    updateState: UpdateAvailabilityState,
    onReviewClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summaryText = when {
        updateState.appUpdate != null && updateState.firmwareUpdate != null ->
            "Updates available: App ${updateState.appUpdate.tagName} & Firmware ${updateState.firmwareUpdate.tagName}"
        updateState.firmwareUpdate != null ->
            "Firmware update available: ${updateState.firmwareUpdate.tagName}"
        updateState.appUpdate != null ->
            "App update available: ${updateState.appUpdate.tagName}"
        else -> return
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = OpenHaylouIcons.FirmwareUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = onReviewClick,
                shape = CircleShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("Review", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("Not now", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UpdateAvailableSheet(
    updateState: UpdateAvailabilityState,
    telemetry: DeviceTelemetryState,
    otaState: OtaUiState,
    onInstall: (UpdateInstallTarget) -> Unit,
    onDismiss: () -> Unit,
    onSkipVersion: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hasApp = updateState.appUpdate != null
    val hasFw = updateState.firmwareUpdate != null

    val defaultTarget = when {
        hasApp && hasFw -> UpdateInstallTarget.Both
        hasFw -> UpdateInstallTarget.FirmwareOnly
        else -> UpdateInstallTarget.AppOnly
    }
    var selectedTarget by remember(hasApp, hasFw) { mutableStateOf(defaultTarget) }
    val busy = updateState.isInstalling || otaState.isTransferActive

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Available updates",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (hasApp && hasFw) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UpdateInstallTarget.entries.forEach { target ->
                        val selected = selectedTarget == target
                        Surface(
                            modifier = Modifier.clickable(enabled = !busy, role = Role.RadioButton) {
                                selectedTarget = target
                            },
                            color = if (selected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = CircleShape,
                        ) {
                            Text(
                                text = target.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            updateState.firmwareUpdate?.let { fw ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Phon firmware",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${telemetry.resolvedFirmwareVersionDisplay} -> ${fw.tagName}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "${fw.assetName} · SHA-256 & ECDSA verified",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (fw.releaseNotes.isNotBlank()) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                            Text(
                                text = fw.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            updateState.appUpdate?.let { app ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "OpenHaylou app",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "v${BuildConfig.VERSION_NAME} -> ${app.tagName}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = app.assetName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (app.releaseNotes.isNotBlank()) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                            Text(
                                text = app.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    val statusMsg = when {
                        otaState.isTransferActive ->
                            "${otaState.phase.label} (${(otaState.progressFraction * 100f).toInt()}%)"
                        updateState.installStatus.isNotBlank() -> updateState.installStatus
                        else -> "Preparing update…"
                    }
                    Text(
                        text = statusMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            updateState.lastError?.let { err ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Not now")
                }
                Button(
                    onClick = { onInstall(selectedTarget) },
                    enabled = !busy && (hasApp || hasFw),
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Install")
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = {
                        onSkipVersion()
                        onDismiss()
                    },
                    enabled = !busy,
                ) {
                    Text("Skip this version")
                }
            }
        }
    }
}

internal enum class DiagFilter(val label: String) {
    All("All"),
    Crashes("Crashes"),
    Runtime("Runtime"),
}

internal data class DiagDisplayEntry(
    val id: String,
    val isCrash: Boolean,
    val sortTimestampMs: Long,
    val sortSlotIndex: Int,
    val sortUptimeMs: Long,
    val header: String,
    val meta: String,
    val body: String,
)

internal fun formatDiagnosticsEntryText(
    header: String,
    meta: String,
    body: String,
): String = "[$header]\n$meta\n$body"

internal fun formatDiagnosticsEntryText(entry: DiagDisplayEntry): String =
    formatDiagnosticsEntryText(entry.header, entry.meta, entry.body)

internal fun buildDiagDisplayEntries(
    diagnostics: PhonDiagnosticsState,
    filter: DiagFilter,
    newestFirst: Boolean,
    formatTimestamp: (Long) -> String,
): List<DiagDisplayEntry> {
    val fetchTimeStr = if (diagnostics.capturedAtMs > 0L) {
        formatTimestamp(diagnostics.capturedAtMs)
    } else {
        null
    }
    val list = buildList {
        if (filter == DiagFilter.All || filter == DiagFilter.Crashes) {
            diagnostics.crashSlots.forEach { slot: PhonCrashSlot ->
                val firstSeenMs = if (slot.firstSeenAtMs > 0L) {
                    slot.firstSeenAtMs
                } else {
                    diagnostics.capturedAtMs
                }
                val firstSeenStr = if (firstSeenMs > 0L) {
                    formatTimestamp(firstSeenMs)
                } else {
                    "Unknown"
                }
                val statusTag = if (slot.crcValid) "CRC valid" else "CRC invalid"
                add(
                    DiagDisplayEntry(
                        id = "crash-${slot.slotIndex}-${slot.bank}-${slot.uptimeMs}-${slot.crc16}",
                        isCrash = true,
                        sortTimestampMs = firstSeenMs,
                        sortSlotIndex = slot.slotIndex,
                        sortUptimeMs = slot.uptimeMs,
                        header = "Crash slot ${slot.slotIndex} · Bank ${slot.bank} · ${slot.reason.ifBlank { "Reset" }}",
                        meta = "First seen $firstSeenStr · Uptime ${formatUptimeMs(slot.uptimeMs)} · $statusTag",
                        body = slot.formatted.ifBlank { slot.logTail }.ifBlank { "No payload" },
                    )
                )
            }
        }
        if (filter == DiagFilter.All || filter == DiagFilter.Runtime) {
            val raw = diagnostics.runtimeLogs.trim()
            if (raw.isNotEmpty()) {
                add(
                    DiagDisplayEntry(
                        id = "runtime-${diagnostics.capturedAtMs}",
                        isCrash = false,
                        sortTimestampMs = diagnostics.capturedAtMs,
                        sortSlotIndex = Int.MAX_VALUE,
                        sortUptimeMs = Long.MAX_VALUE,
                        header = "Runtime device logs",
                        meta = if (fetchTimeStr != null) "Fetched $fetchTimeStr" else "Fetched time unavailable",
                        body = raw,
                    )
                )
            }
        }
    }
    val comparator = if (newestFirst) {
        compareByDescending<DiagDisplayEntry> { it.sortTimestampMs }
            .thenBy { it.isCrash }
            .thenByDescending { it.sortSlotIndex }
            .thenByDescending { it.sortUptimeMs }
    } else {
        compareBy<DiagDisplayEntry> { it.sortTimestampMs }
            .thenByDescending { it.isCrash }
            .thenBy { it.sortSlotIndex }
            .thenBy { it.sortUptimeMs }
    }
    return list.sortedWith(comparator)
}

internal fun formatDiagnosticsExportText(
    entries: List<DiagDisplayEntry>,
    fetchTimeStr: String?,
): String = buildString {
    appendLine("Phon Diagnostics Export (${fetchTimeStr ?: "Not fetched"})")
    appendLine("======================================")
    entries.forEach { entry ->
        appendLine()
        appendLine(formatDiagnosticsEntryText(entry))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhonDiagnosticsSheet(
    diagnostics: PhonDiagnosticsState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var filter by remember { mutableStateOf(DiagFilter.All) }
    var newestFirst by remember { mutableStateOf(true) }
    var copiedAllNotice by remember { mutableStateOf(false) }
    var copiedEntryId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedAllNotice) {
        if (copiedAllNotice) {
            delay(1_800L)
            copiedAllNotice = false
        }
    }
    LaunchedEffect(copiedEntryId) {
        if (copiedEntryId != null) {
            delay(1_800L)
            copiedEntryId = null
        }
    }

    val dateFormatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
    val captureTimeStr = remember(diagnostics.capturedAtMs) {
        if (diagnostics.capturedAtMs > 0L) dateFormatter.format(Date(diagnostics.capturedAtMs)) else null
    }

    val entries = remember(diagnostics, filter, newestFirst) {
        buildDiagDisplayEntries(
            diagnostics = diagnostics,
            filter = filter,
            newestFirst = newestFirst,
            formatTimestamp = { ms -> dateFormatter.format(Date(ms)) },
        )
    }

    val exportText = remember(entries, captureTimeStr) {
        formatDiagnosticsExportText(entries, captureTimeStr)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Device logs",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (captureTimeStr != null) "Fetched $captureTimeStr" else "Not fetched yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onRefresh,
                    enabled = !diagnostics.isLoading,
                ) {
                    Text(if (diagnostics.isLoading) "Loading…" else "Refresh")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DiagFilter.entries.forEach { candidate ->
                    FilterChip(
                        selected = filter == candidate,
                        onClick = { filter = candidate },
                        label = { Text(candidate.label) },
                        shape = CircleShape,
                    )
                }
                FilterChip(
                    selected = newestFirst,
                    onClick = { newestFirst = !newestFirst },
                    label = { Text(if (newestFirst) "Newest first" else "Oldest first") },
                    shape = CircleShape,
                )
            }

            if (diagnostics.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    diagnostics.crashError?.let { err ->
                        Text(
                            text = "Crash dump read warning: $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    diagnostics.logsError?.let { err ->
                        Text(
                            text = "Runtime log read warning: $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (entries.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.large,
                        ) {
                            Text(
                                text = "No crash dumps or runtime log entries captured",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    } else {
                        entries.forEach { entry ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = if (entry.isCrash) {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = MaterialTheme.shapes.large,
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val isEntryCopied = copiedEntryId == entry.id
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = entry.header,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = entry.meta,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isEntryCopied) {
                                                Text(
                                                    text = "Copied",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                    cm?.setPrimaryClip(
                                                        ClipData.newPlainText(
                                                            entry.header,
                                                            formatDiagnosticsEntryText(entry),
                                                        )
                                                    )
                                                    copiedEntryId = entry.id
                                                },
                                                modifier = Modifier.size(36.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (isEntryCopied) OpenHaylouIcons.Check else OpenHaylouIcons.Copy,
                                                    contentDescription = if (isEntryCopied) "Copied" else "Copy entry",
                                                    tint = if (isEntryCopied) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                    )
                                    Text(
                                        text = entry.body,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Phon Device Logs", exportText))
                        copiedAllNotice = true
                    },
                    enabled = entries.isNotEmpty(),
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (copiedAllNotice) OpenHaylouIcons.Check else OpenHaylouIcons.Copy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (copiedAllNotice) "Copied all" else "Copy all")
                }
                Button(
                    onClick = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Phon Device Logs")
                            putExtra(Intent.EXTRA_TEXT, exportText)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(shareIntent, "Share device logs"))
                        }
                    },
                    enabled = entries.isNotEmpty(),
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = OpenHaylouIcons.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }
        }
    }
}

private fun formatUptimeMs(uptimeMs: Long): String {
    if (uptimeMs <= 0L) return "0s"
    val totalSec = uptimeMs / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return when {
        hours > 0L -> String.format(Locale.US, "%dh %02dm %02ds", hours, mins, secs)
        mins > 0L -> String.format(Locale.US, "%dm %02ds", mins, secs)
        else -> String.format(Locale.US, "%.2fs", uptimeMs / 1000.0)
    }
}

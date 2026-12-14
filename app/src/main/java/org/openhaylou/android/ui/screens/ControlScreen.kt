/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.AncDepth
import org.openhaylou.android.domain.AncMode
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.PhonFitCalibAction
import org.openhaylou.android.domain.PhonSmartAncConfig
import org.openhaylou.android.domain.truncateUtf8Safe
import org.openhaylou.android.ui.components.AncStageCard
import org.openhaylou.android.ui.components.SmartAncLabSection
import org.openhaylou.android.ui.theme.OpenHaylouIcons
import org.openhaylou.android.ui.theme.groupedCardShape

@Composable
fun ControlScreen(
    telemetry: DeviceTelemetryState,
    capabilities: DeviceCapabilities,
    onSelectAncMode: (AncMode) -> Unit,
    onSelectAncDepth: (AncDepth) -> Unit,
    onToggleWindReduction: (Boolean) -> Unit,
    onToggleFindRing: (Boolean) -> Unit,
    onRenameBluetooth: (String) -> Unit,
    onSelectAutoOffMinutes: (Int) -> Unit,
    onToggleWearDetection: (Boolean) -> Unit,
    onFactoryReset: () -> Unit,
    onUpdateSmartAncConfig: (PhonSmartAncConfig) -> Unit = {},
    onRefreshSmartAncTelemetry: () -> Unit = {},
    onRunFitCalibration: (PhonFitCalibAction, Boolean, Int) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var showFactoryResetDialog by remember { mutableStateOf(false) }

    val deviceNoun = if (capabilities.formFactor == DeviceFormFactor.TwsStereo) "earbuds" else "headphones"

    val settingRows = buildList<@Composable () -> Unit> {
        if (capabilities.supportsFindRing) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = OpenHaylouIcons.RingBell,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "Find my $deviceNoun",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Remove before playing sound",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    FilledTonalButton(
                        onClick = { onToggleFindRing(!telemetry.isRingingHeadset) },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = if (telemetry.isRingingHeadset) "Stop" else "Play sound",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }

        if (capabilities.supportsWearDetection) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Switch) {
                            onToggleWearDetection(!telemetry.wearDetectionEnabled)
                        }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "In-ear detection",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Pause audio automatically when removed",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = telemetry.wearDetectionEnabled,
                        onCheckedChange = onToggleWearDetection,
                    )
                }
            }
        }

        if (capabilities.supportsAutoOff) {
            add {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Text(
                        text = "Auto power-off",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(0 to "Never", 15 to "15 min", 30 to "30 min", 60 to "60 min").forEach { (mins, label) ->
                            val selected = telemetry.autoOffMinutes == mins
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clickable(role = Role.RadioButton) { onSelectAutoOffMinutes(mins) },
                                color = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = CircleShape,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (capabilities.supportsRename) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { showRenameDialog = true }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Device name",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = telemetry.localBluetoothName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = OpenHaylouIcons.ChevronRight,
                        contentDescription = "Rename",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        if (capabilities.supportsFactoryReset) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { showFactoryResetDialog = true }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Factory reset",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = "Restore default sound and connection settings",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (capabilities.supportsAnc || capabilities.supportsTransparency) {
            AncStageCard(
                ancMode = telemetry.ancMode,
                ancDepth = telemetry.ancDepth,
                windNoiseReduction = telemetry.windNoiseReduction,
                capabilities = capabilities,
                onSelectMode = onSelectAncMode,
                onSelectDepth = onSelectAncDepth,
                onToggleWindReduction = onToggleWindReduction,
            )
        }

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsAnySmartAncLab) {
            SmartAncLabSection(
                config = telemetry.phonSmartAncConfig,
                telemetry = telemetry.phonSmartAncTelemetry,
                fitResult = telemetry.phonFitCalibResult,
                capabilities = capabilities,
                onUpdateConfig = onUpdateSmartAncConfig,
                onRefreshTelemetry = onRefreshSmartAncTelemetry,
                onRunFitCalibration = onRunFitCalibration,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            settingRows.forEachIndexed { idx, rowContent ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = groupedCardShape(index = idx, count = settingRows.size),
                ) {
                    rowContent()
                }
            }
        }
    }

    if (showRenameDialog) {
        var draftName by remember(telemetry.localBluetoothName) {
            mutableStateOf(telemetry.localBluetoothName)
        }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Device name") },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { candidate ->
                        draftName = truncateUtf8Safe(candidate, 31)
                    },
                    singleLine = true,
                    label = { Text("Name") },
                    shape = MaterialTheme.shapes.medium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (draftName.isNotBlank()) {
                            onRenameBluetooth(draftName.trim())
                        }
                        showRenameDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showFactoryResetDialog) {
        AlertDialog(
            onDismissRequest = { showFactoryResetDialog = false },
            title = { Text("Reset $deviceNoun?") },
            text = {
                Text(
                    text = "This restores the original device name, equalizer preset, and connection settings.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onFactoryReset()
                        showFactoryResetDialog = false
                    }
                ) {
                    Text("Reset", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showFactoryResetDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

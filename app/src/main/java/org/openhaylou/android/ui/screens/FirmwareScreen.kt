/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.OtaPhase
import org.openhaylou.android.domain.OtaUiState
import org.openhaylou.android.domain.UfwValidationReport
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles
import org.openhaylou.android.ui.theme.OpenHaylouIcons
import org.openhaylou.android.ui.theme.groupedCardShape

@Composable
fun FirmwareScreen(
    telemetry: DeviceTelemetryState,
    capabilities: DeviceCapabilities,
    ufwReport: UfwValidationReport?,
    otaState: OtaUiState,
    onPickUfwFile: () -> Unit,
    onRunDryPreflight: () -> Unit,
    onStartLiveOta: () -> Unit,
    onCancelOta: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showInstallConfirm by remember { mutableStateOf(false) }

    val batteryPct = telemetry.battery.primaryAvailablePercent ?: 0
    val batteryGateOk = batteryPct >= 50
    val singleHostGateOk = telemetry.connectedPeers.size <= 1
    val supportsAnyOta = capabilities.supportsRcspOta || capabilities.supportsSignedDualbankOta
    val canStartOta = supportsAnyOta &&
        ufwReport?.isValid == true &&
        batteryGateOk &&
        singleHostGateOk &&
        !otaState.isTransferActive

    val progressAnim by animateFloatAsState(
        targetValue = otaState.progressFraction.coerceIn(0f, 1f),
        animationSpec = OpenHaylouExpressiveMotion.floatSpring,
        label = "otaProgress",
    )

    val readinessSummary = when {
        !supportsAnyOta -> "Up to date"
        !batteryGateOk -> "Charge to at least 50% before updating"
        !singleHostGateOk -> "Disconnect your second device before updating"
        else -> "Ready for update"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = groupedCardShape(0, 2),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = OpenHaylouIcons.FirmwareUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "Firmware version",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = readinessSummary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Text(
                        text = telemetry.firmwareVersion,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = groupedCardShape(1, 2),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Model",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = capabilities.marketingName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (supportsAnyOta) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Local firmware update",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Install a verified update package from your device",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        FilledTonalButton(
                            onClick = onPickUfwFile,
                            enabled = !otaState.isTransferActive,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = OpenHaylouIcons.FolderFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Choose file", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    if (ufwReport != null) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = if (ufwReport.isValid) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (ufwReport.isValid) {
                                        OpenHaylouIcons.VerifiedCheck
                                    } else {
                                        OpenHaylouIcons.AlertTriangle
                                    },
                                    contentDescription = null,
                                    tint = if (ufwReport.isValid) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = ufwReport.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (ufwReport.isValid) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        },
                                    )
                                    Text(
                                        text = ufwReport.userMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (ufwReport.isValid) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (otaState.isTransferActive || otaState.phase != OtaPhase.Idle) {
                        val canCancelHandshake = otaState.phase in setOf(
                            OtaPhase.PrimingSppSlot,
                            OtaPhase.Authenticating,
                            OtaPhase.QueryingTarget,
                            OtaPhase.InquiringPermission,
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = otaState.phase.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = when (otaState.phase) {
                                        OtaPhase.Failed -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                if (otaState.phase == OtaPhase.Failed && otaState.detail != OtaPhase.Failed.label && otaState.detail.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = otaState.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (canCancelHandshake) {
                                TextButton(onClick = onCancelOta) {
                                    Text("Cancel", style = MaterialTheme.typography.labelLarge)
                                }
                            } else if (otaState.isTransferActive || otaState.phase == OtaPhase.Completed) {
                                Text(
                                    text = "${(otaState.progressFraction * 100f).toInt()}%",
                                    style = OpenHaylouFigureStyles.BandReadout,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progressAnim)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(
                                        if (otaState.phase == OtaPhase.Failed) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        }
                                    )
                            )
                        }
                    }

                    if (ufwReport?.isValid == true) {
                        Spacer(modifier = Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onRunDryPreflight,
                                enabled = canStartOta,
                                shape = CircleShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            ) {
                                Text("Check readiness", style = MaterialTheme.typography.labelLarge)
                            }

                            Button(
                                onClick = { showInstallConfirm = true },
                                enabled = canStartOta,
                                shape = CircleShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            ) {
                                Text("Install update", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInstallConfirm && ufwReport != null) {
        AlertDialog(
            onDismissRequest = { showInstallConfirm = false },
            title = { Text("Install firmware update?") },
            text = {
                Text(
                    text = "Keep your headphones turned on and close to your phone until the update finishes and they restart.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showInstallConfirm = false
                        onStartLiveOta()
                    }
                ) {
                    Text("Install")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

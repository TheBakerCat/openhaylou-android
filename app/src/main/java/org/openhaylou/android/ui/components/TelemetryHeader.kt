/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.ConnectionPhase
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.TransportKind
import org.openhaylou.android.domain.truncateUtf8Safe
import org.openhaylou.android.ui.theme.OpenHaylouIcons

/**
 * Pixel Buds / Android 16 Material 3 Expressive device hero card.
 * Uses stock tonal surface containers (`surfaceContainerLow` + `primaryContainer` badge),
 * Dynamic Color, and a non-blocking live status dot with zero technical jargon.
 */
@Composable
fun TelemetryHeader(
    connectionPhase: ConnectionPhase,
    transportKind: TransportKind,
    capabilities: DeviceCapabilities,
    telemetry: DeviceTelemetryState,
    onOpenDevicePicker: () -> Unit,
    onCancelConnect: () -> Unit,
    onRefreshTelemetry: () -> Unit,
    onRenameBluetooth: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val displayedName = if (
        connectionPhase == ConnectionPhase.Connected ||
        connectionPhase == ConnectionPhase.Connecting ||
        connectionPhase == ConnectionPhase.ReconnectingCodecChange
    ) {
        telemetry.localBluetoothName.ifBlank { capabilities.marketingName }
    } else {
        "Haylou Audio"
    }
    val canRename = connectionPhase == ConnectionPhase.Connected && capabilities.supportsRename
    val maxNameBytes = if (telemetry.firmwareFlavor == FirmwareFlavor.Phon) 28 else 31
    var isEditingName by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf(TextFieldValue(displayedName)) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(canRename) {
        if (!canRename) {
            isEditingName = false
        }
    }

    LaunchedEffect(isEditingName) {
        if (isEditingName) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    fun cancelRename() {
        isEditingName = false
        keyboardController?.hide()
    }

    fun commitRename() {
        val clean = truncateUtf8Safe(
            draftName.text.filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }.trim(),
            maxNameBytes,
        ).trim()
        if (clean.isNotEmpty() && clean != displayedName) {
            onRenameBluetooth(clean)
        }
        isEditingName = false
        keyboardController?.hide()
    }
    val statusDotColor = when (connectionPhase) {
        ConnectionPhase.Connected -> MaterialTheme.colorScheme.primary
        ConnectionPhase.Scanning,
        ConnectionPhase.Connecting,
        ConnectionPhase.ReconnectingCodecChange -> MaterialTheme.colorScheme.tertiary
        ConnectionPhase.Disconnected -> MaterialTheme.colorScheme.outline
    }

    val statusText = when (connectionPhase) {
        ConnectionPhase.Disconnected -> "Not connected"
        ConnectionPhase.Scanning -> "Looking for nearby devices"
        ConnectionPhase.Connecting -> "Connecting"
        ConnectionPhase.ReconnectingCodecChange -> "Reconnecting"
        ConnectionPhase.Connected -> when {
            transportKind == TransportKind.SimulatedDevice -> "Preview · ${capabilities.formFactor.label}"
            telemetry.multipointEnabled && telemetry.connectedPeers.size > 1 -> "Connected to 2 devices"
            else -> "Connected"
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(
                                if (connectionPhase == ConnectionPhase.Connected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = capabilities.formFactor.heroIcon(),
                            contentDescription = null,
                            tint = if (connectionPhase == ConnectionPhase.Connected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(26.dp),
                        )
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = isEditingName && canRename,
                            label = "inlineDeviceRename",
                        ) { editing ->
                            if (editing) {
                                val trimmedValid = draftName.text.trim().isNotEmpty()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        modifier = Modifier.weight(1f),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        BasicTextField(
                                            value = draftName,
                                            onValueChange = { candidate ->
                                                val noCtrl = candidate.text.filter { ch ->
                                                    ch.code >= 0x20 && ch.code != 0x7F
                                                }
                                                val bounded = truncateUtf8Safe(noCtrl, maxNameBytes)
                                                val clampedStart = candidate.selection.start.coerceAtMost(bounded.length)
                                                val clampedEnd = candidate.selection.end.coerceAtMost(bounded.length)
                                                draftName = candidate.copy(
                                                    text = bounded,
                                                    selection = TextRange(clampedStart, clampedEnd),
                                                )
                                            },
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.titleLarge.copy(
                                                color = MaterialTheme.colorScheme.onSurface,
                                            ),
                                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                            keyboardOptions = KeyboardOptions(
                                                capitalization = KeyboardCapitalization.Words,
                                                imeAction = ImeAction.Done,
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onDone = { commitRename() },
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .focusRequester(focusRequester)
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                    FilledTonalIconButton(
                                        onClick = { commitRename() },
                                        enabled = trimmedValid,
                                        modifier = Modifier.size(36.dp),
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                    ) {
                                        Icon(
                                            imageVector = OpenHaylouIcons.Check,
                                            contentDescription = "Save name",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { cancelRename() },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = OpenHaylouIcons.Close,
                                            contentDescription = "Cancel rename",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = displayedName,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = if (canRename) {
                                        Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(
                                                role = Role.Button,
                                                onClickLabel = "Rename device",
                                            ) {
                                                draftName = TextFieldValue(
                                                    text = displayedName,
                                                    selection = TextRange(displayedName.length),
                                                )
                                                isEditingName = true
                                            }
                                            .padding(vertical = 2.dp)
                                    } else {
                                        Modifier.padding(vertical = 2.dp)
                                    },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor),
                            )
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (!(isEditingName && canRename)) {
                    Spacer(modifier = Modifier.width(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (connectionPhase == ConnectionPhase.Connected) {
                            IconButton(onClick = onRefreshTelemetry) {
                                Icon(
                                    imageVector = OpenHaylouIcons.RefreshSync,
                                    contentDescription = "Refresh status",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        FilledTonalButton(
                            onClick = if (connectionPhase == ConnectionPhase.Connecting) {
                                onCancelConnect
                            } else {
                                onOpenDevicePicker
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = when (connectionPhase) {
                                    ConnectionPhase.Connected -> "Switch"
                                    ConnectionPhase.Connecting -> "Cancel"
                                    else -> "Connect"
                                },
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            if (connectionPhase == ConnectionPhase.Connected ||
                connectionPhase == ConnectionPhase.ReconnectingCodecChange
            ) {
                Spacer(modifier = Modifier.height(16.dp))
                BatteryCluster(
                    battery = telemetry.battery,
                    capabilities = capabilities,
                    ldacEnabled = telemetry.ldacEnabled,
                )
            }
        }
    }
}

fun DeviceFormFactor.heroIcon(): ImageVector = when (this) {
    DeviceFormFactor.HeadsetSingle -> OpenHaylouIcons.Headphones
    DeviceFormFactor.TwsStereo -> OpenHaylouIcons.Earbuds
    DeviceFormFactor.OpenBack -> OpenHaylouIcons.OpenEar
}

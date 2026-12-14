/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.ConnectionPhase
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.TransportKind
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
    modifier: Modifier = Modifier,
) {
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
                        Text(
                            text = if (
                                connectionPhase == ConnectionPhase.Connected ||
                                connectionPhase == ConnectionPhase.Connecting ||
                                connectionPhase == ConnectionPhase.ReconnectingCodecChange
                            ) {
                                telemetry.localBluetoothName.ifBlank { capabilities.marketingName }
                            } else {
                                "Haylou Audio"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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

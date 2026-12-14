/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.EarSide
import org.openhaylou.android.domain.EcosystemKeyCodec
import org.openhaylou.android.domain.FindMyNetwork
import org.openhaylou.android.domain.FindMyState
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.GestureAction
import org.openhaylou.android.domain.GestureBinding
import org.openhaylou.android.domain.MultipointPolicy
import org.openhaylou.android.domain.MultipointState
import org.openhaylou.android.domain.PhonAudioMode
import org.openhaylou.android.domain.PhonAuracastSource
import org.openhaylou.android.domain.PhonAuracastState
import org.openhaylou.android.domain.PhonCodec
import org.openhaylou.android.domain.PhonCueConfig
import org.openhaylou.android.domain.PairingProtoState
import org.openhaylou.android.domain.SpatialAudioMode
import org.openhaylou.android.domain.SpatialAudioScene
import org.openhaylou.android.domain.TouchTrigger
import org.openhaylou.android.domain.parseAuracastBroadcastCode
import org.openhaylou.android.ui.components.EcosystemSection
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles
import org.openhaylou.android.ui.theme.OpenHaylouIcons
import org.openhaylou.android.ui.theme.groupedCardShape

@Composable
fun ConnectScreen(
    telemetry: DeviceTelemetryState,
    capabilities: DeviceCapabilities,
    onToggleLdac: (Boolean) -> Unit,
    onSelectSpatialMode: (SpatialAudioMode) -> Unit,
    onSelectSpatialScene: (SpatialAudioScene) -> Unit,
    onToggleGameMode: (Boolean) -> Unit,
    onToggleMultipoint: (Boolean) -> Unit,
    onUpdateGesture: (EarSide, TouchTrigger, GestureAction) -> Unit,
    auracastSources: List<PhonAuracastSource> = emptyList(),
    isScanningAuracast: Boolean = false,
    onSelectPhonAudioMode: (PhonAudioMode) -> Unit = {},
    onUpdatePhonCueConfig: (PhonCueConfig) -> Unit = {},
    onScanAuracast: () -> Unit = {},
    onJoinAuracast: (Long, ByteArray?) -> Unit = { _, _ -> },
    onStopAuracast: () -> Unit = {},
    multipointState: MultipointState = MultipointState(),
    pairingProtoState: PairingProtoState = PairingProtoState(),
    findMyState: FindMyState = FindMyState(),
    onSetPhonMultipointConfig: (Boolean, MultipointPolicy) -> Unit = { _, _ -> },
    onSwitchPhonMultipointActive: (Int) -> Unit = {},
    onDisconnectPhonMultipointHost: (Int) -> Unit = {},
    onUpdatePairingProto: (PairingProtoState) -> Unit = {},
    onSetFastPairKey: (ByteArray?) -> Unit = {},
    onSetFindMySiren: (Boolean, Int) -> Unit = { _, _ -> },
    onUpdateFindMyBeaconConfig: (FindMyState) -> Unit = {},
    onSetFindMyBeaconKey: (FindMyNetwork, ByteArray?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var pendingLdacTarget by remember { mutableStateOf<Boolean?>(null) }
    var editingGesture by remember { mutableStateOf<GestureBinding?>(null) }
    var pendingEncryptedSource by remember { mutableStateOf<PhonAuracastSource?>(null) }

    val connectionItems = buildList<@Composable () -> Unit> {
        if (capabilities.supportsMultipoint && telemetry.firmwareFlavor != FirmwareFlavor.Phon) {
            add {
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
                            Icon(
                                imageVector = OpenHaylouIcons.Multipoint,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Dual-device connection",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Stay connected to two devices at once",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = telemetry.multipointEnabled,
                            onCheckedChange = onToggleMultipoint,
                        )
                    }

                    if (telemetry.connectedPeers.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            telemetry.connectedPeers.forEach { peer ->
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                        Text(
                                            text = peer.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = if (peer.isCurrentHost) "Connected" else "Second device",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            if (telemetry.multipointEnabled && telemetry.connectedPeers.size < 2) {
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                        Text(
                                            text = "Second device",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = "Ready to pair",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (capabilities.supportsLdac &&
            !(telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsAudioModeSwitch)) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Switch) { pendingLdacTarget = !telemetry.ldacEnabled }
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = OpenHaylouIcons.BluetoothLink,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "High-resolution audio (LDAC)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Higher wireless sound quality",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = telemetry.ldacEnabled,
                        onCheckedChange = { pendingLdacTarget = it },
                    )
                }
            }
        }

        if (capabilities.supportsGameMode) {
            add {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Switch) { onToggleGameMode(!telemetry.gameModeEnabled) }
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = OpenHaylouIcons.LowLatency,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "Low-latency gaming",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Keeps sound in sync during games and video",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = telemetry.gameModeEnabled,
                        onCheckedChange = onToggleGameMode,
                    )
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (connectionItems.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                connectionItems.forEachIndexed { idx, content ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = groupedCardShape(idx, connectionItems.size),
                    ) {
                        content()
                    }
                }
            }
        }

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon) {
            EcosystemSection(
                multipoint = multipointState,
                pairingProto = pairingProtoState,
                findMy = findMyState,
                onSetMultipointConfig = onSetPhonMultipointConfig,
                onSwitchMultipointActive = onSwitchPhonMultipointActive,
                onDisconnectMultipointHost = onDisconnectPhonMultipointHost,
                onUpdatePairingProto = onUpdatePairingProto,
                onSetFastPairKey = onSetFastPairKey,
                onSetFindMySiren = onSetFindMySiren,
                onUpdateFindMyBeaconConfig = onUpdateFindMyBeaconConfig,
                onSetFindMyBeaconKey = onSetFindMyBeaconKey,
            )
        }

        if (capabilities.supportsSpatialAudio) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = OpenHaylouIcons.SpatialField,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Spatial audio",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SpatialAudioMode.entries.forEach { mode ->
                            val selected = telemetry.spatialMode == mode
                            val radius by animateDpAsState(
                                targetValue = if (selected) 22.dp else 12.dp,
                                animationSpec = OpenHaylouExpressiveMotion.cornerMorphSpring,
                                label = "spatialRadius",
                            )
                            val bg by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                animationSpec = OpenHaylouExpressiveMotion.colorSpring,
                                label = "spatialBg",
                            )
                            val fg by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                animationSpec = OpenHaylouExpressiveMotion.colorSpring,
                                label = "spatialFg",
                            )

                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(radius))
                                    .clickable(role = Role.RadioButton) { onSelectSpatialMode(mode) },
                                color = bg,
                                shape = RoundedCornerShape(radius),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = fg,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = telemetry.spatialMode != SpatialAudioMode.Off) {
                        Column {
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SpatialAudioScene.entries.forEach { scene ->
                                    val selected = telemetry.spatialScene == scene
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(38.dp)
                                            .clickable(role = Role.RadioButton) { onSelectSpatialScene(scene) },
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                        shape = CircleShape,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = scene.label,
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
            }
        }

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsAudioModeSwitch) {
            val isUacActive = telemetry.phonCodec == PhonCodec.UacPcm
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Audio transport mode",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (telemetry.phonVbusPresent && !isUacActive) {
                                Text(
                                    text = "USB-C power connected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = if (isUacActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            shape = CircleShape,
                        ) {
                            Text(
                                text = telemetry.phonTransportPillLabel,
                                style = OpenHaylouFigureStyles.BandReadout,
                                color = if (isUacActive) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PhonAudioMode.entries.filter { mode ->
                            when (mode) {
                                PhonAudioMode.LeUnicast -> capabilities.supportsLeAudioUnicast
                                PhonAudioMode.Auracast -> capabilities.supportsAuracastSink
                                else -> true
                            }
                        }.forEach { mode ->
                            val selected = telemetry.phonAudioMode == mode
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clickable(role = Role.RadioButton) { onSelectPhonAudioMode(mode) },
                                color = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = CircleShape,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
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
        } else if (
            telemetry.firmwareFlavor == FirmwareFlavor.Phon &&
            (telemetry.phonCodec != PhonCodec.Idle || telemetry.phonVbusPresent)
        ) {
            val isUacActive = telemetry.phonCodec == PhonCodec.UacPcm
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Active audio",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (telemetry.phonVbusPresent && !isUacActive) {
                            Text(
                                text = "USB-C power connected",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = if (isUacActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = telemetry.phonTransportPillLabel,
                            style = OpenHaylouFigureStyles.BandReadout,
                            color = if (isUacActive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsCustomCues) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Acoustic chimes & cues",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Soft musical chimes for power, ANC, and alerts",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = telemetry.phonCueConfig.enabled,
                            onCheckedChange = { enabled ->
                                onUpdatePhonCueConfig(telemetry.phonCueConfig.copy(enabled = enabled))
                            },
                        )
                    }
                    if (telemetry.phonCueConfig.enabled) {
                        var draftCueVol by remember(telemetry.phonCueConfig.volumePercent) {
                            mutableStateOf(telemetry.phonCueConfig.volumePercent.coerceIn(0, 100))
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Cue volume",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "$draftCueVol%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Slider(
                            value = draftCueVol.toFloat(),
                            onValueChange = { vol ->
                                draftCueVol = vol.roundToInt().coerceIn(0, 100)
                            },
                            onValueChangeFinished = {
                                if (draftCueVol != telemetry.phonCueConfig.volumePercent) {
                                    onUpdatePhonCueConfig(
                                        telemetry.phonCueConfig.copy(volumePercent = draftCueVol),
                                    )
                                }
                            },
                            valueRange = 0f..100f,
                            steps = 19,
                        )
                    }
                }
            }
        }

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsAuracastSink) {
            val auracastState = if (isScanningAuracast && telemetry.phonAuracastState == 0) {
                PhonAuracastState.Scanning
            } else {
                telemetry.phonAuracastStatus
            }
            val (stateChipBg, stateChipFg) = when (auracastState) {
                PhonAuracastState.Playing ->
                    MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                PhonAuracastState.CodeRequired ->
                    MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                PhonAuracastState.Scanning,
                PhonAuracastState.PaSynced ->
                    MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                PhonAuracastState.Idle ->
                    MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Auracast broadcasts",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Surface(
                                color = stateChipBg,
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = auracastState.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = stateChipFg,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        TextButton(onClick = {
                            if (telemetry.phonBroadcastId != 0L) onStopAuracast() else onScanAuracast()
                        }) {
                            Text(
                                when {
                                    telemetry.phonBroadcastId != 0L -> "Leave"
                                    isScanningAuracast -> "Scanning…"
                                    else -> "Scan"
                                }
                            )
                        }
                    }
                    auracastSources.forEach { src ->
                        val isJoined = telemetry.phonBroadcastId == src.broadcastId && telemetry.phonBroadcastId != 0L
                        val needsCode = isJoined && auracastState == PhonAuracastState.CodeRequired
                        val displayName = src.broadcastName.ifBlank {
                            "Auracast #${src.broadcastId.toString(16).uppercase().padStart(6, '0')}"
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(role = Role.Button) {
                                    if (src.encrypted) {
                                        pendingEncryptedSource = src
                                    } else {
                                        onJoinAuracast(src.broadcastId, null)
                                    }
                                },
                            color = if (isJoined) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = if (isJoined) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (src.encrypted) {
                                            Icon(
                                                imageVector = OpenHaylouIcons.Lock,
                                                contentDescription = "Encrypted broadcast",
                                                tint = if (isJoined) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "${src.rssiDbm} dBm",
                                            style = OpenHaylouFigureStyles.BandReadout,
                                            color = if (isJoined) {
                                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                        Text(
                                            text = if (src.encrypted) "Broadcast code" else "Open",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isJoined) {
                                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                if (isJoined) {
                                    Surface(
                                        color = if (needsCode) {
                                            MaterialTheme.colorScheme.tertiaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.primaryContainer
                                        },
                                        shape = CircleShape,
                                    ) {
                                        Text(
                                            text = if (needsCode) "Enter code" else "Joined",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (needsCode) {
                                                MaterialTheme.colorScheme.onTertiaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            },
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "Join",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (capabilities.supportsTouchGestures && telemetry.gestures.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Touch controls",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
                telemetry.gestures.forEachIndexed { idx, binding ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { editingGesture = binding },
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = groupedCardShape(idx, telemetry.gestures.size),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${binding.side.label} · ${binding.trigger.label}",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = binding.action.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = OpenHaylouIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingLdacTarget?.let { targetEnable ->
        AlertDialog(
            onDismissRequest = { pendingLdacTarget = null },
            title = { Text(if (targetEnable) "Turn on LDAC?" else "Turn off LDAC?") },
            text = {
                Text(
                    text = if (targetEnable) {
                        "Your headphones will briefly restart to switch to LDAC. Dual-device connection, Spatial audio, and Game mode turn off while LDAC is active."
                    } else {
                        "Your headphones will briefly restart and reconnect automatically."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onToggleLdac(targetEnable)
                        pendingLdacTarget = null
                    }
                ) {
                    Text(if (targetEnable) "Turn on" else "Turn off")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingLdacTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    editingGesture?.let { current ->
        AlertDialog(
            onDismissRequest = { editingGesture = null },
            title = { Text("${current.side.label} · ${current.trigger.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GestureAction.entries.forEach { candidate ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.RadioButton) {
                                    onUpdateGesture(current.side, current.trigger, candidate)
                                    editingGesture = null
                                },
                            color = if (candidate == current.action) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                text = candidate.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (candidate == current.action) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingGesture = null }) {
                    Text("Close")
                }
            },
        )
    }

    pendingEncryptedSource?.let { source ->
        val sourceTitle = source.broadcastName.ifBlank {
            "Auracast #${source.broadcastId.toString(16).uppercase().padStart(6, '0')}"
        }
        var codeInput by remember(source.broadcastId) { mutableStateOf("") }
        var showCode by remember(source.broadcastId) { mutableStateOf(false) }
        val parsedCode = remember(codeInput) { parseAuracastBroadcastCode(codeInput) }
        val utf8Bytes = remember(codeInput) { codeInput.toByteArray(Charsets.UTF_8).size }
        val isHex32 = remember(codeInput) { EcosystemKeyCodec.parseHex(codeInput, 16) != null }
        val isInvalid = codeInput.isNotEmpty() && parsedCode == null

        AlertDialog(
            onDismissRequest = { pendingEncryptedSource = null },
            title = { Text("Join $sourceTitle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Enter the broadcast code to decrypt this Auracast stream.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it },
                        label = { Text("Broadcast code") },
                        placeholder = { Text("Passphrase or 32 hex chars") },
                        singleLine = true,
                        isError = isInvalid,
                        visualTransformation = if (showCode) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { showCode = !showCode }) {
                                Text(
                                    text = if (showCode) "Hide" else "Show",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                parsedCode?.let {
                                    onJoinAuracast(source.broadcastId, it)
                                    pendingEncryptedSource = null
                                }
                            },
                        ),
                        supportingText = {
                            Text(
                                text = when {
                                    isInvalid -> "Use 1–16 UTF-8 bytes or 32 hex characters"
                                    isHex32 -> "32-char hex key (16 bytes)"
                                    else -> "Up to 16 UTF-8 bytes ($utf8Bytes/16) or 32 hex"
                                },
                                color = if (isInvalid) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(
                    enabled = parsedCode != null,
                    shape = CircleShape,
                    onClick = {
                        parsedCode?.let {
                            onJoinAuracast(source.broadcastId, it)
                            pendingEncryptedSource = null
                        }
                    },
                ) {
                    Text("Join")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingEncryptedSource = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

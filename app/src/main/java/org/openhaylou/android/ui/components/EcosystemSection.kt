/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.EcosystemKeyCodec
import org.openhaylou.android.domain.FindMyNetwork
import org.openhaylou.android.domain.FindMyState
import org.openhaylou.android.domain.MultipointPolicy
import org.openhaylou.android.domain.MultipointState
import org.openhaylou.android.domain.PairingProtoState
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure Material 3 Expressive (MD3E) Ecosystem Cards for Phon v3 Wave 3:
 * - D1 Dual-Device Multipoint (2 host slots, 1-tap source switch, priority policy)
 * - D2 Microsoft Swift Pair & Google Fast Pair Developer (Model ID + masked write-only key)
 * - D3 Find-My High-Volume Siren & Offline Beacons (MaclessHaystack / Google FMDN + sleep wakeup)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EcosystemSection(
    multipoint: MultipointState,
    pairingProto: PairingProtoState,
    findMy: FindMyState,
    onSetMultipointConfig: (Boolean, MultipointPolicy) -> Unit,
    onSwitchMultipointActive: (Int) -> Unit,
    onDisconnectMultipointHost: (Int) -> Unit,
    onUpdatePairingProto: (PairingProtoState) -> Unit,
    onSetFastPairKey: (ByteArray?) -> Unit,
    onSetFindMySiren: (Boolean, Int) -> Unit,
    onUpdateFindMyBeaconConfig: (FindMyState) -> Unit,
    onSetFindMyBeaconKey: (FindMyNetwork, ByteArray?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var modelIdDraft by remember(pairingProto.fastPairModelIdHex) {
        mutableStateOf(pairingProto.fastPairModelIdHex)
    }
    var fpTxPowerDraft by remember(pairingProto.fastPairTxPowerDbm) {
        mutableStateOf(pairingProto.fastPairTxPowerDbm.coerceIn(-40, 4).toFloat())
    }
    var modelIdError by remember { mutableStateOf<String?>(null) }
    var modelIdStatus by remember { mutableStateOf<String?>(null) }
    var antiSpoofingKeyDraft by remember { mutableStateOf("") }
    var antiSpoofingKeyVisible by remember { mutableStateOf(false) }
    var antiSpoofingKeyError by remember { mutableStateOf<String?>(null) }
    var antiSpoofingKeyStatus by remember { mutableStateOf<String?>(null) }
    var appleKeyDraft by remember { mutableStateOf("") }
    var appleKeyVisible by remember { mutableStateOf(false) }
    var appleKeyError by remember { mutableStateOf<String?>(null) }
    var appleKeyStatus by remember { mutableStateOf<String?>(null) }
    var googleKeyDraft by remember { mutableStateOf("") }
    var googleKeyVisible by remember { mutableStateOf(false) }
    var googleKeyError by remember { mutableStateOf<String?>(null) }
    var googleKeyStatus by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // D1: Dual-Device Multipoint Card (MD3E tonal surface)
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
                            text = "Dual-device multipoint",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Switch audio across two connected devices in one tap",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = multipoint.enabled,
                        onCheckedChange = { onSetMultipointConfig(it, multipoint.policy) },
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MultipointPolicy.entries.forEach { policy ->
                        val selected = multipoint.policy == policy
                        FilledTonalButton(
                            onClick = { onSetMultipointConfig(multipoint.enabled, policy) },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = if (selected) {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        ) {
                            Text(policy.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (multipoint.hosts.isEmpty()) {
                    Text(
                        text = "No active Bluetooth hosts connected",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        multipoint.hosts.forEach { host ->
                            val isActive = host.connected && (host.activeAudioSource || multipoint.activeSlot == host.slot)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = host.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (isActive) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                        )
                                        val statusLabel = when {
                                            host.hfpCallActive -> "Active call"
                                            isActive -> "Active source"
                                            host.connected -> "Connected · Standby"
                                            else -> "Paired"
                                        }
                                        Text(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isActive) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    if (host.connected) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (isActive) {
                                                Button(
                                                    onClick = { onSwitchMultipointActive(host.slot) },
                                                    shape = CircleShape,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Active", style = MaterialTheme.typography.labelMedium)
                                                }
                                            } else {
                                                FilledTonalButton(
                                                    onClick = { onSwitchMultipointActive(host.slot) },
                                                    shape = CircleShape,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Switch", style = MaterialTheme.typography.labelMedium)
                                                }
                                            }
                                            TextButton(
                                                onClick = { onDisconnectMultipointHost(host.slot) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                            ) {
                                                Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // D2: Microsoft Swift Pair & Google Fast Pair Developer Card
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
                Text(
                    text = "Fast Pair & Swift Pair",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Microsoft Swift Pair",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Quick-connect popup on Windows 10 and 11",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = pairingProto.swiftPairEnabled,
                        onCheckedChange = {
                            onUpdatePairingProto(pairingProto.copy(swiftPairEnabled = it))
                        },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Google Fast Pair (Developer)",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Custom Model ID & write-only Anti-Spoofing key",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = pairingProto.fastPairEnabled,
                        onCheckedChange = { enable ->
                            if (enable) {
                                val normalized = EcosystemKeyCodec.normalizeFastPairModelId(modelIdDraft)
                                    ?: EcosystemKeyCodec.normalizeFastPairModelId(pairingProto.fastPairModelIdHex)
                                if (normalized != null) {
                                    modelIdDraft = normalized
                                    modelIdError = null
                                    modelIdStatus = "Fast Pair active with Model ID $normalized"
                                    onUpdatePairingProto(
                                        pairingProto.copy(
                                            fastPairEnabled = true,
                                            fastPairModelIdHex = normalized,
                                            fastPairTxPowerDbm = fpTxPowerDraft.roundToInt().coerceIn(-40, 4),
                                        ),
                                    )
                                } else {
                                    modelIdStatus = null
                                    modelIdError = "Enter a valid 6-hex Model ID (not 000000) before enabling"
                                }
                            } else {
                                modelIdError = null
                                modelIdStatus = null
                                onUpdatePairingProto(pairingProto.copy(fastPairEnabled = false))
                            }
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = modelIdDraft,
                        onValueChange = {
                            if (it.length <= 8) {
                                modelIdDraft = it.uppercase()
                                modelIdError = null
                                modelIdStatus = null
                            }
                        },
                        label = { Text("Model ID (6 hex)") },
                        placeholder = { Text("e.g. A1B2C3") },
                        singleLine = true,
                        isError = modelIdError != null,
                        supportingText = {
                            val err = modelIdError
                            val st = modelIdStatus
                            when {
                                err != null -> Text(err, color = MaterialTheme.colorScheme.error)
                                st != null -> Text(st, color = MaterialTheme.colorScheme.primary)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val normalized = EcosystemKeyCodec.normalizeFastPairModelId(modelIdDraft)
                            if (normalized != null) {
                                modelIdDraft = normalized
                                modelIdError = null
                                modelIdStatus = "Model ID $normalized applied"
                                onUpdatePairingProto(
                                    pairingProto.copy(
                                        fastPairModelIdHex = normalized,
                                        fastPairTxPowerDbm = fpTxPowerDraft.roundToInt().coerceIn(-40, 4),
                                    ),
                                )
                            } else {
                                modelIdStatus = null
                                modelIdError = "Enter a valid 6-hex Model ID (not 000000)"
                            }
                        },
                        shape = CircleShape,
                    ) {
                        Text("Apply")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Anti-Spoofing Key (write-only)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (pairingProto.fastPairKeyLoaded) "Stored on device" else "Not loaded",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (pairingProto.fastPairKeyLoaded) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                OutlinedTextField(
                    value = antiSpoofingKeyDraft,
                    onValueChange = {
                        antiSpoofingKeyDraft = it
                        antiSpoofingKeyError = null
                        antiSpoofingKeyStatus = null
                    },
                    label = { Text("Anti-Spoofing Private Key") },
                    placeholder = { Text("64 hex chars or Base64 (from Google Console)") },
                    singleLine = true,
                    isError = antiSpoofingKeyError != null,
                    visualTransformation = if (antiSpoofingKeyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { antiSpoofingKeyVisible = !antiSpoofingKeyVisible }) {
                            Text(
                                text = if (antiSpoofingKeyVisible) "Hide" else "Show",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    },
                    supportingText = {
                        val err = antiSpoofingKeyError
                        val status = antiSpoofingKeyStatus
                        when {
                            err != null -> Text(err, color = MaterialTheme.colorScheme.error)
                            status != null -> Text(status, color = MaterialTheme.colorScheme.primary)
                            else -> Text(
                                text = "Accepts 64 hex chars or Base64 (from Google Console)",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            val parsed = EcosystemKeyCodec.parseKey(antiSpoofingKeyDraft, 32)
                            if (parsed != null) {
                                antiSpoofingKeyError = null
                                antiSpoofingKeyStatus = "Key sent to headset (32 bytes)"
                                onSetFastPairKey(parsed)
                            } else {
                                antiSpoofingKeyStatus = null
                                antiSpoofingKeyError = "Enter 64 hex chars or Base64 (32 bytes)"
                            }
                        },
                        shape = CircleShape,
                    ) {
                        Text("Save key")
                    }
                    FilledTonalButton(
                        onClick = {
                            val generated = EcosystemKeyCodec.generateRandomKey(32)
                            antiSpoofingKeyDraft = EcosystemKeyCodec.formatHex(generated)
                            antiSpoofingKeyVisible = true
                            antiSpoofingKeyError = null
                            antiSpoofingKeyStatus = "Generated 32-byte key and sent to headset"
                            onSetFastPairKey(generated)
                        },
                        shape = CircleShape,
                    ) {
                        Text("Generate 32B")
                    }
                    if (pairingProto.fastPairKeyLoaded) {
                        TextButton(
                            onClick = {
                                antiSpoofingKeyDraft = ""
                                antiSpoofingKeyError = null
                                antiSpoofingKeyStatus = "Clear requested on headset"
                                onSetFastPairKey(null)
                            },
                        ) {
                            Text("Clear key", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Calibrated TX Power",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val txInt = fpTxPowerDraft.roundToInt().coerceIn(-40, 4)
                        Text(
                            text = formatFastPairTxPowerDbm(txInt),
                            style = OpenHaylouFigureStyles.BandReadout,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = fpTxPowerDraft,
                        onValueChange = { fpTxPowerDraft = it.coerceIn(-40f, 4f) },
                        onValueChangeFinished = {
                            val nextTx = fpTxPowerDraft.roundToInt().coerceIn(-40, 4)
                            fpTxPowerDraft = nextTx.toFloat()
                            if (nextTx != pairingProto.fastPairTxPowerDbm) {
                                onUpdatePairingProto(pairingProto.copy(fastPairTxPowerDbm = nextTx))
                            }
                        },
                        valueRange = -40f..4f,
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        text = "Settings -> Google -> Devices only lists already-saved Account-Key devices. To see the Fast Pair half-sheet popup, test on an Android phone where Phon-S40 is not currently paired in system Bluetooth (or tap \"Forget\" in Bluetooth settings first, or use Fast Pair Validator).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // D3: Find-My High-Volume Siren & Offline Beacons Card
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
                Text(
                    text = "Find-My & offline beacons",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                var draftSirenVol by remember(findMy.sirenVolumePct) {
                    mutableStateOf(findMy.sirenVolumePct.coerceIn(10, 100))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (findMy.sirenActive) {
                        Button(
                            onClick = { onSetFindMySiren(false, draftSirenVol) },
                            shape = CircleShape,
                        ) {
                            Text("Stop siren")
                        }
                    } else {
                        FilledTonalButton(
                            onClick = { onSetFindMySiren(true, draftSirenVol) },
                            shape = CircleShape,
                        ) {
                            Text("Play siren")
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (findMy.sirenActive) "Locator siren active" else "Audio locator ready",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (findMy.sirenActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        Text(
                            text = "Volume $draftSirenVol%",
                            style = OpenHaylouFigureStyles.BandReadout,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Slider(
                    value = draftSirenVol.toFloat(),
                    onValueChange = { vol ->
                        draftSirenVol = vol.roundToInt().coerceIn(10, 100)
                    },
                    onValueChangeFinished = {
                        if (draftSirenVol != findMy.sirenVolumePct) {
                            onSetFindMySiren(findMy.sirenActive, draftSirenVol)
                        }
                    },
                    valueRange = 10f..100f,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "MaclessHaystack offline beacon",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Switch(
                        checked = findMy.appleHaystackEnabled,
                        onCheckedChange = {
                            onUpdateFindMyBeaconConfig(findMy.copy(appleHaystackEnabled = it))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Google FMDN offline beacon",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Switch(
                        checked = findMy.googleFmdnEnabled,
                        onCheckedChange = {
                            onUpdateFindMyBeaconConfig(findMy.copy(googleFmdnEnabled = it))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Periodic wakeup in sleep",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Briefly advertise offline beacon during soft power-off",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = findMy.periodicWakeEnabled,
                        onCheckedChange = {
                            onUpdateFindMyBeaconConfig(findMy.copy(periodicWakeEnabled = it))
                        },
                    )
                }

                val wakePresets = listOf(60 to "1m", 300 to "5m", 900 to "15m", 1800 to "30m", 3600 to "60m")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    wakePresets.forEach { (sec, label) ->
                        val selected = findMy.wakeIntervalSec == sec
                        FilledTonalButton(
                            onClick = { onUpdateFindMyBeaconConfig(findMy.copy(wakeIntervalSec = sec)) },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = if (selected) {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        ) {
                            Text(label, style = OpenHaylouFigureStyles.BandReadout)
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                BeaconKeyInputRow(
                    title = "MaclessHaystack key (28B)",
                    expectedBytes = FindMyNetwork.AppleHaystack.keyByteLen,
                    loaded = findMy.appleKeyLoaded,
                    draft = appleKeyDraft,
                    visible = appleKeyVisible,
                    errorText = appleKeyError,
                    statusText = appleKeyStatus,
                    onToggleVisible = { appleKeyVisible = !appleKeyVisible },
                    onDraftChange = {
                        appleKeyDraft = it
                        appleKeyError = null
                        appleKeyStatus = null
                    },
                    onImport = {
                        val expected = FindMyNetwork.AppleHaystack.keyByteLen
                        val parsed = EcosystemKeyCodec.parseKey(appleKeyDraft, expected)
                        if (parsed != null) {
                            appleKeyError = null
                            appleKeyStatus = "Key sent to headset ($expected bytes)"
                            onSetFindMyBeaconKey(FindMyNetwork.AppleHaystack, parsed)
                        } else {
                            appleKeyStatus = null
                            appleKeyError = "Enter ${expected * 2} hex chars or Base64 ($expected bytes)"
                        }
                    },
                    onGenerate = {
                        val expected = FindMyNetwork.AppleHaystack.keyByteLen
                        val generated = EcosystemKeyCodec.generateRandomKey(expected)
                        appleKeyDraft = EcosystemKeyCodec.formatHex(generated)
                        appleKeyVisible = true
                        appleKeyError = null
                        appleKeyStatus = "Generated $expected-byte key and sent to headset"
                        onSetFindMyBeaconKey(FindMyNetwork.AppleHaystack, generated)
                    },
                    onClear = {
                        appleKeyDraft = ""
                        appleKeyError = null
                        appleKeyStatus = "Clear requested on headset"
                        onSetFindMyBeaconKey(FindMyNetwork.AppleHaystack, null)
                    },
                )

                Spacer(modifier = Modifier.height(4.dp))

                BeaconKeyInputRow(
                    title = "Google FMDN key (32B)",
                    expectedBytes = FindMyNetwork.GoogleFmdn.keyByteLen,
                    loaded = findMy.googleKeyLoaded,
                    draft = googleKeyDraft,
                    visible = googleKeyVisible,
                    errorText = googleKeyError,
                    statusText = googleKeyStatus,
                    onToggleVisible = { googleKeyVisible = !googleKeyVisible },
                    onDraftChange = {
                        googleKeyDraft = it
                        googleKeyError = null
                        googleKeyStatus = null
                    },
                    onImport = {
                        val expected = FindMyNetwork.GoogleFmdn.keyByteLen
                        val parsed = EcosystemKeyCodec.parseKey(googleKeyDraft, expected)
                        if (parsed != null) {
                            googleKeyError = null
                            googleKeyStatus = "Key sent to headset ($expected bytes)"
                            onSetFindMyBeaconKey(FindMyNetwork.GoogleFmdn, parsed)
                        } else {
                            googleKeyStatus = null
                            googleKeyError = "Enter ${expected * 2} hex chars or Base64 ($expected bytes)"
                        }
                    },
                    onGenerate = {
                        val expected = FindMyNetwork.GoogleFmdn.keyByteLen
                        val generated = EcosystemKeyCodec.generateRandomKey(expected)
                        googleKeyDraft = EcosystemKeyCodec.formatHex(generated)
                        googleKeyVisible = true
                        googleKeyError = null
                        googleKeyStatus = "Generated $expected-byte key and sent to headset"
                        onSetFindMyBeaconKey(FindMyNetwork.GoogleFmdn, generated)
                    },
                    onClear = {
                        googleKeyDraft = ""
                        googleKeyError = null
                        googleKeyStatus = "Clear requested on headset"
                        onSetFindMyBeaconKey(FindMyNetwork.GoogleFmdn, null)
                    },
                )
            }
        }
    }
}

@Composable
private fun BeaconKeyInputRow(
    title: String,
    expectedBytes: Int,
    loaded: Boolean,
    draft: String,
    visible: Boolean,
    errorText: String?,
    statusText: String?,
    onToggleVisible: () -> Unit,
    onDraftChange: (String) -> Unit,
    onImport: () -> Unit,
    onGenerate: () -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (loaded) "Loaded" else "Not set",
                style = MaterialTheme.typography.labelMedium,
                color = if (loaded) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            label = { Text("Import key (${expectedBytes * 2} hex or Base64)") },
            placeholder = { Text("${expectedBytes * 2} hex chars or Base64 ($expectedBytes bytes)") },
            singleLine = true,
            isError = errorText != null,
            visualTransformation = if (visible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                TextButton(onClick = onToggleVisible) {
                    Text(
                        text = if (visible) "Hide" else "Show",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            },
            supportingText = {
                when {
                    errorText != null -> Text(errorText, color = MaterialTheme.colorScheme.error)
                    statusText != null -> Text(statusText, color = MaterialTheme.colorScheme.primary)
                    else -> Text(
                        text = "Accepts ${expectedBytes * 2} hex chars or Base64 ($expectedBytes bytes)",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onImport, shape = CircleShape) {
                Text("Save key")
            }
            FilledTonalButton(onClick = onGenerate, shape = CircleShape) {
                Text("Generate")
            }
            if (loaded) {
                TextButton(onClick = onClear) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

internal fun formatFastPairTxPowerDbm(txInt: Int): String =
    String.format(Locale.US, "%+d dBm", txInt)

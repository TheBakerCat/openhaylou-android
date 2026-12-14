/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.PhonFitCalibAction
import org.openhaylou.android.domain.PhonFitCalibResult
import org.openhaylou.android.domain.PhonFitState
import org.openhaylou.android.domain.PhonHoodMode
import org.openhaylou.android.domain.PhonQuietRoomMode
import org.openhaylou.android.domain.PhonSmartAncConfig
import org.openhaylou.android.domain.PhonSmartAncTelemetry
import org.openhaylou.android.domain.PhonTransProfile
import org.openhaylou.android.domain.PhonWindMode
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SmartAncLabSection(
    config: PhonSmartAncConfig,
    telemetry: PhonSmartAncTelemetry,
    fitResult: PhonFitCalibResult,
    capabilities: DeviceCapabilities,
    onUpdateConfig: (PhonSmartAncConfig) -> Unit,
    onRefreshTelemetry: () -> Unit,
    onRunFitCalibration: (PhonFitCalibAction, Boolean, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draftCfg by remember { mutableStateOf(config) }
    LaunchedEffect(config) { draftCfg = config }

    var draftFitComp by remember { mutableStateOf(fitResult.isCompEnabled) }
    var draftFitMaxDb by remember {
        mutableFloatStateOf((fitResult.maxBoostDbX10.coerceIn(10, 60)) / 10f)
    }
    LaunchedEffect(fitResult.flags, fitResult.maxBoostDbX10) {
        draftFitComp = fitResult.isCompEnabled
        draftFitMaxDb = (fitResult.maxBoostDbX10.coerceIn(10, 60)) / 10f
    }

    val effFfPct = (telemetry.effFfQ14 * 100.0 / 16384.0).roundToInt()
    val effFbPct = (telemetry.effFbQ14 * 100.0 / 16384.0).roundToInt()
    val labActive = draftCfg.antiShockEnabled ||
        draftCfg.humEnabled ||
        draftCfg.speakToChatEnabled ||
        draftCfg.quietRoomMode == PhonQuietRoomMode.ManualGeek

    CollapsibleSectionCard(
        title = "Smart ANC Lab",
        subtitle = "FF $effFfPct% · FB $effFbPct% · LF ${telemetry.ambientLfDb} dB",
        statusBadge = if (labActive) "Active" else draftCfg.quietRoomMode.label,
        statusActive = labActive,
        initiallyExpanded = false,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onRefreshTelemetry) {
                Text("Refresh telemetry")
            }
        }

        if (capabilities.supportsQuietRoomAnc) {
            LabCard {
                val effFfPct = (telemetry.effFfQ14 * 100.0 / 16384.0).roundToInt()
                val effFbPct = (telemetry.effFbQ14 * 100.0 / 16384.0).roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Quiet Room & Gain", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "FF $effFfPct% · FB $effFbPct% · LF ${telemetry.ambientLfDb} dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Auto scales dynamically in Adaptive mode; Noise Control runs fixed Depth (Light 50% / Balanced 75% / Strong 100%).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        PhonQuietRoomMode.Auto,
                        PhonQuietRoomMode.Deep,
                        PhonQuietRoomMode.Balanced,
                        PhonQuietRoomMode.QuietRoom,
                        PhonQuietRoomMode.ManualGeek,
                    ).forEach { mode ->
                        val selected = draftCfg.quietRoomMode == mode
                        FilledTonalButton(
                            onClick = {
                                val next = draftCfg.copy(quietRoomMode = mode)
                                draftCfg = next
                                onUpdateConfig(next)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            colors = pillColors(selected),
                        ) {
                            Text(mode.label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val ffPct = (draftCfg.manualFfQ14 * 100f) / 16384f
                val fbPct = (draftCfg.manualFbQ14 * 100f) / 16384f
                LabSliderRow(
                    label = "Manual FF Gain (Geek)",
                    valueText = "${ffPct.roundToInt()}%",
                    value = ffPct,
                    valueRange = 0f..100f,
                    onValueChange = { pct ->
                        draftCfg = draftCfg.copy(
                            quietRoomMode = PhonQuietRoomMode.ManualGeek,
                            manualFfQ14 = ((pct * 16384f) / 100f).roundToInt().coerceIn(0, 16384),
                        )
                    },
                    onValueChangeFinished = { onUpdateConfig(draftCfg) },
                )
                LabSliderRow(
                    label = "Manual FB Gain (Geek)",
                    valueText = "${fbPct.roundToInt()}%",
                    value = fbPct,
                    valueRange = 0f..100f,
                    onValueChange = { pct ->
                        draftCfg = draftCfg.copy(
                            quietRoomMode = PhonQuietRoomMode.ManualGeek,
                            manualFbQ14 = ((pct * 16384f) / 100f).roundToInt().coerceIn(0, 16384),
                        )
                    },
                    onValueChangeFinished = { onUpdateConfig(draftCfg) },
                )
                LabSliderRow(
                    label = "Quiet Room Min FB Floor",
                    valueText = "${draftCfg.quietMinFbPct}%",
                    value = draftCfg.quietMinFbPct.toFloat(),
                    valueRange = 10f..100f,
                    onValueChange = { pct ->
                        draftCfg = draftCfg.copy(quietMinFbPct = pct.roundToInt().coerceIn(10, 100))
                    },
                    onValueChangeFinished = { onUpdateConfig(draftCfg) },
                )
            }
        }

        if (capabilities.supportsWindReduction || capabilities.supportsHoodMode) {
            LabCard {
                Text("Wind & Hood Mitigation", style = MaterialTheme.typography.titleSmall)
                if (capabilities.supportsWindReduction) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Wind", style = MaterialTheme.typography.bodyMedium)
                        Text("${telemetry.windLevelPct}%", style = MaterialTheme.typography.labelMedium)
                    }
                    LinearProgressIndicator(
                        progress = { (telemetry.windLevelPct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhonWindMode.entries.forEach { mode ->
                            FilledTonalButton(
                                onClick = {
                                    val next = draftCfg.copy(windMode = mode)
                                    draftCfg = next
                                    onUpdateConfig(next)
                                },
                                modifier = Modifier.weight(1f),
                                colors = pillColors(draftCfg.windMode == mode),
                            ) {
                                Text(mode.label, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    LabSliderRow(
                        label = "Wind Sensitivity",
                        valueText = "${draftCfg.windSens}%",
                        value = draftCfg.windSens.toFloat(),
                        valueRange = 0f..100f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(windSens = v.roundToInt().coerceIn(0, 100)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
                if (capabilities.supportsWindReduction && capabilities.supportsHoodMode) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                }
                if (capabilities.supportsHoodMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Hood Mode", style = MaterialTheme.typography.bodyMedium)
                        Text("${telemetry.hoodLevelPct}%", style = MaterialTheme.typography.labelMedium)
                    }
                    LinearProgressIndicator(
                        progress = { (telemetry.hoodLevelPct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhonHoodMode.entries.forEach { mode ->
                            FilledTonalButton(
                                onClick = {
                                    val next = draftCfg.copy(hoodMode = mode)
                                    draftCfg = next
                                    onUpdateConfig(next)
                                },
                                modifier = Modifier.weight(1f),
                                colors = pillColors(draftCfg.hoodMode == mode),
                            ) {
                                Text(mode.label, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    LabSliderRow(
                        label = "Hood Rustle Sensitivity",
                        valueText = "${draftCfg.hoodSens}%",
                        value = draftCfg.hoodSens.toFloat(),
                        valueRange = 0f..100f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(hoodSens = v.roundToInt().coerceIn(0, 100)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
            }
        }

        if (capabilities.supportsFitSealCalib) {
            LabCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Fit / Seal Calibration", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = fitResult.fitState.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (fitResult.fitState == PhonFitState.Ready) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            onRunFitCalibration(
                                PhonFitCalibAction.CaptureRef,
                                draftFitComp,
                                (draftFitMaxDb * 10f).roundToInt(),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Calibrate Reference", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = {
                            onRunFitCalibration(
                                PhonFitCalibAction.RunCheck,
                                draftFitComp,
                                (draftFitMaxDb * 10f).roundToInt(),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Check Seal", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Left: ${fitResult.sealScoreLPct}% (${formatDbX10(fitResult.leakLDbX10)})",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        LinearProgressIndicator(
                            progress = { (fitResult.sealScoreLPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Right: ${fitResult.sealScoreRPct}% (${formatDbX10(fitResult.leakRDbX10)})",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        LinearProgressIndicator(
                            progress = { (fitResult.sealScoreRPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Bass Seal Compensation", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = draftFitComp,
                        onCheckedChange = { en ->
                            draftFitComp = en
                            onRunFitCalibration(
                                PhonFitCalibAction.SetCompCfg,
                                en,
                                (draftFitMaxDb * 10f).roundToInt(),
                            )
                        },
                    )
                }
                LabSliderRow(
                    label = "Max Bass Boost",
                    valueText = formatDbX10((draftFitMaxDb * 10f).roundToInt()),
                    value = draftFitMaxDb,
                    valueRange = 1.0f..6.0f,
                    onValueChange = { draftFitMaxDb = it },
                    onValueChangeFinished = {
                        onRunFitCalibration(
                            PhonFitCalibAction.SetCompCfg,
                            draftFitComp,
                            (draftFitMaxDb * 10f).roundToInt(),
                        )
                    },
                )
            }
        }

        if (capabilities.supportsAntiShockDrc || capabilities.supportsHumNotchTracker) {
            LabCard {
                if (capabilities.supportsAntiShockDrc) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Anti-Shock DRC", style = MaterialTheme.typography.titleSmall)
                        Switch(
                            checked = draftCfg.antiShockEnabled,
                            onCheckedChange = { en ->
                                val next = draftCfg.copy(antiShockEnabled = en)
                                draftCfg = next
                                onUpdateConfig(next)
                            },
                        )
                    }
                    LabSliderRow(
                        label = "Shock Sensitivity",
                        valueText = "${draftCfg.antiShockSens}%",
                        value = draftCfg.antiShockSens.toFloat(),
                        valueRange = 0f..100f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(antiShockSens = v.roundToInt().coerceIn(0, 100)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
                if (capabilities.supportsAntiShockDrc && capabilities.supportsHumNotchTracker) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                }
                if (capabilities.supportsHumNotchTracker) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Dynamic Hum Eliminator", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = if (telemetry.humFreqHz > 0) {
                                    "Locked: ${telemetry.humFreqHz} Hz (${formatDbX10(telemetry.humProminenceDbX10)})"
                                } else {
                                    "Unlocked"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (telemetry.humFreqHz > 0) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Switch(
                            checked = draftCfg.humEnabled,
                            onCheckedChange = { en ->
                                val next = draftCfg.copy(humEnabled = en)
                                draftCfg = next
                                onUpdateConfig(next)
                            },
                        )
                    }
                    LabSliderRow(
                        label = "Tracker Interval",
                        valueText = "${draftCfg.humIntervalMs} ms",
                        value = draftCfg.humIntervalMs.toFloat(),
                        valueRange = 40f..2000f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(humIntervalMs = v.roundToInt().coerceIn(40, 2000)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                    LabSliderRow(
                        label = "Max Boost",
                        valueText = formatDbX10(draftCfg.humMaxBoostDbX10),
                        value = draftCfg.humMaxBoostDbX10 / 10f,
                        valueRange = 1.0f..6.0f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(humMaxBoostDbX10 = (v * 10f).roundToInt().coerceIn(10, 60)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                    LabSliderRow(
                        label = "Notch Q",
                        valueText = "${draftCfg.humQX10 / 10}.${draftCfg.humQX10 % 10}",
                        value = draftCfg.humQX10 / 10f,
                        valueRange = 2.0f..10.0f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(humQX10 = (v * 10f).roundToInt().coerceIn(20, 100)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
            }
        }

        if (capabilities.supportsTransparencyProfiles || capabilities.supportsSpeakToChat) {
            LabCard {
                if (capabilities.supportsTransparencyProfiles) {
                    Text("Transparency 2.0", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhonTransProfile.entries.forEach { prof ->
                            FilledTonalButton(
                                onClick = {
                                    val next = draftCfg.copy(transProfile = prof)
                                    draftCfg = next
                                    onUpdateConfig(next)
                                },
                                modifier = Modifier.weight(1f),
                                colors = pillColors(draftCfg.transProfile == prof),
                            ) {
                                Text(prof.label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    val tgPct = (draftCfg.transGainQ14 * 100f) / 16384f
                    LabSliderRow(
                        label = "Transparency Gain",
                        valueText = "${tgPct.roundToInt()}%",
                        value = tgPct,
                        valueRange = 0f..150f,
                        onValueChange = { pct ->
                            draftCfg = draftCfg.copy(
                                transProfile = PhonTransProfile.CustomGain,
                                transGainQ14 = ((pct * 16384f) / 100f).roundToInt().coerceIn(0, 24576),
                            )
                        },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
                if (capabilities.supportsTransparencyProfiles && capabilities.supportsSpeakToChat) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                }
                if (capabilities.supportsSpeakToChat) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Speak-to-Chat", style = MaterialTheme.typography.titleSmall)
                        Switch(
                            checked = draftCfg.speakToChatEnabled,
                            onCheckedChange = { en ->
                                val next = draftCfg.copy(speakToChatEnabled = en)
                                draftCfg = next
                                onUpdateConfig(next)
                            },
                        )
                    }
                    LabSliderRow(
                        label = "Voice Sensitivity",
                        valueText = "${draftCfg.speakSens}%",
                        value = draftCfg.speakSens.toFloat(),
                        valueRange = 0f..100f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(speakSens = v.roundToInt().coerceIn(0, 100)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                    LabSliderRow(
                        label = "Hold Duration",
                        valueText = "${draftCfg.speakHoldS} s",
                        value = draftCfg.speakHoldS.toFloat(),
                        valueRange = 2f..20f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(speakHoldS = v.roundToInt().coerceIn(2, 20)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                    LabSliderRow(
                        label = "Media Duck",
                        valueText = "${draftCfg.speakDuckPct}%",
                        value = draftCfg.speakDuckPct.toFloat(),
                        valueRange = 0f..90f,
                        onValueChange = { v -> draftCfg = draftCfg.copy(speakDuckPct = v.roundToInt().coerceIn(0, 90)) },
                        onValueChangeFinished = { onUpdateConfig(draftCfg) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LabCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun LabSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = valueText, style = MaterialTheme.typography.labelMedium)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

@Composable
private fun pillColors(selected: Boolean) = if (selected) {
    ButtonDefaults.filledTonalButtonColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
} else {
    ButtonDefaults.filledTonalButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun formatDbX10(value: Int): String {
    val sign = if (value < 0) "-" else "+"
    val a = abs(value)
    return "$sign${a / 10}.${a % 10} dB"
}

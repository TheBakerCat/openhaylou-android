/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.BuiltInEqPreset
import org.openhaylou.android.domain.ConvolverState
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.PeripheralsConfigState
import org.openhaylou.android.domain.PsychoacousticsState
import org.openhaylou.android.domain.SoundMarketPreset
import org.openhaylou.android.domain.TargetEmulationPreset
import org.openhaylou.android.ui.components.CollapsibleSectionCard
import org.openhaylou.android.ui.components.EqResponseCanvas
import org.openhaylou.android.ui.components.ProPeqStudioSection
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundScreen(
    telemetry: DeviceTelemetryState,
    capabilities: DeviceCapabilities,
    savedCustomPresets: List<CustomEqPreset>,
    peqStudio: PeqStudioState = PeqStudioState.initial(),
    psychoacoustics: PsychoacousticsState = PsychoacousticsState(),
    convolver: ConvolverState = ConvolverState(),
    peripherals: PeripheralsConfigState = PeripheralsConfigState(),
    onSelectBuiltInPreset: (BuiltInEqPreset) -> Unit,
    onApplyCustomBands: (List<Int>) -> Unit,
    onSaveCustomPreset: (String, List<Int>) -> Unit,
    onDeleteCustomPreset: (String) -> Unit = {},
    onSelectSoundMarketPreset: (SoundMarketPreset) -> Unit,
    onToggleFactoryComp: (Boolean) -> Unit = {},
    onSelectProBand: (Long) -> Unit = {},
    onAddProBand: (Float, Float) -> Unit = { _, _ -> },
    onDragProBand: (Long, Float, Float) -> Unit = { _, _, _ -> },
    onAdjustProQ: (Long, Float) -> Unit = { _, _ -> },
    onSetProBandType: (Long, PeqFilterType) -> Unit = { _, _ -> },
    onToggleProBandEnabled: (Long) -> Unit = {},
    onDeleteProBand: (Long) -> Unit = {},
    onToggleProSolo: (Long?) -> Unit = {},
    onToggleProLayer: (PeqLayerKind) -> Unit = {},
    onToggleProAutoPreamp: (Boolean) -> Unit = {},
    onSetProManualPreamp: (Float) -> Unit = {},
    onToggleProBypass: (Boolean) -> Unit = {},
    onCommitProRam: () -> Unit = {},
    onSaveProFlash: () -> Unit = {},
    onRevertProSaved: () -> Unit = {},
    onImportAutoEq: (String) -> Unit = {},
    onApplyEmulation: (TargetEmulationPreset) -> Unit = {},
    onClearProLayer: (PeqLayerKind) -> Unit = {},
    onUpdatePsychoacoustics: (PsychoacousticsState) -> Unit = {},
    onUpdateConvolverParams: (Boolean, Int, Int) -> Unit = { _, _, _ -> },
    onPickConvolverIrFile: () -> Unit = {},
    onClearConvolverIr: () -> Unit = {},
    onUpdatePeripherals: (PeripheralsConfigState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isPhon = telemetry.firmwareFlavor == FirmwareFlavor.Phon
    var showProStudio by remember(isPhon) { mutableStateOf(isPhon) }
    var draftBands by remember { mutableStateOf(telemetry.customEqGainsDb) }
    LaunchedEffect(telemetry.customEqGainsDb) {
        if (draftBands != telemetry.customEqGainsDb) {
            draftBands = telemetry.customEqGainsDb
        }
    }
    var showSaveDialog by remember { mutableStateOf(false) }

    val visiblePresets = remember(capabilities) {
        buildList {
            val base = capabilities.supportedEqPresets
                .filter { it != BuiltInEqPreset.Custom }
                .ifEmpty {
                    listOf(
                        BuiltInEqPreset.Default,
                        BuiltInEqPreset.Subwoofer,
                        BuiltInEqPreset.Rock,
                        BuiltInEqPreset.Soft,
                        BuiltInEqPreset.Classical,
                    )
                }
            addAll(base)
            if (capabilities.supportsCustom10BandEq) {
                add(BuiltInEqPreset.Custom)
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (isPhon) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ExpressivePresetPill(
                    label = "Pro Studio",
                    selected = showProStudio,
                    onClick = { showProStudio = true },
                )
                ExpressivePresetPill(
                    label = "Quick EQ",
                    selected = !showProStudio,
                    onClick = { showProStudio = false },
                )
            }
        }

        AnimatedContent(
            targetState = isPhon && showProStudio,
            transitionSpec = {
                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
            },
            label = "soundModeTransition",
        ) { useProStudio ->
            if (useProStudio) {
                ProPeqStudioSection(
                    studio = peqStudio,
                    psychoacoustics = psychoacoustics,
                    convolver = convolver,
                    peripherals = peripherals,
                    onSelectBand = onSelectProBand,
                    onAddBand = onAddProBand,
                    onDragBand = onDragProBand,
                    onAdjustQ = onAdjustProQ,
                    onSetBandType = onSetProBandType,
                    onToggleBandEnabled = onToggleProBandEnabled,
                    onDeleteBand = onDeleteProBand,
                    onToggleSolo = onToggleProSolo,
                    onToggleLayer = onToggleProLayer,
                    onToggleAutoPreamp = onToggleProAutoPreamp,
                    onSetManualPreamp = onSetProManualPreamp,
                    onToggleBypass = onToggleProBypass,
                    onCommitRam = onCommitProRam,
                    onSaveFlash = onSaveProFlash,
                    onRevertSaved = onRevertProSaved,
                    onImportAutoEq = onImportAutoEq,
                    onApplyEmulation = onApplyEmulation,
                    onClearLayer = onClearProLayer,
                    onUpdatePsychoacoustics = onUpdatePsychoacoustics,
                    onUpdateConvolverParams = onUpdateConvolverParams,
                    onPickConvolverIrFile = onPickConvolverIrFile,
                    onClearConvolverIr = onClearConvolverIr,
                    onUpdatePeripherals = onUpdatePeripherals,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (capabilities.supportsBuiltInEq) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "Sound presets",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        visiblePresets.forEach { preset ->
                            val isSelected = telemetry.activeEqPreset == preset &&
                                telemetry.activeSoundMarketPreset == null
                            ExpressivePresetPill(
                                label = preset.label,
                                selected = isSelected,
                                onClick = { onSelectBuiltInPreset(preset) },
                            )
                        }
                    }
                }
            }
        }

        if (capabilities.supportsCustom10BandEq) {
            val isCustomActive = telemetry.activeEqPreset == BuiltInEqPreset.Custom &&
                telemetry.activeSoundMarketPreset == null
            CollapsibleSectionCard(
                title = "Custom equalizer",
                subtitle = "10-band acoustic curve",
                statusBadge = if (isCustomActive) "Active" else "Off",
                statusActive = isCustomActive,
                initiallyExpanded = isCustomActive || !capabilities.supportsBuiltInEq,
            ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val flat = List(10) { 0 }
                                    draftBands = flat
                                    onApplyCustomBands(flat)
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text("Reset", style = MaterialTheme.typography.labelLarge)
                            }
                            FilledTonalButton(
                                onClick = { showSaveDialog = true },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text("Save", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }

                    EqResponseCanvas(
                        gainsDb = draftBands,
                        onBandChanged = { idx, db ->
                            draftBands = draftBands.toMutableList().also { it[idx] = db }
                        },
                        onDragCompleted = { finalBands ->
                            draftBands = finalBands
                            onApplyCustomBands(finalBands)
                        },
                    )

                    if (savedCustomPresets.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Saved curves",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            savedCustomPresets.forEach { preset ->
                                val matches = draftBands == preset.gainsDb &&
                                    telemetry.activeEqPreset == BuiltInEqPreset.Custom
                                val isUserSaved = preset.id.startsWith("user-")
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    ExpressivePresetPill(
                                        label = preset.name,
                                        selected = matches,
                                        onClick = {
                                            draftBands = preset.gainsDb
                                            onApplyCustomBands(preset.gainsDb)
                                        },
                                    )
                                    if (isUserSaved) {
                                        Surface(
                                            onClick = { onDeleteCustomPreset(preset.id) },
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.height(34.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "Remove",
                                                    style = MaterialTheme.typography.labelSmall,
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
        }

        if (capabilities.supportsSoundMarket) {
            CollapsibleSectionCard(
                title = "More sound profiles",
                subtitle = "Curated acoustic stage presets",
                statusBadge = telemetry.activeSoundMarketPreset?.label ?: "Off",
                statusActive = telemetry.activeSoundMarketPreset != null,
                initiallyExpanded = telemetry.activeSoundMarketPreset != null,
            ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoundMarketPreset.entries.chunked(2).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowItems.forEach { profile ->
                                    val selected = telemetry.activeSoundMarketPreset == profile
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable(role = Role.RadioButton) {
                                                onSelectSoundMarketPreset(profile)
                                            },
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                        shape = MaterialTheme.shapes.medium,
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Text(
                                                text = profile.label,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = profile.subtitle,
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

        if (telemetry.firmwareFlavor == FirmwareFlavor.Phon && capabilities.supportsFactoryCurveToggle) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Factory reference curve",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Apply factory acoustic tuning beneath custom EQ",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = telemetry.phonFactoryCompEnabled,
                        onCheckedChange = onToggleFactoryComp,
                    )
                }
            }
        }

        if (!capabilities.supportsBuiltInEq && !capabilities.supportsCustom10BandEq) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    text = "This device uses its built-in acoustic tuning automatically",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
                }
            }
        }
    }

    if (showSaveDialog) {
        var curveName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save preset") },
            text = {
                OutlinedTextField(
                    value = curveName,
                    onValueChange = { curveName = it },
                    singleLine = true,
                    label = { Text("Name") },
                    shape = MaterialTheme.shapes.medium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveCustomPreset(curveName, draftBands)
                        showSaveDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ExpressivePresetPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val radius by animateDpAsState(
        targetValue = if (selected) 22.dp else 12.dp,
        animationSpec = OpenHaylouExpressiveMotion.cornerMorphSpring,
        label = "presetPillRadius",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "presetPillBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "presetPillFg",
    )

    Surface(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(radius))
            .clickable(role = Role.RadioButton, onClick = onClick),
        color = bg,
        shape = RoundedCornerShape(radius),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
            )
        }
    }
}

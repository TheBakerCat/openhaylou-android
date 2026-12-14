/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.AutoEqParser
import org.openhaylou.android.domain.Bs2bPreset
import org.openhaylou.android.domain.ConvolverBuiltinPreset
import org.openhaylou.android.domain.ConvolverState
import org.openhaylou.android.domain.CrashDumpSummary
import org.openhaylou.android.domain.LedIndicatorMode
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.PeripheralsConfigState
import org.openhaylou.android.domain.PsychoacousticsState
import org.openhaylou.android.domain.TargetEmulationPreset
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles
import org.openhaylou.android.ui.theme.groupedCardShape
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Non-intrusive Material 3 Expressive inline crash dump banner (`F3`) with 1-click export.
 */
@Composable
fun CrashDumpBanner(
    crash: CrashDumpSummary,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onTertiaryContainer),
            )
            Text(
                text = crash.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Phon Silent Crash Report")
                        putExtra(Intent.EXTRA_TEXT, crash.formattedReport)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(shareIntent, "Export crash report"))
                    }
                    onDismiss()
                },
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("Export", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("Dismiss", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * Airy Material 3 Expressive 64-Band Pro PEQ Studio, AutoEQ / Emulation, and Psychoacoustics cards.
 * Uses Dynamic Color tonal surfaces (`surfaceContainerLow`, `surfaceContainerHigh`, `primaryContainer`,
 * `secondaryContainer`) and Android 16 grouped-card shapes without any custom desktop palette overrides.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProPeqStudioSection(
    studio: PeqStudioState,
    psychoacoustics: PsychoacousticsState,
    convolver: ConvolverState = ConvolverState(),
    peripherals: PeripheralsConfigState = PeripheralsConfigState(),
    onSelectBand: (Long) -> Unit,
    onAddBand: (freqHz: Float, gainDb: Float) -> Unit,
    onDragBand: (bandId: Long, freqHz: Float, gainDb: Float) -> Unit,
    onAdjustQ: (bandId: Long, q: Float) -> Unit,
    onSetBandType: (bandId: Long, type: PeqFilterType) -> Unit,
    onToggleBandEnabled: (bandId: Long) -> Unit,
    onDeleteBand: (bandId: Long) -> Unit,
    onToggleSolo: (Long?) -> Unit,
    onToggleLayer: (PeqLayerKind) -> Unit,
    onToggleAutoPreamp: (Boolean) -> Unit,
    onSetManualPreamp: (Float) -> Unit = {},
    onToggleBypass: (Boolean) -> Unit,
    onCommitRam: () -> Unit,
    onSaveFlash: () -> Unit,
    onRevertSaved: () -> Unit,
    onImportAutoEq: (String) -> Unit,
    onApplyEmulation: (TargetEmulationPreset) -> Unit,
    onClearLayer: (PeqLayerKind) -> Unit,
    onUpdatePsychoacoustics: (PsychoacousticsState) -> Unit,
    onUpdateConvolverParams: (Boolean, Int, Int) -> Unit = { _, _, _ -> },
    onPickConvolverIrFile: () -> Unit = {},
    onClearConvolverIr: () -> Unit = {},
    onUpdatePeripherals: (PeripheralsConfigState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showAutoEqDialog by remember { mutableStateOf(false) }
    var autoEqDraft by remember { mutableStateOf(AutoEqParser.SAMPLE_S40_PROFILE) }

    val primaryCol = MaterialTheme.colorScheme.primary
    val secondaryCol = MaterialTheme.colorScheme.secondary
    val tertiaryCol = MaterialTheme.colorScheme.tertiary

    fun layerDotColor(kind: PeqLayerKind): Color = when (kind) {
        PeqLayerKind.Base -> secondaryCol
        PeqLayerKind.User -> primaryCol
        PeqLayerKind.AutoEq -> tertiaryCol
        PeqLayerKind.Emulation -> primaryCol.copy(alpha = 0.78f)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Primary Moment: 64-Band Pro PEQ Studio Card (MD3E tonal container)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Parametric EQ Studio",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = CircleShape,
                    ) {
                        val baseSlots = if (PeqLayerKind.Base in studio.enabledLayers) {
                            PeqStudioState.StockBaseProfile.size
                        } else {
                            0
                        }
                        Text(
                            text = "${studio.bands.size + baseSlots} / ${PeqStudioState.MAX_BANDS}",
                            style = OpenHaylouFigureStyles.BandReadout,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                // Expressive pill transport bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ExpressiveStudioPill(
                        label = formatStudioPreampLabel(studio.autoPreampEnabled, studio.effectivePreampDb),
                        selected = studio.autoPreampEnabled,
                        onClick = { onToggleAutoPreamp(!studio.autoPreampEnabled) },
                    )
                    ExpressiveStudioPill(
                        label = if (studio.globalBypass) "Bypassed" else "Bypass",
                        selected = studio.globalBypass,
                        onClick = { onToggleBypass(!studio.globalBypass) },
                    )
                    ExpressiveStudioPill(
                        label = "Revert",
                        selected = false,
                        onClick = onRevertSaved,
                    )
                    ExpressiveStudioPill(
                        label = if (studio.ramDirty) "Save to Flash" else "Saved",
                        selected = studio.ramDirty,
                        emphasized = studio.ramDirty,
                        onClick = onSaveFlash,
                    )
                }

                // Airy MD3E Manual Preamp slider shown when Auto-Preamp is disabled
                if (!studio.autoPreampEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            StudioSliderRow(
                                label = "Manual Preamp",
                                valueText = formatStudioSignedDb(studio.manualPreampDb),
                                value = studio.manualPreampDb.coerceIn(-18f, 0f),
                                range = -18f..0f,
                                onValueChange = onSetManualPreamp,
                                onFinished = onCommitRam,
                            )
                        }
                    }
                }

                // Layer toggles + Add Band
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PeqLayerKind.entries.forEach { layer ->
                        val enabled = layer in studio.enabledLayers
                        val count = studio.layerCount(layer)
                        Surface(
                            color = if (enabled) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = CircleShape,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    if (layer == PeqLayerKind.AutoEq && count == 0) {
                                        showAutoEqDialog = true
                                    } else {
                                        onToggleLayer(layer)
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (enabled) layerDotColor(layer)
                                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        ),
                                )
                                Text(
                                    text = if (layer == PeqLayerKind.Base) {
                                        "Base (${PeqStudioState.StockBaseProfile.size})"
                                    } else {
                                        "${layer.label} ($count)"
                                    },
                                    style = OpenHaylouFigureStyles.BandReadout,
                                    color = if (enabled) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }

                    ExpressiveStudioPill(
                        label = "+ Add band",
                        selected = false,
                        onClick = { onAddBand(1000f, 2f) },
                    )
                }

                // 64-band frequency response canvas
                ProPeqStudioCanvas(
                    studio = studio,
                    onSelectBand = onSelectBand,
                    onAddBand = onAddBand,
                    onDragBand = onDragBand,
                    onCommitRam = onCommitRam,
                )

                // Selected band inspector
                val sel = studio.selectedBand
                if (sel != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PeqFilterType.entries.forEach { ftype ->
                                    ExpressiveStudioPill(
                                        label = ftype.shortCode,
                                        selected = sel.type == ftype,
                                        onClick = { onSetBandType(sel.id, ftype) },
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = sel.type.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ExpressiveStudioPill(
                                        label = "Solo",
                                        selected = studio.soloBandId == sel.id,
                                        emphasized = studio.soloBandId == sel.id,
                                        onClick = { onToggleSolo(sel.id) },
                                    )
                                    ExpressiveStudioPill(
                                        label = if (sel.enabled) "Active" else "Muted",
                                        selected = sel.enabled,
                                        onClick = { onToggleBandEnabled(sel.id) },
                                    )
                                    ExpressiveStudioPill(
                                        label = "Remove",
                                        selected = false,
                                        onClick = { onDeleteBand(sel.id) },
                                    )
                                }
                            }

                            val logMin = log10(20.0)
                            val logMax = log10(20_000.0)
                            val normFreq = ((log10(sel.frequencyHz.coerceAtLeast(20f).toDouble()) - logMin) / (logMax - logMin)).toFloat()
                            val freqText = formatStudioFrequencyHz(sel.frequencyHz)
                            StudioSliderRow(
                                label = "Frequency",
                                valueText = freqText,
                                value = normFreq,
                                range = 0f..1f,
                                onValueChange = { t ->
                                    val hz = 10.0.pow(logMin + t.coerceIn(0f, 1f) * (logMax - logMin)).toFloat()
                                    onDragBand(sel.id, hz, sel.gainDb)
                                },
                                onFinished = onCommitRam,
                            )

                            StudioSliderRow(
                                label = "Gain",
                                valueText = formatStudioSignedDb(sel.gainDb),
                                value = sel.gainDb,
                                range = -15f..15f,
                                onValueChange = { g -> onDragBand(sel.id, sel.frequencyHz, g) },
                                onFinished = onCommitRam,
                            )

                            StudioSliderRow(
                                label = "Bandwidth (Q)",
                                valueText = formatStudioBandwidthQ(sel.q),
                                value = sel.q,
                                range = 0.1f..16f,
                                onValueChange = { q -> onAdjustQ(sel.id, q) },
                                onFinished = onCommitRam,
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Tap anywhere on the plot to add a band, or select an existing node",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 2. AutoEQ & Target Emulation Card (MD3E grouped list)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "AutoEQ & target emulation",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    studio.activeAutoEqName?.let { name ->
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { showAutoEqDialog = true },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("Import AutoEQ (.txt / JSON)", style = MaterialTheme.typography.labelLarge)
                    }
                    if (studio.layerCount(PeqLayerKind.AutoEq) > 0) {
                        ExpressiveStudioPill(
                            label = "Clear",
                            selected = false,
                            onClick = { onClearLayer(PeqLayerKind.AutoEq) },
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val presets = TargetEmulationPreset.BuiltIn
                    presets.forEachIndexed { idx, preset ->
                        val active = studio.activeEmulationName == preset.name
                        val shape = groupedCardShape(idx, presets.size)
                        Surface(
                            color = if (active) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = shape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .clickable { onApplyEmulation(preset) },
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (active) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (active) {
                                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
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

        // 3. Psychoacoustics Engine Card (C1-C3, native MD3E tonal card)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Psychoacoustics",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Fletcher-Munson loudness", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "ISO 226 equal-loudness contour compensation",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = psychoacoustics.fletcherMunsonEnabled,
                        onCheckedChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(fletcherMunsonEnabled = it))
                        },
                    )
                }

                if (psychoacoustics.fletcherMunsonEnabled) {
                    StudioSliderRow(
                        label = "Reference SPL",
                        valueText = "${psychoacoustics.referenceSplDb} dB",
                        value = psychoacoustics.referenceSplDb.toFloat(),
                        range = 65f..95f,
                        onValueChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(referenceSplDb = it.roundToInt()))
                        },
                    )
                    StudioSliderRow(
                        label = "Contour strength",
                        valueText = "${psychoacoustics.loudnessStrengthPct}%",
                        value = psychoacoustics.loudnessStrengthPct.toFloat(),
                        range = 0f..100f,
                        onValueChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(loudnessStrengthPct = it.roundToInt()))
                        },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Text("BS2B crossfeed", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Bs2bPreset.entries.forEach { preset ->
                        ExpressiveStudioPill(
                            label = preset.label,
                            selected = psychoacoustics.bs2bPreset == preset,
                            onClick = { onUpdatePsychoacoustics(psychoacoustics.copy(bs2bPreset = preset)) },
                        )
                    }
                }

                StudioSliderRow(
                    label = "Mid / Side stereo width",
                    valueText = "${psychoacoustics.midSideWidthPct}%",
                    value = psychoacoustics.midSideWidthPct.toFloat(),
                    range = 50f..150f,
                    onValueChange = {
                        onUpdatePsychoacoustics(psychoacoustics.copy(midSideWidthPct = it.roundToInt()))
                    },
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Warm tube harmonics", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Soft even-order harmonic saturation",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = psychoacoustics.warmTubeEnabled,
                        onCheckedChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(warmTubeEnabled = it))
                        },
                    )
                }
                if (psychoacoustics.warmTubeEnabled) {
                    StudioSliderRow(
                        label = "Tube drive",
                        valueText = "${psychoacoustics.warmTubeDrivePct}%",
                        value = psychoacoustics.warmTubeDrivePct.toFloat(),
                        range = 0f..100f,
                        onValueChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(warmTubeDrivePct = it.roundToInt()))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Psycho-bass generator", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Sub-harmonic low-end perceived extension",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = psychoacoustics.psychoBassEnabled,
                        onCheckedChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(psychoBassEnabled = it))
                        },
                    )
                }
                if (psychoacoustics.psychoBassEnabled) {
                    StudioSliderRow(
                        label = "Sub-harmonic blend",
                        valueText = "${psychoacoustics.psychoBassBlendPct}%",
                        value = psychoacoustics.psychoBassBlendPct.toFloat(),
                        range = 0f..100f,
                        onValueChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(psychoBassBlendPct = it.roundToInt()))
                        },
                    )
                    StudioSliderRow(
                        label = "Crossover cutoff",
                        valueText = "${psychoacoustics.psychoBassCutoffHz} Hz",
                        value = psychoacoustics.psychoBassCutoffHz.toFloat(),
                        range = 60f..140f,
                        onValueChange = {
                            onUpdatePsychoacoustics(psychoacoustics.copy(psychoBassCutoffHz = it.roundToInt()))
                        },
                    )
                }
            }
        }

        // 4. Short 48 kHz Partitioned Stereo Convolver Card (C4, GATT 0x16, MD3E)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Convolver (48 kHz IR)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (convolver.loadedTaps > 0) {
                                "${convolver.loadedIrName ?: "Loaded IR"} · ${convolver.loadedTaps} taps"
                            } else {
                                "Built-in studio rooms or custom .wav / .irs (max 1024 taps)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = convolver.enabled,
                        onCheckedChange = { onUpdateConvolverParams(it, convolver.wetPct, convolver.gainDbX10) },
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ConvolverBuiltinPreset.entries.forEach { preset ->
                        val isSelected = convolver.loadedTaps > 0 && convolver.loadedIrName == preset.label
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                onUpdateConvolverParams(
                                    true,
                                    preset.encodePresetWetArg(convolver.wetPct),
                                    convolver.gainDbX10,
                                )
                            },
                            label = { Text(preset.label) },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onPickConvolverIrFile,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("Choose .wav / .irs", style = MaterialTheme.typography.labelLarge)
                    }
                    if (convolver.loadedTaps > 0) {
                        ExpressiveStudioPill(
                            label = "Clear",
                            selected = false,
                            onClick = onClearConvolverIr,
                        )
                    }
                }

                StudioSliderRow(
                    label = "Wet / Dry mix",
                    valueText = "${convolver.wetPct}%",
                    value = convolver.wetPct.toFloat(),
                    range = 0f..100f,
                    onValueChange = {
                        onUpdateConvolverParams(convolver.enabled, it.roundToInt(), convolver.gainDbX10)
                    },
                )

                StudioSliderRow(
                    label = "Output trim",
                    valueText = formatStudioSignedDb(convolver.gainDbX10 / 10f),
                    value = convolver.gainDbX10 / 10f,
                    range = -12f..6f,
                    onValueChange = {
                        onUpdateConvolverParams(convolver.enabled, convolver.wetPct, (it * 10f).roundToInt())
                    },
                )
            }
        }

        // 5. Sensors, Palm-to-Transparency, Bi-Color LED & Auto-Sleep Card (GATT 0x20, MD3E)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Sensors, palm touch & LED",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Palm-to-Transparency", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Cover right earcup to hear surroundings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = peripherals.palmTransparencyEnabled,
                        onCheckedChange = {
                            onUpdatePeripherals(peripherals.copy(palmTransparencyEnabled = it))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Duck media on palm hold", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = peripherals.palmDuckMedia,
                        onCheckedChange = {
                            onUpdatePeripherals(peripherals.copy(palmDuckMedia = it))
                        },
                    )
                }

                var draftPalmDuck by remember(peripherals.palmDuckPct) {
                    mutableStateOf(peripherals.palmDuckPct.coerceIn(0, 100))
                }
                StudioSliderRow(
                    label = "Palm duck level",
                    valueText = "$draftPalmDuck%",
                    value = draftPalmDuck.toFloat(),
                    range = 0f..100f,
                    onValueChange = { draftPalmDuck = it.roundToInt().coerceIn(0, 100) },
                    onFinished = {
                        if (draftPalmDuck != peripherals.palmDuckPct) {
                            onUpdatePeripherals(peripherals.copy(palmDuckPct = draftPalmDuck))
                        }
                    },
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Text("Status LED", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LedIndicatorMode.entries.forEach { mode ->
                        ExpressiveStudioPill(
                            label = mode.label,
                            selected = peripherals.ledMode == mode,
                            onClick = {
                                val needColorHeal = mode != LedIndicatorMode.OffSilent &&
                                    !peripherals.ledRedEnabled && !peripherals.ledWhiteEnabled
                                val nextBrightness = if (mode != LedIndicatorMode.OffSilent && peripherals.ledBrightnessPct == 0) {
                                    40
                                } else {
                                    peripherals.ledBrightnessPct
                                }
                                onUpdatePeripherals(
                                    peripherals.copy(
                                        ledMode = mode,
                                        ledBrightnessPct = nextBrightness,
                                        ledRedEnabled = if (needColorHeal) true else peripherals.ledRedEnabled,
                                        ledWhiteEnabled = if (needColorHeal) true else peripherals.ledWhiteEnabled,
                                    ),
                                )
                            },
                        )
                    }
                }
                Text(
                    text = peripherals.ledMode.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val ledColorsEditable = peripherals.ledMode != LedIndicatorMode.OffSilent
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = peripherals.ledWhiteEnabled,
                        enabled = ledColorsEditable,
                        onClick = {
                            val nextWhite = !peripherals.ledWhiteEnabled
                            if (!nextWhite && !peripherals.ledRedEnabled) {
                                onUpdatePeripherals(
                                    peripherals.copy(
                                        ledMode = LedIndicatorMode.OffSilent,
                                        ledWhiteEnabled = true,
                                        ledRedEnabled = true,
                                    ),
                                )
                            } else {
                                onUpdatePeripherals(peripherals.copy(ledWhiteEnabled = nextWhite))
                            }
                        },
                        shape = CircleShape,
                        label = { Text("White LED") },
                    )
                    FilterChip(
                        selected = peripherals.ledRedEnabled,
                        enabled = ledColorsEditable,
                        onClick = {
                            val nextRed = !peripherals.ledRedEnabled
                            if (!nextRed && !peripherals.ledWhiteEnabled) {
                                onUpdatePeripherals(
                                    peripherals.copy(
                                        ledMode = LedIndicatorMode.OffSilent,
                                        ledWhiteEnabled = true,
                                        ledRedEnabled = true,
                                    ),
                                )
                            } else {
                                onUpdatePeripherals(peripherals.copy(ledRedEnabled = nextRed))
                            }
                        },
                        shape = CircleShape,
                        label = { Text("Red LED") },
                    )
                }
                if (ledColorsEditable) {
                    var draftLedBrightness by remember(peripherals.ledBrightnessPct) {
                        mutableStateOf(peripherals.ledBrightnessPct.coerceIn(5, 100))
                    }
                    StudioSliderRow(
                        label = "LED brightness",
                        valueText = "$draftLedBrightness%",
                        value = draftLedBrightness.toFloat(),
                        range = 5f..100f,
                        onValueChange = { draftLedBrightness = it.roundToInt().coerceIn(5, 100) },
                        onFinished = {
                            if (draftLedBrightness != peripherals.ledBrightnessPct) {
                                onUpdatePeripherals(peripherals.copy(ledBrightnessPct = draftLedBrightness))
                            }
                        },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("IMU wear detection", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Auto-pause and ANC standby when removed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = peripherals.imuWearEnabled,
                        onCheckedChange = {
                            onUpdatePeripherals(peripherals.copy(imuWearEnabled = it))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Head-shake Speak-to-Chat gate", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = peripherals.imuHeadShakeStcGate,
                        onCheckedChange = {
                            onUpdatePeripherals(peripherals.copy(imuHeadShakeStcGate = it))
                        },
                    )
                }

                var draftAutoOff by remember(peripherals.autoOffMinutes) {
                    mutableStateOf(peripherals.autoOffMinutes.coerceIn(0, 120))
                }
                StudioSliderRow(
                    label = "Auto sleep",
                    valueText = if (draftAutoOff == 0) "Off" else "$draftAutoOff min",
                    value = draftAutoOff.toFloat(),
                    range = 0f..120f,
                    onValueChange = { draftAutoOff = it.roundToInt().coerceIn(0, 120) },
                    onFinished = {
                        if (draftAutoOff != peripherals.autoOffMinutes) {
                            onUpdatePeripherals(peripherals.copy(autoOffMinutes = draftAutoOff))
                        }
                    },
                )
            }
        }
    }

    if (showAutoEqDialog) {
        AlertDialog(
            onDismissRequest = { showAutoEqDialog = false },
            title = { Text("Import AutoEQ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste ParametricEQ .txt or Squiglink JSON filters into the shared 64-band hardware budget.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = autoEqDraft,
                        onValueChange = { autoEqDraft = it },
                        minLines = 6,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onImportAutoEq(autoEqDraft)
                    showAutoEqDialog = false
                }) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAutoEqDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ExpressiveStudioPill(
    label: String,
    selected: Boolean,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = when {
            emphasized -> MaterialTheme.colorScheme.primary
            selected -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "studioPillBg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            emphasized -> MaterialTheme.colorScheme.onPrimary
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "studioPillFg",
    )
    Surface(
        color = bg,
        shape = CircleShape,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = OpenHaylouFigureStyles.BandReadout,
            color = fg,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun StudioSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueText,
                style = OpenHaylouFigureStyles.BandReadout,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onFinished,
            valueRange = range,
        )
    }
}

internal fun formatStudioPreampLabel(autoPreampEnabled: Boolean, effectivePreampDb: Float): String =
    if (autoPreampEnabled) {
        String.format(Locale.US, "Auto-Preamp %+.1f dB", effectivePreampDb)
    } else {
        String.format(Locale.US, "Preamp %+.1f dB", effectivePreampDb)
    }

internal fun formatStudioSignedDb(db: Float): String =
    String.format(Locale.US, "%+.1f dB", db)

internal fun formatStudioFrequencyHz(frequencyHz: Float): String =
    if (frequencyHz >= 1000f) {
        String.format(Locale.US, "%.2f kHz", frequencyHz / 1000f)
    } else {
        String.format(Locale.US, "%.0f Hz", frequencyHz)
    }

internal fun formatStudioBandwidthQ(q: Float): String =
    String.format(Locale.US, "Q %.2f", q)

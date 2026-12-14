/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.AncDepth
import org.openhaylou.android.domain.AncMode
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion
import org.openhaylou.android.ui.theme.OpenHaylouIcons
import org.openhaylou.android.ui.theme.groupedCardShape

/**
 * Authentic Material 3 Expressive listening mode card:
 * Morphs mode tiles between squircles and full pills with Dynamic Color support,
 * adapting visible modes strictly to `DeviceCapabilities`.
 */
@Composable
fun AncStageCard(
    ancMode: AncMode,
    ancDepth: AncDepth,
    windNoiseReduction: Boolean,
    capabilities: DeviceCapabilities,
    onSelectMode: (AncMode) -> Unit,
    onSelectDepth: (AncDepth) -> Unit,
    onToggleWindReduction: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val availableModes = buildList {
        if (capabilities.supportsAnc) {
            add(AncMode.NoiseCancellation to OpenHaylouIcons.NoiseCancel)
        }
        if (capabilities.supportsTransparency) {
            add(AncMode.Transparency to OpenHaylouIcons.Transparency)
        }
        if (capabilities.supportsAdaptiveAnc) {
            add(AncMode.Adaptive to OpenHaylouIcons.AdaptiveMode)
        }
        add(AncMode.Off to OpenHaylouIcons.ModeOff)
    }

    val showDepthRow = capabilities.supportsAncDepth && ancMode == AncMode.NoiseCancellation
    val showWindRow = capabilities.supportsWindReduction &&
        (ancMode == AncMode.NoiseCancellation || ancMode == AncMode.Adaptive)
    val subCardCount = 1 + (if (showDepthRow) 1 else 0) + (if (showWindRow) 1 else 0)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Primary listening mode selector card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = groupedCardShape(index = 0, count = subCardCount),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "Listening mode",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(14.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    availableModes.chunked(2).forEach { rowModes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowModes.forEach { (mode, icon) ->
                                ExpressiveListeningTile(
                                    label = mode.shortLabel,
                                    icon = icon,
                                    selected = ancMode == mode,
                                    onClick = { onSelectMode(mode) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Noise cancellation strength card
        AnimatedVisibility(
            visible = showDepthRow,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val idx = 1
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = groupedCardShape(index = idx, count = subCardCount),
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "Noise cancellation level",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AncDepth.entries.forEach { depth ->
                            val selected = ancDepth == depth
                            val radius by animateDpAsState(
                                targetValue = if (selected) 22.dp else 12.dp,
                                animationSpec = OpenHaylouExpressiveMotion.cornerMorphSpring,
                                label = "depthRadius",
                            )
                            val bg by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                animationSpec = OpenHaylouExpressiveMotion.colorSpring,
                                label = "depthBg",
                            )
                            val fg by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                animationSpec = OpenHaylouExpressiveMotion.colorSpring,
                                label = "depthFg",
                            )

                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(radius))
                                    .clickable(role = Role.RadioButton) { onSelectDepth(depth) },
                                color = bg,
                                shape = RoundedCornerShape(radius),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = depth.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = fg,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Wind noise reduction card
        AnimatedVisibility(
            visible = showWindRow,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val idx = subCardCount - 1
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = groupedCardShape(index = idx, count = subCardCount),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Switch) { onToggleWindReduction(!windNoiseReduction) }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = OpenHaylouIcons.WindShield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "Wind noise reduction",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Reduces wind sound outdoors",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = windNoiseReduction,
                        onCheckedChange = onToggleWindReduction,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpressiveListeningTile(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 28.dp else 16.dp,
        animationSpec = OpenHaylouExpressiveMotion.cornerMorphSpring,
        label = "listeningTileCorner",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "listeningTileBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = OpenHaylouExpressiveMotion.colorSpring,
        label = "listeningTileFg",
    )

    Surface(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(role = Role.RadioButton, onClick = onClick),
        color = bg,
        shape = RoundedCornerShape(cornerRadius),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier.size(32.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) fg else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

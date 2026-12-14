/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.BatteryTelemetry
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveMotion
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles

/**
 * Adaptive Material 3 battery capsules:
 * - TWS earbuds render Left, Right, and Charging Case pills.
 * - Single-unit / Open-ear headphones render a unified Battery pill + optional LDAC badge.
 */
@Composable
fun BatteryCluster(
    battery: BatteryTelemetry,
    capabilities: DeviceCapabilities,
    ldacEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val showTwsCells = capabilities.hasDualEarbudBattery ||
        battery.leftPercent != null ||
        battery.rightPercent != null

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!showTwsCells) {
            BatteryPill(
                label = "Battery",
                percent = battery.headsetPercent,
                charging = battery.leftCharging || battery.rightCharging,
                modifier = Modifier.weight(1f),
            )
            if (capabilities.supportsLdac && ldacEnabled) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.height(68.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "LDAC",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "High-res",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        } else {
            BatteryPill(
                label = "Left",
                percent = battery.leftPercent ?: battery.headsetPercent,
                charging = battery.leftCharging,
                modifier = Modifier.weight(1f),
            )
            BatteryPill(
                label = "Right",
                percent = battery.rightPercent ?: battery.headsetPercent,
                charging = battery.rightCharging,
                modifier = Modifier.weight(1f),
            )
            if (capabilities.hasCaseBattery || battery.casePercent != null) {
                BatteryPill(
                    label = "Case",
                    percent = battery.casePercent,
                    charging = battery.caseCharging,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BatteryPill(
    label: String,
    percent: Int?,
    charging: Boolean,
    modifier: Modifier = Modifier,
) {
    val clamped = (percent ?: 0).coerceIn(0, 100)
    val fillFraction by animateFloatAsState(
        targetValue = if (percent != null) clamped / 100f else 0f,
        animationSpec = OpenHaylouExpressiveMotion.floatSpring,
        label = "batteryFill",
    )

    val barColor = when {
        percent == null -> MaterialTheme.colorScheme.outlineVariant
        percent <= 15 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = if (charging) "$label · Charging" else label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (percent != null) "$clamped%" else "—",
                    style = OpenHaylouFigureStyles.BatteryValue,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fillFraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(barColor)
                )
            }
        }
    }
}

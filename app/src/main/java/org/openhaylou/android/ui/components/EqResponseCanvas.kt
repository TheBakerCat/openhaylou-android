/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.ui.theme.OpenHaylouFigureStyles
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Consumer-friendly interactive 10-band equalizer (`31 Hz .. 16 kHz`, `-12..+12 dB`).
 * Uses Dynamic Color (`primary` curve + `surfaceContainer` backdrop) with exact
 * 10-octave log-frequency alignment (`31.25 * 2^-0.5` .. `16000 * 2^+0.5`).
 */
@Composable
fun EqResponseCanvas(
    gainsDb: List<Int>,
    onBandChanged: (bandIndex: Int, newGainDb: Int) -> Unit,
    onDragCompleted: (List<Int>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeGains = remember(gainsDb) {
        if (gainsDb.size == 10) gainsDb else List(10) { idx -> gainsDb.getOrElse(idx) { 0 } }
    }

    var isDragging by remember { mutableStateOf(false) }
    var liveGains by remember { mutableStateOf(safeGains) }
    LaunchedEffect(safeGains) {
        if (!isDragging && liveGains != safeGains) {
            liveGains = safeGains
        }
    }
    val latestOnBandChanged by rememberUpdatedState(onBandChanged)
    val latestOnDragCompleted by rememberUpdatedState(onDragCompleted)

    val curveColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val zeroLineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val thumbFill = MaterialTheme.colorScheme.surfaceContainerLowest

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            liveGains.forEach { db ->
                val formatted = if (db > 0) "+$db" else "$db"
                Text(
                    text = formatted,
                    style = OpenHaylouFigureStyles.BandReadout,
                    color = if (db == 0) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 18.dp)
                    .pointerInput(Unit) {
                        fun updateAt(position: Offset) {
                            val colWidth = size.width / 10f
                            val bandIdx = (position.x / colWidth).toInt().coerceIn(0, 9)
                            val normalizedY = (1f - (position.y / size.height.toFloat())).coerceIn(0f, 1f)
                            val db = (-12f + normalizedY * 24f).roundToInt().coerceIn(-12, 12)
                            if (liveGains[bandIdx] != db) {
                                val updated = liveGains.toMutableList().also { it[bandIdx] = db }
                                liveGains = updated
                                latestOnBandChanged(bandIdx, db)
                            }
                        }

                        detectTapGestures { offset ->
                            updateAt(offset)
                            latestOnDragCompleted(liveGains)
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                isDragging = true
                                val colWidth = size.width / 10f
                                val bandIdx = (offset.x / colWidth).toInt().coerceIn(0, 9)
                                val normalizedY = (1f - (offset.y / size.height.toFloat())).coerceIn(0f, 1f)
                                val db = (-12f + normalizedY * 24f).roundToInt().coerceIn(-12, 12)
                                val updated = liveGains.toMutableList().also { it[bandIdx] = db }
                                liveGains = updated
                                latestOnBandChanged(bandIdx, db)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val pos = change.position
                                val colWidth = size.width / 10f
                                val bandIdx = (pos.x / colWidth).toInt().coerceIn(0, 9)
                                val normalizedY = (1f - (pos.y / size.height.toFloat())).coerceIn(0f, 1f)
                                val db = (-12f + normalizedY * 24f).roundToInt().coerceIn(-12, 12)
                                if (liveGains[bandIdx] != db) {
                                    val updated = liveGains.toMutableList().also { it[bandIdx] = db }
                                    liveGains = updated
                                    latestOnBandChanged(bandIdx, db)
                                }
                            },
                            onDragEnd = {
                                isDragging = false
                                latestOnDragCompleted(liveGains)
                            },
                            onDragCancel = {
                                isDragging = false
                                latestOnDragCompleted(liveGains)
                            },
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height

                    fun dbToY(db: Float): Float {
                        val clamped = db.coerceIn(-15f, 15f)
                        val norm = (clamped + 12f) / 24f
                        return h * (1f - norm.coerceIn(0f, 1f))
                    }

                    listOf(-6f, 0f, 6f).forEach { markDb ->
                        val y = dbToY(markDb)
                        drawLine(
                            color = if (markDb == 0f) zeroLineColor else gridColor,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    val colWidth = w / 10f
                    for (i in 0 until 10) {
                        val cx = colWidth * (i + 0.5f)
                        drawLine(
                            color = trackColor,
                            start = Offset(cx, 0f),
                            end = Offset(cx, h),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }

                    // Exact 10-octave log-frequency span aligning u = (i + 0.5) / 10 with 31.25 * 2^i Hz
                    val samplePoints = 140
                    val minFreq = 31.25 * 2.0.pow(-0.5)
                    val maxFreq = 16000.0 * 2.0.pow(0.5)
                    val logMin = ln(minFreq)
                    val logMax = ln(maxFreq)

                    val strokePath = Path()
                    val fillPath = Path()
                    val midZeroY = dbToY(0f)

                    for (s in 0..samplePoints) {
                        val u = s.toFloat() / samplePoints.toFloat()
                        val x = w * u
                        val freq = exp(logMin + (logMax - logMin) * u.toDouble())
                        val responseDb = evaluateTenBandResponseDb(freq, liveGains)
                        val y = dbToY(responseDb)
                        if (s == 0) {
                            strokePath.moveTo(x, y)
                            fillPath.moveTo(x, midZeroY)
                            fillPath.lineTo(x, y)
                        } else {
                            strokePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, midZeroY)
                    fillPath.close()

                    drawPath(
                        path = fillPath,
                        color = curveColor.copy(alpha = 0.11f),
                    )

                    drawPath(
                        path = strokePath,
                        color = curveColor,
                        style = Stroke(
                            width = 2.6.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )

                    for (i in 0 until 10) {
                        val cx = colWidth * (i + 0.5f)
                        val cy = dbToY(liveGains[i].toFloat())

                        drawLine(
                            color = curveColor,
                            start = Offset(cx, midZeroY),
                            end = Offset(cx, cy),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )

                        drawCircle(
                            color = thumbFill,
                            radius = 7.dp.toPx(),
                            center = Offset(cx, cy),
                        )
                        drawCircle(
                            color = curveColor,
                            radius = 7.dp.toPx(),
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.4.dp.toPx()),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CustomEqPreset.BandLabels.forEach { hzLabel ->
                Text(
                    text = hzLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun evaluateTenBandResponseDb(freqHz: Double, gainsDb: List<Int>): Float {
    val fs = 48000.0
    val q = 0.70
    val omega = 2.0 * PI * freqHz / fs
    val cosW = cos(omega)
    val sinW = sin(omega)
    val cos2W = cos(2.0 * omega)
    val sin2W = sin(2.0 * omega)

    var totalDb = 0.0
    val freqs = CustomEqPreset.BandFrequenciesHz
    for (i in 0 until 10) {
        val gain = gainsDb.getOrElse(i) { 0 }
        if (gain == 0) continue

        val f0 = freqs[i].toDouble()
        val a = 10.0.pow(gain.toDouble() / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = a0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)

        val mag = sqrt((numRe * numRe + numIm * numIm) / (denRe * denRe + denIm * denIm).coerceAtLeast(1e-12))
        totalDb += 20.0 * log10(mag.coerceAtLeast(1e-6))
    }
    return totalDb.toFloat()
}

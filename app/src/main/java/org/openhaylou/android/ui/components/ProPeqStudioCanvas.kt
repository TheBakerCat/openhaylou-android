/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.ProPeqBand
import org.openhaylou.android.domain.ProPeqMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Airy Material 3 Expressive interactive 64-band frequency-response canvas (20 Hz .. 20 kHz, -15..+15 dB).
 * Uses system Dynamic Color (`primary` / `secondary` / `tertiary` / `surfaceContainer`) with zero custom overrides.
 */
@Composable
fun ProPeqStudioCanvas(
    studio: PeqStudioState,
    onSelectBand: (Long) -> Unit,
    onAddBand: (freqHz: Float, gainDb: Float) -> Unit,
    onDragBand: (bandId: Long, freqHz: Float, gainDb: Float) -> Unit,
    onCommitRam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val curveAccent = MaterialTheme.colorScheme.primary
    val secondaryTone = MaterialTheme.colorScheme.secondary
    val tertiaryTone = MaterialTheme.colorScheme.tertiary
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainer
    val cardFill = MaterialTheme.colorScheme.surfaceContainerLowest
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val zeroLineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    fun layerColor(kind: PeqLayerKind): Color = when (kind) {
        PeqLayerKind.Base -> secondaryTone
        PeqLayerKind.User -> curveAccent
        PeqLayerKind.AutoEq -> tertiaryTone
        PeqLayerKind.Emulation -> curveAccent.copy(alpha = 0.78f)
    }

    val latestStudio by rememberUpdatedState(studio)
    val latestOnSelect by rememberUpdatedState(onSelectBand)
    val latestOnAdd by rememberUpdatedState(onAddBand)
    val latestOnDrag by rememberUpdatedState(onDragBand)
    val latestOnCommit by rememberUpdatedState(onCommitRam)

    var draggingBandId by remember { mutableStateOf<Long?>(null) }

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val axisLabelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 10.sp,
        color = mutedColor.copy(alpha = 0.85f),
    )
    val preampLabelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 10.sp,
        color = tertiaryTone,
    )

    val plotLeftPx = with(density) { 28.dp.toPx() }
    val plotTopPx = with(density) { 6.dp.toPx() }
    val plotRightInsetPx = with(density) { 6.dp.toPx() }
    val plotBottomInsetPx = with(density) { 18.dp.toPx() }

    val minHz = 20.0
    val maxHz = 20_000.0
    val logMin = log10(minHz)
    val logMax = log10(maxHz)

    val evalGrid = remember(studio.bands, studio.enabledLayers) {
        val baseSteps = 240
        val pts = ArrayList<Double>(baseSteps + 1 + studio.bands.size * 3)
        for (i in 0..baseSteps) {
            val t = i.toDouble() / baseSteps.toDouble()
            pts.add(10.0.pow(logMin + t * (logMax - logMin)))
        }
        // Merge band center frequencies +/-3% so narrow high-Q AutoEQ notches/peaks never alias or shimmer.
        for (b in studio.bands) {
            if (!b.enabled || b.layer == PeqLayerKind.Base || b.layer !in studio.enabledLayers) continue
            val fc = b.frequencyHz.toDouble()
            pts.add((fc * 0.97).coerceIn(minHz, maxHz))
            pts.add(fc.coerceIn(minHz, maxHz))
            pts.add((fc * 1.03).coerceIn(minHz, maxHz))
        }
        pts.sort()
        pts.toDoubleArray()
    }

    val curveEval = remember(evalGrid, studio.activeBands, studio.bands, studio.enabledLayers, studio.effectivePreampDb, studio.globalBypass) {
        val n = evalGrid.size
        val composite = FloatArray(n)
        var maxAbsDb = if (studio.globalBypass) 0f else abs(studio.effectivePreampDb)
        val active = studio.activeBands
        // Evaluate primary composite EQ transfer curve on the 0 dB axis so every band node sits directly on the curve.
        for (i in 0 until n) {
            val db = if (studio.globalBypass) {
                0f
            } else {
                ProPeqMath.compositeResponseDb(active, evalGrid[i], 0f)
            }
            composite[i] = db
            maxAbsDb = max(maxAbsDb, abs(db))
        }
        val autoEqBands = if (!studio.globalBypass && PeqLayerKind.AutoEq in studio.enabledLayers) {
            studio.bands.filter { it.layer == PeqLayerKind.AutoEq && it.enabled }
        } else {
            emptyList()
        }
        val hasNonAutoEqActive = active.any { it.layer != PeqLayerKind.AutoEq }
        // Draw separate AutoEQ overlay only when non-AutoEQ bands are also active (avoids redundant double line).
        val autoEqCurve = if (autoEqBands.isNotEmpty() && hasNonAutoEqActive) {
            FloatArray(n) { i ->
                val db = ProPeqMath.compositeResponseDb(autoEqBands, evalGrid[i], 0f)
                maxAbsDb = max(maxAbsDb, abs(db))
                db
            }
        } else {
            null
        }
        for (b in studio.bands) {
            if (b.layer != PeqLayerKind.Base && b.layer in studio.enabledLayers) {
                maxAbsDb = max(maxAbsDb, abs(b.gainDb))
            }
        }
        val dynamicRange = when {
            maxAbsDb > 18f -> 24f
            maxAbsDb > 15f -> 18f
            else -> 15f
        }
        Triple(composite, autoEqCurve, dynamicRange)
    }

    val latestYRangeDb by rememberUpdatedState(curveEval.third)

    fun plotWidth(totalW: Float): Float = (totalW - plotLeftPx - plotRightInsetPx).coerceAtLeast(1f)
    fun plotHeight(totalH: Float): Float = (totalH - plotTopPx - plotBottomInsetPx).coerceAtLeast(1f)

    fun freqToX(hz: Double, totalW: Float): Float {
        val norm = ((log10(hz.coerceIn(minHz, maxHz)) - logMin) / (logMax - logMin)).toFloat()
        return plotLeftPx + norm * plotWidth(totalW)
    }

    fun xToFreq(x: Float, totalW: Float): Float {
        val t = ((x - plotLeftPx) / plotWidth(totalW)).coerceIn(0f, 1f).toDouble()
        return 10.0.pow(logMin + t * (logMax - logMin)).toFloat()
    }

    fun dbToY(db: Float, totalH: Float, rangeDb: Float = latestYRangeDb): Float {
        val minDb = -rangeDb
        val maxDb = rangeDb
        val norm = (maxDb - db.coerceIn(minDb, maxDb)) / (maxDb - minDb)
        return plotTopPx + norm * plotHeight(totalH)
    }

    fun yToDb(y: Float, totalH: Float, rangeDb: Float = latestYRangeDb): Float {
        val minDb = -rangeDb
        val maxDb = rangeDb
        val norm = ((y - plotTopPx) / plotHeight(totalH)).coerceIn(0f, 1f)
        val lo = (-rangeDb).coerceAtLeast(-15f)
        val hi = rangeDb.coerceAtMost(15f)
        return (maxDb - norm * (maxDb - minDb)).coerceIn(lo, hi)
    }

    fun findNearest(pos: Offset, totalW: Float, totalH: Float, maxDistPx: Float): ProPeqBand? {
        var best: ProPeqBand? = null
        var bestDist = maxDistPx
        for (band in latestStudio.bands) {
            if (band.layer == PeqLayerKind.Base || band.layer !in latestStudio.enabledLayers) continue
            val d = hypot(pos.x - freqToX(band.frequencyHz.toDouble(), totalW), pos.y - dbToY(band.gainDb, totalH))
            if (d < bestDist) {
                bestDist = d
                best = band
            }
        }
        return best
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(252.dp),
        color = surfaceBg,
        shape = MaterialTheme.shapes.large,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 12.dp)
                .pointerInput(density) {
                    detectTapGestures { offset ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val hit = findNearest(offset, w, h, with(density) { 28.dp.toPx() })
                        if (hit != null) {
                            latestOnSelect(hit.id)
                        } else {
                            latestOnAdd(xToFreq(offset.x, w), yToDb(offset.y, h))
                        }
                    }
                }
                .pointerInput(density) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            val hit = findNearest(offset, w, h, with(density) { 32.dp.toPx() })
                            draggingBandId = hit?.id
                            if (hit != null) {
                                latestOnSelect(hit.id)
                                latestOnDrag(hit.id, xToFreq(offset.x, w), yToDb(offset.y, h))
                            }
                        },
                        onDrag = { change, _ ->
                            val id = draggingBandId ?: return@detectDragGestures
                            change.consume()
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            latestOnDrag(id, xToFreq(change.position.x, w), yToDb(change.position.y, h))
                        },
                        onDragEnd = {
                            if (draggingBandId != null) {
                                draggingBandId = null
                                latestOnCommit()
                            }
                        },
                        onDragCancel = {
                            if (draggingBandId != null) {
                                draggingBandId = null
                                latestOnCommit()
                            }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val plotRight = w - plotRightInsetPx
                val plotBottom = h - plotBottomInsetPx
                val (compositeDb, autoEqDb, yRangeDb) = curveEval
                val zeroY = dbToY(0f, h, yRangeDb)

                listOf(-18f, -12f, -6f, 0f, 6f, 12f, 18f)
                    .filter { abs(it) < yRangeDb }
                    .forEach { db ->
                        val y = dbToY(db, h, yRangeDb)
                        drawLine(
                            color = if (db == 0f) zeroLineColor else gridColor,
                            start = Offset(plotLeftPx, y),
                            end = Offset(plotRight, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                        val dbText = when {
                            db > 0f -> "+${db.toInt()}"
                            db < 0f -> "${db.toInt()}"
                            else -> "0"
                        }
                        val measured = textMeasurer.measure(dbText, style = axisLabelStyle)
                        val tx = (plotLeftPx - 5.dp.toPx() - measured.size.width).coerceAtLeast(0f)
                        val ty = (y - measured.size.height / 2f).coerceIn(0f, (plotBottom - measured.size.height).coerceAtLeast(0f))
                        drawText(measured, topLeft = Offset(tx, ty))
                    }

                listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0).forEach { hz ->
                    val x = freqToX(hz, w)
                    drawLine(
                        color = gridColor,
                        start = Offset(x, plotTopPx),
                        end = Offset(x, plotBottom),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                listOf(
                    50.0 to "50",
                    100.0 to "100",
                    500.0 to "500",
                    1000.0 to "1k",
                    5000.0 to "5k",
                    10000.0 to "10k",
                ).forEach { (hz, label) ->
                    val x = freqToX(hz, w)
                    val measured = textMeasurer.measure(label, style = axisLabelStyle)
                    val tx = (x - measured.size.width / 2f)
                        .coerceIn(plotLeftPx, (plotRight - measured.size.width).coerceAtLeast(plotLeftPx))
                    val ty = plotBottom + 3.dp.toPx()
                    drawText(measured, topLeft = Offset(tx, ty))
                }

                if (!studio.globalBypass && studio.effectivePreampDb < -0.05f) {
                    val py = dbToY(studio.effectivePreampDb, h, yRangeDb)
                    drawLine(
                        color = tertiaryTone.copy(alpha = 0.72f),
                        start = Offset(plotLeftPx, py),
                        end = Offset(plotRight, py),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f),
                    )
                    val preLabel = String.format(Locale.US, "Preamp %.1f dB", studio.effectivePreampDb)
                    val measured = textMeasurer.measure(preLabel, style = preampLabelStyle)
                    val padH = 4.dp.toPx()
                    val padV = 1.5.dp.toPx()
                    val badgeW = measured.size.width + padH * 2f
                    val badgeH = measured.size.height + padV * 2f
                    val badgeX = (plotRight - badgeW - 4.dp.toPx()).coerceAtLeast(plotLeftPx)
                    val badgeY = if (py - badgeH - 3.dp.toPx() >= plotTopPx) {
                        py - badgeH - 3.dp.toPx()
                    } else {
                        (py + 3.dp.toPx()).coerceAtMost(plotBottom - badgeH)
                    }
                    drawRoundRect(
                        color = surfaceBg.copy(alpha = 0.88f),
                        topLeft = Offset(badgeX, badgeY),
                        size = Size(badgeW, badgeH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    )
                    drawText(measured, topLeft = Offset(badgeX + padH, badgeY + padV))
                }

                val sel = studio.selectedBand
                if (sel != null && !studio.globalBypass && sel.enabled && sel.layer != PeqLayerKind.Base && sel.layer in studio.enabledLayers) {
                    val bellPath = Path().apply {
                        moveTo(plotLeftPx, zeroY)
                        for (i in evalGrid.indices) {
                            val hz = evalGrid[i]
                            val db = ProPeqMath.singleBandResponseDb(sel, hz)
                            lineTo(freqToX(hz, w), dbToY(db, h, yRangeDb))
                        }
                        lineTo(plotRight, zeroY)
                        close()
                    }
                    drawPath(path = bellPath, color = layerColor(sel.layer).copy(alpha = 0.14f))
                }

                if (autoEqDb != null) {
                    val autoEqPath = Path()
                    for (i in evalGrid.indices) {
                        val x = freqToX(evalGrid[i], w)
                        val y = dbToY(autoEqDb[i], h, yRangeDb)
                        if (i == 0) autoEqPath.moveTo(x, y) else autoEqPath.lineTo(x, y)
                    }
                    drawPath(
                        path = autoEqPath,
                        color = layerColor(PeqLayerKind.AutoEq).copy(alpha = 0.55f),
                        style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                val curveCol = if (studio.globalBypass) mutedColor.copy(alpha = 0.45f) else curveAccent
                val strokePath = Path()
                val fillPath = Path().apply { moveTo(plotLeftPx, zeroY) }

                for (i in evalGrid.indices) {
                    val x = freqToX(evalGrid[i], w)
                    val y = dbToY(compositeDb[i], h, yRangeDb)
                    if (i == 0) strokePath.moveTo(x, y) else strokePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                fillPath.lineTo(plotRight, zeroY)
                fillPath.close()

                drawPath(path = fillPath, color = curveCol.copy(alpha = 0.11f))
                drawPath(
                    path = strokePath,
                    color = curveCol,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                for (band in studio.bands) {
                    if (band.layer == PeqLayerKind.Base || band.layer !in studio.enabledLayers) continue
                    val cx = freqToX(band.frequencyHz.toDouble(), w)
                    val cy = dbToY(band.gainDb, h, yRangeDb)
                    val isSel = studio.selectedBandId == band.id
                    val isSolo = studio.soloBandId == band.id
                    val nodeCol = if (band.enabled && !studio.globalBypass) layerColor(band.layer) else mutedColor

                    if (isSel || isSolo) {
                        drawCircle(color = nodeCol.copy(alpha = 0.20f), radius = 12.dp.toPx(), center = Offset(cx, cy))
                    }
                    val r = if (isSel) 7.5.dp.toPx() else 6.dp.toPx()
                    drawCircle(color = if (isSel) nodeCol else cardFill, radius = r, center = Offset(cx, cy))
                    drawCircle(
                        color = nodeCol,
                        radius = r,
                        center = Offset(cx, cy),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
    }
}

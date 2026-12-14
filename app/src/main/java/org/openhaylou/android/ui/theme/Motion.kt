/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/**
 * Material 3 Expressive spring physics complementing `MotionScheme.expressive()`.
 */
object OpenHaylouExpressiveMotion {
    val cornerMorphSpring: SpringSpec<Dp> = spring(
        dampingRatio = 0.82f,
        stiffness = 480f,
    )

    val floatSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.85f,
        stiffness = 420f,
    )

    val colorSpring: SpringSpec<Color> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 500f,
    )
}

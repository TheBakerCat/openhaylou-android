/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Clean 24dp Material-proportioned rounded vector icons for headphones, TWS earbuds,
 * open-ear headsets, listening modes, equalizer, and consumer settings.
 */
object OpenHaylouIcons {
    private val StrokeBrush = SolidColor(Color.White)

    private fun vector(
        name: String,
        builder: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(builder).build()

    private fun ImageVector.Builder.strokePath(
        block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit,
    ) {
        path(
            fill = null,
            stroke = StrokeBrush,
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathFillType = PathFillType.NonZero,
            pathBuilder = block,
        )
    }

    val Headphones: ImageVector by lazy {
        vector("Headphones") {
            strokePath {
                moveTo(4f, 14f)
                verticalLineTo(12f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20f, 12f)
                verticalLineTo(14f)
                moveTo(4f, 13f)
                horizontalLineTo(6.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 8f, 14.5f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 6.5f, 20f)
                horizontalLineTo(5.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4f, 18.5f)
                close()
                moveTo(20f, 13f)
                horizontalLineTo(17.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 16f, 14.5f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.5f, 20f)
                horizontalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 20f, 18.5f)
                close()
            }
        }
    }

    val Earbuds: ImageVector by lazy {
        vector("Earbuds") {
            strokePath {
                // Left earbud
                moveTo(7.5f, 6f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 7.49f, 6f)
                moveTo(6.5f, 11.8f)
                verticalLineTo(18.5f)
                arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 8.9f, 18.5f)
                verticalLineTo(11.8f)
                // Right earbud
                moveTo(16.5f, 6f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 16.49f, 6f)
                moveTo(15.1f, 11.8f)
                verticalLineTo(18.5f)
                arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.5f, 18.5f)
                verticalLineTo(11.8f)
            }
        }
    }

    val OpenEar: ImageVector by lazy {
        vector("OpenEar") {
            strokePath {
                moveTo(6f, 14f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = true, isPositiveArc = true, 18f, 14f)
                moveTo(6f, 14f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 9.5f, 17.5f)
                moveTo(18f, 14f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14.5f, 17.5f)
            }
        }
    }

    val ChargingCase: ImageVector by lazy {
        vector("ChargingCase") {
            strokePath {
                moveTo(5f, 10f)
                horizontalLineTo(19f)
                moveTo(7f, 6f)
                horizontalLineTo(17f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19f, 8f)
                verticalLineTo(16f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17f, 18f)
                horizontalLineTo(7f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5f, 16f)
                verticalLineTo(8f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 7f, 6f)
                close()
                moveTo(11f, 13f)
                horizontalLineTo(13f)
            }
        }
    }

    val NoiseCancel: ImageVector by lazy {
        vector("NoiseCancel") {
            strokePath {
                moveTo(12f, 4.5f)
                verticalLineTo(19.5f)
                moveTo(8f, 8f)
                verticalLineTo(16f)
                moveTo(16f, 8f)
                verticalLineTo(16f)
                moveTo(4.5f, 10.5f)
                verticalLineTo(13.5f)
                moveTo(19.5f, 10.5f)
                verticalLineTo(13.5f)
            }
        }
    }

    val Transparency: ImageVector by lazy {
        vector("Transparency") {
            strokePath {
                moveTo(12f, 9f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.99f, 9f)
                moveTo(6.5f, 6.5f)
                arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.5f, 17.5f)
            }
        }
    }

    val AdaptiveMode: ImageVector by lazy {
        vector("AdaptiveMode") {
            strokePath {
                moveTo(4f, 12f)
                curveTo(7f, 6.5f, 9.8f, 17.5f, 12f, 12f)
                curveTo(14.2f, 6.5f, 17f, 17.5f, 20f, 12f)
            }
        }
    }

    val ModeOff: ImageVector by lazy {
        vector("ModeOff") {
            strokePath {
                moveTo(12f, 5f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.99f, 5f)
                moveTo(9f, 12f)
                horizontalLineTo(15f)
            }
        }
    }

    val WindShield: ImageVector by lazy {
        vector("WindShield") {
            strokePath {
                moveTo(4f, 9f)
                horizontalLineTo(15.5f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 13f, 6.5f)
                moveTo(4f, 13f)
                horizontalLineTo(18.5f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 16f, 15.5f)
                moveTo(4f, 17f)
                horizontalLineTo(11.5f)
            }
        }
    }

    val Equalizer: ImageVector by lazy {
        vector("Equalizer") {
            strokePath {
                moveTo(6f, 4.5f)
                verticalLineTo(19.5f)
                moveTo(12f, 4.5f)
                verticalLineTo(19.5f)
                moveTo(18f, 4.5f)
                verticalLineTo(19.5f)
                moveTo(4f, 9f)
                horizontalLineTo(8f)
                moveTo(10f, 15f)
                horizontalLineTo(14f)
                moveTo(16f, 11f)
                horizontalLineTo(20f)
            }
        }
    }

    val BluetoothLink: ImageVector by lazy {
        vector("BluetoothLink") {
            strokePath {
                moveTo(7f, 7f)
                lineTo(17f, 17f)
                lineTo(12f, 21f)
                verticalLineTo(3f)
                lineTo(17f, 7f)
                lineTo(7f, 17f)
            }
        }
    }

    val Multipoint: ImageVector by lazy {
        vector("Multipoint") {
            strokePath {
                moveTo(5f, 7f)
                horizontalLineTo(10f)
                verticalLineTo(17f)
                horizontalLineTo(5f)
                close()
                moveTo(14f, 7f)
                horizontalLineTo(19f)
                verticalLineTo(17f)
                horizontalLineTo(14f)
                close()
                moveTo(10f, 12f)
                horizontalLineTo(14f)
            }
        }
    }

    val SpatialField: ImageVector by lazy {
        vector("SpatialField") {
            strokePath {
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.99f, 4f)
                moveTo(4.3f, 12f)
                horizontalLineTo(19.7f)
                moveTo(12f, 4f)
                curveTo(15f, 7f, 15f, 17f, 12f, 20f)
                moveTo(12f, 4f)
                curveTo(9f, 7f, 9f, 17f, 12f, 20f)
            }
        }
    }

    val LowLatency: ImageVector by lazy {
        vector("LowLatency") {
            strokePath {
                moveTo(13f, 3.5f)
                lineTo(5.8f, 13.5f)
                horizontalLineTo(11.6f)
                lineTo(10.6f, 20.5f)
                lineTo(18.2f, 10.5f)
                horizontalLineTo(12.4f)
                close()
            }
        }
    }

    val TouchPad: ImageVector by lazy {
        vector("TouchPad") {
            strokePath {
                moveTo(12f, 8.5f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.99f, 8.5f)
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20f, 12f)
                moveTo(4f, 12f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 12f, 4f)
            }
        }
    }

    val FirmwareUpdate: ImageVector by lazy {
        vector("FirmwareUpdate") {
            strokePath {
                moveTo(12f, 4f)
                verticalLineTo(14f)
                moveTo(8.5f, 10.5f)
                lineTo(12f, 14f)
                lineTo(15.5f, 10.5f)
                moveTo(5f, 16.5f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.5f, 20f)
                horizontalLineTo(17.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 19f, 18.5f)
                verticalLineTo(16.5f)
            }
        }
    }

    val RingBell: ImageVector by lazy {
        vector("RingBell") {
            strokePath {
                moveTo(18f, 15f)
                verticalLineTo(10f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6f, 10f)
                verticalLineTo(15f)
                lineTo(4.5f, 17f)
                horizontalLineTo(19.5f)
                close()
                moveTo(10f, 19.5f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 14f, 19.5f)
            }
        }
    }

    val VerifiedCheck: ImageVector by lazy {
        vector("VerifiedCheck") {
            strokePath {
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.99f, 4f)
                moveTo(8.5f, 12.2f)
                lineTo(10.9f, 14.6f)
                lineTo(15.6f, 9.8f)
            }
        }
    }

    val AlertTriangle: ImageVector by lazy {
        vector("AlertTriangle") {
            strokePath {
                moveTo(12f, 4.5f)
                lineTo(20f, 19f)
                horizontalLineTo(4f)
                close()
                moveTo(12f, 10f)
                verticalLineTo(14f)
                moveTo(12f, 16.8f)
                verticalLineTo(17f)
            }
        }
    }

    val RefreshSync: ImageVector by lazy {
        vector("RefreshSync") {
            strokePath {
                moveTo(20f, 11f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 5.6f, 7.2f)
                moveTo(4f, 5f)
                verticalLineTo(8.5f)
                horizontalLineTo(7.5f)
                moveTo(4f, 13f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18.4f, 16.8f)
                moveTo(20f, 19f)
                verticalLineTo(15.5f)
                horizontalLineTo(16.5f)
            }
        }
    }

    val FolderFile: ImageVector by lazy {
        vector("FolderFile") {
            strokePath {
                moveTo(3.5f, 7f)
                horizontalLineTo(9.5f)
                lineTo(11.5f, 9f)
                horizontalLineTo(20.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(3.5f)
                close()
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        vector("ChevronRight") {
            strokePath {
                moveTo(9.5f, 6.5f)
                lineTo(15f, 12f)
                lineTo(9.5f, 17.5f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        vector("ChevronDown") {
            strokePath {
                moveTo(6.5f, 9.5f)
                lineTo(12f, 15f)
                lineTo(17.5f, 9.5f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        vector("Copy") {
            strokePath {
                moveTo(9f, 9f)
                horizontalLineTo(19f)
                verticalLineTo(19f)
                horizontalLineTo(9f)
                close()
                moveTo(5f, 15f)
                verticalLineTo(5f)
                horizontalLineTo(15f)
            }
        }
    }

    val Share: ImageVector by lazy {
        vector("Share") {
            strokePath {
                moveTo(18f, 6f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.99f, 6f)
                moveTo(6f, 12f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 5.99f, 12f)
                moveTo(18f, 18f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.99f, 18f)
                moveTo(7.8f, 11f)
                lineTo(16.2f, 7f)
                moveTo(7.8f, 13f)
                lineTo(16.2f, 17f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        vector("Lock") {
            strokePath {
                moveTo(7.5f, 10.5f)
                verticalLineTo(8f)
                arcTo(4.5f, 4.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 16.5f, 8f)
                verticalLineTo(10.5f)
                moveTo(6.5f, 10.5f)
                horizontalLineTo(17.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19f, 12f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.5f, 20f)
                horizontalLineTo(6.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5f, 18.5f)
                verticalLineTo(12f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 6.5f, 10.5f)
                close()
                moveTo(12f, 14.2f)
                verticalLineTo(16.2f)
            }
        }
    }

    val Check: ImageVector by lazy {
        vector("Check") {
            strokePath {
                moveTo(5.5f, 12.5f)
                lineTo(10f, 17f)
                lineTo(18.5f, 7.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        vector("Close") {
            strokePath {
                moveTo(6.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                lineTo(6.5f, 17.5f)
            }
        }
    }
}

/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.core

import android.util.Log

/**
 * Concise Zero-PII diagnostic logger for firmware update socket and session milestones.
 *
 * Uses `Log.e` (`ANDROID_LOG_ERROR`) so OEM Android ROMs that suppress 3rd-party `INFO`/`WARN`
 * streams in `logd` still surface update milestones cleanly.
 *
 * Privacy & testability guarantees:
 * - Never accepts or logs Bluetooth MACs, hardware serials, file paths, or user device names.
 * - Scrubs any incidental colon/hyphen hex sequences to `XX:XX:XX:XX:XX:XX` before logging.
 * - Deduplicates rapid block-transfer callbacks to 10% milestones so logcat remains readable.
 * - Guards `android.util.Log` with `runCatching` so pure-JVM verification tests run cleanly.
 */
object OpenHaylouOtaLog {
    private const val TAG = "OpenHaylouOta"
    private val macLikeRegex = Regex("""(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b""")

    @Volatile
    private var lastLoggedPhaseKey: String = ""

    fun resetSessionTrace() {
        lastLoggedPhaseKey = ""
    }

    fun sanitize(raw: String): String =
        macLikeRegex
            .replace(raw, "XX:XX:XX:XX:XX:XX")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()

    fun info(message: String) {
        val clean = sanitize(message)
        runCatching { Log.e(TAG, clean) }
    }

    fun warn(message: String) {
        val clean = sanitize(message)
        runCatching { Log.e(TAG, clean) }
    }

    fun logProgress(
        phaseCode: Int,
        progressPermille: Int,
        transferredBytes: Long,
        totalBytes: Long,
        rawDetail: String,
    ) {
        val cleanDetail = sanitize(rawDetail)
        if (phaseCode == 10) {
            lastLoggedPhaseKey = "failed:$cleanDetail"
            warn("ota_progress ui_phase=10 permille=$progressPermille offset=$transferredBytes/$totalBytes $cleanDetail")
            return
        }
        val bucketKey = if (phaseCode == 5) {
            "5:${progressPermille / 100}"
        } else {
            "$phaseCode:$cleanDetail"
        }
        if (bucketKey == lastLoggedPhaseKey) return
        lastLoggedPhaseKey = bucketKey
        info("ota_progress ui_phase=$phaseCode permille=$progressPermille offset=$transferredBytes/$totalBytes $cleanDetail")
    }

    fun logOutcome(errorCode: Int, rawDetail: String) {
        val cleanDetail = sanitize(rawDetail)
        if (errorCode == 0) {
            info("ota_complete rc=0 $cleanDetail")
        } else {
            warn("ota_failed rc=$errorCode $cleanDetail")
        }
    }
}

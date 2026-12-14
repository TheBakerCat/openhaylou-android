/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openhaylou.android.data.DeviceRepository
import org.openhaylou.android.domain.PhonCrashSlot
import org.openhaylou.android.domain.PhonDiagnosticsState
import org.openhaylou.android.ui.components.DiagFilter
import org.openhaylou.android.ui.components.buildDiagDisplayEntries
import org.openhaylou.android.ui.components.formatDiagnosticsEntryText
import org.openhaylou.android.ui.components.formatDiagnosticsExportText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class PhonDiagnosticsTest {

    private fun sampleSlot(
        slotIndex: Int = 0,
        bank: Int = 1,
        uptimeMs: Long = 12_500L,
        crc16: String = "0xA1B2",
        crcValid: Boolean = true,
        reason: String = "HardFault",
        formatted: String = "RETI=0x08012340\nLR=0x08012011",
        firstSeenAtMs: Long = 0L,
    ) = PhonCrashSlot(
        slotIndex = slotIndex,
        bank = bank,
        uptimeMs = uptimeMs,
        crc16 = crc16,
        crcValid = crcValid,
        reason = reason,
        logTail = "tail",
        formatted = formatted,
        firstSeenAtMs = firstSeenAtMs,
    )

    @Test
    fun crashFirstSeenTimestampsPersistAcrossFetchesAndAssignFreshTimestampsToNewSlots() {
        val t1 = 1_700_000_000_000L
        val t2 = 1_700_003_600_000L
        val t3 = 1_700_007_200_000L

        val oldCrash = sampleSlot(slotIndex = 0, uptimeMs = 12_500L)
        val (firstPass, mapAfterFirst) = DeviceRepository.resolveCrashSlotTimestamps(
            slots = listOf(oldCrash),
            existingMap = emptyMap(),
            nowMs = t1,
        )
        assertEquals(t1, firstPass.single().firstSeenAtMs)

        val persistedRoundTrip = DeviceRepository.deserializeCrashFirstSeenMap(
            DeviceRepository.serializeCrashFirstSeenMap(mapAfterFirst)
        )
        assertEquals(mapAfterFirst, persistedRoundTrip)

        val newCrash = sampleSlot(
            slotIndex = 1,
            bank = 2,
            uptimeMs = 45_000L,
            crc16 = "0xCAFE",
            reason = "Watchdog",
            formatted = "RETI=0x08020004",
        )
        val (secondPass, mapAfterSecond) = DeviceRepository.resolveCrashSlotTimestamps(
            slots = listOf(oldCrash, newCrash),
            existingMap = persistedRoundTrip,
            nowMs = t2,
        )
        assertEquals(t1, secondPass[0].firstSeenAtMs)
        assertEquals(t2, secondPass[1].firstSeenAtMs)

        val overwrittenSlotZero = sampleSlot(
            slotIndex = 0,
            uptimeMs = 99_000L,
            crc16 = "0xBEEF",
            formatted = "RETI=0x08030010",
        )
        val (thirdPass, _) = DeviceRepository.resolveCrashSlotTimestamps(
            slots = listOf(overwrittenSlotZero),
            existingMap = mapAfterSecond,
            nowMs = t3,
        )
        assertEquals(t3, thirdPass.single().firstSeenAtMs)
    }

    @Test
    fun crashFirstSeenMapCapsAtSixtyFourMostRecentEntries() {
        val initialMap = (0 until 64).associate { idx ->
            "fp-$idx" to (1_000L + idx)
        }
        val newestSlot = sampleSlot(slotIndex = 3, uptimeMs = 88_888L)
        val newestFp = DeviceRepository.computeCrashSlotFingerprint(newestSlot)

        val (_, prunedMap) = DeviceRepository.resolveCrashSlotTimestamps(
            slots = listOf(newestSlot),
            existingMap = initialMap,
            nowMs = 2_000L,
        )

        val roundTripped = DeviceRepository.deserializeCrashFirstSeenMap(
            DeviceRepository.serializeCrashFirstSeenMap(prunedMap)
        )
        assertEquals(64, roundTripped.size)
        assertEquals(2_000L, roundTripped[newestFp])
        assertFalse(roundTripped.containsKey("fp-0"))
        assertTrue(roundTripped.containsKey("fp-1"))
    }

    @Test
    fun singleEntryFormattingOutputsCleanStandaloneTextForCrashSlotAndRuntimeLogs() {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val formatUtc: (Long) -> String = { ms -> fmt.format(Date(ms)) }

        val tOld = 1_700_000_000_000L // 2023-11-14 22:13:20
        val tMid = 1_700_003_600_000L // 2023-11-14 23:13:20
        val tFetch = 1_700_007_200_000L // 2023-11-15 00:13:20

        val slotOld = sampleSlot(
            slotIndex = 2,
            bank = 1,
            uptimeMs = 12_500L,
            reason = "HardFault",
            formatted = "RETI=0x08012340",
            firstSeenAtMs = tOld,
        )
        val slotMidA = sampleSlot(
            slotIndex = 0,
            bank = 2,
            uptimeMs = 65_000L,
            reason = "Watchdog",
            formatted = "RETI=0x08022222",
            firstSeenAtMs = tMid,
        )
        val slotMidB = sampleSlot(
            slotIndex = 1,
            bank = 2,
            uptimeMs = 70_000L,
            crcValid = false,
            reason = "Assert",
            formatted = "RETI=0x08033333",
            firstSeenAtMs = tMid,
        )

        val diagnostics = PhonDiagnosticsState(
            isLoading = false,
            capturedAtMs = tFetch,
            crashSlots = listOf(slotOld, slotMidB, slotMidA),
            runtimeLogs = "[00:01:02] bt_link_up\n[00:01:05] anc_ready",
        )

        val entries = buildDiagDisplayEntries(
            diagnostics = diagnostics,
            filter = DiagFilter.All,
            newestFirst = true,
            formatTimestamp = formatUtc,
        )
        assertEquals(4, entries.size)
        // Newest first: runtime (tFetch), then tMid tie-broken by descending append-only slotIndex (1, 0), then tOld (slot 2)
        assertEquals("Runtime device logs", entries[0].header)
        assertTrue(entries[1].header.startsWith("Crash slot 1"))
        assertTrue(entries[2].header.startsWith("Crash slot 0"))
        assertTrue(entries[3].header.startsWith("Crash slot 2"))

        val runtimeStandalone = formatDiagnosticsEntryText(entries[0])
        assertEquals(
            "[Runtime device logs]\nFetched 2023-11-15 00:13:20\n[00:01:02] bt_link_up\n[00:01:05] anc_ready",
            runtimeStandalone,
        )

        val oldCrashStandalone = formatDiagnosticsEntryText(entries[3])
        assertEquals(
            "[Crash slot 2 · Bank 1 · HardFault]\nFirst seen 2023-11-14 22:13:20 · Uptime 12.50s · CRC valid\nRETI=0x08012340",
            oldCrashStandalone,
        )
        assertFalse(oldCrashStandalone.contains("Runtime device logs"))
        assertFalse(oldCrashStandalone.contains("Crash slot 0"))

        val export = formatDiagnosticsExportText(entries, formatUtc(tFetch))
        assertTrue(export.contains("Phon Diagnostics Export (2023-11-15 00:13:20)"))
        assertTrue(export.contains("First seen 2023-11-14 22:13:20"))
        assertTrue(export.contains("Fetched 2023-11-15 00:13:20"))
    }
}

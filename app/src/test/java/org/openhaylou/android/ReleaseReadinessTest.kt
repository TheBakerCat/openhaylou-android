/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openhaylou.android.core.FirmwareReleaseInfo
import org.openhaylou.android.core.GitHubReleaseUpdater
import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.core.SemVer
import org.openhaylou.android.core.UpdateCheckInterval
import org.openhaylou.android.data.DeviceRepository
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.EarSide
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.GestureAction
import org.openhaylou.android.domain.PhonCapabilities
import org.openhaylou.android.domain.TouchTrigger
import org.openhaylou.android.domain.TransportKind

class ReleaseReadinessTest {

    @Test
    fun gestureActionWireCodesMatchOfficialV158AndLibphon() {
        assertEquals(0x00, GestureAction.VoiceAssistant.wireAction)
        assertEquals(0x01, GestureAction.PlayPause.wireAction)
        assertEquals(0x02, GestureAction.PreviousTrack.wireAction)
        assertEquals(0x03, GestureAction.NextTrack.wireAction)
        assertEquals(0x04, GestureAction.VolumeUp.wireAction)
        assertEquals(0x05, GestureAction.VolumeDown.wireAction)
        assertEquals(0x06, GestureAction.CycleAnc.wireAction)
        assertEquals(0x07, GestureAction.ToggleGameMode.wireAction)
        assertEquals(0xFF, GestureAction.Disabled.wireAction)
    }

    @Test
    fun stockTelemetryOmitsFakeGesturesAndDecodesTouchSleepMode() {
        val engine = OpenHaylouCoreEngine()
        val stockNoGestures = engine.decodeTelemetrySnapshot(
            """
            bt_name=Haylou S35 ANC
            touch_sleep_mode=1
            """.trimIndent()
        )
        assertTrue(stockNoGestures.gestures.isEmpty())
        assertTrue(stockNoGestures.touchSleepModeEnabled)
        assertEquals("Unknown", stockNoGestures.resolvedFirmwareVersionDisplay)

        val x1WithGestures = engine.decodeTelemetrySnapshot(
            """
            bt_name=Haylou X1 2023
            fw_version=V1.0.5.0
            touch_sleep_mode=0
            gesture.0.1=255
            gesture.1.2=7
            """.trimIndent()
        )
        assertEquals("1.0.5.0", x1WithGestures.resolvedFirmwareVersionDisplay)
        assertFalse(x1WithGestures.touchSleepModeEnabled)
        assertEquals(2, x1WithGestures.gestures.size)
        assertEquals(EarSide.Left, x1WithGestures.gestures[0].side)
        assertEquals(TouchTrigger.DoubleTap, x1WithGestures.gestures[0].trigger)
        assertEquals(GestureAction.Disabled, x1WithGestures.gestures[0].action)
        assertEquals(EarSide.Right, x1WithGestures.gestures[1].side)
        assertEquals(TouchTrigger.TripleTap, x1WithGestures.gestures[1].trigger)
        assertEquals(GestureAction.ToggleGameMode, x1WithGestures.gestures[1].action)
    }

    @Test
    fun phonCapabilitiesExposeBuildInfoBankSwitchAndDeviceLogs() {
        val engine = OpenHaylouCoreEngine()
        val flags = (1L shl 35) or (1L shl 36) or (1L shl 37)
        val caps = PhonCapabilities(featureFlags = flags)
        assertTrue(caps.supportsBuildInfo)
        assertTrue(caps.supportsBankSwitch)
        assertTrue(caps.supportsDeviceLogs)

        val applied = engine.applyPhonCapabilities(DeviceCapabilities(), caps)
        assertTrue(applied.supportsBuildInfo)
        assertTrue(applied.supportsBankSwitch)
        assertTrue(applied.supportsDeviceLogs)
        assertFalse(applied.supportsTouchSleepMode)
    }

    @Test
    fun phonBuildInfoFormatsReleaseAndDirtyGitHashCorrectly() {
        val engine = OpenHaylouCoreEngine()
        val releaseTel = engine.decodeTelemetrySnapshot(
            """
            firmware_flavor=phon
            phon_has_build_info=1
            phon_build_major=0
            phon_build_minor=2
            phon_build_patch=0
            phon_build_is_release=1
            phon_build_is_dirty=0
            phon_build_str=0.2.0
            phon_model_name=Haylou S40
            phon_active_bank=2
            """.trimIndent()
        )
        assertEquals("v0.2.0", releaseTel.resolvedFirmwareVersionDisplay)
        assertEquals("Haylou S40", releaseTel.phonModelName)
        assertEquals(2, releaseTel.phonActiveBank)

        val devDirtyTel = engine.decodeTelemetrySnapshot(
            """
            firmware_flavor=phon
            phon_has_build_info=1
            phon_build_major=0
            phon_build_minor=2
            phon_build_patch=0
            phon_build_is_release=0
            phon_build_is_dirty=1
            phon_build_str=db39d4a
            """.trimIndent()
        )
        assertEquals("db39d4a-dirty", devDirtyTel.resolvedFirmwareVersionDisplay)
    }

    @Test
    fun dismissedCrashFingerprintPersistsAcrossReconnectsUntilNewCrash() {
        val reportA = "Slot 0 | Bank 1 | uptime=1234ms | reason=WDT | crc_valid: true"
        val initialA = DeviceRepository.evaluateCrashDumpReport(reportA, dismissedFingerprint = null)
        assertTrue(initialA.present)
        assertFalse(initialA.dismissed)
        assertTrue(initialA.crcValid)
        assertTrue(initialA.fingerprint.isNotBlank())

        // Persisted dismissed fingerprint keeps same crash dismissed across reconnects/tabs
        val persistedFp = initialA.fingerprint
        val reconnectedA = DeviceRepository.evaluateCrashDumpReport(reportA, dismissedFingerprint = persistedFp)
        assertTrue(reconnectedA.present)
        assertTrue(reconnectedA.dismissed)

        // A different new crash produces a different fingerprint and re-surfaces the banner
        val reportB = "Slot 1 | Bank 2 | uptime=9999ms | reason=ASSERT | crc_valid: true"
        val newCrashB = DeviceRepository.evaluateCrashDumpReport(reportB, dismissedFingerprint = persistedFp)
        assertTrue(newCrashB.present)
        assertFalse(newCrashB.dismissed)
        assertNotEquals(persistedFp, newCrashB.fingerprint)
    }

    @Test
    fun semverComparisonAndFirmwareUpdateAvailabilityAreAccurate() {
        val v020 = SemVer.parse("v0.2.0")!!
        val v020Rc1 = SemVer.parse("v0.2.0-rc.1")!!
        val v021 = SemVer.parse("0.2.1")!!
        assertTrue(v020 > v020Rc1)
        assertTrue(v021 > v020)
        assertEquals(0, v020.compareTo(SemVer.parse("0.2.0")!!))

        val devBuild = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.Phon,
            phonHasBuildInfo = true,
            phonBuildMajor = 0,
            phonBuildMinor = 2,
            phonBuildPatch = 0,
            phonBuildIsRelease = false,
            phonBuildStr = "db39d4a",
        )
        assertTrue(GitHubReleaseUpdater.isFirmwareUpdateAvailable("v0.2.0", devBuild))

        val releaseBuild = devBuild.copy(phonBuildIsRelease = true, phonBuildStr = "0.2.0")
        assertFalse(GitHubReleaseUpdater.isFirmwareUpdateAvailable("v0.2.0", releaseBuild))
        assertTrue(GitHubReleaseUpdater.isFirmwareUpdateAvailable("v0.2.1", releaseBuild))
    }

    @Test
    fun sha256SumsParsingAndVerificationRejectMissingOrMismatchedDigests() {
        val payload = "PHONOTA_TEST_PAYLOAD_BYTES".toByteArray(Charsets.UTF_8)
        val expectedHex = GitHubReleaseUpdater.sha256Hex(payload)
        val sumsText = """
            # Release checksums
            0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  other-file.zip
            $expectedHex  ./build/phon-s40-v0.2.0.phonota
        """.trimIndent()

        assertEquals(
            expectedHex,
            GitHubReleaseUpdater.parseSha256Sums(sumsText, "phon-s40-v0.2.0.phonota"),
        )
        assertNull(GitHubReleaseUpdater.parseSha256Sums(sumsText, "missing.phonota"))

        val release = FirmwareReleaseInfo(
            tagName = "v0.2.0",
            title = "v0.2.0",
            releaseNotes = "",
            publishedAt = "",
            assetName = "phon-s40-v0.2.0.phonota",
            downloadUrl = "https://example.invalid/fw.phonota",
            sha256SumsUrl = "https://example.invalid/SHA256SUMS.txt",
            sizeBytes = payload.size.toLong(),
        )

        val validUpdater = GitHubReleaseUpdater(
            fetchText = { sumsText },
            fetchBytes = { payload },
        )
        val validResult = validUpdater.downloadAndVerifyFirmware(release)
        assertTrue(validResult.isSuccess)
        assertTrue(payload.contentEquals(validResult.getOrThrow()))

        val mismatchUpdater = GitHubReleaseUpdater(
            fetchText = { sumsText },
            fetchBytes = { "TAMPERED_BYTES".toByteArray(Charsets.UTF_8) },
        )
        val mismatchResult = mismatchUpdater.downloadAndVerifyFirmware(release)
        assertTrue(mismatchResult.isFailure)
        assertTrue(mismatchResult.exceptionOrNull() is SecurityException)

        val missingEntryUpdater = GitHubReleaseUpdater(
            fetchText = { "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  unrelated.bin" },
            fetchBytes = { payload },
        )
        val missingEntryResult = missingEntryUpdater.downloadAndVerifyFirmware(release)
        assertTrue(missingEntryResult.isFailure)
        assertTrue(missingEntryResult.exceptionOrNull() is SecurityException)
    }

    @Test
    fun updateCheckIntervalsEnforceOffAndManualOnlyAndElapsedThresholds() {
        val now = 1_000_000_000L
        assertFalse(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.Off, 0L, now))
        assertFalse(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.ManualOnly, 0L, now))
        assertTrue(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.OnLaunch, now - 10L, now))

        val oneHour = 3_600_000L
        val twentyFiveHours = 25 * oneHour
        assertFalse(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.Daily, now - oneHour, now))
        assertTrue(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.Daily, now - twentyFiveHours, now))
        assertFalse(DeviceRepository.shouldRunAutoUpdateCheck(UpdateCheckInterval.Weekly, now - twentyFiveHours, now))
        assertTrue(
            DeviceRepository.shouldRunAutoUpdateCheck(
                UpdateCheckInterval.Weekly,
                now - (8L * 24L * oneHour),
                now,
            )
        )
    }

    @Test
    fun resolvePhonOtaBoardSlugMapsKnownBoardsAndRejectsUnknownOrStock() {
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(18, null))
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(null, "S40"))
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(18, "Haylou S40"))
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(null, "Phon-S40"))
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(null, "Haylou S40 (Phon)"))

        assertEquals("generic-br28", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(null, "Phon-BR28"))
        assertEquals("generic-br28", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(0, "generic_br28"))
        assertEquals("generic-br28", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(0, "Phon Generic BR28"))
        assertEquals("generic-br28", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(18, "Phon Generic BR28"))

        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(null, null))
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(0, null))
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(0, "Haylou S35 ANC"))
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(18, "Unknown Board"))
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(11, "Haylou Flowbuds N55"))

        val stockS40 = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.StockHaylou,
            localBluetoothName = "Haylou S40",
        )
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(stockS40, 18))

        val renamedPhonS40 = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.Phon,
            localBluetoothName = "Studio Headphones",
            phonModelName = "Haylou S40",
            phonModelId = 18,
        )
        assertEquals("s40", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(renamedPhonS40))

        val phonBr28 = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.Phon,
            localBluetoothName = "Phon-BR28",
            phonModelName = "Phon Generic BR28",
            phonModelId = 0,
        )
        assertEquals("generic-br28", GitHubReleaseUpdater.resolvePhonOtaBoardSlug(phonBr28))

        val unknownPhon = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.Phon,
            localBluetoothName = "Phon Device",
            phonModelName = "Phon Custom Board",
            phonModelId = 18,
        )
        assertNull(GitHubReleaseUpdater.resolvePhonOtaBoardSlug(unknownPhon))
    }

    @Test
    fun multiBoardReleaseSelectsMatchingBoardPhonotaAndRejectsUnknownOrMissingChecksums() {
        val multiBoardReleaseJson = """
            {
              "tag_name": "v0.2.0",
              "name": "v0.2.0",
              "body": "Multi-board Phon release",
              "published_at": "2026-12-14T00:00:00Z",
              "draft": false,
              "assets": [
                {
                  "name": "phon-s40-0.2.0.phonota",
                  "browser_download_url": "https://example.invalid/phon-s40-0.2.0.phonota",
                  "size": 1024
                },
                {
                  "name": "phon-generic-br28-0.2.0.phonota",
                  "browser_download_url": "https://example.invalid/phon-generic-br28-0.2.0.phonota",
                  "size": 2048
                },
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://example.invalid/SHA256SUMS.txt",
                  "size": 256
                }
              ]
            }
        """.trimIndent()

        val s40Parsed = GitHubReleaseUpdater.parseFirmwareReleaseJson(multiBoardReleaseJson, "s40")
        assertNotNull(s40Parsed)
        assertEquals("phon-s40-0.2.0.phonota", s40Parsed!!.assetName)

        val br28Parsed = GitHubReleaseUpdater.parseFirmwareReleaseJson(multiBoardReleaseJson, "generic-br28")
        assertNotNull(br28Parsed)
        assertEquals("phon-generic-br28-0.2.0.phonota", br28Parsed!!.assetName)

        assertNull(GitHubReleaseUpdater.parseFirmwareReleaseJson(multiBoardReleaseJson, null))
        assertNull(GitHubReleaseUpdater.parseFirmwareReleaseJson(multiBoardReleaseJson, "other-board"))

        val s40Digest = GitHubReleaseUpdater.sha256Hex("S40_BYTES".toByteArray())
        val br28Digest = GitHubReleaseUpdater.sha256Hex("BR28_BYTES".toByteArray())
        val fullSums = """
            $s40Digest  phon-s40-0.2.0.phonota
            $br28Digest  phon-generic-br28-0.2.0.phonota
        """.trimIndent()
        val s40OnlySums = "$s40Digest  phon-s40-0.2.0.phonota"

        val fullUpdater = GitHubReleaseUpdater(
            fetchText = { url ->
                if (url == GitHubReleaseUpdater.FW_RELEASE_URL) multiBoardReleaseJson else fullSums
            },
        )
        val br28Tel = DeviceTelemetryState(
            firmwareFlavor = FirmwareFlavor.Phon,
            phonHasBuildInfo = true,
            phonBuildMajor = 0,
            phonBuildMinor = 1,
            phonBuildPatch = 0,
            phonBuildIsRelease = true,
            phonModelName = "Phon Generic BR28",
            phonModelId = 0,
        )
        val br28Update = fullUpdater.checkFirmwareUpdate(br28Tel).getOrThrow()
        assertNotNull(br28Update)
        assertEquals("phon-generic-br28-0.2.0.phonota", br28Update!!.assetName)

        val s40Tel = br28Tel.copy(phonModelName = "Haylou S40", phonModelId = 18)
        val s40Update = fullUpdater.checkFirmwareUpdate(s40Tel).getOrThrow()
        assertNotNull(s40Update)
        assertEquals("phon-s40-0.2.0.phonota", s40Update!!.assetName)

        val unknownBoardTel = br28Tel.copy(phonModelName = "Phon Unknown Board", phonModelId = 18)
        assertNull(fullUpdater.checkFirmwareUpdate(unknownBoardTel).getOrThrow())

        val stockTel = br28Tel.copy(firmwareFlavor = FirmwareFlavor.StockHaylou, phonModelName = "Haylou S40")
        assertNull(fullUpdater.checkFirmwareUpdate(stockTel).getOrThrow())

        val missingBr28SumUpdater = GitHubReleaseUpdater(
            fetchText = { url ->
                if (url == GitHubReleaseUpdater.FW_RELEASE_URL) multiBoardReleaseJson else s40OnlySums
            },
        )
        assertNull(missingBr28SumUpdater.checkFirmwareUpdate(br28Tel).getOrThrow())
    }

    @Test
    fun rcspOta0x8eDiagnosticsSurfaceBlockContextAndMessage() {
        val engine = OpenHaylouCoreEngine()
        val earlyFail = engine.friendlyOtaFailureMessage(
            errorCode = 12,
            rawDetail = "step=TransferringBlocks code=12 status=142 e5=3 msg=Incompatible stock flash/bank layout (0x8E REMOTE_FILE_NOT_MATCH after 3 header reads; verify stock S40 v1.0.3.0)",
        )
        assertTrue(earlyFail.contains("Incompatible stock flash/bank layout"))
        assertTrue(earlyFail.contains("status=142"))
        assertTrue(earlyFail.contains("e5=3"))

        val midTransferFail = engine.friendlyOtaFailureMessage(
            errorCode = 12,
            rawDetail = "step=TransferringBlocks code=12 status=142 e5=42 msg=Transfer aborted by headphones (0x8E after 42 blocks, 21504 bytes; RFCOMM read timeout or flash mismatch)",
        )
        assertTrue(midTransferFail.contains("Transfer aborted by headphones"))
        assertTrue(midTransferFail.contains("RFCOMM read timeout"))
        assertTrue(midTransferFail.contains("status=142"))
        assertTrue(midTransferFail.contains("e5=42"))
    }

    @Test
    fun lastDeviceRecordRoundTripsOpaqueIdsAndRejectsRawMacPii() {
        val stock = DeviceRepository.LastDeviceRecord(
            stableId = "bt:a1b2c3d4",
            displayName = "Haylou S40",
            firmwareFlavor = FirmwareFlavor.StockHaylou,
            transportKind = TransportKind.ClassicRfcomm,
            pid = 0x22,
            modelId = 18,
        )
        val encoded = DeviceRepository.serializeLastDeviceRecord(stock)
        val decoded = DeviceRepository.deserializeLastDeviceRecord(encoded)
        assertEquals(stock, decoded)

        val piiRejected = DeviceRepository.deserializeLastDeviceRecord(
            "AA:BB:CC:DD:EE:FF\tHaylou S40\tStockHaylou\tClassicRfcomm\t34\t18"
        )
        assertNull(piiRejected)
    }
}

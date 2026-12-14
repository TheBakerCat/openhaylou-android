/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.data.DeviceRepository
import org.openhaylou.android.domain.AutoEqParser
import org.openhaylou.android.domain.Bs2bPreset
import org.openhaylou.android.domain.BuiltInEqPreset
import org.openhaylou.android.domain.ConvolverBuiltinPreset
import org.openhaylou.android.domain.EcosystemKeyCodec
import org.openhaylou.android.domain.LedIndicatorMode
import org.openhaylou.android.domain.MultipointPolicy
import org.openhaylou.android.domain.PhonAudioMode
import org.openhaylou.android.domain.PhonAuracastState
import org.openhaylou.android.domain.PhonCodec
import org.openhaylou.android.domain.PhonSmartAncConfig
import org.openhaylou.android.domain.PhonWindMode
import org.openhaylou.android.domain.PairingProtoState
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.PeripheralsConfigState
import org.openhaylou.android.domain.ProPeqBand
import org.openhaylou.android.domain.ProPeqMath
import org.openhaylou.android.domain.SoundMarketPreset
import org.openhaylou.android.domain.TargetEmulationPreset
import org.openhaylou.android.domain.parseAuracastBroadcastCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class EcosystemKeyCodecTest {

    @Test
    fun parseKey_accepts64CharHexWithOptionalSeparatorsAndPrefix() {
        val expected = ByteArray(32) { idx -> (idx * 7 + 3).toByte() }
        val hex = EcosystemKeyCodec.formatHex(expected)
        assertEquals(64, hex.length)

        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(hex, 32))
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(hex.lowercase(), 32))
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey("0x$hex", 32))

        val colonFormatted = hex.chunked(2).joinToString(":")
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey("  $colonFormatted\n", 32))

        val hyphenFormatted = hex.chunked(8).joinToString("-")
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(hyphenFormatted, 32))
    }

    @Test
    fun parseKey_accepts44CharGoogleConsoleBase64AndUrlSafeBase64() {
        // 32-byte sample P-256 Anti-Spoofing Private Key with bytes exercising + / = in Base64
        val expected = ByteArray(32) { idx ->
            when (idx) {
                0 -> 0xFB.toByte()
                1 -> 0xEF.toByte()
                2 -> 0xFF.toByte()
                31 -> 0x3F.toByte()
                else -> (idx * 13 + 5).toByte()
            }
        }
        val stdBase64 = Base64.getEncoder().encodeToString(expected)
        assertEquals(44, stdBase64.length)
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(stdBase64, 32))
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(" $stdBase64 \n", 32))

        // Unpadded standard Base64 (43 chars)
        val unpadded = stdBase64.trimEnd('=')
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(unpadded, 32))

        // URL-safe Base64 (- and _)
        val urlSafe = Base64.getUrlEncoder().encodeToString(expected)
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(urlSafe, 32))
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(urlSafe.trimEnd('='), 32))
    }

    @Test
    fun parseKey_accepts28ByteAppleKeyHexAndBase64() {
        val expected = EcosystemKeyCodec.generateRandomKey(28)
        val hex = EcosystemKeyCodec.formatHex(expected)
        assertEquals(56, hex.length)
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(hex, 28))

        val b64 = Base64.getEncoder().encodeToString(expected)
        assertEquals(40, b64.length)
        assertArrayEquals(expected, EcosystemKeyCodec.parseKey(b64, 28))
    }

    @Test
    fun parseKey_rejectsInvalidLengthsAndCorruptedInputs() {
        assertNull(EcosystemKeyCodec.parseKey("", 32))
        assertNull(EcosystemKeyCodec.parseKey("   ", 32))
        assertNull(EcosystemKeyCodec.parseKey("ABCDEF", 32))
        // 32-byte key rejected when 28 bytes expected
        val key32 = EcosystemKeyCodec.generateRandomKey(32)
        assertNull(EcosystemKeyCodec.parseKey(EcosystemKeyCodec.formatHex(key32), 28))
        assertNull(EcosystemKeyCodec.parseKey(Base64.getEncoder().encodeToString(key32), 28))
        // Invalid characters
        assertNull(EcosystemKeyCodec.parseKey("Z".repeat(64), 32))
        assertNull(EcosystemKeyCodec.parseKey("!!!invalid_base64!!!", 32))
        // Non-canonical padding bits in 44-char Base64
        val badPad = "A".repeat(42) + "B="
        assertNull(EcosystemKeyCodec.parseKey(badPad, 32))
    }

    @Test
    fun pairingProtoDefaultTxPowerIsMinus22DbmAndClampsCleanly() {
        val defaults = PairingProtoState()
        assertEquals(-22, defaults.fastPairTxPowerDbm)
        val generated = EcosystemKeyCodec.generateRandomKey(32)
        assertNotNull(EcosystemKeyCodec.parseKey(EcosystemKeyCodec.formatHex(generated), 32))

        // Unconfigured -60 dBm simulator snapshot heals to -22 dBm
        val healed = DeviceRepository.parsePairingProtoSnapshotKv(
            "pair_has=1\npair_fp_en=0\npair_fp_mid=000000\npair_fp_tx=-60\n"
        )
        assertNotNull(healed)
        assertEquals(-22, healed!!.fastPairTxPowerDbm)

        // Configured TX power clamps into -40..+4 dBm slider range
        val configured = DeviceRepository.parsePairingProtoSnapshotKv(
            "pair_has=1\npair_fp_en=1\npair_fp_mid=DB1AFB\npair_fp_tx=-24\n"
        )
        assertNotNull(configured)
        assertEquals(-24, configured!!.fastPairTxPowerDbm)
    }

    @Test
    fun normalizeFastPairModelId_validates6HexAndRejectsZeroes() {
        assertEquals("A1B2C3", EcosystemKeyCodec.normalizeFastPairModelId("a1b2c3"))
        assertEquals("112233", EcosystemKeyCodec.normalizeFastPairModelId("0x112233"))
        assertNull(EcosystemKeyCodec.normalizeFastPairModelId("000000"))
        assertNull(EcosystemKeyCodec.normalizeFastPairModelId("0x000000"))
        assertNull(EcosystemKeyCodec.normalizeFastPairModelId("1234"))
        assertNull(EcosystemKeyCodec.normalizeFastPairModelId("GGGGGG"))
    }

    @Test
    fun peripheralsDefaultsAndSnapshotHydration_matchFirmware0x03AndHealZeroMask() {
        val defaults = PeripheralsConfigState()
        assertEquals(LedIndicatorMode.Standard, defaults.ledMode)
        assertTrue(defaults.ledRedEnabled)
        assertTrue(defaults.ledWhiteEnabled)

        val hydrated = DeviceRepository.parsePeripheralsSnapshotKv(
            """
            periph_has=1
            periph_idle_to_standby_sec=120
            periph_layflat_to_deep_sec=2400
            periph_wom_threshold_mg=55
            periph_gestures_mask=7
            periph_touch_flags=11
            periph_palm_hold_ms_x10=30
            periph_palm_duck_pct=65
            periph_led_mode=1
            periph_led_brightness_pct=80
            periph_led_color_mask=2
            periph_imu_flags=9
            periph_auto_off_minutes=45
            """.trimIndent(),
        )
        assertNotNull(hydrated)
        assertEquals(120, hydrated!!.idleToStandbySec)
        assertEquals(2400, hydrated.layflatToDeepSec)
        assertEquals(300, hydrated.palmHoldMs)
        assertEquals(65, hydrated.palmDuckPct)
        assertEquals(LedIndicatorMode.Minimal, hydrated.ledMode)
        assertEquals(80, hydrated.ledBrightnessPct)
        assertFalse(hydrated.ledRedEnabled)
        assertTrue(hydrated.ledWhiteEnabled)
        assertTrue(hydrated.imuWearEnabled)
        assertFalse(hydrated.imuWearPause)
        assertTrue(hydrated.imuHeadShakeStcGate)
        assertEquals(45, hydrated.autoOffMinutes)

        // Corrupted KV with color_mask == 0 and brightness == 0 auto-heals to Red+White & 40%
        val healed = DeviceRepository.parsePeripheralsSnapshotKv(
            "periph_has=1\nperiph_led_mode=2\nperiph_led_brightness_pct=0\nperiph_led_color_mask=0\n",
        )
        assertNotNull(healed)
        assertEquals(LedIndicatorMode.Standard, healed!!.ledMode)
        assertEquals(40, healed.ledBrightnessPct)
        assertTrue(healed.ledRedEnabled)
        assertTrue(healed.ledWhiteEnabled)

        // Missing periph_has returns null without overwriting existing state
        assertNull(DeviceRepository.parsePeripheralsSnapshotKv("bt_name=Haylou S40 (Phon)\nperiph_has=0\n"))
    }

    @Test
    fun connectHydration_hydratesPeqPsychoConvolverAndEcosystemFromSnapshotKv() {
        val snapshotKv = """
            firmware_flavor=phon
            peq_has=1
            peq_flags=6
            peq_solo_mode=0
            peq_solo_slot=0
            peq_active_bands=8
            peq_preamp_l=-4.5
            peq_preamp_r=-4.5
            peq_sr_hz=96000
            psycho_has=1
            psycho_loud_en=1
            psycho_ref_spl=83
            psycho_loud_pct=70
            psycho_bs2b=2
            psycho_ms_width_pct=115
            psycho_tube_en=1
            psycho_tube_drive_pct=40
            psycho_pbass_en=1
            psycho_pbass_blend_pct=50
            psycho_pbass_cutoff_hz=95
            conv_has=1
            conv_en=1
            conv_ch=2
            conv_wet_pct=85
            conv_gain_db_x10=-15
            conv_loaded_taps=512
            conv_max_taps=1024
            conv_sr_hz=48000
            mp_has=1
            mp_enabled=1
            mp_policy=1
            mp_active_slot=1
            mp_host_count=2
            mp_host_0=1|-52|Pixel 9 Pro
            mp_host_1=11|-48|MacBook Pro
            pair_has=1
            pair_fp_en=1
            pair_sp_en=1
            pair_fp_key=1
            pair_fp_disc=1
            pair_fp_mid=A1B2C3
            pair_fp_tx=-16
            pair_sp_int=300
            pair_sp_name=Haylou S40 Studio
            fm_has=1
            fm_siren=1
            fm_siren_vol=85
            fm_siren_rem=42
            fm_apple_en=1
            fm_google_en=1
            fm_wake_en=1
            fm_apple_key=1
            fm_google_key=1
            fm_wake_s=600
            fm_burst_s=5
            fm_tx_dbm=-4
            fm_rot_min=30
        """.trimIndent()

        // 0x14 Studio PEQ (flags=6 -> AutoPreamp=1, Dirty=1, Bypass=0, FactoryComp=0)
        // Legacy FW snapshot without peq_bands while peq_active_bands=8 preserves wire preamp (-4.5 dB) instead of clobbering to 0 dB
        val peq = DeviceRepository.parsePeqStudioSnapshotKv(snapshotKv)
        assertNotNull(peq)
        assertFalse(peq!!.globalBypass)
        assertTrue(peq.autoPreampEnabled)
        assertTrue(peq.ramDirty)
        assertFalse(PeqLayerKind.Base in peq.enabledLayers)
        assertEquals(-4.5f, peq.effectivePreampDb, 0.01f)

        // Manual Preamp mode (flags=4 -> AutoPreamp=0, Dirty=1) hydrates wire peq_preamp_l directly
        val manualPeq = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=4\npeq_active_bands=3\npeq_preamp_l=-4.5\n"
        )
        assertNotNull(manualPeq)
        assertFalse(manualPeq!!.autoPreampEnabled)
        assertEquals(-4.5f, manualPeq.manualPreampDb, 0.01f)
        assertEquals(-4.5f, manualPeq.effectivePreampDb, 0.01f)

        // Fresh uninitialized headset/simulator (active=0, flags=8 -> FactoryComp only) keeps AutoPreamp true
        val freshPeq = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=8\npeq_active_bands=0\npeq_preamp_l=0\n"
        )
        assertNotNull(freshPeq)
        assertTrue(freshPeq!!.autoPreampEnabled)
        assertFalse(freshPeq.ramDirty)
        assertTrue(PeqLayerKind.Base in freshPeq.enabledLayers)

        // 0x15 Psychoacoustics
        val psy = DeviceRepository.parsePsychoacousticsSnapshotKv(snapshotKv)
        assertNotNull(psy)
        assertTrue(psy!!.fletcherMunsonEnabled)
        assertEquals(83, psy.referenceSplDb)
        assertEquals(70, psy.loudnessStrengthPct)
        assertEquals(Bs2bPreset.Cmoy, psy.bs2bPreset)
        assertEquals(115, psy.midSideWidthPct)
        assertTrue(psy.warmTubeEnabled)
        assertEquals(40, psy.warmTubeDrivePct)
        assertTrue(psy.psychoBassEnabled)
        assertEquals(50, psy.psychoBassBlendPct)
        assertEquals(95, psy.psychoBassCutoffHz)

        // 0x16 Convolver
        val conv = DeviceRepository.parseConvolverSnapshotKv(snapshotKv)
        assertNotNull(conv)
        assertTrue(conv!!.enabled)
        assertEquals(85, conv.wetPct)
        assertEquals(-15, conv.gainDbX10)
        assertEquals(512, conv.loadedTaps)
        assertEquals("Headset IR (512 taps)", conv.loadedIrName)

        // 0x25 Multipoint
        val mp = DeviceRepository.parseMultipointSnapshotKv(snapshotKv)
        assertNotNull(mp)
        assertTrue(mp!!.enabled)
        assertEquals(MultipointPolicy.LastActiveWins, mp.policy)
        assertEquals(1, mp.activeSlot)
        assertEquals(2, mp.hosts.size)
        assertEquals("MacBook Pro", mp.hosts[1].name)
        assertTrue(mp.hosts[1].activeAudioSource)

        // 0x26 Pairing Proto
        val pp = DeviceRepository.parsePairingProtoSnapshotKv(snapshotKv)
        assertNotNull(pp)
        assertTrue(pp!!.fastPairEnabled)
        assertTrue(pp.swiftPairEnabled)
        assertTrue(pp.fastPairKeyLoaded)
        assertTrue(pp.fastPairDiscoverableOnly)
        assertEquals("A1B2C3", pp.fastPairModelIdHex)
        assertEquals(-16, pp.fastPairTxPowerDbm)
        assertEquals("Haylou S40 Studio", pp.swiftPairName)

        // 0x27 Find-My
        val fm = DeviceRepository.parseFindMySnapshotKv(snapshotKv)
        assertNotNull(fm)
        assertTrue(fm!!.sirenActive)
        assertEquals(85, fm.sirenVolumePct)
        assertEquals(42, fm.sirenRemainingSec)
        assertTrue(fm.appleHaystackEnabled)
        assertTrue(fm.googleFmdnEnabled)
        assertTrue(fm.periodicWakeEnabled)
        assertTrue(fm.appleKeyLoaded)
        assertTrue(fm.googleKeyLoaded)
        assertEquals(600, fm.wakeIntervalSec)
        assertEquals(30, fm.keyRotationMin)
    }

    @Test
    fun presetPickerAndBypass_syncCleanlyIntoProPeqStudioWithoutLayerClobber() {
        // Default Studio state boots flat (empty bands, selectedBandId=null, nextBandId=1L) while displaying stock Base (10)
        assertTrue(PeqStudioState.initial().bands.isEmpty())
        assertEquals(PeqStudioState.StockBaseProfile.size, PeqStudioState.initial().layerCount(PeqLayerKind.Base))
        assertEquals(10, PeqStudioState.StockBaseProfile.size)

        // Start with Emulation bands present
        val emuPreset = TargetEmulationPreset.BuiltIn.first()
        var nextId = 10L
        val emuBands = emuPreset.bands.map { it.copy(id = nextId++) }
        val baseStudio = PeqStudioState.initial().copy(
            bands = PeqStudioState.defaultBands() + emuBands,
            nextBandId = nextId,
        )

        // Applying Rock preset updates User layer with non-zero ISO peaking bands while preserving Emulation
        val rockGains = DeviceRepository.presetTenBandGainsDb(BuiltInEqPreset.Rock)
        val afterRock = DeviceRepository.applyTenBandCurveToStudio(baseStudio, rockGains)
        assertEquals(emuBands.size, afterRock.layerCount(PeqLayerKind.Emulation))
        assertEquals(10, afterRock.layerCount(PeqLayerKind.Base))
        assertTrue(afterRock.bands.none { it.layer == PeqLayerKind.Base })
        assertEquals(rockGains.count { it != 0 }, afterRock.layerCount(PeqLayerKind.User))
        assertTrue(afterRock.ramDirty)
        assertTrue(afterRock.effectivePreampDb < -1f)

        // Applying Balanced (all 0 dB) clears User layer cleanly without clobbering Emulation
        val flatGains = DeviceRepository.presetTenBandGainsDb(BuiltInEqPreset.Default)
        val afterFlat = DeviceRepository.applyTenBandCurveToStudio(afterRock, flatGains)
        assertEquals(0, afterFlat.layerCount(PeqLayerKind.User))
        assertEquals(emuBands.size, afterFlat.layerCount(PeqLayerKind.Emulation))

        // SoundMarket CinemaSub curve maps into non-zero User bands
        val cinemaGains = DeviceRepository.soundMarketTenBandGainsDb(SoundMarketPreset.CinemaSub)
        val afterCinema = DeviceRepository.applyTenBandCurveToStudio(afterFlat, cinemaGains)
        assertTrue(afterCinema.layerCount(PeqLayerKind.User) > 0)

        // Global Bypass keeps all enabled band definitions intact (enabled = true); bypass is sent via 0x14 flag
        val bypassed = afterCinema.copy(globalBypass = true).withRecomputedPreamp()
        val txBandsBypass = DeviceRepository.txBandsForStudio(bypassed)
        assertEquals(afterCinema.bands.size, txBandsBypass.size)
        assertTrue(txBandsBypass.all { it.enabled })

        // Solo keeps all enabled bands intact and maps soloBandId -> Isolate (2) + wire slot index
        val targetSoloBand = afterCinema.bands[1]
        val soloStudio = afterCinema.copy(soloBandId = targetSoloBand.id).withRecomputedPreamp()
        val txBandsSolo = DeviceRepository.txBandsForStudio(soloStudio)
        assertEquals(afterCinema.bands.size, txBandsSolo.size)
        val (soloMode, soloSlot) = DeviceRepository.soloWireForStudio(soloStudio, txBandsSolo)
        assertEquals(2, soloMode)
        assertEquals(1, soloSlot)

        // Snapshot hydration maps peq_solo_mode=2 & peq_solo_slot=1 back to targetSoloBand.id
        val hydratedSolo = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=10\npeq_solo_mode=2\npeq_solo_slot=1\npeq_active_bands=${txBandsSolo.size}\npeq_preamp_l=-3.0\n",
            afterCinema,
        )
        assertNotNull(hydratedSolo)
        assertEquals(targetSoloBand.id, hydratedSolo!!.soloBandId)
    }

    @Test
    fun convolverBuiltinPresets_encodeDecodeAndAutoLabelDefaultTaps() {
        ConvolverBuiltinPreset.entries.forEach { preset ->
            val encoded = preset.encodePresetWetArg(75)
            val (decodedPreset, decodedWet) = ConvolverBuiltinPreset.decodePresetWetArg(encoded)
            assertEquals(preset, decodedPreset)
            assertEquals(75, decodedWet)
        }
        val (plainPreset, plainWet) = ConvolverBuiltinPreset.decodePresetWetArg(65)
        assertNull(plainPreset)
        assertEquals(65, plainWet)

        val autoNearfield = DeviceRepository.parseConvolverSnapshotKv(
            "conv_has=1\nconv_en=1\nconv_wet_pct=100\nconv_loaded_taps=256\nconv_max_taps=1024\nconv_sr_hz=48000\n"
        )
        assertNotNull(autoNearfield)
        assertTrue(autoNearfield!!.enabled)
        assertEquals(256, autoNearfield.loadedTaps)
        assertEquals("Studio Nearfield", autoNearfield.loadedIrName)

        val warmRoom = DeviceRepository.parseConvolverSnapshotKv(
            "conv_has=1\nconv_en=1\nconv_wet_pct=85\nconv_loaded_taps=384\nconv_max_taps=1024\nconv_sr_hz=48000\n"
        )
        assertNotNull(warmRoom)
        assertEquals("Warm Room", warmRoom!!.loadedIrName)
    }

    @Test
    fun autoEqParserAndHighQAutoPreamp_accurateWithoutDoubleDrop() {
        val rawTxt = """
            Preamp: -6.2 dB
            Filter 1: OFF None
            Filter 2: ON None Fc 0 Hz Gain 0 dB
            Filter 3: ON LOWSHELF Fc 105Hz Gain +4.2dB
            Filter 4: ON PEAKING Fc 3173 Hz Gain 6.0 dB BW Oct 1.0
            Filter 5: ON HIGHSHELF Fc 10000 Hz Gain -1.5 dB
            Filter 6: ON LPF Fc 16000 Hz
            Filter 7: ON NOTCH Fc 6000 Hz Q 8.0
        """.trimIndent()
        val parsed = AutoEqParser.parse(rawTxt, maxBands = 54, startId = 100L)
        assertEquals(5, parsed.size)
        assertEquals(PeqFilterType.LowShelf, parsed[0].type)
        assertEquals(105f, parsed[0].frequencyHz, 0.01f)
        assertEquals(4.2f, parsed[0].gainDb, 0.01f)
        assertEquals(0.7071f, parsed[0].q, 0.001f)

        assertEquals(PeqFilterType.Peaking, parsed[1].type)
        assertEquals(3173f, parsed[1].frequencyHz, 0.01f)
        assertEquals(6.0f, parsed[1].gainDb, 0.01f)
        assertEquals(1.4142f, parsed[1].q, 0.01f)

        assertEquals(PeqFilterType.HighShelf, parsed[2].type)
        assertEquals(0.7071f, parsed[2].q, 0.001f)

        assertEquals(PeqFilterType.LowPass, parsed[3].type)
        assertEquals(0.7071f, parsed[3].q, 0.001f)

        assertEquals(PeqFilterType.Notch, parsed[4].type)
        assertEquals(8.0f, parsed[4].q, 0.01f)

        // Case-insensitive JSON skips None & Fc=0 and applies non-peaking default Q=0.7071
        val rawJson = """
            [
              {"Type": "None", "Fc": 1000, "Gain": 3.0},
              {"Type": "PK", "Fc": 0, "Gain": 3.0},
              {"Type": "HIGH_SHELF", "Frequency": 8000, "Gain_Db": 2.5, "Enabled": true}
            ]
        """.trimIndent()
        val jsonParsed = AutoEqParser.parse(rawJson, maxBands = 10, startId = 200L)
        assertEquals(1, jsonParsed.size)
        assertEquals(PeqFilterType.HighShelf, jsonParsed[0].type)
        assertEquals(8000f, jsonParsed[0].frequencyHz, 0.01f)
        assertEquals(2.5f, jsonParsed[0].gainDb, 0.01f)
        assertEquals(0.7071f, jsonParsed[0].q, 0.001f)

        // High-Q narrow peak (Q=10 at odd frequency 3173 Hz) is captured accurately by computeAutoPreampDb
        val narrowPeakBand = ProPeqBand(
            id = 1L,
            layer = PeqLayerKind.AutoEq,
            enabled = true,
            type = PeqFilterType.Peaking,
            frequencyHz = 3173f,
            q = 10f,
            gainDb = 7.5f,
        )
        val autoPreamp = ProPeqMath.computeAutoPreampDb(listOf(narrowPeakBand))
        assertEquals(-7.5f, autoPreamp, 0.15f)

        // Snapshot hydration with AutoPreamp=1 does NOT double-drop preamp even if wire peq_preamp_l=-10.0
        val studioWithBoost = PeqStudioState.initial().copy(
            bands = listOf(
                ProPeqBand(
                    id = 50L,
                    layer = PeqLayerKind.AutoEq,
                    enabled = true,
                    type = PeqFilterType.Peaking,
                    frequencyHz = 1000f,
                    q = 2.0f,
                    gainDb = 4.0f,
                )
            ),
            enabledLayers = setOf(PeqLayerKind.Base, PeqLayerKind.User, PeqLayerKind.AutoEq),
            autoPreampEnabled = true,
        ).withRecomputedPreamp()
        assertEquals(-4.0f, studioWithBoost.effectivePreampDb, 0.1f)
        val hydrated = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=10\npeq_active_bands=1\npeq_preamp_l=-10.0\n",
            studioWithBoost,
        )
        assertNotNull(hydrated)
        assertTrue(hydrated!!.autoPreampEnabled)
        assertEquals(-4.0f, hydrated.effectivePreampDb, 0.1f)
    }

    @Test
    fun studioDefaults_sampleAutoEqPreampAndBaseExclusion_matchFirmwareContract() {
        // 1. Studio boots completely flat with no phantom User bands
        val init = PeqStudioState.initial()
        assertTrue(init.bands.isEmpty())
        assertNull(init.selectedBandId)
        assertEquals(1L, init.nextBandId)
        assertEquals(0f, init.effectivePreampDb, 0.001f)
        assertEquals(10, PeqStudioState.StockBaseProfile.size)
        assertEquals(10, init.layerCount(PeqLayerKind.Base))
        // Stock mode 5 Custom EQ base (0.00 dB global gain)
        assertEquals(130f, PeqStudioState.StockBaseProfile[1].frequencyHz, 0.01f)
        assertEquals(2.0f, PeqStudioState.StockBaseProfile[1].gainDb, 0.01f)
        assertEquals(-8.0f, PeqStudioState.StockBaseProfile[7].gainDb, 0.01f)
        assertEquals(10000f, PeqStudioState.StockBaseProfile[9].frequencyHz, 0.01f)
        assertEquals(-5.0f, PeqStudioState.StockBaseProfile[9].gainDb, 0.01f)

        // 2. AutoEqParser.parseWithPreamp preserves Preamp: -4.6 dB header + all SAMPLE_S40_PROFILE bands
        val parsed = AutoEqParser.parseWithPreamp(AutoEqParser.SAMPLE_S40_PROFILE, maxBands = 54, startId = 1L)
        assertNotNull(parsed.preampDb)
        assertEquals(-4.6f, parsed.preampDb!!, 0.01f)
        assertEquals(6, parsed.bands.size)
        assertEquals(PeqFilterType.LowShelf, parsed.bands[0].type)
        assertEquals(105f, parsed.bands[0].frequencyHz, 0.01f)
        assertEquals(4.2f, parsed.bands[0].gainDb, 0.01f)

        // 3. txBandsForStudio strictly excludes PeqLayerKind.Base even if Base bands are injected
        val withBaseAndAutoEq = init.copy(
            bands = PeqStudioState.StockBaseProfile + parsed.bands,
            enabledLayers = PeqLayerKind.entries.toSet(),
        ).withRecomputedPreamp()
        val tx = DeviceRepository.txBandsForStudio(withBaseAndAutoEq)
        assertEquals(parsed.bands.size, tx.size)
        assertTrue(tx.none { it.layer == PeqLayerKind.Base })

        // 4. withRecomputedPreamp() on SAMPLE_S40_PROFILE matches firmware non-BASE auto_db (peak ~4.2 dB @ low shelf)
        val expectedAutoDb = ProPeqMath.computeAutoPreampDb(parsed.bands)
        assertEquals(expectedAutoDb, withBaseAndAutoEq.effectivePreampDb, 0.01f)
        assertTrue(withBaseAndAutoEq.effectivePreampDb in -4.6f..-3.9f)

        // 5. parsePeqStudioSnapshotKv keeps Base synced via peq_factory_comp KV key
        val compOff = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=10\npeq_factory_comp=0\npeq_active_bands=6\npeq_preamp_l=-4.2\n",
            withBaseAndAutoEq,
        )
        assertNotNull(compOff)
        assertFalse(PeqLayerKind.Base in compOff!!.enabledLayers)
        assertEquals(expectedAutoDb, compOff.effectivePreampDb, 0.01f)
    }

    @Test
    fun autoPreampToggleManualSliderLayerSafetyAndHardwareCap_behaveCleanly() {
        val parsed = AutoEqParser.parseWithPreamp(AutoEqParser.SAMPLE_S40_PROFILE, maxBands = 54, startId = 1L)
        val withBoost = PeqStudioState.initial().copy(
            bands = parsed.bands,
            enabledLayers = PeqLayerKind.entries.toSet(),
            nextBandId = 10L,
        ).withRecomputedPreamp()
        assertTrue(withBoost.autoPreampEnabled)
        assertTrue(withBoost.effectivePreampDb < -3.5f)

        // 1. Toggling Auto-Preamp OFF resets manualPreampDb & effectivePreampDb to 0 dB immediately
        val autoOff = DeviceRepository.applyToggleAutoPreamp(withBoost, enabled = false)
        assertFalse(autoOff.autoPreampEnabled)
        assertEquals(0f, autoOff.manualPreampDb, 0.001f)
        assertEquals(0f, autoOff.effectivePreampDb, 0.001f)

        // 2. Setting Manual Preamp applies exact snapped dB headroom
        val manualDialed = DeviceRepository.applyManualPreamp(autoOff, -3.54f)
        assertFalse(manualDialed.autoPreampEnabled)
        assertEquals(-3.5f, manualDialed.manualPreampDb, 0.001f)
        assertEquals(-3.5f, manualDialed.effectivePreampDb, 0.001f)

        // Re-enabling Auto-Preamp clears manualPreampDb and restores computed headroom
        val autoBackOn = DeviceRepository.applyToggleAutoPreamp(manualDialed, enabled = true)
        assertTrue(autoBackOn.autoPreampEnabled)
        assertEquals(0f, autoBackOn.manualPreampDb, 0.001f)
        assertEquals(withBoost.effectivePreampDb, autoBackOn.effectivePreampDb, 0.01f)

        // 3. Tapping Base NEVER hijacks activeEditLayer; disabling current activeEditLayer moves to an enabled editable layer
        val afterBaseOff = DeviceRepository.applyToggleLayer(withBoost, PeqLayerKind.Base)
        assertFalse(PeqLayerKind.Base in afterBaseOff.enabledLayers)
        assertEquals(PeqLayerKind.User, afterBaseOff.activeEditLayer)

        val afterBaseOn = DeviceRepository.applyToggleLayer(afterBaseOff, PeqLayerKind.Base)
        assertTrue(PeqLayerKind.Base in afterBaseOn.enabledLayers)
        assertEquals(PeqLayerKind.User, afterBaseOn.activeEditLayer)

        val afterUserOff = DeviceRepository.applyToggleLayer(afterBaseOn, PeqLayerKind.User)
        assertFalse(PeqLayerKind.User in afterUserOff.enabledLayers)
        assertTrue(afterUserOff.activeEditLayer != PeqLayerKind.Base)
        assertTrue(afterUserOff.activeEditLayer in afterUserOff.enabledLayers)

        // Adding a band when activeEditLayer was stale/Base or disabled ALWAYS creates a visible enabled editable band
        val brokenState = PeqStudioState.initial().copy(
            enabledLayers = setOf(PeqLayerKind.Base),
            activeEditLayer = PeqLayerKind.Base,
        )
        val afterAdd = DeviceRepository.applyAddBand(brokenState, 1200f, 3.0f)
        assertNotNull(afterAdd)
        assertEquals(PeqLayerKind.User, afterAdd!!.bands.single().layer)
        assertTrue(PeqLayerKind.User in afterAdd.enabledLayers)
        assertEquals(PeqLayerKind.User, afterAdd.activeEditLayer)

        // 4. Hardware slot budget: caps at 54 when Base is enabled, 64 when Base is disabled
        var studioWithBase = PeqStudioState.initial()
        for (i in 1..54) {
            val next = DeviceRepository.applyAddBand(studioWithBase, 100f + i * 50f, 1.0f)
            assertNotNull("Expected band $i to fit with Base enabled", next)
            studioWithBase = next!!
        }
        assertEquals(54, studioWithBase.bands.size)
        assertNull(DeviceRepository.applyAddBand(studioWithBase, 2000f, 1.0f))

        // Disabling Base frees the remaining 10 hardware slots up to 64 total
        var studioNoBase = DeviceRepository.applyToggleLayer(studioWithBase, PeqLayerKind.Base)
        for (i in 55..64) {
            val next = DeviceRepository.applyAddBand(studioNoBase, 100f + i * 50f, 1.0f)
            assertNotNull("Expected band $i to fit with Base disabled", next)
            studioNoBase = next!!
        }
        assertEquals(64, studioNoBase.bands.size)
        assertNull(DeviceRepository.applyAddBand(studioNoBase, 4000f, 1.0f))
    }

    @Test
    fun smartAncConfigDefaults_matchPhonFirmwareDefaults() {
        val cfg = PhonSmartAncConfig()
        assertFalse(cfg.antiShockEnabled)
        assertFalse(cfg.humEnabled)
        assertEquals(55, cfg.quietMinFbPct)
        assertEquals(PhonWindMode.Auto, cfg.windMode)
    }

    @Test
    fun peqBandsWireHydrationLayerTagPackingAndPrefsRoundTrip() {
        // 1. Layer-tag bit packing into types[i]: bits [3:0] = filter type, bits [5:4] = layerTag (1=User, 2=AutoEq, 3=Emulation)
        val packedUserPeak = OpenHaylouCoreEngine.packBandTypeWithLayer(PeqFilterType.Peaking, PeqLayerKind.User)
        assertEquals(0x10, packedUserPeak)
        assertEquals(0, packedUserPeak and 0x0F)
        assertEquals(1, (packedUserPeak shr 4) and 0x03)

        val packedAutoEqShelf = OpenHaylouCoreEngine.packBandTypeWithLayer(PeqFilterType.LowShelf, PeqLayerKind.AutoEq)
        assertEquals(0x21, packedAutoEqShelf)
        assertEquals(1, packedAutoEqShelf and 0x0F)
        assertEquals(2, (packedAutoEqShelf shr 4) and 0x03)

        val packedEmuNotch = OpenHaylouCoreEngine.packBandTypeWithLayer(PeqFilterType.Notch, PeqLayerKind.Emulation)
        assertEquals(0x35, packedEmuNotch)
        assertEquals(5, packedEmuNotch and 0x0F)
        assertEquals(3, (packedEmuNotch shr 4) and 0x03)

        // 2. Hydrating real bands from firmware peq_bands KV (slot:ch:en:layer:type:freq:q:gain;...)
        val cachedBase = PeqStudioState.initial().copy(
            activeAutoEqName = "Harman S40",
            activeEmulationName = "Warm Reference",
        )
        val hydratedKv = """
            peq_has=1
            peq_flags=10
            peq_solo_mode=0
            peq_solo_slot=0
            peq_active_bands=3
            peq_preamp_l=-4.5
            peq_bands_hydrated=1
            peq_bands=0:3:1:1:0:250.0:1.41:3.0;1:3:1:2:1:105.0:0.71:4.2;2:3:0:3:2:10000.0:0.75:-1.5
        """.trimIndent()
        val hydrated = DeviceRepository.parsePeqStudioSnapshotKv(hydratedKv, cachedBase)
        assertNotNull(hydrated)
        assertEquals(3, hydrated!!.bands.size)
        assertEquals(3, hydrated.savedFlashBands.size)
        assertEquals(PeqLayerKind.User, hydrated.bands[0].layer)
        assertEquals(PeqFilterType.Peaking, hydrated.bands[0].type)
        assertTrue(hydrated.bands[0].enabled)
        assertEquals(250f, hydrated.bands[0].frequencyHz, 0.01f)
        assertEquals(3.0f, hydrated.bands[0].gainDb, 0.01f)

        assertEquals(PeqLayerKind.AutoEq, hydrated.bands[1].layer)
        assertEquals(PeqFilterType.LowShelf, hydrated.bands[1].type)
        assertTrue(hydrated.bands[1].enabled)
        assertEquals(105f, hydrated.bands[1].frequencyHz, 0.01f)
        assertEquals(0.71f, hydrated.bands[1].q, 0.01f)
        assertEquals(4.2f, hydrated.bands[1].gainDb, 0.01f)

        assertEquals(PeqLayerKind.Emulation, hydrated.bands[2].layer)
        assertEquals(PeqFilterType.HighShelf, hydrated.bands[2].type)
        assertFalse(hydrated.bands[2].enabled)
        assertEquals("Harman S40", hydrated.activeAutoEqName)
        assertEquals("Warm Reference", hydrated.activeEmulationName)
        assertTrue(hydrated.effectivePreampDb < -3.8f)

        // 3. Explicit empty peq_bands with peq_bands_hydrated=1 & peq_active_bands=0 clears cached bands cleanly
        val cleared = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=8\npeq_active_bands=0\npeq_preamp_l=0\npeq_bands_hydrated=1\npeq_bands=\n",
            hydrated,
        )
        assertNotNull(cleared)
        assertTrue(cleared!!.bands.isEmpty())
        assertTrue(cleared.savedFlashBands.isEmpty())
        assertNull(cleared.activeAutoEqName)
        assertNull(cleared.activeEmulationName)

        // 4. Older FW returning empty peq_bands while peq_active_bands>0 preserves cached bands instead of wiping
        val legacyPreserved = DeviceRepository.parsePeqStudioSnapshotKv(
            "peq_has=1\npeq_flags=10\npeq_active_bands=3\npeq_preamp_l=-4.5\npeq_bands=\n",
            hydrated,
        )
        assertNotNull(legacyPreserved)
        assertEquals(3, legacyPreserved!!.bands.size)

        // 5. SharedPreferences serialization round-trip preserves bands, layers, labels, and preamp mode
        val manualState = hydrated.copy(
            autoPreampEnabled = false,
            manualPreampDb = -3.2f,
        ).withRecomputedPreamp()
        val encoded = DeviceRepository.serializePeqStudioForPrefs(manualState)
        val decoded = DeviceRepository.deserializePeqStudioFromPrefs(encoded)
        assertNotNull(decoded)
        assertEquals(3, decoded!!.bands.size)
        assertFalse(decoded.autoPreampEnabled)
        assertEquals(-3.2f, decoded.manualPreampDb, 0.01f)
        assertEquals(-3.2f, decoded.effectivePreampDb, 0.01f)
        assertEquals("Harman S40", decoded.activeAutoEqName)
        assertEquals("Warm Reference", decoded.activeEmulationName)
        assertEquals(PeqLayerKind.AutoEq, decoded.bands[1].layer)
        assertEquals(PeqFilterType.LowShelf, decoded.bands[1].type)
    }

    @Test
    fun phonTelemetryDecodesCodecSampleRateVbusAndAuracastState() {
        val engine = OpenHaylouCoreEngine()
        val uacSnap = engine.decodeTelemetrySnapshot(
            """
            firmware_flavor=phon
            phon_audio_mode=0
            phon_codec=7
            phon_sample_rate_hz=48000
            phon_vbus_present=1
            phon_auracast_state=3
            phon_broadcast_id=4478566
            """.trimIndent()
        )
        assertEquals(PhonCodec.UacPcm, uacSnap.phonCodec)
        assertEquals(48000, uacSnap.phonSampleRateHz)
        assertTrue(uacSnap.phonVbusPresent)
        assertEquals("USB-C Audio (UAC) · 48 kHz", uacSnap.phonTransportPillLabel)
        assertEquals(PhonAuracastState.CodeRequired, uacSnap.phonAuracastStatus)
        assertEquals(4478566L, uacSnap.phonBroadcastId)

        val cisSnap = engine.decodeTelemetrySnapshot(
            "firmware_flavor=phon\nphon_audio_mode=2\nphon_codec=4\nphon_sample_rate_hz=0\nphon_vbus_present=0\n"
        )
        assertEquals(PhonCodec.Lc3Cis, cisSnap.phonCodec)
        assertFalse(cisSnap.phonVbusPresent)
        assertEquals("LE Audio (LC3)", cisSnap.phonTransportPillLabel)

        val bisSnap = engine.decodeTelemetrySnapshot(
            "firmware_flavor=phon\nphon_audio_mode=3\nphon_codec=5\nphon_sample_rate_hz=0\nphon_auracast_state=4\n"
        )
        assertEquals(PhonCodec.Lc3Bis, bisSnap.phonCodec)
        assertEquals(PhonAuracastState.Playing, bisSnap.phonAuracastStatus)
        assertEquals("Auracast (LC3 BIS)", bisSnap.phonTransportPillLabel)

        val ldacSnap = engine.decodeTelemetrySnapshot(
            "firmware_flavor=phon\nphon_audio_mode=0\nphon_codec=3\nphon_sample_rate_hz=96000\n"
        )
        assertEquals(PhonCodec.Ldac, ldacSnap.phonCodec)
        assertEquals("LDAC · 96 kHz", ldacSnap.phonTransportPillLabel)
    }

    @Test
    fun parseAuracastBroadcastCode_supportsUtf8ZeroPadAnd32Hex() {
        assertNull(parseAuracastBroadcastCode(""))
        assertNull(parseAuracastBroadcastCode("12345678901234567"))

        val pass = parseAuracastBroadcastCode("MyPass")
        assertNotNull(pass)
        assertEquals(16, pass!!.size)
        assertEquals('M'.code.toByte(), pass[0])
        assertEquals('s'.code.toByte(), pass[5])
        for (i in 6 until 16) {
            assertEquals(0.toByte(), pass[i])
        }

        val hexBytes = ByteArray(16) { idx -> (idx + 0x10).toByte() }
        val hexStr = "0x" + EcosystemKeyCodec.formatHex(hexBytes).chunked(4).joinToString("-")
        val parsedHex = parseAuracastBroadcastCode(hexStr)
        assertNotNull(parsedHex)
        assertArrayEquals(hexBytes, parsedHex)
    }

    @Test
    fun stage2_syncMetadataAndRollbackDecodeInEngine() {
        val engine = OpenHaylouCoreEngine()
        val rolledSnap = engine.decodeTelemetrySnapshot(
            """
            firmware_flavor=phon
            phon_state_rev=42
            phon_pending=0
            phon_rolled_back=1
            anc_mode=1
            anc_depth=0
            wind_reduction=1
            battery_headset=84
            """.trimIndent()
        )
        assertEquals(84, rolledSnap.battery.headsetPercent)
        assertTrue(rolledSnap.windNoiseReduction)
    }
}

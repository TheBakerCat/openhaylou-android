/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

enum class PeqFilterType(val wireCode: Int, val shortCode: String, val label: String) {
    Peaking(0, "PK", "Peak"),
    LowShelf(1, "LS", "Low Shelf"),
    HighShelf(2, "HS", "High Shelf"),
    LowPass(3, "LP", "Low Pass"),
    HighPass(4, "HP", "High Pass"),
    Notch(5, "NO", "Notch"),
    BandPass(6, "BP", "Band Pass"),
    AllPass(7, "AP", "All Pass"),
}

enum class PeqLayerKind(val label: String) {
    Base("Base"),
    User("User"),
    AutoEq("AutoEQ"),
    Emulation("Emulation"),
}

data class ProPeqBand(
    val id: Long,
    val layer: PeqLayerKind = PeqLayerKind.User,
    val enabled: Boolean = true,
    val type: PeqFilterType = PeqFilterType.Peaking,
    val frequencyHz: Float = 1000f,
    val q: Float = 1.41f,
    val gainDb: Float = 0f,
)

data class PeqStudioState(
    val bands: List<ProPeqBand> = defaultBands(),
    val savedFlashBands: List<ProPeqBand> = defaultBands(),
    val enabledLayers: Set<PeqLayerKind> = PeqLayerKind.entries.toSet(),
    val activeEditLayer: PeqLayerKind = PeqLayerKind.User,
    val autoPreampEnabled: Boolean = true,
    val manualPreampDb: Float = 0f,
    val effectivePreampDb: Float = 0f,
    val globalBypass: Boolean = false,
    val soloBandId: Long? = null,
    val selectedBandId: Long? = null,
    val activeAutoEqName: String? = null,
    val activeEmulationName: String? = null,
    val ramDirty: Boolean = false,
    val nextBandId: Long = 1L,
) {
    val activeBands: List<ProPeqBand>
        get() {
            if (globalBypass) return emptyList()
            return bands.filter { b ->
                b.enabled &&
                    b.layer != PeqLayerKind.Base &&
                    b.layer in enabledLayers &&
                    (soloBandId == null || b.id == soloBandId)
            }.take(MAX_BANDS)
        }

    val selectedBand: ProPeqBand?
        get() = selectedBandId?.let { id -> bands.firstOrNull { it.id == id } }

    fun layerCount(layer: PeqLayerKind): Int =
        if (layer == PeqLayerKind.Base) StockBaseProfile.size else bands.count { it.layer == layer }

    fun withRecomputedPreamp(): PeqStudioState {
        val pre = when {
            globalBypass -> 0f
            autoPreampEnabled -> ProPeqMath.computeAutoPreampDb(activeBands)
            else -> manualPreampDb.coerceIn(-24f, 0f)
        }
        return copy(effectivePreampDb = pre)
    }

    companion object {
        const val MAX_BANDS = 64

        /**
         * Read-only representation of the 10-band Haylou S40 stock acoustic driver curve
         * (verbatim stock v1.0.3.0 `mode 5` Custom EQ base, `0.00 dB` global gain, from
         * `s40_driver_curve.c`). Owned by firmware in hardware slots 54..63 and NEVER transmitted
         * via Studio `txBandsForStudio()`.
         */
        val StockBaseProfile: List<ProPeqBand> = listOf(
            ProPeqBand(-1L, PeqLayerKind.Base, true, PeqFilterType.HighPass, 30f, 0.70f, 0.0f),
            ProPeqBand(-2L, PeqLayerKind.Base, true, PeqFilterType.LowShelf, 130f, 1.50f, 2.0f),
            ProPeqBand(-3L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 130f, 0.45f, -5.5f),
            ProPeqBand(-4L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 265f, 0.70f, -5.5f),
            ProPeqBand(-5L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 700f, 1.00f, -2.0f),
            ProPeqBand(-6L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 1100f, 1.10f, -2.5f),
            ProPeqBand(-7L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 2500f, 2.20f, -2.0f),
            ProPeqBand(-8L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 6200f, 3.00f, -8.0f),
            ProPeqBand(-9L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 8000f, 4.00f, -1.5f),
            ProPeqBand(-10L, PeqLayerKind.Base, true, PeqFilterType.Peaking, 10000f, 4.00f, -5.0f),
        )

        fun defaultBands(): List<ProPeqBand> = emptyList()

        fun initial(): PeqStudioState = PeqStudioState().withRecomputedPreamp()
    }
}

data class TargetEmulationPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val bands: List<ProPeqBand>,
) {
    companion object {
        val BuiltIn: List<TargetEmulationPreset> = listOf(
            TargetEmulationPreset(
                id = "harman_2018",
                name = "Harman Over-Ear 2018",
                subtitle = "Controlled sub-bass shelf with balanced upper-mid presence",
                bands = listOf(
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.LowShelf, 105f, 0.71f, 3.2f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 220f, 1.10f, -1.8f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 2900f, 1.40f, 2.4f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.HighShelf, 9500f, 0.75f, 1.1f),
                ),
            ),
            TargetEmulationPreset(
                id = "studio_diffuse",
                name = "Studio Reference Diffuse",
                subtitle = "Flat midband with restrained bass for analytical mixing",
                bands = listOf(
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.LowShelf, 85f, 0.70f, -1.5f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 340f, 1.20f, -1.0f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 3600f, 1.80f, 1.5f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.HighShelf, 11000f, 0.80f, 0.8f),
                ),
            ),
            TargetEmulationPreset(
                id = "warm_audiophile",
                name = "Warm Reference",
                subtitle = "Gentle low-mid warmth and relaxed 6 kHz sibilance",
                bands = listOf(
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.LowShelf, 120f, 0.65f, 2.5f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 1800f, 1.10f, 0.8f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 6200f, 2.40f, -2.6f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.HighShelf, 12000f, 0.70f, -1.0f),
                ),
            ),
            TargetEmulationPreset(
                id = "vocal_monitor",
                name = "Vocal Monitor",
                subtitle = "Intimate presence band with clean sub-bass roll-off",
                bands = listOf(
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.HighPass, 35f, 0.71f, 0f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 250f, 1.30f, -2.0f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 2400f, 1.20f, 3.0f),
                    ProPeqBand(0, PeqLayerKind.Emulation, true, PeqFilterType.Peaking, 5200f, 2.00f, 1.2f),
                ),
            ),
        )
    }
}

enum class Bs2bPreset(val label: String) {
    Off("Off"),
    Default700("700 Hz"),
    Cmoy("CMoy"),
    JMeier("JMeier"),
}

data class PsychoacousticsState(
    val fletcherMunsonEnabled: Boolean = false,
    val referenceSplDb: Int = 80,
    val loudnessStrengthPct: Int = 55,
    val bs2bPreset: Bs2bPreset = Bs2bPreset.Off,
    val midSideWidthPct: Int = 100,
    val warmTubeEnabled: Boolean = false,
    val warmTubeDrivePct: Int = 30,
    val psychoBassEnabled: Boolean = false,
    val psychoBassBlendPct: Int = 35,
    val psychoBassCutoffHz: Int = 90,
)

enum class ConvolverBuiltinPreset(val id: Int, val label: String, val tapsHint: Int) {
    StudioNearfield(0, "Studio Nearfield", 256),
    WarmRoom(1, "Warm Room", 384),
    TightMonitor(2, "Tight Monitor", 256),
    ;

    fun encodePresetWetArg(wetPct: Int): Int =
        (id + 1) * 1000 + wetPct.coerceIn(0, 100)

    companion object {
        fun decodePresetWetArg(rawWet: Int): Pair<ConvolverBuiltinPreset?, Int> {
            if (rawWet in 1000..3100) {
                val presetId = (rawWet / 1000) - 1
                val cleanWet = (rawWet % 1000).coerceIn(0, 100)
                val preset = entries.firstOrNull { it.id == presetId }
                if (preset != null) return preset to cleanWet
            }
            return null to rawWet.coerceIn(0, 100)
        }
    }
}

data class ConvolverState(
    val enabled: Boolean = false,
    val wetPct: Int = 100,
    val gainDbX10: Int = 0,
    val channels: Int = 2,
    val loadedTaps: Int = 0,
    val maxTaps: Int = 1024,
    val sampleRateHz: Int = 48_000,
    val loadedIrName: String? = null,
)

enum class LedIndicatorMode(
    val wireCode: Int,
    val label: String,
    val subtitle: String,
) {
    OffSilent(0, "Off (Silent)", "Off: all LEDs disabled"),
    Minimal(1, "Minimal", "Minimal: stealth in use, pairing & battery alerts"),
    Standard(2, "Standard", "Standard: smooth PWM breathing, alerts & charging"),
    ChargingOnly(3, "Charging", "Charging: USB-C power indicator only"),
    ;

    companion object {
        fun fromWire(code: Int): LedIndicatorMode =
            entries.firstOrNull { it.wireCode == code } ?: Standard
    }
}

data class PeripheralsConfigState(
    val idleToStandbySec: Int = 60,
    val layflatToDeepSec: Int = 1800,
    val womThresholdMg: Int = 62,
    val gesturesMask: Int = 0x0F,
    val touchEnabled: Boolean = true,
    val palmTransparencyEnabled: Boolean = true,
    val tapEnabled: Boolean = true,
    val palmDuckMedia: Boolean = true,
    val palmHoldMs: Int = 250,
    val palmDuckPct: Int = 70,
    val ledMode: LedIndicatorMode = LedIndicatorMode.Standard,
    val ledBrightnessPct: Int = 40,
    val ledRedEnabled: Boolean = true,
    val ledWhiteEnabled: Boolean = true,
    val imuWearEnabled: Boolean = true,
    val imuWearPause: Boolean = true,
    val imuWearAnc: Boolean = true,
    val imuHeadShakeStcGate: Boolean = true,
    val autoOffMinutes: Int = 30,
)

data class CrashDumpSummary(
    val present: Boolean = false,
    val dismissed: Boolean = false,
    val crcValid: Boolean = false,
    val uptimeMs: Long = 0L,
    val activeBankBase: Long = 0L,
    val summary: String = "",
    val formattedReport: String = "",
    val fingerprint: String = "",
)

data class PhonCrashSlot(
    val slotIndex: Int,
    val bank: Int,
    val uptimeMs: Long,
    val crc16: String,
    val crcValid: Boolean,
    val reason: String,
    val logTail: String,
    val formatted: String,
    val firstSeenAtMs: Long = 0L,
)

data class PhonDiagnosticsState(
    val isLoading: Boolean = false,
    val capturedAtMs: Long = 0L,
    val crashSlots: List<PhonCrashSlot> = emptyList(),
    val runtimeLogs: String = "",
    val crashError: String? = null,
    val logsError: String? = null,
)

// Wave 3 Ecosystem: D1 Multipoint (0x25), D2 Fast/Swift Pair (0x26), D3 Find-My Siren & Beacons (0x27)

enum class MultipointPolicy(val wireCode: Int, val label: String) {
    CallPriority(0, "Call priority"),
    LastActiveWins(1, "Last active"),
    ManualLock(2, "Manual lock"),
    ;

    companion object {
        fun fromWire(code: Int): MultipointPolicy =
            entries.firstOrNull { it.wireCode == code } ?: CallPriority
    }
}

data class MultipointHostSlot(
    val slot: Int,
    val name: String,
    val connected: Boolean = false,
    val a2dpStreaming: Boolean = false,
    val hfpCallActive: Boolean = false,
    val activeAudioSource: Boolean = false,
    val rssiDbm: Int = 0,
)

data class MultipointState(
    val enabled: Boolean = true,
    val policy: MultipointPolicy = MultipointPolicy.CallPriority,
    val activeSlot: Int? = null,
    val hosts: List<MultipointHostSlot> = emptyList(),
)

data class PairingProtoState(
    val fastPairEnabled: Boolean = false,
    val swiftPairEnabled: Boolean = false,
    val fastPairKeyLoaded: Boolean = false,
    val fastPairDiscoverableOnly: Boolean = false,
    val fastPairModelIdHex: String = "000000",
    val fastPairTxPowerDbm: Int = -22,
    val swiftPairIntervalMs: Int = 250,
    val swiftPairName: String = "Phon Device",
)

enum class FindMyNetwork(val wireCode: Int, val keyByteLen: Int, val label: String) {
    AppleHaystack(0, 28, "MaclessHaystack"),
    GoogleFmdn(1, 32, "Google FMDN"),
}

data class FindMyState(
    val sirenActive: Boolean = false,
    val sirenVolumePct: Int = 90,
    val sirenRemainingSec: Int = 0,
    val appleHaystackEnabled: Boolean = false,
    val googleFmdnEnabled: Boolean = false,
    val periodicWakeEnabled: Boolean = false,
    val appleKeyLoaded: Boolean = false,
    val googleKeyLoaded: Boolean = false,
    val wakeIntervalSec: Int = 300,
    val burstDurationSec: Int = 3,
    val beaconTxPowerDbm: Int = 0,
    val keyRotationMin: Int = 15,
)

object EcosystemKeyCodec {
    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    fun parseHex(raw: String, expectedBytes: Int): ByteArray? {
        if (expectedBytes <= 0) return null
        var cleaned = raw.trim()
            .replace(":", "")
            .replace("-", "")
            .replace(" ", "")
            .replace("\n", "")
            .replace("\r", "")
            .replace("\t", "")
        if (cleaned.startsWith("0x", ignoreCase = true)) {
            cleaned = cleaned.substring(2)
        }
        if (cleaned.length != expectedBytes * 2) return null
        val out = ByteArray(expectedBytes)
        for (i in 0 until expectedBytes) {
            val hi = hexNibble(cleaned[i * 2])
            val lo = hexNibble(cleaned[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /**
     * Parses a binary key from either:
     * 1. Hex string (`2 * expectedBytes` hex chars, ignoring spaces/colons/hyphens/newlines and optional `0x` prefix), or
     * 2. Standard or URL-safe Base64 (with or without `=` padding) decoding to exactly `expectedBytes` bytes
     *    (for example, a 44-char Google Nearby Devices Console Anti-Spoofing Private Key for 32 bytes).
     */
    fun parseKey(input: String, expectedBytes: Int): ByteArray? {
        if (expectedBytes <= 0) return null
        parseHex(input, expectedBytes)?.let { return it }
        val decoded = decodeBase64Flexible(input) ?: return null
        return if (decoded.size == expectedBytes) decoded else null
    }

    fun formatHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    /**
     * Validates and normalizes a 3-byte (6-hex-char) Google Fast Pair Model ID,
     * rejecting all-zero `"000000"` or malformed strings.
     */
    fun normalizeFastPairModelId(raw: String): String? {
        val bytes = parseHex(raw, 3) ?: return null
        if (bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 0.toByte()) {
            return null
        }
        return formatHex(bytes)
    }

    fun generateRandomKey(byteCount: Int): ByteArray {
        val out = ByteArray(byteCount)
        java.security.SecureRandom().nextBytes(out)
        if (byteCount > 0) {
            out[0] = (out[0].toInt() or 1).toByte()
        }
        return out
    }

    private fun hexNibble(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun base64Value(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+', '-' -> 62
        '/', '_' -> 63
        else -> -1
    }

    private fun decodeBase64Flexible(raw: String): ByteArray? {
        val stripped = buildString(raw.length) {
            for (ch in raw) {
                if (!ch.isWhitespace()) append(ch)
            }
        }
        if (stripped.isEmpty()) return null

        val firstPad = stripped.indexOf('=')
        val unpadded: String
        if (firstPad >= 0) {
            // Padding '=' may only appear at the end (1 or 2 chars) and total length must be a multiple of 4.
            if (stripped.length % 4 != 0) return null
            val padLen = stripped.length - firstPad
            if (padLen > 2) return null
            for (i in firstPad until stripped.length) {
                if (stripped[i] != '=') return null
            }
            unpadded = stripped.substring(0, firstPad)
        } else {
            unpadded = stripped
        }

        val rem = unpadded.length % 4
        if (rem == 1) return null
        val fullGroups = unpadded.length / 4
        val outLen = fullGroups * 3 + when (rem) {
            2 -> 1
            3 -> 2
            else -> 0
        }
        val out = ByteArray(outLen)
        var outIdx = 0
        var inIdx = 0
        repeat(fullGroups) {
            val c0 = base64Value(unpadded[inIdx])
            val c1 = base64Value(unpadded[inIdx + 1])
            val c2 = base64Value(unpadded[inIdx + 2])
            val c3 = base64Value(unpadded[inIdx + 3])
            if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            out[outIdx++] = (triple and 0xFF).toByte()
            inIdx += 4
        }
        when (rem) {
            2 -> {
                val c0 = base64Value(unpadded[inIdx])
                val c1 = base64Value(unpadded[inIdx + 1])
                if (c0 < 0 || c1 < 0) return null
                // Canonical check: trailing unused 4 bits must be 0
                if ((c1 and 0x0F) != 0) return null
                out[outIdx] = (((c0 shl 2) or (c1 ushr 4)) and 0xFF).toByte()
            }
            3 -> {
                val c0 = base64Value(unpadded[inIdx])
                val c1 = base64Value(unpadded[inIdx + 1])
                val c2 = base64Value(unpadded[inIdx + 2])
                if (c0 < 0 || c1 < 0 || c2 < 0) return null
                // Canonical check: trailing unused 2 bits must be 0
                if ((c2 and 0x03) != 0) return null
                val pair = (c0 shl 10) or (c1 shl 4) or (c2 ushr 2)
                out[outIdx++] = ((pair ushr 8) and 0xFF).toByte()
                out[outIdx] = (pair and 0xFF).toByte()
            }
        }
        return out
    }
}

object ProPeqMath {
    data class BiquadCoeffs(
        val b0: Double = 1.0,
        val b1: Double = 0.0,
        val b2: Double = 0.0,
        val a1: Double = 0.0,
        val a2: Double = 0.0,
    )

    fun makeRbjBiquad(
        type: PeqFilterType,
        frequencyHz: Double,
        gainDb: Double,
        q: Double,
        sampleRateHz: Double = 48_000.0,
    ): BiquadCoeffs {
        val safeQ = q.coerceIn(0.1, 24.0)
        if (frequencyHz <= 5.0 || frequencyHz >= sampleRateHz * 0.495) return BiquadCoeffs()
        val gainDependent = type == PeqFilterType.Peaking ||
            type == PeqFilterType.LowShelf ||
            type == PeqFilterType.HighShelf
        if (gainDependent && abs(gainDb) < 1e-4) return BiquadCoeffs()

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * frequencyHz / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * safeQ)

        var b0 = 1.0
        var b1 = 0.0
        var b2 = 0.0
        var a0 = 1.0
        var a1 = 0.0
        var a2 = 0.0

        when (type) {
            PeqFilterType.Peaking -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / a
            }
            PeqFilterType.LowShelf -> {
                val t = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + t)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - t)
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + t
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - t
            }
            PeqFilterType.HighShelf -> {
                val t = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + t)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - t)
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + t
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - t
            }
            PeqFilterType.LowPass -> {
                b0 = (1.0 - cosW0) * 0.5
                b1 = 1.0 - cosW0
                b2 = (1.0 - cosW0) * 0.5
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.HighPass -> {
                b0 = (1.0 + cosW0) * 0.5
                b1 = -(1.0 + cosW0)
                b2 = (1.0 + cosW0) * 0.5
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.Notch -> {
                b0 = 1.0
                b1 = -2.0 * cosW0
                b2 = 1.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.BandPass -> {
                b0 = alpha
                b1 = 0.0
                b2 = -alpha
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.AllPass -> {
                b0 = 1.0 - alpha
                b1 = -2.0 * cosW0
                b2 = 1.0 + alpha
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
        }
        if (abs(a0) < 1e-12) return BiquadCoeffs()
        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    fun magnitudeSquared(c: BiquadCoeffs, freqHz: Double, sampleRateHz: Double = 48_000.0): Double {
        val w = 2.0 * PI * freqHz / sampleRateHz
        val phi = sin(w * 0.5)
        val phi2 = phi * phi
        val num = (c.b0 + c.b1 + c.b2).pow(2.0) -
            4.0 * (c.b0 * c.b1 + 4.0 * c.b0 * c.b2 + c.b1 * c.b2) * phi2 +
            16.0 * c.b0 * c.b2 * phi2 * phi2
        val den = (1.0 + c.a1 + c.a2).pow(2.0) -
            4.0 * (c.a1 + 4.0 * c.a2 + c.a1 * c.a2) * phi2 +
            16.0 * c.a2 * phi2 * phi2
        if (den <= 1e-18) return 1.0
        return (num / den).coerceAtLeast(1e-12)
    }

    fun singleBandResponseDb(band: ProPeqBand, freqHz: Double, sampleRateHz: Double = 48_000.0): Float {
        if (!band.enabled) return 0f
        val c = makeRbjBiquad(band.type, band.frequencyHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), sampleRateHz)
        return (10.0 * log10(magnitudeSquared(c, freqHz, sampleRateHz))).toFloat()
    }

    fun compositeResponseDb(
        bands: List<ProPeqBand>,
        freqHz: Double,
        preampDb: Float = 0f,
        sampleRateHz: Double = 48_000.0,
    ): Float {
        var mag2 = 1.0
        for (b in bands.take(PeqStudioState.MAX_BANDS)) {
            if (!b.enabled) continue
            val c = makeRbjBiquad(b.type, b.frequencyHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), sampleRateHz)
            mag2 *= magnitudeSquared(c, freqHz, sampleRateHz)
        }
        return preampDb + (10.0 * log10(mag2.coerceAtLeast(1e-12))).toFloat()
    }

    fun computeAutoPreampDb(bands: List<ProPeqBand>, sampleRateHz: Double = 48_000.0): Float {
        val logMin = log10(20.0)
        val logMax = log10(20_000.0)
        var peakDb = 0.0
        val steps = 240
        for (i in 0..steps) {
            val t = i.toDouble() / steps.toDouble()
            val hz = 10.0.pow(logMin + t * (logMax - logMin))
            val db = compositeResponseDb(bands, hz, 0f, sampleRateHz).toDouble()
            if (db > peakDb) peakDb = db
        }
        // Also probe exact band center frequencies +/-2% so narrow high-Q AutoEQ peaks are never missed.
        for (b in bands.take(PeqStudioState.MAX_BANDS)) {
            if (!b.enabled) continue
            val fc = b.frequencyHz.toDouble()
            for (mult in doubleArrayOf(0.98, 1.0, 1.02)) {
                val hz = (fc * mult).coerceIn(20.0, 20_000.0)
                val db = compositeResponseDb(bands, hz, 0f, sampleRateHz).toDouble()
                if (db > peakDb) peakDb = db
            }
        }
        return if (peakDb > 0.05) {
            -(round(peakDb * 10.0) / 10.0).coerceAtMost(24.0).toFloat()
        } else {
            0f
        }
    }
}

data class AutoEqParseResult(
    val bands: List<ProPeqBand>,
    val preampDb: Float? = null,
)

object AutoEqParser {
    const val SAMPLE_S40_PROFILE =
        "Preamp: -4.6 dB\n" +
            "Filter 1: ON LSC Fc 105 Hz Gain 4.2 dB Q 0.71\n" +
            "Filter 2: ON PK Fc 210 Hz Gain -2.4 dB Q 1.30\n" +
            "Filter 3: ON PK Fc 1650 Hz Gain 2.1 dB Q 1.90\n" +
            "Filter 4: ON PK Fc 3200 Hz Gain 3.4 dB Q 2.20\n" +
            "Filter 5: ON PK Fc 5900 Hz Gain -3.8 dB Q 3.60\n" +
            "Filter 6: ON HSC Fc 10000 Hz Gain 1.5 dB Q 0.70"

    private fun parseTypeOrNull(token: String): PeqFilterType? = when (token.uppercase()) {
        "PK", "PEAK", "PEAKING" -> PeqFilterType.Peaking
        "LSC", "LS", "LSQ", "LOWSHELF", "LOW_SHELF", "LOW-SHELF" -> PeqFilterType.LowShelf
        "HSC", "HS", "HSQ", "HIGHSHELF", "HIGH_SHELF", "HIGH-SHELF" -> PeqFilterType.HighShelf
        "LP", "LPQ", "LPF", "LOWPASS", "LOW_PASS", "LOW-PASS" -> PeqFilterType.LowPass
        "HP", "HPQ", "HPF", "HIGHPASS", "HIGH_PASS", "HIGH-PASS" -> PeqFilterType.HighPass
        "NO", "NOTCH" -> PeqFilterType.Notch
        "BP", "BANDPASS", "BAND_PASS", "BAND-PASS" -> PeqFilterType.BandPass
        "AP", "ALLPASS", "ALL_PASS", "ALL-PASS" -> PeqFilterType.AllPass
        else -> null
    }

    private fun defaultQFor(type: PeqFilterType): Float =
        if (type == PeqFilterType.Peaking) 1.41f else 0.7071f

    private fun bandwidthOctToQ(bwOct: Double): Float {
        if (bwOct <= 0.01) return 24f
        val p = 2.0.pow(bwOct)
        val denom = p - 1.0
        if (denom <= 1e-6) return 24f
        return (sqrt(p) / denom).toFloat().coerceIn(0.1f, 24f)
    }

    private fun parseNumericWithUnit(token: String?): Float? {
        if (token.isNullOrBlank()) return null
        val cleaned = token.trim()
            .replace(Regex("(?i)(k?hz|db|oct)$"), "")
            .trim()
        val raw = cleaned.toFloatOrNull() ?: return null
        return if (token.trim().endsWith("khz", ignoreCase = true)) raw * 1000f else raw
    }

    fun extractPreampHeader(raw: String): Float? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val jsonPreamp = Regex("\"(?:preamp|preamp_db)\"\\s*:\\s*\"?([+-]?[0-9]+(?:\\.[0-9]+)?)\"?", RegexOption.IGNORE_CASE)
                .find(trimmed)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            return jsonPreamp?.coerceIn(-24f, 12f)
        }
        for (line in trimmed.lineSequence()) {
            val s = line.trim()
            if (s.startsWith("Preamp", ignoreCase = true)) {
                val colon = s.indexOf(':')
                if (colon >= 0) {
                    val valueToken = s.substring(colon + 1).trim().split(Regex("\\s+")).firstOrNull()
                    val parsed = parseNumericWithUnit(valueToken)
                    if (parsed != null) return parsed.coerceIn(-24f, 12f)
                }
            }
        }
        return null
    }

    fun parseWithPreamp(raw: String, maxBands: Int, startId: Long): AutoEqParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || maxBands <= 0) return AutoEqParseResult(emptyList(), null)
        val preampDb = extractPreampHeader(trimmed)
        val out = mutableListOf<ProPeqBand>()
        var nextId = startId

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val objRegex = Regex("\\{[^{}]+\\}")
            val numRegex = { key: String ->
                Regex("\"$key\"\\s*:\\s*\"?([+-]?[0-9]+(?:\\.[0-9]+)?)\"?", RegexOption.IGNORE_CASE)
            }
            val boolRegex = Regex("\"enabled\"\\s*:\\s*(true|false|0|1)", RegexOption.IGNORE_CASE)
            val typeRegex = Regex("\"type\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            for (m in objRegex.findAll(trimmed)) {
                if (out.size >= maxBands) break
                val obj = m.value
                val typeStr = typeRegex.find(obj)?.groupValues?.getOrNull(1)?.trim() ?: "PK"
                if (typeStr.equals("NONE", ignoreCase = true)) continue
                val ftype = parseTypeOrNull(typeStr) ?: PeqFilterType.Peaking
                val freq = (numRegex("fc").find(obj) ?: numRegex("freq").find(obj) ?: numRegex("frequency").find(obj))
                    ?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: continue
                if (freq <= 0f) continue
                val gain = (numRegex("gain").find(obj) ?: numRegex("gain_db").find(obj))
                    ?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: 0f
                val qVal = numRegex("q").find(obj)?.groupValues?.getOrNull(1)?.toFloatOrNull()
                val bwVal = (numRegex("bw").find(obj) ?: numRegex("bandwidth").find(obj))
                    ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                val q = qVal ?: bwVal?.let(::bandwidthOctToQ) ?: defaultQFor(ftype)
                val enRaw = boolRegex.find(obj)?.groupValues?.getOrNull(1)?.lowercase()
                val enabled = when (enRaw) {
                    "false", "0" -> false
                    else -> true
                }
                out.add(
                    ProPeqBand(
                        id = nextId++,
                        layer = PeqLayerKind.AutoEq,
                        enabled = enabled,
                        type = ftype,
                        frequencyHz = freq.coerceIn(20f, 20000f),
                        q = q.coerceIn(0.1f, 24f),
                        gainDb = gain.coerceIn(-15f, 15f),
                    )
                )
            }
            return AutoEqParseResult(out, preampDb)
        }

        for (line in trimmed.lineSequence()) {
            if (out.size >= maxBands) break
            val s = line.trim()
            if (!s.startsWith("Filter", ignoreCase = true)) continue
            val colon = s.indexOf(':')
            if (colon < 0) continue
            val tokens = s.substring(colon + 1).trim().split(Regex("\\s+"))
            var enabled = true
            var isNone = false
            var ftype = PeqFilterType.Peaking
            var freq: Float? = null
            var gain = 0f
            var explicitQ: Float? = null
            var explicitBw: Double? = null
            var idx = 0
            while (idx < tokens.size) {
                val up = tokens[idx].uppercase()
                when {
                    up == "ON" -> enabled = true
                    up == "OFF" -> enabled = false
                    up == "NONE" -> isNone = true
                    parseTypeOrNull(up) != null -> ftype = parseTypeOrNull(up)!!
                    up == "FC" -> parseNumericWithUnit(tokens.getOrNull(idx + 1))?.let { freq = it; idx++ }
                    up == "GAIN" -> parseNumericWithUnit(tokens.getOrNull(idx + 1))?.let { gain = it; idx++ }
                    up == "Q" -> parseNumericWithUnit(tokens.getOrNull(idx + 1))?.let { explicitQ = it; idx++ }
                    up == "BW" -> {
                        val nextUp = tokens.getOrNull(idx + 1)?.uppercase()
                        if (nextUp == "OCT") {
                            parseNumericWithUnit(tokens.getOrNull(idx + 2))?.let { explicitBw = it.toDouble(); idx += 2 }
                        } else {
                            parseNumericWithUnit(tokens.getOrNull(idx + 1))?.let { explicitBw = it.toDouble(); idx++ }
                        }
                    }
                }
                idx++
            }
            if (isNone) continue
            val f = freq ?: continue
            if (f <= 0f) continue
            val q = explicitQ ?: explicitBw?.let(::bandwidthOctToQ) ?: defaultQFor(ftype)
            out.add(
                ProPeqBand(
                    id = nextId++,
                    layer = PeqLayerKind.AutoEq,
                    enabled = enabled,
                    type = ftype,
                    frequencyHz = f.coerceIn(20f, 20000f),
                    q = q.coerceIn(0.1f, 24f),
                    gainDb = gain.coerceIn(-15f, 15f),
                )
            )
        }
        return AutoEqParseResult(out, preampDb)
    }

    fun parse(raw: String, maxBands: Int, startId: Long): List<ProPeqBand> =
        parseWithPreamp(raw, maxBands, startId).bands
}

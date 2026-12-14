/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.domain

fun truncateUtf8Safe(input: String, maxUtf8Bytes: Int = 31): String {
    val bytes = input.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxUtf8Bytes) return input
    val sb = StringBuilder()
    var used = 0
    var i = 0
    while (i < input.length) {
        val cp = input.codePointAt(i)
        val cpChars = String(Character.toChars(cp))
        val cpBytes = cpChars.toByteArray(Charsets.UTF_8).size
        if (used + cpBytes > maxUtf8Bytes) break
        sb.append(cpChars)
        used += cpBytes
        i += Character.charCount(cp)
    }
    return sb.toString()
}

/**
 * Consumer-native domain & UI models for OpenHaylou Android.
 * Adapts universally to any Haylou model in C++ `DeviceRegistry` (Over-ear ANC headphones,
 * TWS stereo earbuds with charging case, and Open-ear / bone-conduction headsets).
 */
enum class ConnectionPhase {
    Disconnected,
    Scanning,
    Connecting,
    Connected,
    ReconnectingCodecChange,
}

enum class TransportKind {
    None,
    ClassicRfcomm,
    BlePhonGatt,
    SimulatedDevice,
}

enum class FirmwareFlavor {
    StockHaylou,
    Phon,
}

data class PhonBeaconInfo(
    val beaconVersion: Int = 1,
    val modelId: Int = 18,
    val protoVersion: Int = 1,
    val flags: Int = 0x01,
    val batteryPercent: Int? = null,
    val featureHintLo16: Int = 0,
    val isConnectableReady: Boolean = true,
    val isCharging: Boolean = false,
    val isOtaTentativePending: Boolean = false,
    val hasManufacturerBeacon: Boolean = true,
)

enum class PhonAudioMode(val wireCode: Int, val label: String) {
    ClassicLdac(0, "LDAC Hi-Res"),
    ClassicAacSbc(1, "AAC / SBC"),
    LeUnicast(2, "LE Audio"),
    Auracast(3, "Auracast"),
}

enum class PhonCodec(val wireCode: Int, val label: String) {
    Idle(0, "Idle"),
    Sbc(1, "SBC"),
    Aac(2, "AAC"),
    Ldac(3, "LDAC"),
    Lc3Cis(4, "LE Audio (LC3)"),
    Lc3Bis(5, "Auracast (LC3 BIS)"),
    HfpMsbc(6, "Voice Call (mSBC)"),
    UacPcm(7, "USB-C Audio (UAC)");

    companion object {
        fun fromWire(code: Int): PhonCodec =
            entries.firstOrNull { it.wireCode == code } ?: Idle
    }
}

enum class PhonAuracastState(val wireCode: Int, val label: String) {
    Idle(0, "Idle"),
    Scanning(1, "Scanning"),
    PaSynced(2, "PA Synced"),
    CodeRequired(3, "Code Required"),
    Playing(4, "Playing");

    companion object {
        fun fromWire(code: Int): PhonAuracastState =
            entries.firstOrNull { it.wireCode == code } ?: Idle
    }
}

fun formatSampleRateHz(sampleRateHz: Int): String = when {
    sampleRateHz <= 0 -> ""
    sampleRateHz % 1000 == 0 -> "${sampleRateHz / 1000} kHz"
    else -> String.format(java.util.Locale.US, "%.1f kHz", sampleRateHz / 1000.0)
}

/**
 * Parses a human-entered Auracast Broadcast_Code into a 16-byte zero-padded array
 * per Bluetooth SIG BAP §C.1: accepts either 32 hex chars (with optional separators / `0x` prefix)
 * or 1..16 UTF-8 bytes. Returns null for empty or >16-byte non-hex inputs.
 */
fun parseAuracastBroadcastCode(raw: String): ByteArray? {
    if (raw.isEmpty()) return null
    EcosystemKeyCodec.parseHex(raw, 16)?.let { return it }
    val utf8 = raw.toByteArray(Charsets.UTF_8)
    if (utf8.isEmpty() || utf8.size > 16) return null
    return ByteArray(16).also { out ->
        System.arraycopy(utf8, 0, out, 0, utf8.size)
    }
}

data class PhonCueConfig(
    val enabled: Boolean = true,
    val volumePercent: Int = 60,
    val enabledMask: Long = 0xFFFFL,
)

data class PhonAuracastSource(
    val broadcastId: Long,
    val rssiDbm: Int,
    val encrypted: Boolean,
    val broadcastName: String,
)

data class PhonCapabilities(
    val modelId: Int = 18,
    val hwRev: Int = 1,
    val maxPeqBands: Int = 64,
    val factoryPeqBands: Int = 10,
    val ancDepthLevels: Int = 3,
    val supportedCodecsMask: Int = 0x67,
    val featureFlags: Long = 0L,
    val synthesizedFallback: Boolean = false,
) {
    fun hasFeature(bit: Int): Boolean = (featureFlags and (1L shl bit)) != 0L
    val supportsFactoryCurveToggle: Boolean get() = hasFeature(9)
    val supportsAudioModeSwitch: Boolean get() = hasFeature(10)
    val supportsLeAudioUnicast: Boolean get() = hasFeature(11)
    val supportsAuracastSink: Boolean get() = hasFeature(12)
    val supportsCustomCues: Boolean get() = hasFeature(16)
    val supportsSignedDualbankOta: Boolean get() = hasFeature(17)
    val supportsQuietRoomAnc: Boolean get() = hasFeature(20)
    val supportsHoodMode: Boolean get() = hasFeature(21)
    val supportsFitSealCalib: Boolean get() = hasFeature(22)
    val supportsAntiShockDrc: Boolean get() = hasFeature(23)
    val supportsHumNotchTracker: Boolean get() = hasFeature(24)
    val supportsSpeakToChat: Boolean get() = hasFeature(25)
    val supportsTransparencyProfiles: Boolean get() = hasFeature(26)
    val supportsFindMyBeacons: Boolean get() = hasFeature(33)
    val supportsDeviceRename: Boolean get() = hasFeature(34)
    val supportsBuildInfo: Boolean get() = hasFeature(35)
    val supportsBankSwitch: Boolean get() = hasFeature(36)
    val supportsDeviceLogs: Boolean get() = hasFeature(37)
}

enum class PhonQuietRoomMode(val wireCode: Int, val label: String) {
    ManualGeek(0, "Geek"),
    Deep(1, "Deep"),
    Balanced(2, "Balanced"),
    QuietRoom(3, "Quiet"),
    Auto(4, "Auto"),
}

enum class PhonWindMode(val wireCode: Int, val label: String) {
    Off(0, "Off"),
    Auto(1, "Auto"),
    ManualCut(2, "Cut"),
}

enum class PhonHoodMode(val wireCode: Int, val label: String) {
    Off(0, "Off"),
    Auto(1, "Auto"),
    On(2, "On"),
}

enum class PhonTransProfile(val wireCode: Int, val label: String) {
    Natural(0, "Natural"),
    VoiceBoost(1, "Voice Boost"),
    CustomGain(2, "Custom"),
}

enum class PhonFitCalibAction(val wireCode: Int) {
    GetStatus(0),
    CaptureRef(1),
    RunCheck(2),
    SetCompCfg(3),
    ResetRef(4),
}

enum class PhonFitState(val wireCode: Int, val label: String) {
    Idle(0, "Idle"),
    CapturingRef(1, "Capturing…"),
    Checking(2, "Checking…"),
    Ready(3, "Ready"),
    NoisyEnv(4, "Noisy environment"),
    AncRequired(5, "ANC required"),
    RefMissing(6, "Reference missing"),
    Error(7, "Error"),
}

data class PhonSmartAncConfig(
    val quietRoomMode: PhonQuietRoomMode = PhonQuietRoomMode.Auto,
    val manualFfQ14: Int = 16384,
    val manualFbQ14: Int = 16384,
    val quietMinFbPct: Int = 55,
    val windMode: PhonWindMode = PhonWindMode.Auto,
    val windSens: Int = 60,
    val hoodMode: PhonHoodMode = PhonHoodMode.Auto,
    val hoodSens: Int = 60,
    val antiShockEnabled: Boolean = false,
    val antiShockSens: Int = 65,
    val humEnabled: Boolean = false,
    val humIntervalMs: Int = 160,
    val humMaxBoostDbX10: Int = 40,
    val humQX10: Int = 60,
    val transProfile: PhonTransProfile = PhonTransProfile.Natural,
    val transGainQ14: Int = 16384,
    val speakToChatEnabled: Boolean = false,
    val speakSens: Int = 60,
    val speakHoldS: Int = 6,
    val speakDuckPct: Int = 70,
)

data class PhonSmartAncTelemetry(
    val effFfQ14: Int = 0,
    val effFbQ14: Int = 0,
    val ambientLfDb: Int = -60,
    val ambientHfDb: Int = -60,
    val windLevelPct: Int = 0,
    val hoodLevelPct: Int = 0,
    val humFreqHz: Int = 0,
    val humProminenceDbX10: Int = 0,
    val stateFlags: Int = 0,
    val dmaFrames: Long = 0L,
) {
    val isQuietActive: Boolean get() = (stateFlags and (1 shl 0)) != 0
    val isWindMitigating: Boolean get() = (stateFlags and (1 shl 1)) != 0
    val isHoodMitigating: Boolean get() = (stateFlags and (1 shl 2)) != 0
    val isHumActive: Boolean get() = (stateFlags and (1 shl 3)) != 0
    val isSpeakActive: Boolean get() = (stateFlags and (1 shl 4)) != 0
    val isFitCompActive: Boolean get() = (stateFlags and (1 shl 5)) != 0
    val isFitRefValid: Boolean get() = (stateFlags and (1 shl 6)) != 0
    val isShockActive: Boolean get() = (stateFlags and (1 shl 7)) != 0
}

data class PhonFitCalibResult(
    val fitState: PhonFitState = PhonFitState.Idle,
    val flags: Int = 0,
    val maxBoostDbX10: Int = 40,
    val sealScoreLPct: Int = 0,
    val sealScoreRPct: Int = 0,
    val leakLDbX10: Int = 0,
    val leakRDbX10: Int = 0,
    val appliedCompLDbX10: Int = 0,
    val appliedCompRDbX10: Int = 0,
) {
    val isRefValid: Boolean get() = (flags and (1 shl 0)) != 0
    val isCompEnabled: Boolean get() = (flags and (1 shl 1)) != 0
}

enum class DeviceFormFactor(val label: String) {
    HeadsetSingle("Over-ear headphones"),
    TwsStereo("Wireless earbuds"),
    OpenBack("Open-ear headphones"),
}

data class DeviceCapabilities(
    val pid: Int = 0x22,
    val modelCode: String = "S40",
    val marketingName: String = "Haylou S40",
    val formFactor: DeviceFormFactor = DeviceFormFactor.HeadsetSingle,
    val primaryRfcommUuid: String = "0000fd3d-0000-1000-8000-00805f9b34fb",
    val fallbackRfcommUuid: String = "0000fd3d-0000-1000-8000-00805f9b34fb",
    val inReleaseCatalog: Boolean = true,
    val supportsAnc: Boolean = true,
    val supportsTransparency: Boolean = true,
    val supportsAncDepth: Boolean = true,
    val supportsAdaptiveAnc: Boolean = true,
    val supportsWindReduction: Boolean = true,
    val supportsBuiltInEq: Boolean = true,
    val supportsCustom10BandEq: Boolean = true,
    val supportsSoundMarket: Boolean = true,
    val supportsLdac: Boolean = true,
    val supportsSpatialAudio: Boolean = true,
    val supportsGameMode: Boolean = true,
    val supportsMultipoint: Boolean = true,
    val supportsTouchGestures: Boolean = true,
    val supportsTouchSleepMode: Boolean = false,
    val supportsFindRing: Boolean = true,
    val supportsRename: Boolean = true,
    val supportsAutoOff: Boolean = true,
    val supportsWearDetection: Boolean = false,
    val supportsFactoryReset: Boolean = true,
    val supportsRcspOta: Boolean = true,
    val hasDualEarbudBattery: Boolean = false,
    val hasCaseBattery: Boolean = false,
    val supportsFactoryCurveToggle: Boolean = false,
    val supportsAudioModeSwitch: Boolean = false,
    val supportsLeAudioUnicast: Boolean = false,
    val supportsAuracastSink: Boolean = false,
    val supportsCustomCues: Boolean = false,
    val supportsSignedDualbankOta: Boolean = false,
    val supportsQuietRoomAnc: Boolean = false,
    val supportsHoodMode: Boolean = false,
    val supportsFitSealCalib: Boolean = false,
    val supportsAntiShockDrc: Boolean = false,
    val supportsHumNotchTracker: Boolean = false,
    val supportsSpeakToChat: Boolean = false,
    val supportsTransparencyProfiles: Boolean = false,
    val supportsBuildInfo: Boolean = false,
    val supportsBankSwitch: Boolean = false,
    val supportsDeviceLogs: Boolean = false,
    val supportedEqPresets: List<BuiltInEqPreset> = listOf(
        BuiltInEqPreset.Default,
        BuiltInEqPreset.Subwoofer,
        BuiltInEqPreset.Rock,
        BuiltInEqPreset.Soft,
        BuiltInEqPreset.Classical,
    ),
) {
    val supportsAnySmartAncLab: Boolean
        get() = supportsQuietRoomAnc || supportsHoodMode || supportsFitSealCalib ||
            supportsAntiShockDrc || supportsHumNotchTracker ||
            supportsSpeakToChat || supportsTransparencyProfiles
}

data class DiscoveredDevice(
    val id: String,
    val name: String,
    val redactedAddress: String = REDACTED_MAC,
    val pid: Int = 0x22,
    val modelLabel: String = "Haylou S40",
    val formFactor: DeviceFormFactor = DeviceFormFactor.HeadsetSingle,
    val rssiDbm: Int? = null,
    val isBonded: Boolean = false,
    val isSimulated: Boolean = false,
    val firmwareFlavor: FirmwareFlavor = FirmwareFlavor.StockHaylou,
    val modelId: Int = 18,
    val phonBeacon: PhonBeaconInfo? = null,
) {
    companion object {
        const val REDACTED_MAC = "XX:XX:XX:XX:XX:XX"

        fun simulatedFromCapabilities(cap: DeviceCapabilities): DiscoveredDevice = DiscoveredDevice(
            id = "sim:${cap.pid}",
            name = cap.marketingName,
            redactedAddress = REDACTED_MAC,
            pid = cap.pid,
            modelLabel = cap.formFactor.label,
            formFactor = cap.formFactor,
            rssiDbm = null,
            isBonded = false,
            isSimulated = true,
        )

        val DefaultSimulatedS40 = DiscoveredDevice(
            id = "sim:34",
            name = "Haylou S40",
            redactedAddress = REDACTED_MAC,
            pid = 0x22,
            modelLabel = DeviceFormFactor.HeadsetSingle.label,
            formFactor = DeviceFormFactor.HeadsetSingle,
            isSimulated = true,
        )
    }
}

data class BatteryTelemetry(
    val headsetPercent: Int? = null,
    val leftPercent: Int? = null,
    val rightPercent: Int? = null,
    val casePercent: Int? = null,
    val leftCharging: Boolean = false,
    val rightCharging: Boolean = false,
    val caseCharging: Boolean = false,
) {
    val primaryAvailablePercent: Int?
        get() = headsetPercent ?: listOfNotNull(leftPercent, rightPercent).minOrNull()
}

enum class AncMode(val wireCode: Int, val label: String, val shortLabel: String) {
    NoiseCancellation(0x01, "Active Noise Control", "Noise Control"),
    Transparency(0x02, "Transparency", "Transparency"),
    Adaptive(0x04, "Adaptive", "Adaptive"),
    Off(0x00, "Off", "Off"),
}

enum class AncDepth(val visibleStep: Int, val wireCode: Int, val label: String) {
    Low(1, 0x02, "Light"),
    Medium(2, 0x01, "Balanced"),
    High(3, 0x00, "Strong"),
}

enum class BuiltInEqPreset(val wireMode: Int, val label: String) {
    Default(0x00, "Balanced"),
    Subwoofer(0x06, "Bass boost"),
    Rock(0x02, "Rock"),
    Soft(0x07, "Soft"),
    Classical(0x03, "Classical"),
    Vocal(0x01, "Clear vocals"),
    Pop(0x04, "Pop"),
    Custom(0xF0, "Custom"),
}

enum class SoundMarketPreset(val slotId: Int, val label: String, val subtitle: String) {
    StudioMonitor(6, "Studio", "Neutral soundstage"),
    VocalClarity(7, "Vocals", "Forward midrange"),
    CinemaSub(8, "Cinema", "Deep low-end impact"),
    AcousticAir(9, "Airy", "Open treble detail"),
}

data class CustomEqPreset(
    val id: String,
    val name: String,
    val gainsDb: List<Int>,
) {
    companion object {
        val BandFrequenciesHz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val BandLabels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
        const val MIN_GAIN_DB = -12
        const val MAX_GAIN_DB = 12

        val Flat = CustomEqPreset(
            id = "flat",
            name = "Flat",
            gainsDb = List(10) { 0 },
        )

        val WarmSmooth = CustomEqPreset(
            id = "warm",
            name = "Warm",
            gainsDb = listOf(3, 2, 1, 0, -1, 0, 1, -2, 1, 2),
        )

        val ClearTreble = CustomEqPreset(
            id = "bright",
            name = "Clear",
            gainsDb = listOf(0, 0, -1, 0, 1, 2, 3, 2, 3, 2),
        )
    }
}

enum class SpatialAudioMode(val wireCode: Int, val label: String) {
    Off(0x02, "Off"),
    Static(0x01, "Fixed"),
    HeadTracked(0x00, "Head tracking"),
}

enum class SpatialAudioScene(val wireCode: Int, val label: String) {
    Music(0x00, "Music"),
    Cinema(0x01, "Cinema"),
    Game(0x02, "Gaming"),
}

data class ConnectedPeer(
    val slot: Int,
    val displayName: String,
    val isCurrentHost: Boolean = false,
)

enum class EarSide(val wireSide: Int, val label: String) {
    Left(0, "Left"),
    Right(1, "Right"),
}

enum class TouchTrigger(val wireTrigger: Int, val label: String) {
    SingleTap(0, "Single tap"),
    DoubleTap(1, "Double tap"),
    TripleTap(2, "Triple tap"),
    LongPress(3, "Touch and hold"),
}

enum class GestureAction(val wireAction: Int, val label: String) {
    PlayPause(0x01, "Play / Pause"),
    PreviousTrack(0x02, "Previous track"),
    NextTrack(0x03, "Next track"),
    VolumeUp(0x04, "Volume up"),
    VolumeDown(0x05, "Volume down"),
    VoiceAssistant(0x00, "Voice assistant"),
    CycleAnc(0x06, "Noise control"),
    ToggleGameMode(0x07, "Game mode"),
    Disabled(0xFF, "None"),
}

data class GestureBinding(
    val side: EarSide,
    val trigger: TouchTrigger,
    val action: GestureAction,
)

data class UfwValidationReport(
    val isValid: Boolean,
    val fileName: String,
    val fileSizeBytes: Long,
    val targetDeviceName: String,
    val preservesCalibration: Boolean,
    val userMessage: String,
)

enum class OtaPhase(val label: String) {
    Idle("Ready"),
    PrimingSppSlot("Preparing headphones..."),
    Authenticating("Connecting for update..."),
    QueryingTarget("Checking headphones..."),
    InquiringPermission("Verifying readiness..."),
    TransferringBlocks("Updating headphones..."),
    VerifyingBankCrc("Verifying installation..."),
    RebootingDevice("Restarting headphones..."),
    Completed("Update complete"),
    DryRunPassed("Update file verified"),
    Failed("Couldn't complete update"),
}

data class OtaUiState(
    val phase: OtaPhase = OtaPhase.Idle,
    val progressFraction: Float = 0f,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val detail: String = "Choose an update file to install on your headphones",
    val isTransferActive: Boolean = false,
)

data class DeviceTelemetryState(
    val localBluetoothName: String = "",
    val firmwareVersion: String = "",
    val battery: BatteryTelemetry = BatteryTelemetry(headsetPercent = 85),
    val ancMode: AncMode = AncMode.NoiseCancellation,
    val ancDepth: AncDepth = AncDepth.High,
    val windNoiseReduction: Boolean = true,
    val activeEqPreset: BuiltInEqPreset = BuiltInEqPreset.Default,
    val activeSoundMarketPreset: SoundMarketPreset? = null,
    val customEqGainsDb: List<Int> = CustomEqPreset.Flat.gainsDb,
    val ldacEnabled: Boolean = false,
    val spatialMode: SpatialAudioMode = SpatialAudioMode.Off,
    val spatialScene: SpatialAudioScene = SpatialAudioScene.Music,
    val gameModeEnabled: Boolean = false,
    val multipointEnabled: Boolean = false,
    val connectedPeers: List<ConnectedPeer> = listOf(
        ConnectedPeer(slot = 1, displayName = "This phone", isCurrentHost = true)
    ),
    val gestures: List<GestureBinding> = emptyList(),
    val touchSleepModeEnabled: Boolean = false,
    val isRingingHeadset: Boolean = false,
    val wearDetectionEnabled: Boolean = true,
    val autoOffMinutes: Int = 30,
    val firmwareFlavor: FirmwareFlavor = FirmwareFlavor.StockHaylou,
    val phonAudioMode: PhonAudioMode = PhonAudioMode.ClassicLdac,
    val phonCodec: PhonCodec = PhonCodec.Idle,
    val phonSampleRateHz: Int = 0,
    val phonVbusPresent: Boolean = false,
    val phonCueConfig: PhonCueConfig = PhonCueConfig(),
    val phonFactoryCompEnabled: Boolean = true,
    val phonActiveBank: Int = 1,
    val phonHasBuildInfo: Boolean = false,
    val phonBuildMajor: Int = 0,
    val phonBuildMinor: Int = 0,
    val phonBuildPatch: Int = 0,
    val phonBuildStr: String = "",
    val phonBuildIsRelease: Boolean = false,
    val phonBuildIsDirty: Boolean = false,
    val phonModelName: String = "",
    val phonModelId: Int? = null,
    val phonBank1Valid: Boolean = false,
    val phonBank2Valid: Boolean = false,
    val phonBank1Seq: Int = 0,
    val phonBank2Seq: Int = 0,
    val phonBatteryMv: Int = 0,
    val phonAuracastState: Int = 0,
    val phonBroadcastId: Long = 0L,
    val phonSmartAncConfig: PhonSmartAncConfig = PhonSmartAncConfig(),
    val phonSmartAncTelemetry: PhonSmartAncTelemetry = PhonSmartAncTelemetry(),
    val phonFitCalibResult: PhonFitCalibResult = PhonFitCalibResult(),
) {
    val phonAuracastStatus: PhonAuracastState
        get() = PhonAuracastState.fromWire(phonAuracastState)

    val phonTransportPillLabel: String
        get() {
            val base = if (phonCodec == PhonCodec.Idle) {
                phonAudioMode.label
            } else {
                phonCodec.label
            }
            val rate = formatSampleRateHz(phonSampleRateHz)
            return if (rate.isNotEmpty()) "$base · $rate" else base
        }

    val resolvedFirmwareVersionDisplay: String
        get() = if (firmwareFlavor == FirmwareFlavor.Phon) {
            if (phonHasBuildInfo) {
                if (phonBuildIsRelease) {
                    "v$phonBuildMajor.$phonBuildMinor.$phonBuildPatch"
                } else {
                    val base = phonBuildStr.ifBlank { "$phonBuildMajor.$phonBuildMinor.$phonBuildPatch" }
                    if (phonBuildIsDirty && !base.endsWith("-dirty")) "$base-dirty" else base
                }
            } else {
                firmwareVersion.takeIf { it.isNotBlank() && it != "0.0.0" }?.let { "v$it" } ?: "Unknown"
            }
        } else {
            firmwareVersion.ifBlank { "Unknown" }
        }
}

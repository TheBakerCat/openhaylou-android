/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.core

import org.openhaylou.android.BuildConfig
import org.openhaylou.android.domain.AncDepth
import org.openhaylou.android.domain.AncMode
import org.openhaylou.android.domain.BatteryTelemetry
import org.openhaylou.android.domain.BuiltInEqPreset
import org.openhaylou.android.domain.ConnectedPeer
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.DiscoveredDevice
import org.openhaylou.android.domain.EarSide
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.GestureAction
import org.openhaylou.android.domain.GestureBinding
import org.openhaylou.android.domain.PhonAudioMode
import org.openhaylou.android.domain.PhonAuracastSource
import org.openhaylou.android.domain.PhonBeaconInfo
import org.openhaylou.android.domain.PhonCapabilities
import org.openhaylou.android.domain.PhonCodec
import org.openhaylou.android.domain.PhonCrashSlot
import org.openhaylou.android.domain.PhonCueConfig
import org.openhaylou.android.domain.PhonFitCalibAction
import org.openhaylou.android.domain.PhonFitCalibResult
import org.openhaylou.android.domain.PhonFitState
import org.openhaylou.android.domain.PhonHoodMode
import org.openhaylou.android.domain.PhonQuietRoomMode
import org.openhaylou.android.domain.PhonSmartAncConfig
import org.openhaylou.android.domain.PhonSmartAncTelemetry
import org.openhaylou.android.domain.PhonTransProfile
import org.openhaylou.android.domain.PhonWindMode
import org.openhaylou.android.domain.OtaPhase
import org.openhaylou.android.domain.OtaUiState
import org.openhaylou.android.domain.SoundMarketPreset
import org.openhaylou.android.domain.SpatialAudioMode
import org.openhaylou.android.domain.SpatialAudioScene
import org.openhaylou.android.domain.TouchTrigger
import org.openhaylou.android.domain.UfwValidationReport
import org.openhaylou.android.domain.truncateUtf8Safe

/**
 * Kotlin domain adapter over `OpenHaylouNativeBridge` (JNI -> `deps/libphon`).
 * Maps universal Haylou model capabilities, live device state, and consumer-friendly
 * firmware validation reports without duplicating any protocol framing in Kotlin.
 */
class OpenHaylouCoreEngine {

    fun coreVersion(): String = OpenHaylouNativeBridge.nativeCoreVersion()

    fun listSupportedDemoDevices(): List<DiscoveredDevice> {
        if (!BuildConfig.DEBUG) return emptyList()
        val raw = OpenHaylouNativeBridge.nativeListSupportedModels()
        if (raw.isBlank()) {
            return listOf(DiscoveredDevice.DefaultSimulatedS40)
        }
        val parsed = LinkedHashMap<Int, DiscoveredDevice>()
        for (line in raw.lineSequence()) {
            val cols = line.split('|')
            if (cols.size < 5) continue
            val pid = cols[0].trim().toIntOrNull() ?: continue
            val displayName = cols[2].trim().ifEmpty { continue }
            val formFactor = parseFormFactor(cols[3].trim())
            val inRelease = cols.getOrNull(4)?.trim() != "0"
            if (!inRelease && parsed.containsKey(pid)) continue

            parsed.putIfAbsent(
                pid,
                DiscoveredDevice(
                    id = "sim:$pid",
                    name = displayName,
                    redactedAddress = DiscoveredDevice.REDACTED_MAC,
                    pid = pid,
                    modelLabel = formFactor.label,
                    formFactor = formFactor,
                    isSimulated = true,
                )
            )
        }
        if (parsed.isEmpty()) {
            return listOf(DiscoveredDevice.DefaultSimulatedS40)
        }

        // Surface representative Over-ear, TWS, and Open-ear flagships first, then the rest of the catalog
        val priorityPids = listOf(0x22, 0x10, 0x25, 0x16, 0x12, 0x13, 0x14, 0x27)
        val sorted = parsed.values.sortedWith(
            compareBy<DiscoveredDevice> { dev ->
                val idx = priorityPids.indexOf(dev.pid)
                if (idx >= 0) idx else 100 + dev.pid
            }.thenBy { it.name }
        )
        val phonS40 = DiscoveredDevice(
            id = "sim:phon:18",
            name = "Haylou S40 (Phon)",
            redactedAddress = DiscoveredDevice.REDACTED_MAC,
            pid = 0x22,
            modelLabel = "Phon · Over-ear headphones",
            formFactor = DeviceFormFactor.HeadsetSingle,
            isSimulated = true,
            firmwareFlavor = FirmwareFlavor.Phon,
            modelId = 18,
            phonBeacon = PhonBeaconInfo(isConnectableReady = true),
        )
        return listOf(sorted.first(), phonS40) + sorted.drop(1)
    }

    fun inferPidFromName(name: String): Int? {
        val pid = OpenHaylouNativeBridge.nativeInferPidFromName(name)
        return if (pid > 0) pid else null
    }

    fun parseBleAdvertisementPid(manufacturerPayload: ByteArray?, localName: String?): Int? {
        if (manufacturerPayload == null || manufacturerPayload.isEmpty()) {
            return localName?.let { inferPidFromName(it) }
        }
        val pid = OpenHaylouNativeBridge.nativeParseBleAdvertisement(manufacturerPayload, localName ?: "")
        return if (pid > 0) pid else null
    }

    fun isPhonServiceUuid(uuid: String): Boolean =
        OpenHaylouNativeBridge.nativeIsPhonServiceUuid(uuid)

    fun parsePhonAdvertisement(
        manufacturerPayload0x464F: ByteArray?,
        serviceUuids: List<String>,
        localName: String?,
    ): PhonBeaconInfo? {
        if (!localName.isNullOrBlank() &&
            org.openhaylou.android.bluetooth.BluetoothTransportManager.isLeAudioMediaEndpointName(localName)
        ) {
            return null
        }
        val hasMfg = manufacturerPayload0x464F != null && manufacturerPayload0x464F.isNotEmpty()
        if (!hasMfg && serviceUuids.isEmpty()) {
            return null
        }
        val raw = OpenHaylouNativeBridge.nativeParsePhonAdvertisement(
            manufacturerPayload0x464F,
            serviceUuids.toTypedArray(),
            localName ?: "",
        )
        val kv = parseKv(raw)
        if (!kv.bool("matched", false)) return null
        val batt = kv["battery_pct"]?.toIntOrNull()?.takeIf { it in 0..100 }
        val hasMfgBeacon = kv.bool("has_mfg_beacon", hasMfg)
        return PhonBeaconInfo(
            beaconVersion = kv["beacon_version"]?.toIntOrNull() ?: 1,
            modelId = kv["model_id"]?.toIntOrNull() ?: 0,
            protoVersion = kv["proto_version"]?.toIntOrNull() ?: 1,
            flags = kv["flags"]?.toIntOrNull() ?: 0x01,
            batteryPercent = batt,
            featureHintLo16 = kv["feature_hint_lo16"]?.toIntOrNull() ?: 0,
            isConnectableReady = kv.bool("connectable_ready", true),
            isCharging = kv.bool("charging", false),
            isOtaTentativePending = kv.bool("ota_tentative", false),
            hasManufacturerBeacon = hasMfgBeacon,
        )
    }

    fun capabilitiesForPid(pid: Int): DeviceCapabilities {
        val kv = parseKv(OpenHaylouNativeBridge.nativeGetModelCapabilities(pid))
        val formFactor = parseFormFactor(kv["form_factor"])
        val parsedEqPresets = kv["supported_eq_presets"]
            ?.split(",")
            ?.mapNotNull { token ->
                val wire = token.trim().toIntOrNull() ?: return@mapNotNull null
                BuiltInEqPreset.entries.firstOrNull { it.wireMode == wire }
            }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(
                BuiltInEqPreset.Default,
                BuiltInEqPreset.Subwoofer,
                BuiltInEqPreset.Rock,
                BuiltInEqPreset.Soft,
                BuiltInEqPreset.Classical,
            )
        return DeviceCapabilities(
            pid = kv["pid"]?.toIntOrNull() ?: pid,
            modelCode = kv["model_code"] ?: "S40",
            marketingName = kv["marketing_name"] ?: "Haylou Audio",
            formFactor = formFactor,
            primaryRfcommUuid = kv["primary_uuid"] ?: "0000fd3d-0000-1000-8000-00805f9b34fb",
            fallbackRfcommUuid = kv["fallback_uuid"] ?: "0000fd3d-0000-1000-8000-00805f9b34fb",
            inReleaseCatalog = kv.bool("in_release", true),
            supportsAnc = kv.bool("supports_anc", true),
            supportsTransparency = kv.bool("supports_transparency", kv.bool("supports_anc", true)),
            supportsAncDepth = kv.bool("supports_anc_depth", false),
            supportsAdaptiveAnc = kv.bool("supports_adaptive_anc", false),
            supportsWindReduction = kv.bool("supports_wind_reduction", false),
            supportsBuiltInEq = kv.bool("supports_builtin_eq", true),
            supportsCustom10BandEq = kv.bool("supports_custom_eq", false),
            supportsSoundMarket = kv.bool("supports_sound_market", false),
            supportsLdac = kv.bool("supports_ldac", false),
            supportsSpatialAudio = kv.bool("supports_spatial_audio", false),
            supportsGameMode = kv.bool("supports_game_mode", true),
            supportsMultipoint = kv.bool("supports_multipoint", false),
            supportsTouchGestures = kv.bool("supports_touch_gestures", true),
            supportsTouchSleepMode = kv.bool("supports_touch_sleep_mode", false),
            supportsFindRing = kv.bool("supports_find_ring", true),
            supportsRename = kv.bool("supports_rename", true),
            supportsAutoOff = kv.bool("supports_auto_off", false),
            supportsWearDetection = kv.bool("supports_wear_detection", formFactor == DeviceFormFactor.TwsStereo),
            supportsRcspOta = kv.bool("supports_rcsp_ota", false),
            hasDualEarbudBattery = kv.bool("has_dual_battery", formFactor == DeviceFormFactor.TwsStereo),
            hasCaseBattery = kv.bool("has_case_battery", formFactor == DeviceFormFactor.TwsStereo),
            supportedEqPresets = parsedEqPresets,
        )
    }

    fun openSession(
        pid: Int,
        simulatedDevice: Boolean,
        callbacks: OpenHaylouNativeCallbacks,
    ): Long = OpenHaylouNativeBridge.nativeCreateSession(pid, simulatedDevice, callbacks)

    fun openPhonSession(
        modelId: Int,
        simulatedDevice: Boolean,
        callbacks: OpenHaylouNativeCallbacks,
    ): Long = OpenHaylouNativeBridge.nativeCreatePhonSession(modelId, simulatedDevice, callbacks)

    fun feedPhonGattBytes(handle: Long, bytes: ByteArray) {
        if (handle != 0L && bytes.isNotEmpty()) {
            OpenHaylouNativeBridge.nativeFeedPhonGattBytes(handle, bytes)
        }
    }

    fun negotiatePhonCapabilities(
        handle: Long,
        fallbackModelId: Int,
        cacheKey: String,
        forceRefresh: Boolean = false,
    ): PhonCapabilities {
        val raw = OpenHaylouNativeBridge.nativeNegotiatePhonCapabilities(handle, fallbackModelId, cacheKey, forceRefresh)
        val kv = parseKv(raw)
        return PhonCapabilities(
            modelId = kv["model_id"]?.toIntOrNull() ?: fallbackModelId,
            hwRev = kv["hw_rev"]?.toIntOrNull() ?: 1,
            maxPeqBands = kv["max_peq_bands"]?.toIntOrNull() ?: 64,
            factoryPeqBands = kv["factory_peq_bands"]?.toIntOrNull() ?: 10,
            ancDepthLevels = kv["anc_depth_levels"]?.toIntOrNull() ?: 3,
            supportedCodecsMask = kv["supported_codecs_mask"]?.toIntOrNull() ?: 0x67,
            featureFlags = kv["feature_flags"]?.toLongOrNull() ?: 0L,
            synthesizedFallback = kv.bool("synthesized_fallback", false),
        )
    }

    fun applyPhonCapabilities(
        base: DeviceCapabilities,
        ofCaps: PhonCapabilities,
        deviceName: String = "",
        modelName: String = "",
    ): DeviceCapabilities {
        val candidateName = modelName.ifBlank { deviceName }
            .takeIf { it.isNotBlank() && it != "Phon Device" && it != "Haylou Audio" }
        val resolvedSlug = GitHubReleaseUpdater.resolvePhonOtaBoardSlug(
            modelId = ofCaps.modelId,
            modelName = candidateName,
        )
        val isS40 = resolvedSlug == "s40"
        val resolvedMarketingName = when {
            modelName.isNotBlank() -> modelName
            isS40 -> "Haylou S40"
            deviceName.isNotBlank() && deviceName != "Haylou Audio" -> deviceName
            else -> "Phon Device"
        }
        val resolvedModelCode = when {
            isS40 -> "S40"
            resolvedSlug != null -> resolvedSlug.uppercase(java.util.Locale.US)
            else -> "PHON"
        }
        return base.copy(
            modelCode = resolvedModelCode,
            marketingName = resolvedMarketingName,
            supportsAnc = ofCaps.hasFeature(2),
            supportsTransparency = ofCaps.hasFeature(3),
            supportsAdaptiveAnc = ofCaps.hasFeature(4),
            supportsAncDepth = ofCaps.hasFeature(5) && ofCaps.ancDepthLevels > 0,
            supportsWindReduction = ofCaps.hasFeature(6),
            supportsBuiltInEq = false,
            supportsCustom10BandEq = ofCaps.hasFeature(7),
            supportsSoundMarket = false,
            supportsLdac = (ofCaps.supportedCodecsMask and 0x04) != 0,
            supportsSpatialAudio = false,
            supportsGameMode = false,
            supportsMultipoint = false,
            supportsTouchGestures = false,
            supportsTouchSleepMode = false,
            supportsFindRing = false,
            supportsRename = ofCaps.supportsDeviceRename,
            supportsAutoOff = false,
            supportsWearDetection = ofCaps.hasFeature(14),
            supportsFactoryReset = false,
            hasDualEarbudBattery = ofCaps.hasFeature(1),
            hasCaseBattery = ofCaps.hasFeature(1),
            supportsRcspOta = false,
            supportsFactoryCurveToggle = ofCaps.supportsFactoryCurveToggle,
            supportsAudioModeSwitch = ofCaps.supportsAudioModeSwitch,
            supportsLeAudioUnicast = ofCaps.supportsLeAudioUnicast,
            supportsAuracastSink = ofCaps.supportsAuracastSink,
            supportsCustomCues = ofCaps.supportsCustomCues,
            supportsSignedDualbankOta = ofCaps.supportsSignedDualbankOta,
            supportsQuietRoomAnc = ofCaps.supportsQuietRoomAnc,
            supportsHoodMode = ofCaps.supportsHoodMode,
            supportsFitSealCalib = ofCaps.supportsFitSealCalib,
            supportsAntiShockDrc = ofCaps.supportsAntiShockDrc,
            supportsHumNotchTracker = ofCaps.supportsHumNotchTracker,
            supportsSpeakToChat = ofCaps.supportsSpeakToChat,
            supportsTransparencyProfiles = ofCaps.supportsTransparencyProfiles,
            supportsBuildInfo = ofCaps.supportsBuildInfo,
            supportsBankSwitch = ofCaps.supportsBankSwitch,
            supportsDeviceLogs = ofCaps.supportsDeviceLogs,
        )
    }

    fun setPhonAudioMode(handle: Long, mode: PhonAudioMode): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetPhonAudioMode(handle, mode.wireCode) == 0

    fun setPhonCueConfig(handle: Long, config: PhonCueConfig): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetPhonCueConfig(
            handle, config.enabled, config.volumePercent, config.enabledMask.toInt()
        ) == 0

    fun setPhonFactoryComp(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetPhonFactoryComp(handle, enabled) == 0

    fun setPhonSmartAncConfig(handle: Long, cfg: PhonSmartAncConfig): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetPhonSmartAncConfig(
            handle,
            cfg.quietRoomMode.wireCode,
            cfg.manualFfQ14.coerceIn(0, 16384),
            cfg.manualFbQ14.coerceIn(0, 16384),
            cfg.quietMinFbPct.coerceIn(10, 100),
            cfg.windMode.wireCode,
            cfg.windSens.coerceIn(0, 100),
            cfg.hoodMode.wireCode,
            cfg.hoodSens.coerceIn(0, 100),
            cfg.antiShockEnabled,
            cfg.antiShockSens.coerceIn(0, 100),
            cfg.humEnabled,
            cfg.humIntervalMs.coerceIn(40, 2000),
            cfg.humMaxBoostDbX10.coerceIn(10, 60),
            cfg.humQX10.coerceIn(20, 100),
            cfg.transProfile.wireCode,
            cfg.transGainQ14.coerceIn(0, 24576),
            cfg.speakToChatEnabled,
            cfg.speakSens.coerceIn(0, 100),
            cfg.speakHoldS.coerceIn(2, 20),
            cfg.speakDuckPct.coerceIn(0, 90),
        ) == 0

    fun refreshPhonSmartAncTelemetry(handle: Long): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeRefreshPhonSmartAncTelemetry(handle) == 0

    fun runPhonFitCalibration(
        handle: Long,
        action: PhonFitCalibAction,
        compEnabled: Boolean,
        maxBoostDbX10: Int,
    ): Boolean = handle != 0L && OpenHaylouNativeBridge.nativeRunPhonFitCalibration(
        handle, action.wireCode, compEnabled, maxBoostDbX10.coerceIn(10, 60)
    ) == 0

    fun auracastScanAndGetSources(handle: Long): List<PhonAuracastSource> {
        if (handle == 0L) return emptyList()
        val raw = OpenHaylouNativeBridge.nativeAuracastScanAndGetSources(handle)
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val cols = line.split('|')
            if (cols.size < 4) return@mapNotNull null
            val bid = cols[0].trim().toLongOrNull() ?: return@mapNotNull null
            PhonAuracastSource(
                broadcastId = bid,
                rssiDbm = cols[1].trim().toIntOrNull() ?: -60,
                encrypted = cols[2].trim() == "1",
                broadcastName = cols[3].trim(),
            )
        }.toList()
    }

    fun auracastJoin(handle: Long, broadcastId: Long, broadcastCode: ByteArray?): Boolean {
        if (handle == 0L) return false
        if (broadcastCode != null && broadcastCode.size > 16) return false
        return OpenHaylouNativeBridge.nativeAuracastJoin(handle, broadcastId, broadcastCode) == 0
    }

    fun auracastStop(handle: Long): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeAuracastStop(handle) == 0

    fun validatePhonOta(fileName: String, bytes: ByteArray): UfwValidationReport {
        val raw = OpenHaylouNativeBridge.nativeValidatePhonOtaBuffer(fileName, bytes)
        val kv = parseKv(raw)
        val isValid = kv.bool("valid", false)
        return UfwValidationReport(
            isValid = isValid,
            fileName = fileName,
            fileSizeBytes = kv["file_size"]?.toLongOrNull() ?: bytes.size.toLong(),
            targetDeviceName = kv["chip_name"] ?: "Phon Device",
            preservesCalibration = true,
            userMessage = if (isValid) {
                "Verified Phon update package · Ready to install"
            } else {
                "This file isn't a valid Phon update package"
            },
        )
    }

    fun startPhonOta(handle: Long, phonotaBytes: ByteArray, maxAttWriteLimit: Int): Int {
        if (handle == 0L) return 2
        return OpenHaylouNativeBridge.nativeStartPhonOta(handle, phonotaBytes, maxAttWriteLimit)
    }

    fun closeSession(handle: Long) {
        if (handle != 0L) {
            OpenHaylouNativeBridge.nativeDestroySession(handle)
        }
    }

    fun setAdapterAvailable(available: Boolean, handle: Long = 0L) {
        OpenHaylouNativeBridge.nativeSetAdapterAvailable(handle, available)
    }

    fun feedControlBytes(handle: Long, bytes: ByteArray) {
        if (handle != 0L && bytes.isNotEmpty()) {
            OpenHaylouNativeBridge.nativeFeedControlBytes(handle, bytes)
        }
    }

    fun syncInitialState(handle: Long): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSyncInitialState(handle) == 0

    fun readStateSnapshot(handle: Long): DeviceTelemetryState {
        if (handle == 0L) return DeviceTelemetryState()
        return decodeTelemetrySnapshot(OpenHaylouNativeBridge.nativeGetStateSnapshot(handle))
    }

    fun setAncMode(handle: Long, mode: AncMode): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetAncMode(handle, mode.wireCode) == 0

    fun setAncDepth(handle: Long, depth: AncDepth): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetAncDepth(handle, depth.wireCode) == 0

    fun setWindNoiseReduction(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetWindNoiseReduction(handle, enabled) == 0

    fun selectBuiltInEq(handle: Long, preset: BuiltInEqPreset): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSelectBuiltInEqPreset(handle, preset.wireMode) == 0

    fun applyCustomEq(handle: Long, gainsDb: List<Int>): Boolean {
        if (handle == 0L || gainsDb.size != 10) return false
        val clamped = IntArray(10) { idx ->
            gainsDb[idx].coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
        }
        return OpenHaylouNativeBridge.nativeApplyCustomEq10Band(handle, clamped) == 0
    }

    fun selectSoundMarketPreset(handle: Long, preset: SoundMarketPreset): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSelectSoundMarketPreset(handle, preset.slotId) == 0

    fun setLdac(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetLdacEnabled(handle, enabled) == 0

    fun setSpatialMode(handle: Long, mode: SpatialAudioMode): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetSpatialAudioMode(handle, mode.wireCode) == 0

    fun setSpatialScene(handle: Long, scene: SpatialAudioScene): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetSpatialAudioScene(handle, scene.wireCode) == 0

    fun setGameMode(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetGameMode(handle, enabled) == 0

    fun setMultipoint(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetMultipointEnabled(handle, enabled) == 0

    fun setGesture(handle: Long, side: EarSide, trigger: TouchTrigger, action: GestureAction): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetTouchGesture(
            handle,
            side.wireSide,
            trigger.wireTrigger,
            action.wireAction,
        ) == 0

    fun setTouchSleepMode(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetTouchSleepMode(handle, enabled) == 0

    fun setFindRing(handle: Long, ringing: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetFindHeadsetRing(handle, ringing) == 0

    fun renameBluetooth(handle: Long, name: String): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeRenameBluetooth(handle, truncateUtf8Safe(name.trim(), 31)) == 0

    fun setWearDetection(handle: Long, enabled: Boolean): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetWearDetection(handle, enabled) == 0

    fun setAutoOffMinutes(handle: Long, minutes: Int): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeSetAutoOffMinutes(handle, minutes) == 0

    fun factoryReset(handle: Long): Boolean =
        handle != 0L && OpenHaylouNativeBridge.nativeFactoryReset(handle) == 0

    fun validateUfw(fileName: String, bytes: ByteArray): UfwValidationReport {
        val raw = OpenHaylouNativeBridge.nativeValidateUfwBuffer(fileName, bytes)
        val kv = parseKv(raw)
        val isValid = kv.bool("valid", false) &&
            kv.bool("bank1_h1000_ok", false) &&
            kv.bool("bank2_h1000_ok", false)
        val preservesCal = kv.bool("preserves_ancif", false)
        val userMsg = if (isValid) {
            if (preservesCal) {
                "Verified update package · Keeps factory acoustic calibration"
            } else {
                "Verified update package · Ready to install"
            }
        } else {
            "This file isn't compatible or was incomplete"
        }
        return UfwValidationReport(
            isValid = isValid,
            fileName = fileName,
            fileSizeBytes = kv["file_size"]?.toLongOrNull() ?: bytes.size.toLong(),
            targetDeviceName = kv["chip_name"] ?: "Haylou Audio",
            preservesCalibration = preservesCal,
            userMessage = userMsg,
        )
    }

    fun startRcspOta(handle: Long, ufwBytes: ByteArray, dryRunOnly: Boolean): Int {
        if (handle == 0L) return 2 // ErrorCode::NotConnected
        return OpenHaylouNativeBridge.nativeStartRcspOta(handle, ufwBytes, dryRunOnly)
    }

    fun feedRcspBytes(handle: Long, bytes: ByteArray) {
        if (handle != 0L && bytes.isNotEmpty()) {
            OpenHaylouNativeBridge.nativeFeedRcspBytes(handle, bytes)
        }
    }

    fun cancelRcspOta(handle: Long) {
        if (handle != 0L) {
            OpenHaylouNativeBridge.nativeCancelRcspOta(handle)
        }
    }

    fun decodeTelemetrySnapshot(rawKv: String): DeviceTelemetryState {
        val kv = parseKv(rawKv)
        val ancWire = kv["anc_mode"]?.toIntOrNull() ?: 1
        val ancMode = AncMode.entries.firstOrNull { it.wireCode == ancWire } ?: AncMode.NoiseCancellation

        val depthWire = kv["anc_depth"]?.toIntOrNull() ?: 0
        val ancDepth = AncDepth.entries.firstOrNull { it.wireCode == depthWire } ?: AncDepth.High

        val eqWire = kv["eq_preset"]?.toIntOrNull() ?: 0
        val eqPreset = BuiltInEqPreset.entries.firstOrNull { it.wireMode == eqWire } ?: BuiltInEqPreset.Default

        val marketSlot = kv["sound_market_slot"]?.toIntOrNull() ?: 0
        val marketPreset = SoundMarketPreset.entries.firstOrNull { it.slotId == marketSlot }

        val customBands = kv["custom_eq"]
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.size == 10 }
            ?: CustomEqPreset.Flat.gainsDb

        val spatialWire = kv["spatial_mode"]?.toIntOrNull() ?: 2
        val spatialMode = SpatialAudioMode.entries.firstOrNull { it.wireCode == spatialWire } ?: SpatialAudioMode.Off

        val sceneWire = kv["spatial_scene"]?.toIntOrNull() ?: 0
        val spatialScene = SpatialAudioScene.entries.firstOrNull { it.wireCode == sceneWire } ?: SpatialAudioScene.Music

        val peerCount = kv["peer_count"]?.toIntOrNull() ?: 1
        val peers = (0 until peerCount).map { idx ->
            val rawPeerName = kv["peer.$idx.name"].orEmpty()
            val cleanPeerName = when {
                rawPeerName.isBlank() || rawPeerName == "PHONE_A" || rawPeerName == "Studio Host" ->
                    if (idx == 0) "This phone" else "Device ${idx + 1}"
                else -> rawPeerName
            }
            ConnectedPeer(
                slot = idx + 1,
                displayName = cleanPeerName,
                isCurrentHost = idx == 0,
            )
        }

        val gestures = buildList {
            for (side in EarSide.entries) {
                for (trigger in TouchTrigger.entries) {
                    val key = "gesture.${side.wireSide}.${trigger.wireTrigger}"
                    val actionWire = kv[key]?.toIntOrNull()
                    if (actionWire != null) {
                        val action = GestureAction.entries.firstOrNull { it.wireAction == actionWire }
                            ?: GestureAction.Disabled
                        add(GestureBinding(side, trigger, action))
                    }
                }
            }
        }

        val rawFw = (kv["fw_version"] ?: "").removePrefix("v").removePrefix("V").trim()
        val flavor = if (kv["firmware_flavor"] == "phon") FirmwareFlavor.Phon else FirmwareFlavor.StockHaylou
        val audioModeWire = kv["phon_audio_mode"]?.toIntOrNull() ?: 0
        val audioMode = PhonAudioMode.entries.firstOrNull { it.wireCode == audioModeWire }
            ?: PhonAudioMode.ClassicLdac
        val phonCodec = PhonCodec.fromWire(kv["phon_codec"]?.toIntOrNull() ?: 0)
        val phonSampleRateHz = kv["phon_sample_rate_hz"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val phonVbusPresent = kv.bool("phon_vbus_present", false)
        val validPctRange = if (flavor == FirmwareFlavor.Phon) 0..100 else 1..100

        return DeviceTelemetryState(
            localBluetoothName = kv["bt_name"]
                ?: if (flavor == FirmwareFlavor.Phon) "Phon Device" else "Haylou Audio",
            firmwareVersion = rawFw,
            battery = BatteryTelemetry(
                headsetPercent = kv["battery_headset"]?.toIntOrNull()?.takeIf { it in validPctRange },
                leftPercent = kv["battery_left"]?.toIntOrNull()?.takeIf { it in validPctRange },
                rightPercent = kv["battery_right"]?.toIntOrNull()?.takeIf { it in validPctRange },
                casePercent = kv["battery_case"]?.toIntOrNull()?.takeIf { it in validPctRange },
                leftCharging = kv.bool("charging_left", false),
                rightCharging = kv.bool("charging_right", false),
                caseCharging = kv.bool("charging_case", false),
            ),
            ancMode = ancMode,
            ancDepth = ancDepth,
            windNoiseReduction = kv.bool("wind_reduction", true),
            activeEqPreset = eqPreset,
            activeSoundMarketPreset = marketPreset,
            customEqGainsDb = customBands,
            ldacEnabled = kv.bool("ldac", false),
            spatialMode = spatialMode,
            spatialScene = spatialScene,
            gameModeEnabled = kv.bool("game_mode", false),
            multipointEnabled = kv.bool("multipoint", false),
            connectedPeers = peers,
            gestures = gestures,
            touchSleepModeEnabled = kv.bool("touch_sleep_mode", false),
            isRingingHeadset = kv.bool("ringing", false),
            wearDetectionEnabled = kv.bool("wear_detection", true),
            autoOffMinutes = kv["auto_off_min"]?.toIntOrNull() ?: 30,
            firmwareFlavor = flavor,
            phonAudioMode = audioMode,
            phonCodec = phonCodec,
            phonSampleRateHz = phonSampleRateHz,
            phonVbusPresent = phonVbusPresent,
            phonCueConfig = PhonCueConfig(
                enabled = kv.bool("phon_cues_enabled", true),
                volumePercent = kv["phon_cues_volume"]?.toIntOrNull() ?: 60,
                enabledMask = kv["phon_cues_mask"]?.toLongOrNull() ?: 0xFFFFL,
            ),
            phonFactoryCompEnabled = kv.bool("phon_factory_comp", true),
            phonActiveBank = kv["phon_active_bank"]?.toIntOrNull() ?: 1,
            phonHasBuildInfo = kv.bool("phon_has_build_info", false),
            phonBuildMajor = kv["phon_build_major"]?.toIntOrNull() ?: 0,
            phonBuildMinor = kv["phon_build_minor"]?.toIntOrNull() ?: 0,
            phonBuildPatch = kv["phon_build_patch"]?.toIntOrNull() ?: 0,
            phonBuildStr = kv["phon_build_str"] ?: "",
            phonBuildIsRelease = kv.bool("phon_build_is_release", false),
            phonBuildIsDirty = kv.bool("phon_build_is_dirty", false),
            phonModelName = kv["phon_model_name"] ?: "",
            phonModelId = kv["phon_model_id"]?.toIntOrNull(),
            phonBank1Valid = kv.bool("phon_bank1_valid", false),
            phonBank2Valid = kv.bool("phon_bank2_valid", false),
            phonBank1Seq = kv["phon_bank1_seq"]?.toIntOrNull() ?: 0,
            phonBank2Seq = kv["phon_bank2_seq"]?.toIntOrNull() ?: 0,
            phonBatteryMv = kv["phon_battery_mv"]?.toIntOrNull() ?: 0,
            phonAuracastState = kv["phon_auracast_state"]?.toIntOrNull() ?: 0,
            phonBroadcastId = kv["phon_broadcast_id"]?.toLongOrNull() ?: 0L,
            phonSmartAncConfig = PhonSmartAncConfig(
                quietRoomMode = PhonQuietRoomMode.entries.firstOrNull {
                    it.wireCode == (kv["sa_quiet_mode"]?.toIntOrNull() ?: 4)
                } ?: PhonQuietRoomMode.Auto,
                manualFfQ14 = kv["sa_manual_ff_q14"]?.toIntOrNull() ?: 16384,
                manualFbQ14 = kv["sa_manual_fb_q14"]?.toIntOrNull() ?: 16384,
                quietMinFbPct = kv["sa_quiet_min_fb_pct"]?.toIntOrNull() ?: 55,
                windMode = PhonWindMode.entries.firstOrNull {
                    it.wireCode == (kv["sa_wind_mode"]?.toIntOrNull() ?: 1)
                } ?: PhonWindMode.Auto,
                windSens = kv["sa_wind_sens"]?.toIntOrNull() ?: 60,
                hoodMode = PhonHoodMode.entries.firstOrNull {
                    it.wireCode == (kv["sa_hood_mode"]?.toIntOrNull() ?: 1)
                } ?: PhonHoodMode.Auto,
                hoodSens = kv["sa_hood_sens"]?.toIntOrNull() ?: 60,
                antiShockEnabled = kv.bool("sa_anti_shock_en", false),
                antiShockSens = kv["sa_anti_shock_sens"]?.toIntOrNull() ?: 65,
                humEnabled = kv.bool("sa_hum_en", false),
                humIntervalMs = kv["sa_hum_interval_ms"]?.toIntOrNull() ?: 160,
                humMaxBoostDbX10 = kv["sa_hum_max_boost_db_x10"]?.toIntOrNull() ?: 40,
                humQX10 = kv["sa_hum_q_x10"]?.toIntOrNull() ?: 60,
                transProfile = PhonTransProfile.entries.firstOrNull {
                    it.wireCode == (kv["sa_trans_profile"]?.toIntOrNull() ?: 0)
                } ?: PhonTransProfile.Natural,
                transGainQ14 = kv["sa_trans_gain_q14"]?.toIntOrNull() ?: 16384,
                speakToChatEnabled = kv.bool("sa_speak_en", false),
                speakSens = kv["sa_speak_sens"]?.toIntOrNull() ?: 60,
                speakHoldS = kv["sa_speak_hold_s"]?.toIntOrNull() ?: 6,
                speakDuckPct = kv["sa_speak_duck_pct"]?.toIntOrNull() ?: 70,
            ),
            phonSmartAncTelemetry = PhonSmartAncTelemetry(
                effFfQ14 = kv["st_eff_ff_q14"]?.toIntOrNull() ?: 0,
                effFbQ14 = kv["st_eff_fb_q14"]?.toIntOrNull() ?: 0,
                ambientLfDb = kv["st_ambient_lf_db"]?.toIntOrNull() ?: -60,
                ambientHfDb = kv["st_ambient_hf_db"]?.toIntOrNull() ?: -60,
                windLevelPct = kv["st_wind_level_pct"]?.toIntOrNull() ?: 0,
                hoodLevelPct = kv["st_hood_level_pct"]?.toIntOrNull() ?: 0,
                humFreqHz = kv["st_hum_freq_hz"]?.toIntOrNull() ?: 0,
                humProminenceDbX10 = kv["st_hum_prom_db_x10"]?.toIntOrNull() ?: 0,
                stateFlags = kv["st_state_flags"]?.toIntOrNull() ?: 0,
                dmaFrames = kv["st_dma_frames"]?.toLongOrNull() ?: 0L,
            ),
            phonFitCalibResult = PhonFitCalibResult(
                fitState = PhonFitState.entries.firstOrNull {
                    it.wireCode == (kv["fit_state"]?.toIntOrNull() ?: 0)
                } ?: PhonFitState.Idle,
                flags = kv["fit_flags"]?.toIntOrNull() ?: 0,
                maxBoostDbX10 = kv["fit_max_boost_db_x10"]?.toIntOrNull() ?: 40,
                sealScoreLPct = kv["fit_seal_l_pct"]?.toIntOrNull() ?: 0,
                sealScoreRPct = kv["fit_seal_r_pct"]?.toIntOrNull() ?: 0,
                leakLDbX10 = kv["fit_leak_l_db_x10"]?.toIntOrNull() ?: 0,
                leakRDbX10 = kv["fit_leak_r_db_x10"]?.toIntOrNull() ?: 0,
                appliedCompLDbX10 = kv["fit_comp_l_db_x10"]?.toIntOrNull() ?: 0,
                appliedCompRDbX10 = kv["fit_comp_r_db_x10"]?.toIntOrNull() ?: 0,
            ),
        )
    }

    fun decodeOtaState(
        phaseCode: Int,
        progressPermille: Int,
        transferredBytes: Long,
        totalBytes: Long,
        rawDetail: String = "",
    ): OtaUiState {
        val phase = when (phaseCode) {
            1 -> OtaPhase.PrimingSppSlot
            2 -> OtaPhase.Authenticating
            3 -> OtaPhase.QueryingTarget
            4 -> OtaPhase.InquiringPermission
            5 -> OtaPhase.TransferringBlocks
            6 -> OtaPhase.VerifyingBankCrc
            7 -> OtaPhase.RebootingDevice
            8 -> OtaPhase.Completed
            9 -> OtaPhase.DryRunPassed
            10 -> OtaPhase.Failed
            else -> OtaPhase.Idle
        }
        val active = phase in setOf(
            OtaPhase.PrimingSppSlot,
            OtaPhase.Authenticating,
            OtaPhase.QueryingTarget,
            OtaPhase.InquiringPermission,
            OtaPhase.TransferringBlocks,
            OtaPhase.VerifyingBankCrc,
            OtaPhase.RebootingDevice,
        )
        val detailText = if (phase == OtaPhase.Failed) {
            val parsedCode = extractDiagnosticCode(rawDetail)
            friendlyOtaFailureMessage(parsedCode, rawDetail)
        } else {
            phase.label
        }
        return OtaUiState(
            phase = phase,
            progressFraction = (progressPermille.coerceIn(0, 1000) / 1000f),
            transferredBytes = transferredBytes,
            totalBytes = totalBytes,
            detail = detailText,
            isTransferActive = active,
        )
    }

    /**
     * Maps C++ `phon::ErrorCode` (`0..13`) and raw non-PII diagnostic detail into plain,
     * accurate consumer copy with a concise parenthesized `(StepName, rc=X[, status=Y])` suffix.
     */
    fun friendlyOtaFailureMessage(errorCode: Int, rawDetail: String): String {
        val resolvedCode = if (errorCode > 0) errorCode else extractDiagnosticCode(rawDetail)
        val step = extractDiagnosticToken(rawDetail, "step=")
        val devStatus = extractDiagnosticToken(rawDetail, "status=").toIntOrNull() ?: 0
        val e5Count = extractDiagnosticToken(rawDetail, "e5=").toIntOrNull()
        val nativeMsg = extractDiagnosticMessage(rawDetail)
        val lower = rawDetail.lowercase()

        val base = when {
            devStatus == 142 -> when {
                nativeMsg.isNotBlank() -> nativeMsg
                e5Count != null && e5Count <= 8 ->
                    "Incompatible stock flash/bank layout (0x8E REMOTE_FILE_NOT_MATCH after $e5Count header reads; verify stock S40 v1.0.3.0)"
                e5Count != null ->
                    "Transfer aborted by headphones (0x8E after $e5Count blocks; RFCOMM read timeout or flash mismatch)"
                else -> "Headphones rejected firmware file match (0x8E REMOTE_FILE_NOT_MATCH)"
            }
            resolvedCode == 9 -> "Headphone verification did not match during update setup"
            resolvedCode == 6 || resolvedCode == 10 -> when {
                "battery" in lower || "low power" in lower ->
                    "Charge your headphones above 50% before updating"
                "multipoint" in lower || "host" in lower || "dual" in lower || "second" in lower ->
                    "Disconnect the second paired device before updating"
                "version" in lower || "up to date" in lower || "same" in lower ->
                    "Headphones declined this firmware version"
                "busy" in lower || "call" in lower ->
                    "Headphones are busy right now. Pause audio and try again"
                else ->
                    "Headphones declined the update request"
            }
            resolvedCode == 8 -> "This update file isn't compatible with these headphones"
            resolvedCode == 12 -> "Headphones could not verify the transferred update package"
            resolvedCode == 5 || resolvedCode == 11 -> when {
                "auth" in lower -> "Headphone verification did not match during update setup"
                else -> "Interrupted while sending update data to headphones"
            }
            resolvedCode == 2 || resolvedCode == 3 -> "Update connection closed by headphones. Keep them nearby and try again"
            resolvedCode == 4 -> "Headphones didn't respond in time. Close other headphone apps and try again"
            else -> when {
                "auth" in lower -> "Headphone verification did not match during update setup"
                "battery" in lower -> "Charge your headphones above 50% before updating"
                "timeout" in lower || "timed out" in lower ->
                    "Headphones didn't respond in time. Close other headphone apps and try again"
                "reject" in lower || "declin" in lower || "cannot" in lower || "can_ota" in lower ->
                    "Headphones declined the update request"
                "closed" in lower || "disconnect" in lower ->
                    "Update connection closed by headphones. Keep them nearby and try again"
                else -> "Update couldn't be completed. Reconnect your headphones and try again"
            }
        }

        val suffixParts = buildList {
            if (step.isNotEmpty() && step != "Failed" && step != "Unknown") {
                add(step)
            }
            if (resolvedCode > 0) {
                add("rc=$resolvedCode")
            }
            if (devStatus > 0) {
                add("status=$devStatus")
            }
            if (devStatus == 142 && e5Count != null) {
                add("e5=$e5Count")
            }
        }
        return if (suffixParts.isEmpty()) base else "$base (${suffixParts.joinToString(", ")})"
    }

    private fun extractDiagnosticCode(rawDetail: String): Int =
        extractDiagnosticToken(rawDetail, "code=").toIntOrNull() ?: -1

    private fun extractDiagnosticToken(rawDetail: String, marker: String): String {
        val idx = rawDetail.indexOf(marker)
        if (idx < 0) return ""
        val start = idx + marker.length
        val end = rawDetail.indexOf(' ', start).let { if (it < 0) rawDetail.length else it }
        return rawDetail.substring(start, end).trim()
    }

    private fun extractDiagnosticMessage(rawDetail: String): String {
        val idx = rawDetail.indexOf("msg=")
        if (idx < 0) return ""
        return rawDetail.substring(idx + 4).trim()
    }

    fun applyPhonProPeq(
        handle: Long,
        preampDb: Float,
        globalBypass: Boolean,
        autoPreamp: Boolean,
        soloMode: Int,
        soloSlot: Int,
        bands: List<org.openhaylou.android.domain.ProPeqBand>,
    ): Boolean {
        val types = IntArray(bands.size) { packBandTypeWithLayer(bands[it].type, bands[it].layer) }
        val freqs = FloatArray(bands.size) { bands[it].frequencyHz }
        val qs = FloatArray(bands.size) { bands[it].q }
        val gains = FloatArray(bands.size) { bands[it].gainDb }
        val enabled = BooleanArray(bands.size) { bands[it].enabled }
        return OpenHaylouNativeBridge.nativeApplyPhonProPeq(
            handle,
            preampDb,
            globalBypass,
            autoPreamp,
            soloMode,
            soloSlot,
            types,
            freqs,
            qs,
            gains,
            enabled,
        ) == 0
    }

    fun cachePhonQuickEq(
        handle: Long,
        presetWireMode: Int,
        customGainsDb: List<Int>,
    ) {
        if (handle == 0L) return
        val clamped = IntArray(10) { idx ->
            (customGainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
        }
        OpenHaylouNativeBridge.nativeCachePhonQuickEq(handle, presetWireMode, clamped)
    }

    fun readPhonCrashDumpReport(handle: Long): String =
        OpenHaylouNativeBridge.nativeReadPhonCrashDumpReport(handle)

    fun switchPhonBank(handle: Long, targetBank: Int): Int {
        if (handle == 0L) return 2
        return OpenHaylouNativeBridge.nativeSwitchPhonBank(handle, targetBank)
    }

    fun rebootPhonMaskromDfu(handle: Long): Int {
        if (handle == 0L) return 2
        return OpenHaylouNativeBridge.nativeRebootPhonMaskromDfu(handle)
    }

    fun readPhonDeviceLogs(handle: Long): Result<String> {
        if (handle == 0L) return Result.failure(IllegalStateException("Not connected"))
        val raw = OpenHaylouNativeBridge.nativeReadPhonDeviceLogs(handle)
        val kv = parseKv(raw)
        if (!kv.bool("ok", false)) {
            return Result.failure(IllegalStateException(kv["error"] ?: "Failed to read device logs"))
        }
        return Result.success(unescapeKvMultiline(kv["logs"].orEmpty()))
    }

    fun readAllPhonCrashDumps(handle: Long): Result<List<PhonCrashSlot>> {
        if (handle == 0L) return Result.failure(IllegalStateException("Not connected"))
        val raw = OpenHaylouNativeBridge.nativeReadAllPhonCrashDumps(handle)
        val kv = parseKv(raw)
        if (!kv.bool("ok", false)) {
            return Result.failure(IllegalStateException(kv["error"] ?: "Failed to read crash dumps"))
        }
        val count = (kv["count"]?.toIntOrNull() ?: 0).coerceIn(0, 32)
        val slots = buildList {
            for (i in 0 until count) {
                val prefix = "slot.$i."
                add(
                    PhonCrashSlot(
                        slotIndex = kv["${prefix}index"]?.toIntOrNull() ?: i,
                        bank = kv["${prefix}bank"]?.toIntOrNull() ?: 0,
                        uptimeMs = kv["${prefix}uptime_ms"]?.toLongOrNull() ?: 0L,
                        crc16 = kv["${prefix}crc16"] ?: "0x0000",
                        crcValid = kv.bool("${prefix}crc_valid", false),
                        reason = kv["${prefix}reason"] ?: "",
                        logTail = unescapeKvMultiline(kv["${prefix}log_tail"].orEmpty()),
                        formatted = unescapeKvMultiline(kv["${prefix}formatted"].orEmpty()),
                    )
                )
            }
        }
        return Result.success(slots)
    }

    private fun unescapeKvMultiline(raw: String): String {
        if ('\\' !in raw) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    '\\' -> { sb.append('\\'); i += 2; continue }
                    'n' -> { sb.append('\n'); i += 2; continue }
                    'r' -> { sb.append('\r'); i += 2; continue }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    fun savePhonProPeqToFlash(handle: Long): Boolean =
        OpenHaylouNativeBridge.nativeSavePhonProPeqToFlash(handle) == 0

    fun revertPhonProPeq(handle: Long): Boolean =
        OpenHaylouNativeBridge.nativeRevertPhonProPeq(handle) == 0

    fun parseAutoEqPresetWithPreamp(
        rawText: String,
        maxBands: Int,
        startId: Long,
    ): org.openhaylou.android.domain.AutoEqParseResult {
        if (rawText.isBlank() || maxBands <= 0) {
            return org.openhaylou.android.domain.AutoEqParseResult(emptyList(), null)
        }
        val nativeRaw = try {
            OpenHaylouNativeBridge.nativeParseAutoEqPreset(rawText, maxBands.coerceIn(1, 64))
        } catch (_: UnsatisfiedLinkError) {
            ""
        }
        if (nativeRaw.isNotBlank()) {
            val out = mutableListOf<org.openhaylou.android.domain.ProPeqBand>()
            var nextId = startId
            var nativePreamp: Float? = null
            for (line in nativeRaw.lineSequence()) {
                if (line.startsWith("preamp=")) {
                    nativePreamp = line.removePrefix("preamp=").trim().toFloatOrNull()
                    continue
                }
                if (!line.startsWith("band=")) continue
                val parts = line.removePrefix("band=").split(',')
                if (parts.size < 5) continue
                val typeCode = parts[0].trim().toIntOrNull() ?: 0
                val freq = parts[1].trim().toFloatOrNull() ?: continue
                val q = parts[2].trim().toFloatOrNull() ?: 1.41f
                val gain = parts[3].trim().toFloatOrNull() ?: 0f
                val enabled = parts[4].trim() != "0"
                val ftype = org.openhaylou.android.domain.PeqFilterType.entries
                    .firstOrNull { it.wireCode == typeCode }
                    ?: org.openhaylou.android.domain.PeqFilterType.Peaking
                out.add(
                    org.openhaylou.android.domain.ProPeqBand(
                        id = nextId++,
                        layer = org.openhaylou.android.domain.PeqLayerKind.AutoEq,
                        enabled = enabled,
                        type = ftype,
                        frequencyHz = freq.coerceIn(20f, 20000f),
                        q = q.coerceIn(0.1f, 24f),
                        gainDb = gain.coerceIn(-15f, 15f),
                    )
                )
            }
            if (out.isNotEmpty()) {
                val headerPreamp = org.openhaylou.android.domain.AutoEqParser.extractPreampHeader(rawText)
                val resolvedPreamp = headerPreamp ?: nativePreamp?.takeIf { kotlin.math.abs(it) > 1e-4f }
                return org.openhaylou.android.domain.AutoEqParseResult(out, resolvedPreamp)
            }
        }
        return org.openhaylou.android.domain.AutoEqParser.parseWithPreamp(rawText, maxBands, startId)
    }

    fun parseAutoEqPreset(
        rawText: String,
        maxBands: Int,
        startId: Long,
    ): List<org.openhaylou.android.domain.ProPeqBand> =
        parseAutoEqPresetWithPreamp(rawText, maxBands, startId).bands

    fun setPhonPsychoacoustics(
        handle: Long,
        cfg: org.openhaylou.android.domain.PsychoacousticsState,
    ): Boolean = OpenHaylouNativeBridge.nativeSetPhonPsychoacoustics(
        handle,
        cfg.fletcherMunsonEnabled,
        cfg.referenceSplDb,
        cfg.loudnessStrengthPct,
        cfg.bs2bPreset.ordinal,
        cfg.midSideWidthPct,
        cfg.warmTubeEnabled,
        cfg.warmTubeDrivePct,
        cfg.psychoBassEnabled,
        cfg.psychoBassBlendPct,
        cfg.psychoBassCutoffHz,
    ) == 0

    fun setPhonConvolverParams(
        handle: Long,
        enabled: Boolean,
        wetPct: Int,
        gainDbX10: Int,
    ): Boolean = OpenHaylouNativeBridge.nativeSetPhonConvolverParams(handle, enabled, wetPct, gainDbX10) == 0

    fun uploadPhonConvolverWav(
        handle: Long,
        wavBytes: ByteArray,
        fileName: String,
    ): org.openhaylou.android.domain.ConvolverState? {
        val kv = parseKv(OpenHaylouNativeBridge.nativeUploadPhonConvolverWav(handle, wavBytes))
        if (!kv.bool("ok", false)) return null
        return org.openhaylou.android.domain.ConvolverState(
            enabled = kv.bool("enabled", true),
            wetPct = kv["wet_pct"]?.toIntOrNull() ?: 100,
            gainDbX10 = kv["gain_db_x10"]?.toIntOrNull() ?: 0,
            channels = kv["channels"]?.toIntOrNull() ?: 2,
            loadedTaps = kv["loaded_taps"]?.toIntOrNull() ?: 0,
            maxTaps = kv["max_taps"]?.toIntOrNull() ?: 1024,
            sampleRateHz = kv["sr_hz"]?.toIntOrNull() ?: 48_000,
            loadedIrName = fileName,
        )
    }

    fun clearPhonConvolverIr(handle: Long): Boolean =
        OpenHaylouNativeBridge.nativeClearPhonConvolverIr(handle) == 0

    fun setPhonPeripherals(
        handle: Long,
        cfg: org.openhaylou.android.domain.PeripheralsConfigState,
    ): Boolean = OpenHaylouNativeBridge.nativeSetPhonPeripherals(
        handle,
        cfg.touchEnabled,
        cfg.palmTransparencyEnabled,
        cfg.tapEnabled,
        cfg.palmDuckMedia,
        cfg.palmHoldMs,
        cfg.palmDuckPct,
        cfg.ledMode.wireCode,
        cfg.ledBrightnessPct,
        cfg.ledRedEnabled,
        cfg.ledWhiteEnabled,
        cfg.imuWearEnabled,
        cfg.imuWearPause,
        cfg.imuWearAnc,
        cfg.imuHeadShakeStcGate,
        cfg.autoOffMinutes,
    ) == 0

    // Wave 3 Ecosystem: D1 Multipoint (0x25), D2 Fast/Swift Pair (0x26), D3 Find-My Siren & Beacons (0x27)
    fun getPhonMultipointState(handle: Long): org.openhaylou.android.domain.MultipointState? =
        parseMultipointKv(OpenHaylouNativeBridge.nativeGetPhonMultipointState(handle))

    fun setPhonMultipointConfig(
        handle: Long,
        enabled: Boolean,
        policy: org.openhaylou.android.domain.MultipointPolicy,
    ): org.openhaylou.android.domain.MultipointState? =
        parseMultipointKv(OpenHaylouNativeBridge.nativeSetPhonMultipointConfig(handle, enabled, policy.wireCode))

    fun switchPhonMultipointActive(
        handle: Long,
        slotIndex: Int,
    ): org.openhaylou.android.domain.MultipointState? =
        parseMultipointKv(OpenHaylouNativeBridge.nativeSwitchPhonMultipointActive(handle, slotIndex))

    fun disconnectPhonMultipointHost(
        handle: Long,
        slotIndex: Int,
    ): org.openhaylou.android.domain.MultipointState? =
        parseMultipointKv(OpenHaylouNativeBridge.nativeDisconnectPhonMultipointHost(handle, slotIndex))

    fun getPhonPairingProto(handle: Long): org.openhaylou.android.domain.PairingProtoState? =
        parsePairingProtoKv(OpenHaylouNativeBridge.nativeGetPhonPairingProto(handle))

    fun setPhonPairingProto(
        handle: Long,
        cfg: org.openhaylou.android.domain.PairingProtoState,
    ): org.openhaylou.android.domain.PairingProtoState? {
        val midBytes = org.openhaylou.android.domain.EcosystemKeyCodec.parseHex(cfg.fastPairModelIdHex, 3)
        val b0 = (midBytes?.get(0)?.toInt() ?: 0) and 0xFF
        val b1 = (midBytes?.get(1)?.toInt() ?: 0) and 0xFF
        val b2 = (midBytes?.get(2)?.toInt() ?: 0) and 0xFF
        return parsePairingProtoKv(
            OpenHaylouNativeBridge.nativeSetPhonPairingProto(
                handle,
                cfg.fastPairEnabled,
                cfg.swiftPairEnabled,
                cfg.fastPairDiscoverableOnly,
                b0,
                b1,
                b2,
                cfg.fastPairTxPowerDbm,
                cfg.swiftPairIntervalMs,
                cfg.swiftPairName,
            ),
        )
    }

    fun setPhonFastPairKey(
        handle: Long,
        key32OrNull: ByteArray?,
    ): org.openhaylou.android.domain.PairingProtoState? =
        parsePairingProtoKv(OpenHaylouNativeBridge.nativeSetPhonFastPairKey(handle, key32OrNull))

    fun getPhonFindMyState(handle: Long): org.openhaylou.android.domain.FindMyState? =
        parseFindMyKv(OpenHaylouNativeBridge.nativeGetPhonFindMyState(handle))

    fun setPhonFindMySiren(
        handle: Long,
        active: Boolean,
        volumePct: Int,
        timeoutSec: Int,
    ): org.openhaylou.android.domain.FindMyState? =
        parseFindMyKv(OpenHaylouNativeBridge.nativeSetPhonFindMySiren(handle, active, volumePct, timeoutSec))

    fun setPhonFindMyBeaconConfig(
        handle: Long,
        cfg: org.openhaylou.android.domain.FindMyState,
    ): org.openhaylou.android.domain.FindMyState? =
        parseFindMyKv(
            OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconConfig(
                handle,
                cfg.appleHaystackEnabled,
                cfg.googleFmdnEnabled,
                cfg.periodicWakeEnabled,
                cfg.wakeIntervalSec,
                cfg.burstDurationSec,
                cfg.beaconTxPowerDbm,
                cfg.keyRotationMin,
            ),
        )

    fun setPhonFindMyBeaconKey(
        handle: Long,
        network: org.openhaylou.android.domain.FindMyNetwork,
        keyOrNull: ByteArray?,
    ): org.openhaylou.android.domain.FindMyState? =
        parseFindMyKv(OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconKey(handle, network.wireCode, keyOrNull))

    private fun parseMultipointKv(raw: String): org.openhaylou.android.domain.MultipointState? {
        val kv = parseKv(raw)
        if (!kv.bool("ok", false)) return null
        val hostCount = (kv["host_count"]?.toIntOrNull() ?: 0).coerceIn(0, 2)
        val hosts = buildList {
            for (i in 0 until hostCount) {
                val entry = kv["host_$i"] ?: continue
                val parts = entry.split("|", limit = 3)
                if (parts.size == 3) {
                    val flags = parts[0].toIntOrNull() ?: 0
                    val rssi = parts[1].toIntOrNull() ?: 0
                    val name = parts[2].ifBlank { "Device ${i + 1}" }
                    add(
                        org.openhaylou.android.domain.MultipointHostSlot(
                            slot = i,
                            name = name,
                            connected = (flags and 0x01) != 0,
                            a2dpStreaming = (flags and 0x02) != 0,
                            hfpCallActive = (flags and 0x04) != 0,
                            activeAudioSource = (flags and 0x08) != 0,
                            rssiDbm = rssi,
                        ),
                    )
                }
            }
        }
        val activeRaw = kv["active_slot"]?.toIntOrNull() ?: 255
        return org.openhaylou.android.domain.MultipointState(
            enabled = kv.bool("enabled", true),
            policy = org.openhaylou.android.domain.MultipointPolicy.fromWire(kv["policy"]?.toIntOrNull() ?: 0),
            activeSlot = if (activeRaw in 0..1) activeRaw else null,
            hosts = hosts,
        )
    }

    private fun parsePairingProtoKv(raw: String): org.openhaylou.android.domain.PairingProtoState? {
        val kv = parseKv(raw)
        if (!kv.bool("ok", false)) return null
        return org.openhaylou.android.domain.PairingProtoState(
            fastPairEnabled = kv.bool("fp_en", false),
            swiftPairEnabled = kv.bool("sp_en", false),
            fastPairKeyLoaded = kv.bool("fp_key", false),
            fastPairDiscoverableOnly = kv.bool("fp_disc", false),
            fastPairModelIdHex = kv["fp_mid"] ?: "000000",
            fastPairTxPowerDbm = kv["fp_tx"]?.toIntOrNull() ?: -60,
            swiftPairIntervalMs = kv["sp_int"]?.toIntOrNull() ?: 250,
            swiftPairName = kv["sp_name"]?.ifBlank { "Phon Device" } ?: "Phon Device",
        )
    }

    private fun parseFindMyKv(raw: String): org.openhaylou.android.domain.FindMyState? {
        val kv = parseKv(raw)
        if (!kv.bool("ok", false)) return null
        return org.openhaylou.android.domain.FindMyState(
            sirenActive = kv.bool("siren", false),
            sirenVolumePct = kv["siren_vol"]?.toIntOrNull() ?: 90,
            sirenRemainingSec = kv["siren_rem"]?.toIntOrNull() ?: 0,
            appleHaystackEnabled = kv.bool("apple_en", false),
            googleFmdnEnabled = kv.bool("google_en", false),
            periodicWakeEnabled = kv.bool("wake_en", false),
            appleKeyLoaded = kv.bool("apple_key", false),
            googleKeyLoaded = kv.bool("google_key", false),
            wakeIntervalSec = kv["wake_s"]?.toIntOrNull() ?: 300,
            burstDurationSec = kv["burst_s"]?.toIntOrNull() ?: 3,
            beaconTxPowerDbm = kv["tx_dbm"]?.toIntOrNull() ?: 0,
            keyRotationMin = kv["rot_min"]?.toIntOrNull() ?: 15,
        )
    }

    private fun parseFormFactor(raw: String?): DeviceFormFactor = when (raw?.lowercase()) {
        "tws" -> DeviceFormFactor.TwsStereo
        "open_back" -> DeviceFormFactor.OpenBack
        else -> DeviceFormFactor.HeadsetSingle
    }

    private fun parseKv(lines: String): Map<String, String> {
        if (lines.isBlank()) return emptyMap()
        return buildMap {
            for (rawLine in lines.lineSequence()) {
                val eq = rawLine.indexOf('=')
                if (eq > 0) {
                    put(rawLine.substring(0, eq).trim(), rawLine.substring(eq + 1).trim())
                }
            }
        }
    }

    private fun Map<String, String>.bool(key: String, default: Boolean): Boolean =
        when (this[key]?.lowercase()) {
            "1", "true", "yes" -> true
            "0", "false", "no" -> false
            else -> default
        }

    companion object {
        fun layerTagFor(layer: org.openhaylou.android.domain.PeqLayerKind): Int = when (layer) {
            org.openhaylou.android.domain.PeqLayerKind.User -> 1
            org.openhaylou.android.domain.PeqLayerKind.AutoEq -> 2
            org.openhaylou.android.domain.PeqLayerKind.Emulation -> 3
            org.openhaylou.android.domain.PeqLayerKind.Base -> 1
        }

        fun packBandTypeWithLayer(
            type: org.openhaylou.android.domain.PeqFilterType,
            layer: org.openhaylou.android.domain.PeqLayerKind,
        ): Int = (type.wireCode and 0x0F) or (layerTagFor(layer) shl 4)
    }
}

/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.core;

/**
 * Thin JNI boundary linking Android/JVM directly to `libopenhaylou_jni` (`openhaylou_jni.cpp` -> `deps/libphon`).
 * Contains zero protocol logic: all framing, TLV encoding, universal model registry lookup,
 * .ufw validation, and RCSP OTA state machines execute natively inside `libphon`.
 */
public final class OpenHaylouNativeBridge {

    static {
        System.loadLibrary("openhaylou_jni");
    }

    private OpenHaylouNativeBridge() {}

    public static native String nativeCoreVersion();

    public static native String nativeListSupportedModels();

    public static native int nativeInferPidFromName(String advertisedOrPairedName);

    public static native int nativeParseBleAdvertisement(byte[] manufacturerPayload, String localName);

    public static native String nativeGetModelCapabilities(int pid);

    public static native long nativeCreateSession(
        int pid,
        boolean simulatedDevice,
        OpenHaylouNativeCallbacks callbacks
    );

    public static native void nativeDestroySession(long handle);

    public static native void nativeSetAdapterAvailable(long handle, boolean available);

    public static native void nativeSimulateHardwareAncButton(long handle);

    public static native int nativeFeedControlBytes(long handle, byte[] chunk);

    public static native int nativeSyncInitialState(long handle);

    public static native String nativeGetStateSnapshot(long handle);

    public static native int nativeSetAncMode(long handle, int wireMode);

    public static native int nativeSetAncDepth(long handle, int wireLevel);

    public static native int nativeSetWindNoiseReduction(long handle, boolean enabled);

    public static native int nativeSelectBuiltInEqPreset(long handle, int wirePreset);

    public static native int nativeApplyCustomEq10Band(long handle, int[] gainsDb);

    public static native int nativeSelectSoundMarketPreset(long handle, int slotId);

    public static native int nativeSetLdacEnabled(long handle, boolean enabled);

    public static native int nativeSetSpatialAudioMode(long handle, int wireMode);

    public static native int nativeSetSpatialAudioScene(long handle, int wireScene);

    public static native int nativeSetGameMode(long handle, boolean enabled);

    public static native int nativeSetMultipointEnabled(long handle, boolean enabled);

    public static native int nativeSetTouchGesture(long handle, int side, int trigger, int action);

    public static native int nativeSetTouchSleepMode(long handle, boolean enabled);

    public static native int nativeSetFindHeadsetRing(long handle, boolean ringing);

    public static native int nativeRenameBluetooth(long handle, String newName);

    public static native int nativeSetWearDetection(long handle, boolean enabled);

    public static native int nativeSetAutoOffMinutes(long handle, int minutes);

    public static native int nativeFactoryReset(long handle);

    public static native String nativeValidateUfwBuffer(String fileName, byte[] ufwBytes);

    public static native int nativeStartRcspOta(long handle, byte[] ufwBytes, boolean dryRunOnly);

    public static native int nativeFeedRcspBytes(long handle, byte[] chunk);

    public static native int nativeCancelRcspOta(long handle);

    // Phon GATT, Beacon, Capabilities, Extended Features, and Dual-Bank OTA

    public static native boolean nativeIsPhonServiceUuid(String uuid);

    public static native String nativeParsePhonAdvertisement(
        byte[] mfgPayload0x464F,
        String[] serviceUuids,
        String localName
    );

    public static native String nativeDefaultPhonCapabilities(int modelId);

    public static native long nativeCreatePhonSession(
        int modelId,
        boolean simulatedDevice,
        OpenHaylouNativeCallbacks callbacks
    );

    public static native int nativeFeedPhonGattBytes(long handle, byte[] chunk);

    public static native String nativeNegotiatePhonCapabilities(
        long handle,
        int fallbackModelId,
        String deviceCacheKey,
        boolean forceRefresh
    );

    public static native int nativeSetPhonAudioMode(long handle, int mode);

    public static native int nativeSetPhonCueConfig(
        long handle,
        boolean enabled,
        int volumePercent,
        int enabledMask
    );

    public static native int nativeSetPhonFactoryComp(long handle, boolean enabled);

    public static native int nativeSetPhonSmartAncConfig(
        long handle,
        int quietRoomMode,
        int manualFfQ14,
        int manualFbQ14,
        int quietMinFbPct,
        int windMode,
        int windSens,
        int hoodMode,
        int hoodSens,
        boolean antiShockEn,
        int antiShockSens,
        boolean humEn,
        int humIntervalMs,
        int humMaxBoostDbX10,
        int humQX10,
        int transProfile,
        int transGainQ14,
        boolean speakToChatEn,
        int speakSens,
        int speakHoldS,
        int speakDuckPct
    );

    public static native int nativeRefreshPhonSmartAncTelemetry(long handle);

    public static native int nativeRunPhonFitCalibration(
        long handle,
        int action,
        boolean compEnabled,
        int maxBoostDbX10
    );

    public static native String nativeAuracastScanAndGetSources(long handle);

    public static native int nativeAuracastJoin(long handle, long broadcastId, byte[] broadcastCode);

    public static native int nativeAuracastStop(long handle);

    public static native String nativeValidatePhonOtaBuffer(String fileName, byte[] phonotaBytes);

    public static native int nativeStartPhonOta(long handle, byte[] phonotaBytes, int maxAttWriteLimit);

    public static native int nativeApplyPhonProPeq(
        long handle,
        float preampDb,
        boolean globalBypass,
        boolean autoPreamp,
        int soloMode,
        int soloSlot,
        int[] types,
        float[] freqsHz,
        float[] qs,
        float[] gainsDb,
        boolean[] enabled
    );

    public static native void nativeCachePhonQuickEq(
        long handle,
        int presetWireMode,
        int[] customGainsDb
    );

    public static native String nativeReadPhonCrashDumpReport(long handle);

    public static native int nativeSwitchPhonBank(long handle, int targetBank);

    public static native int nativeRebootPhonMaskromDfu(long handle);

    public static native String nativeReadPhonDeviceLogs(long handle);

    public static native String nativeReadAllPhonCrashDumps(long handle);

    public static native String nativeParseAutoEq(String rawText, int maxSections);

    public static native String nativeParseAutoEqPreset(String rawText, int maxBands);

    public static native int nativeSavePhonProPeqToFlash(long handle);

    public static native int nativeRevertPhonProPeq(long handle);

    public static native int nativeSetPhonPsychoacoustics(
        long handle,
        boolean loudEn,
        int refSplDb,
        int loudStrengthPct,
        int bs2bPreset,
        int msWidthPct,
        boolean tubeEn,
        int tubeDrivePct,
        boolean pbassEn,
        int pbassBlendPct,
        int pbassCutoffHz
    );

    public static native int nativeSetPhonConvolverParams(
        long handle,
        boolean enabled,
        int wetPct,
        int gainDbX10
    );

    public static native String nativeUploadPhonConvolverWav(long handle, byte[] wavBytes);

    public static native int nativeClearPhonConvolverIr(long handle);

    public static native int nativeSetPhonPeripherals(
        long handle,
        boolean touchEn,
        boolean palmTransEn,
        boolean tapEn,
        boolean palmDuckMedia,
        int palmHoldMs,
        int palmDuckPct,
        int ledMode,
        int ledBrightnessPct,
        boolean ledRedEn,
        boolean ledWhiteEn,
        boolean imuWearEn,
        boolean imuWearPause,
        boolean imuWearAnc,
        boolean imuHeadShakeGate,
        int autoOffMinutes
    );

    // Wave 3 Ecosystem: D1 Multipoint (0x25), D2 Fast/Swift Pair (0x26), D3 Find-My Siren & Beacons (0x27)
    public static native String nativeGetPhonMultipointState(long handle);

    public static native String nativeSetPhonMultipointConfig(long handle, boolean enabled, int policy);

    public static native String nativeSwitchPhonMultipointActive(long handle, int slotIndex);

    public static native String nativeDisconnectPhonMultipointHost(long handle, int slotIndex);

    public static native String nativeGetPhonPairingProto(long handle);

    public static native String nativeSetPhonPairingProto(
        long handle,
        boolean fpEn,
        boolean spEn,
        boolean fpDiscOnly,
        int fpMid0,
        int fpMid1,
        int fpMid2,
        int fpTxDbm,
        int spIntervalMs,
        String spName
    );

    public static native String nativeSetPhonFastPairKey(long handle, byte[] key32OrNull);

    public static native String nativeGetPhonFindMyState(long handle);

    public static native String nativeSetPhonFindMySiren(
        long handle,
        boolean active,
        int volumePct,
        int timeoutSec
    );

    public static native String nativeSetPhonFindMyBeaconConfig(
        long handle,
        boolean appleEn,
        boolean googleEn,
        boolean periodicWakeEn,
        int wakeIntervalSec,
        int burstDurationSec,
        int txPowerDbm,
        int keyRotationMin
    );

    public static native String nativeSetPhonFindMyBeaconKey(long handle, int network, byte[] keyOrNull);
}

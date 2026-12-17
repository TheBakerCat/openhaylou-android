/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.data

import android.content.Context
import org.openhaylou.android.BuildConfig
import org.openhaylou.android.bluetooth.BluetoothTransportManager
import org.openhaylou.android.bluetooth.OpenHaylouConnectionService
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import org.openhaylou.android.core.AppReleaseInfo
import org.openhaylou.android.core.FirmwareReleaseInfo
import org.openhaylou.android.core.GitHubReleaseUpdater
import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.core.OpenHaylouNativeBridge
import org.openhaylou.android.core.OpenHaylouNativeCallbacks
import org.openhaylou.android.core.OpenHaylouOtaLog
import org.openhaylou.android.core.UpdateAvailabilityState
import org.openhaylou.android.core.UpdateCheckInterval
import org.openhaylou.android.core.UpdateInstallTarget
import org.openhaylou.android.domain.AncDepth
import org.openhaylou.android.domain.AncMode
import org.openhaylou.android.domain.AutoEqParser
import org.openhaylou.android.domain.Bs2bPreset
import org.openhaylou.android.domain.BuiltInEqPreset
import org.openhaylou.android.domain.ConnectionPhase
import org.openhaylou.android.domain.ConvolverBuiltinPreset
import org.openhaylou.android.domain.ConvolverState
import org.openhaylou.android.domain.CrashDumpSummary
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.DiscoveredDevice
import org.openhaylou.android.domain.EarSide
import org.openhaylou.android.domain.FindMyNetwork
import org.openhaylou.android.domain.FindMyState
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.GestureAction
import org.openhaylou.android.domain.LedIndicatorMode
import org.openhaylou.android.domain.MultipointHostSlot
import org.openhaylou.android.domain.MultipointPolicy
import org.openhaylou.android.domain.MultipointState
import org.openhaylou.android.domain.PhonAudioMode
import org.openhaylou.android.domain.PhonAuracastSource
import org.openhaylou.android.domain.PhonBeaconInfo
import org.openhaylou.android.domain.PhonCapabilities
import org.openhaylou.android.domain.PhonCrashSlot
import org.openhaylou.android.domain.PhonCueConfig
import org.openhaylou.android.domain.PhonFitCalibAction
import org.openhaylou.android.domain.PhonSmartAncConfig
import org.openhaylou.android.domain.PhonWindMode
import org.openhaylou.android.domain.OtaPhase
import org.openhaylou.android.domain.OtaUiState
import org.openhaylou.android.domain.PairingProtoState
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.PeripheralsConfigState
import org.openhaylou.android.domain.PhonDiagnosticsState
import org.openhaylou.android.domain.ProPeqBand
import org.openhaylou.android.domain.PsychoacousticsState
import org.openhaylou.android.domain.SoundMarketPreset
import org.openhaylou.android.domain.SpatialAudioMode
import org.openhaylou.android.domain.SpatialAudioScene
import org.openhaylou.android.domain.TargetEmulationPreset
import org.openhaylou.android.domain.TouchTrigger
import org.openhaylou.android.domain.TransportKind
import org.openhaylou.android.domain.UfwValidationReport
import org.openhaylou.android.domain.truncateUtf8Safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Single source of truth coordinating universal Haylou Bluetooth connections and
 * multi-model live demo sessions with C++ `libphon`.
 *
 * Concurrency & deadlock guarantees:
 * - Runs on `Dispatchers.Default` / `Dispatchers.IO` so repository mutexes never block the Android
 *   UI thread and work identically in pure-JVM tests.
 * - `disconnect()` and `connectToDevice()` abort any in-flight socket connection *before* acquiring
 *   `sessionMutex`, guaranteeing immediate `<50 ms` user cancellation while `Connecting...`.
 * - `connectToDevice()` deterministically transitions `_connectionPhase` on `result.isSuccess` and
 *   syncs initial device state with retry resilience without relying on side-channel event races.
 * - Inbound socket bytes route to `OpenHaylouCoreEngine.feedControlBytes` without acquiring `sessionMutex`,
 *   preventing RX/TX deadlocks during synchronous C++ protocol transactions.
 */
class DeviceRepository(
    private val coreEngine: OpenHaylouCoreEngine,
    private val transportManager: BluetoothTransportManager,
    private val appContext: Context? = null,
    private val customEqBackingMap: MutableMap<String, String>? = null,
    private val releaseUpdater: GitHubReleaseUpdater = GitHubReleaseUpdater(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessionMutex = Mutex()

    private val _connectionPhase = MutableStateFlow(ConnectionPhase.Disconnected)
    val connectionPhase: StateFlow<ConnectionPhase> = _connectionPhase.asStateFlow()

    private val _transportKind = MutableStateFlow(TransportKind.None)
    val transportKind: StateFlow<TransportKind> = _transportKind.asStateFlow()

    private val _activeDevice = MutableStateFlow<DiscoveredDevice?>(null)
    val activeDevice: StateFlow<DiscoveredDevice?> = _activeDevice.asStateFlow()

    private val _capabilities = MutableStateFlow(DeviceCapabilities())
    val capabilities: StateFlow<DeviceCapabilities> = _capabilities.asStateFlow()

    private val _telemetry = MutableStateFlow(DeviceTelemetryState())
    val telemetry: StateFlow<DeviceTelemetryState> = _telemetry.asStateFlow()

    private val _demoModels = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val demoModels: StateFlow<List<DiscoveredDevice>> = _demoModels.asStateFlow()

    private val _savedCustomPresets = MutableStateFlow(
        listOf(
            CustomEqPreset.Flat,
            CustomEqPreset.WarmSmooth,
            CustomEqPreset.ClearTreble,
        )
    )
    val savedCustomPresets: StateFlow<List<CustomEqPreset>> = _savedCustomPresets.asStateFlow()

    private val _ufwReport = MutableStateFlow<UfwValidationReport?>(null)
    val ufwReport: StateFlow<UfwValidationReport?> = _ufwReport.asStateFlow()

    private val _otaState = MutableStateFlow(OtaUiState())
    val otaState: StateFlow<OtaUiState> = _otaState.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _phonCapabilities = MutableStateFlow<PhonCapabilities?>(null)
    val phonCapabilities: StateFlow<PhonCapabilities?> = _phonCapabilities.asStateFlow()

    private val _auracastSources = MutableStateFlow<List<PhonAuracastSource>>(emptyList())
    val auracastSources: StateFlow<List<PhonAuracastSource>> = _auracastSources.asStateFlow()

    private val _peqStudio = MutableStateFlow(PeqStudioState.initial())
    val peqStudio: StateFlow<PeqStudioState> = _peqStudio.asStateFlow()

    private val _psychoacoustics = MutableStateFlow(PsychoacousticsState())
    val psychoacoustics: StateFlow<PsychoacousticsState> = _psychoacoustics.asStateFlow()

    private val _convolver = MutableStateFlow(ConvolverState())
    val convolver: StateFlow<ConvolverState> = _convolver.asStateFlow()

    private val _peripherals = MutableStateFlow(PeripheralsConfigState())
    val peripherals: StateFlow<PeripheralsConfigState> = _peripherals.asStateFlow()

    private val _multipointState = MutableStateFlow(MultipointState())
    val multipointState: StateFlow<MultipointState> = _multipointState.asStateFlow()

    private val _pairingProtoState = MutableStateFlow(PairingProtoState())
    val pairingProtoState: StateFlow<PairingProtoState> = _pairingProtoState.asStateFlow()

    private val _findMyState = MutableStateFlow(FindMyState())
    val findMyState: StateFlow<FindMyState> = _findMyState.asStateFlow()

    private val _crashDump = MutableStateFlow(CrashDumpSummary())
    val crashDump: StateFlow<CrashDumpSummary> = _crashDump.asStateFlow()

    private val _diagnosticsState = MutableStateFlow(PhonDiagnosticsState())
    val diagnosticsState: StateFlow<PhonDiagnosticsState> = _diagnosticsState.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateAvailabilityState())
    val updateState: StateFlow<UpdateAvailabilityState> = _updateState.asStateFlow()

    // Race-free Latest-Wins Conflated transmitters (Channel.CONFLATED — zero lost wakeups & zero queue backlog)
    private data class PendingPeqTx(
        val preampDb: Float,
        val globalBypass: Boolean,
        val autoPreamp: Boolean,
        val soloMode: Int,
        val soloSlot: Int,
        val txBands: List<ProPeqBand>,
    )
    private data class PendingConvolverTx(
        val enabled: Boolean,
        val wireWetArg: Int,
        val gainDbX10: Int,
        val needsStatusRefresh: Boolean,
        val optimisticName: String?,
    )

    private val peqTxChannel = Channel<PendingPeqTx>(Channel.CONFLATED)
    private val ancModeTxChannel = Channel<AncMode>(Channel.CONFLATED)
    private val psychoTxChannel = Channel<PsychoacousticsState>(Channel.CONFLATED)
    private val convolverTxChannel = Channel<PendingConvolverTx>(Channel.CONFLATED)
    private val peripheralsTxChannel = Channel<PeripheralsConfigState>(Channel.CONFLATED)
    private val cueConfigTxChannel = Channel<PhonCueConfig>(Channel.CONFLATED)
    private val audioModeTxChannel = Channel<PhonAudioMode>(Channel.CONFLATED)
    private val audioModeEditGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val perDeviceStudioCache = java.util.concurrent.ConcurrentHashMap<String, PeqStudioState>()
    private val perDeviceCustomCurveCache = java.util.concurrent.ConcurrentHashMap<String, List<Int>>()
    @Volatile
    private var autoSavePeqJob: Job? = null
    @Volatile
    private var phonAutoReconnectJob: Job? = null
    @Volatile
    private var checkedPhonFwThisSession = false
    @Volatile
    private var updateCheckJob: Job? = null
    @Volatile
    private var updateInstallJob: Job? = null

    // Per-domain monotonic guard timestamps (~450 ms window) preventing stale async callbacks from snapping UI backward
    private val lastTelemetryMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastPeqMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastPsychoMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastConvolverMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastPeripheralsMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastMultipointMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastPairingMutationNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastFindMyMutationNs = java.util.concurrent.atomic.AtomicLong(0L)

    private fun markMutation(stamp: java.util.concurrent.atomic.AtomicLong) {
        stamp.set(System.nanoTime())
    }

    private fun isGuardActive(stamp: java.util.concurrent.atomic.AtomicLong): Boolean {
        val last = stamp.get()
        return last != 0L && (System.nanoTime() - last) in 0L..ASYNC_GUARD_WINDOW_NS
    }

    private fun resetMutationGuards() {
        lastTelemetryMutationNs.set(0L)
        lastPeqMutationNs.set(0L)
        lastPsychoMutationNs.set(0L)
        lastConvolverMutationNs.set(0L)
        lastPeripheralsMutationNs.set(0L)
        lastMultipointMutationNs.set(0L)
        lastPairingMutationNs.set(0L)
        lastFindMyMutationNs.set(0L)
    }

    private fun readCustomEqPref(key: String): String? {
        customEqBackingMap?.let { return it[key] }
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_CUSTOM_EQ_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return null
        return prefs.getString(key, null)
    }

    private fun writeCustomEqPref(key: String, value: String) {
        customEqBackingMap?.let {
            it[key] = value
            return
        }
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_CUSTOM_EQ_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return
        prefs.edit().putString(key, value).apply()
    }

    private fun loadPersistedCustomPresets() {
        val raw = readCustomEqPref("saved_presets_v1") ?: return
        val userPresets = deserializeCustomEqPresets(raw)
        _savedCustomPresets.value = defaultBuiltInCustomPresets() + userPresets
    }

    private fun persistUserCustomPresets(allPresets: List<CustomEqPreset>) {
        val userOnly = allPresets.filter { it.id.startsWith("user-") }
        writeCustomEqPref("saved_presets_v1", serializeCustomEqPresets(userOnly))
    }

    private fun loadPersistedDeviceCustomCurve(deviceId: String): List<Int>? {
        if (deviceId.isBlank()) return null
        perDeviceCustomCurveCache[deviceId]?.let { return it }
        val raw = readCustomEqPref("curve_$deviceId") ?: return null
        return deserializeTenBandCurve(raw)?.also { perDeviceCustomCurveCache[deviceId] = it }
    }

    private fun persistDeviceCustomCurve(deviceId: String?, gainsDb: List<Int>) {
        val id = deviceId?.takeIf { it.isNotBlank() } ?: return
        val clamped = List(10) { idx ->
            (gainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
        }
        perDeviceCustomCurveCache[id] = clamped
        writeCustomEqPref("curve_$id", serializeTenBandCurve(clamped))
    }

    private fun restoreStockCustomCurveIfNeeded(
        snap: DeviceTelemetryState,
        deviceId: String,
    ): DeviceTelemetryState {
        if (snap.firmwareFlavor != FirmwareFlavor.StockHaylou) return snap
        val savedCurve = loadPersistedDeviceCustomCurve(deviceId) ?: return snap
        // Stock Haylou 0xF3/0x0007 only reports preset wire code (e.g. 0xF0 Custom), never the 10 band gains.
        val snapIsAllZero = snap.customEqGainsDb.all { it == 0 }
        return if (snapIsAllZero) {
            snap.copy(customEqGainsDb = savedCurve)
        } else {
            snap
        }
    }

    private fun syncForegroundKeepAlive() {
        val dev = _activeDevice.value
        val phase = _connectionPhase.value
        val keepAliveName = if (
            !userExplicitDisconnect &&
            dev != null &&
            !dev.isSimulated &&
            (phase == ConnectionPhase.Connected ||
                phase == ConnectionPhase.Connecting ||
                phonAutoReconnectJob?.isActive == true)
        ) {
            dev.name.ifBlank { "Headphones" }
        } else {
            null
        }
        OpenHaylouConnectionService.sync(appContext, keepAliveName)
    }

    private val ancEditGeneration = AtomicLong(0L)

    private fun cancelPhonAutoReconnect() {
        phonAutoReconnectJob?.cancel()
        phonAutoReconnectJob = null
        transportManager.cancelPassivePhonWatch(disconnectGatt = true)
    }

    private fun schedulePhonAutoReconnect(device: DiscoveredDevice) {
        if (device.isSimulated || userExplicitDisconnect || !_autoReconnectLastDevice.value || !transportManager.isAdapterEnabled()) return
        cancelPhonAutoReconnect()
        phonAutoReconnectJob = scope.launch {
            try {
                syncForegroundKeepAlive()
                val delaysMs = longArrayOf(800L, 2_000L, 4_000L)
                for ((attemptIdx, waitMs) in delaysMs.withIndex()) {
                    delay(waitMs)
                    if (userExplicitDisconnect || !_autoReconnectLastDevice.value || !transportManager.isAdapterEnabled() || _otaState.value.isTransferActive) return@launch
                    if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                    transportManager.startPhonBleScan(3_500L)
                    val attemptJob = connectToPhonDeviceInternal(
                        device = device,
                        useAutoConnect = attemptIdx >= 1,
                    )
                    attemptJob.join()
                    if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                }

                // Non-blocking passive hardware BLE autoConnect watch: holds ZERO mutexes and keeps
                // _connectionPhase == Disconnected until the headset wakes/returns in range.
                while (isActive && !userExplicitDisconnect && _autoReconnectLastDevice.value && transportManager.isAdapterEnabled() && !_otaState.value.isTransferActive) {
                    if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                    when (transportManager.awaitPassivePhonWake(device.id)) {
                        BluetoothTransportManager.PassiveWakeResult.Ready -> {
                            if (userExplicitDisconnect || !_autoReconnectLastDevice.value || !transportManager.isAdapterEnabled() || _otaState.value.isTransferActive) return@launch
                            if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                            val wakeConnectJob = connectToPhonDeviceInternal(
                                device = device,
                                useAutoConnect = false,
                            )
                            wakeConnectJob.join()
                            if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                            delay(2_000L)
                        }
                        BluetoothTransportManager.PassiveWakeResult.TransientFailure -> {
                            delay(3_000L)
                        }
                        BluetoothTransportManager.PassiveWakeResult.Unavailable -> {
                            return@launch
                        }
                    }
                }
            } finally {
                transportManager.cancelPassivePhonWatch(disconnectGatt = false)
                syncForegroundKeepAlive()
            }
        }
    }

    private fun schedulePassivePhonLastDeviceWatch(record: LastDeviceRecord) {
        if (userExplicitDisconnect || !_autoReconnectLastDevice.value || !transportManager.isAdapterEnabled()) return
        cancelPhonAutoReconnect()
        phonAutoReconnectJob = scope.launch {
            try {
                while (isActive && !userExplicitDisconnect && _autoReconnectLastDevice.value &&
                    transportManager.isAdapterEnabled() && !_otaState.value.isTransferActive
                ) {
                    if (_connectionPhase.value == ConnectionPhase.Connected ||
                        _connectionPhase.value == ConnectionPhase.Connecting
                    ) {
                        return@launch
                    }
                    when (transportManager.awaitPassivePhonWake(record.stableId)) {
                        BluetoothTransportManager.PassiveWakeResult.Ready -> {
                            if (userExplicitDisconnect || !_autoReconnectLastDevice.value ||
                                !transportManager.isAdapterEnabled() || _otaState.value.isTransferActive
                            ) {
                                return@launch
                            }
                            if (_connectionPhase.value == ConnectionPhase.Connected ||
                                _connectionPhase.value == ConnectionPhase.Connecting
                            ) {
                                return@launch
                            }
                            val target = hardwareDevices.value.firstOrNull { it.id == record.stableId }
                                ?: syntheticPhonDeviceFromRecord(record)
                            autoConnectingDeviceId = target.id
                            val wakeConnectJob = connectToPhonDeviceInternal(
                                device = target,
                                useAutoConnect = false,
                            )
                            wakeConnectJob.join()
                            if (_connectionPhase.value == ConnectionPhase.Connected) return@launch
                            delay(2_000L)
                        }
                        BluetoothTransportManager.PassiveWakeResult.TransientFailure -> {
                            delay(3_000L)
                        }
                        BluetoothTransportManager.PassiveWakeResult.Unavailable -> {
                            return@launch
                        }
                    }
                }
            } finally {
                transportManager.cancelPassivePhonWatch(disconnectGatt = false)
            }
        }
    }

    private fun loadPersistedPeqStudio(deviceId: String): PeqStudioState? {
        if (deviceId.isBlank()) return null
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_PRO_EQ_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return null
        val raw = prefs.getString("peq_$deviceId", null) ?: return null
        return deserializePeqStudioFromPrefs(raw)
    }

    private fun persistPeqStudio(deviceId: String, state: PeqStudioState) {
        if (deviceId.isBlank()) return
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_PRO_EQ_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return
        prefs.edit().putString("peq_$deviceId", serializePeqStudioForPrefs(state)).apply()
    }

    private fun setPeqStudioForActiveDevice(next: PeqStudioState) {
        _peqStudio.value = next
        _activeDevice.value?.id?.takeIf { it.isNotBlank() }?.let { devId ->
            perDeviceStudioCache[devId] = next
            persistPeqStudio(devId, next)
        }
    }

    private fun cancelAutoSaveProPeq() {
        autoSavePeqJob?.cancel()
        autoSavePeqJob = null
    }

    private fun scheduleAutoSaveProPeqToFlash() {
        autoSavePeqJob?.cancel()
        autoSavePeqJob = scope.launch {
            delay(AUTO_SAVE_PEQ_DELAY_MS)
            if (sessionHandle != 0L &&
                _telemetry.value.firmwareFlavor == FirmwareFlavor.Phon &&
                _peqStudio.value.ramDirty &&
                !_otaState.value.isTransferActive
            ) {
                saveProPeqToFlash(silent = true)
            }
        }
    }

    private fun hydratePhonStatesFromKv(
        stateKeyValueLines: String,
        fromAsyncCallback: Boolean,
        syncSavedFlashBands: Boolean = false,
    ) {
        if (stateKeyValueLines.isBlank()) return
        val kv = parseKvMap(stateKeyValueLines)
        val rolledBack = kv["phon_rolled_back"] == "1"
        if (rolledBack) {
            resetMutationGuards()
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastPeqMutationNs)) {
            parsePeqStudioSnapshotKv(stateKeyValueLines, _peqStudio.value)?.let { hydrated ->
                val synced = if (syncSavedFlashBands) {
                    hydrated.copy(savedFlashBands = hydrated.bands)
                } else {
                    hydrated
                }
                setPeqStudioForActiveDevice(synced)
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastPsychoMutationNs)) {
            parsePsychoacousticsSnapshotKv(stateKeyValueLines, _psychoacoustics.value)?.let {
                _psychoacoustics.value = it
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastConvolverMutationNs)) {
            parseConvolverSnapshotKv(stateKeyValueLines, _convolver.value)?.let {
                _convolver.value = it
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastPeripheralsMutationNs)) {
            parsePeripheralsSnapshotKv(stateKeyValueLines, _peripherals.value)?.let {
                _peripherals.value = it
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastMultipointMutationNs)) {
            parseMultipointSnapshotKv(stateKeyValueLines)?.let {
                _multipointState.value = it
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastPairingMutationNs)) {
            parsePairingProtoSnapshotKv(stateKeyValueLines, _pairingProtoState.value)?.let {
                _pairingProtoState.value = it
            }
        }
        if (!fromAsyncCallback || rolledBack || !isGuardActive(lastFindMyMutationNs)) {
            parseFindMySnapshotKv(stateKeyValueLines, _findMyState.value)?.let {
                _findMyState.value = it
            }
        }
    }

    private val _isScanningAuracast = MutableStateFlow(false)
    val isScanningAuracast: StateFlow<Boolean> = _isScanningAuracast.asStateFlow()

    private val _autoReconnectLastDevice = MutableStateFlow(true)
    val autoReconnectLastDevice: StateFlow<Boolean> = _autoReconnectLastDevice.asStateFlow()

    val hardwareDevices: StateFlow<List<DiscoveredDevice>> = transportManager.hardwareDevices
    val isScanning: StateFlow<Boolean> = transportManager.isScanning

    @Volatile
    private var userExplicitDisconnect = false
    @Volatile
    private var autoConnectingDeviceId: String? = null
    @Volatile
    private var lastDeviceRecord: LastDeviceRecord? = null

    @Volatile
    private var sessionHandle: Long = 0L
    @Volatile
    private var connectJob: Job? = null
    @Volatile
    private var otaJob: Job? = null
    @Volatile
    private var stagedUfwBytes: ByteArray? = null
    @Volatile
    private var lastInspectedFirmwareName: String? = null
    @Volatile
    private var lastInspectedFirmwareBytes: ByteArray? = null
    @Volatile
    private var pendingLdacReconnect = false
    @Volatile
    private var otaCancelledByUser = false
    @Volatile
    private var lastNativeOtaDetail: String = ""

    private val nativeCallbacks = object : OpenHaylouNativeCallbacks {
        override fun onSendControlBytes(packet: ByteArray) {
            transportManager.writeControlBytes(packet)
        }

        override fun onSendRcspBytes(packet: ByteArray) {
            transportManager.writeRcspBytes(packet)
        }

        override fun onSendPhonGattBytes(packet: ByteArray): Boolean =
            transportManager.writePhonCommandBytes(packet)

        override fun onSendPhonOtaBytes(packet: ByteArray): Boolean =
            transportManager.writePhonOtaBytes(packet)

        override fun onRequestPhonCachedRead() {
            transportManager.requestPhonCachedRead()
        }

        override fun onStateUpdated(stateKeyValueLines: String) {
            val decoded = coreEngine.decodeTelemetrySnapshot(stateKeyValueLines)
            val rolledBack = parseKvMap(stateKeyValueLines)["phon_rolled_back"] == "1"
            val fallbackName = _activeDevice.value?.name
            if (rolledBack || !isGuardActive(lastTelemetryMutationNs)) {
                val activeId = _activeDevice.value?.id.orEmpty()
                val hydrated = restoreStockCustomCurveIfNeeded(decoded, activeId)
                _telemetry.value = resolveDisplayNameFallback(hydrated, fallbackName)
            }
            if (decoded.firmwareFlavor == FirmwareFlavor.Phon) {
                if (decoded.phonModelName.isNotBlank() && _capabilities.value.marketingName != decoded.phonModelName) {
                    _capabilities.value = _capabilities.value.copy(marketingName = decoded.phonModelName)
                }
                hydratePhonStatesFromKv(stateKeyValueLines, fromAsyncCallback = true)
            }
        }

        override fun onOtaProgress(
            phaseCode: Int,
            progressPermille: Int,
            transferredBytes: Long,
            totalBytes: Long,
            detail: String,
        ) {
            lastNativeOtaDetail = detail
            OpenHaylouOtaLog.logProgress(
                phaseCode = phaseCode,
                progressPermille = progressPermille,
                transferredBytes = transferredBytes,
                totalBytes = totalBytes,
                rawDetail = detail,
            )
            val next = coreEngine.decodeOtaState(
                phaseCode = phaseCode,
                progressPermille = progressPermille,
                transferredBytes = transferredBytes,
                totalBytes = totalBytes,
                rawDetail = detail,
            )
            _otaState.value = next
            if (next.phase == OtaPhase.Completed || next.phase == OtaPhase.DryRunPassed || next.phase == OtaPhase.Failed) {
                transportManager.closeRcspOtaStream()
            }
        }
    }

    init {
        loadPersistedCustomPresets()
        loadPersistedUpdateSettings()
        loadPersistedReconnectSettings()

        // Conflated latest-wins ANC mode switcher (prevents voice-prompt queue pileup & stale snapback on Stock Haylou)
        scope.launch {
            for (targetMode in ancModeTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    sessionMutex.withLock {
                        if (_otaState.value.isTransferActive) return@withLock
                        val h = sessionHandle
                        if (h != 0L) {
                            val startGen = ancEditGeneration.get()
                            val ok = withContext(Dispatchers.IO) {
                                markMutation(lastTelemetryMutationNs)
                                val res = coreEngine.setAncMode(h, targetMode)
                                val snap = restoreStockCustomCurveIfNeeded(
                                    coreEngine.readStateSnapshot(h),
                                    _activeDevice.value?.id.orEmpty(),
                                )
                                if (ancEditGeneration.get() == startGen) {
                                    _telemetry.value = resolveDisplayNameFallback(snap, _activeDevice.value?.name)
                                }
                                markMutation(lastTelemetryMutationNs)
                                res
                            }
                            if (!ok && ancEditGeneration.get() == startGen) {
                                _statusBanner.value = "Couldn't switch noise control mode right now"
                            }
                        }
                    }
                }
            }
        }

        // Launch race-free Latest-Wins conflated worker loops
        scope.launch {
            for (next in peqTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    markMutation(lastPeqMutationNs)
                    sessionMutex.withLock {
                        val h = sessionHandle
                        if (h != 0L && !_otaState.value.isTransferActive) {
                            withContext(Dispatchers.IO) {
                                coreEngine.applyPhonProPeq(
                                    handle = h,
                                    preampDb = next.preampDb,
                                    globalBypass = next.globalBypass,
                                    autoPreamp = next.autoPreamp,
                                    soloMode = next.soloMode,
                                    soloSlot = next.soloSlot,
                                    bands = next.txBands,
                                )
                            }
                            markMutation(lastPeqMutationNs)
                        }
                    }
                }
                delay(85L)
            }
        }

        scope.launch {
            for (next in psychoTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    markMutation(lastPsychoMutationNs)
                    sessionMutex.withLock {
                        val h = sessionHandle
                        if (h != 0L && !_otaState.value.isTransferActive) {
                            withContext(Dispatchers.IO) {
                                coreEngine.setPhonPsychoacoustics(h, next)
                            }
                            markMutation(lastPsychoMutationNs)
                        }
                    }
                }
                delay(90L)
            }
        }

        scope.launch {
            for (next in convolverTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    markMutation(lastConvolverMutationNs)
                    sessionMutex.withLock {
                        val h = sessionHandle
                        if (h != 0L && !_otaState.value.isTransferActive) {
                            withContext(Dispatchers.IO) {
                                val ok = coreEngine.setPhonConvolverParams(
                                    h,
                                    next.enabled,
                                    next.wireWetArg,
                                    next.gainDbX10,
                                )
                                if (ok && next.needsStatusRefresh) {
                                    val snapKv = OpenHaylouNativeBridge.nativeGetStateSnapshot(h)
                                    parseConvolverSnapshotKv(snapKv, _convolver.value)?.let { refreshed ->
                                        _convolver.value = if (refreshed.loadedTaps > 0 && !next.optimisticName.isNullOrBlank()) {
                                            refreshed.copy(loadedIrName = next.optimisticName)
                                        } else {
                                            refreshed
                                        }
                                    }
                                }
                            }
                            markMutation(lastConvolverMutationNs)
                        }
                    }
                }
                delay(90L)
            }
        }

        scope.launch {
            for (next in peripheralsTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    markMutation(lastPeripheralsMutationNs)
                    sessionMutex.withLock {
                        val h = sessionHandle
                        if (h != 0L && !_otaState.value.isTransferActive) {
                            withContext(Dispatchers.IO) {
                                coreEngine.setPhonPeripherals(h, next)
                            }
                            markMutation(lastPeripheralsMutationNs)
                        }
                    }
                }
                delay(120L)
            }
        }

        scope.launch {
            for (next in cueConfigTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    markMutation(lastTelemetryMutationNs)
                    sessionMutex.withLock {
                        val h = sessionHandle
                        if (h != 0L && !_otaState.value.isTransferActive) {
                            withContext(Dispatchers.IO) {
                                coreEngine.setPhonCueConfig(h, next)
                            }
                            markMutation(lastTelemetryMutationNs)
                        }
                    }
                }
                delay(120L)
            }
        }

        scope.launch {
            for (targetMode in audioModeTxChannel) {
                if (!_otaState.value.isTransferActive) {
                    val startGen = audioModeEditGeneration.get()
                    sessionMutex.withLock {
                        if (_otaState.value.isTransferActive) return@withLock
                        val h = sessionHandle
                        if (h != 0L) {
                            markMutation(lastTelemetryMutationNs)
                            val snap = withContext(Dispatchers.IO) {
                                coreEngine.setPhonAudioMode(h, targetMode)
                                coreEngine.readStateSnapshot(h)
                            }
                            markMutation(lastTelemetryMutationNs)
                            if (audioModeEditGeneration.get() == startGen) {
                                _telemetry.value = resolveDisplayNameFallback(snap, _activeDevice.value?.name)
                            }
                        }
                    }
                }
                delay(250L)
            }
        }

        scope.launch {
            _demoModels.value = if (BuildConfig.DEBUG) {
                withContext(Dispatchers.IO) {
                    coreEngine.listSupportedDemoDevices()
                }
            } else {
                emptyList()
            }
            transportManager.refreshBondedDevices()
            transportManager.startPhonBleScan(5_000L)
            maybeAutoReconnectLastDevice("startup")
            if (appContext != null) {
                maybeRunScheduledUpdateCheck()
            }
        }

        scope.launch {
            _connectionPhase.collect {
                syncForegroundKeepAlive()
            }
        }

        scope.launch {
            hardwareDevices.collect { list ->
                if (userExplicitDisconnect || !_autoReconnectLastDevice.value || !transportManager.isAdapterEnabled()) {
                    return@collect
                }
                if (_transportKind.value == TransportKind.ClassicRfcomm ||
                    _transportKind.value == TransportKind.BlePhonGatt ||
                    _connectionPhase.value == ConnectionPhase.Connecting ||
                    _connectionPhase.value == ConnectionPhase.Connected) {
                    return@collect
                }
                // If the saved last device is Stock Haylou (e.g. S35/S30/S40), try Stock auto-reconnect
                // whenever bonded/hardware devices update, and never auto-hijack to a nearby Phon headset.
                val last = lastDeviceRecord
                if (last != null && last.firmwareFlavor != FirmwareFlavor.Phon) {
                    maybeAutoReconnectLastDevice("hardware_updated")
                    return@collect
                }
                if (transportManager.hasConnectedStockClassicDevice()) {
                    maybeAutoReconnectLastDevice("stock_connected")
                    return@collect
                }
                val phonReady = if (last != null) {
                    list.firstOrNull {
                        it.id == last.stableId &&
                            it.firmwareFlavor == FirmwareFlavor.Phon &&
                            (it.phonBeacon?.isConnectableReady != false)
                    }
                } else {
                    list.firstOrNull {
                        it.firmwareFlavor == FirmwareFlavor.Phon &&
                            (it.phonBeacon?.isConnectableReady != false)
                    }
                } ?: return@collect
                if (autoConnectingDeviceId != phonReady.id) {
                    autoConnectingDeviceId = phonReady.id
                    autoConnectToDevice(phonReady)
                }
            }
        }

        scope.launch {
            transportManager.linkEvents.collect { event ->
                when (event) {
                    is BluetoothTransportManager.LinkEvent.ControlDisconnected -> {
                        if (_transportKind.value != TransportKind.ClassicRfcomm) return@collect
                        if (pendingLdacReconnect && event.unexpected) {
                            _connectionPhase.value = ConnectionPhase.ReconnectingCodecChange
                            _statusBanner.value = "Restarting headphones to switch audio quality..."
                        } else if (event.unexpected) {
                            _transportKind.value = TransportKind.None
                            _connectionPhase.value = ConnectionPhase.Disconnected
                            _diagnosticsState.value = PhonDiagnosticsState()
                            _statusBanner.value = "Headphones disconnected"
                        }
                    }
                    is BluetoothTransportManager.LinkEvent.AclConnected -> {
                        val retained = _activeDevice.value
                        val phase = _connectionPhase.value
                        if (
                            retained != null &&
                            !retained.isSimulated &&
                            retained.id == event.deviceId &&
                            (pendingLdacReconnect || phase == ConnectionPhase.ReconnectingCodecChange) &&
                            phase != ConnectionPhase.Connecting &&
                            phase != ConnectionPhase.Connected
                        ) {
                            autoConnectToDevice(retained)
                        } else {
                            maybeAutoReconnectLastDevice(
                                trigger = "acl_connected",
                                aclConnectedDeviceId = event.deviceId,
                            )
                        }
                    }
                    BluetoothTransportManager.LinkEvent.BondedDevicesRefreshed -> {
                        maybeAutoReconnectLastDevice("bonded_refreshed")
                    }
                    BluetoothTransportManager.LinkEvent.AdapterOff -> {
                        if (_activeDevice.value?.isSimulated == true && _transportKind.value == TransportKind.SimulatedDevice) {
                            return@collect
                        }
                        val wasActiveOrConnecting = _connectionPhase.value != ConnectionPhase.Disconnected ||
                            _activeDevice.value != null ||
                            sessionHandle != 0L ||
                            phonAutoReconnectJob?.isActive == true
                        autoConnectingDeviceId = null
                        cancelPhonAutoReconnect()
                        cancelAutoSaveProPeq()
                        pendingLdacReconnect = false
                        if (_otaState.value.isTransferActive) {
                            _otaState.value = OtaUiState(
                                phase = OtaPhase.Failed,
                                detail = "Bluetooth was turned off during the update",
                                isTransferActive = false,
                            )
                        }
                        val inFlight = connectJob
                        connectJob = null
                        inFlight?.cancel()
                        scope.launch {
                            inFlight?.join()
                            sessionMutex.withLock {
                                if (_activeDevice.value?.isSimulated == true && _transportKind.value == TransportKind.SimulatedDevice) {
                                    return@withLock
                                }
                                val oldHandle = sessionHandle
                                sessionHandle = 0L
                                if (oldHandle != 0L) {
                                    withContext(Dispatchers.IO) {
                                        coreEngine.closeSession(oldHandle)
                                    }
                                }
                                resetActiveSessionUiStateLocked(
                                    bannerMessage = if (wasActiveOrConnecting) "Bluetooth turned off" else null
                                )
                            }
                        }
                    }
                    BluetoothTransportManager.LinkEvent.AdapterOn -> {
                        if (_statusBanner.value == "Bluetooth turned off") {
                            _statusBanner.value = null
                        }
                        maybeAutoReconnectLastDevice("adapter_on")
                    }
                    is BluetoothTransportManager.LinkEvent.Error -> {
                        _statusBanner.value = event.message
                    }
                }
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun refreshPairedAndScan() {
        transportManager.startDiscoveryScan()
    }

    fun refreshBondedOnly() {
        transportManager.refreshBondedDevices()
        maybeAutoReconnectLastDevice("refresh_bonded")
    }

    fun connectDefaultDemo() {
        if (!BuildConfig.DEBUG) return
        val target = _demoModels.value.firstOrNull() ?: return
        connectToDevice(target)
    }

    fun setAutoReconnectLastDevice(enabled: Boolean) {
        _autoReconnectLastDevice.value = enabled
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_AUTO_RECONNECT_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }
        prefs?.edit()?.putBoolean(KEY_AUTO_RECONNECT_LAST_DEVICE, enabled)?.apply()
        if (!enabled) {
            cancelPhonAutoReconnect()
            syncForegroundKeepAlive()
        } else if (!userExplicitDisconnect) {
            maybeAutoReconnectLastDevice("toggle_enabled")
        }
    }

    private fun loadPersistedReconnectSettings() {
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_AUTO_RECONNECT_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return
        _autoReconnectLastDevice.value = prefs.getBoolean(KEY_AUTO_RECONNECT_LAST_DEVICE, true)
        lastDeviceRecord = deserializeLastDeviceRecord(prefs.getString(KEY_LAST_DEVICE_RECORD, null))
    }

    private fun persistLastDeviceRecord(record: LastDeviceRecord) {
        lastDeviceRecord = record
        val prefs = try {
            appContext?.getSharedPreferences(PREFS_AUTO_RECONNECT_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        } ?: return
        prefs.edit().putString(KEY_LAST_DEVICE_RECORD, serializeLastDeviceRecord(record)).apply()
    }

    private fun syntheticPhonDeviceFromRecord(record: LastDeviceRecord): DiscoveredDevice =
        DiscoveredDevice(
            id = record.stableId,
            name = record.displayName,
            redactedAddress = DiscoveredDevice.REDACTED_MAC,
            pid = record.pid,
            modelLabel = if (record.modelId == GitHubReleaseUpdater.PHON_MODEL_ID_S40) "Phon · Haylou S40" else "Phon Device",
            formFactor = DeviceFormFactor.HeadsetSingle,
            rssiDbm = null,
            isBonded = true,
            isSimulated = false,
            firmwareFlavor = FirmwareFlavor.Phon,
            modelId = record.modelId,
            phonBeacon = PhonBeaconInfo(
                modelId = record.modelId,
                hasManufacturerBeacon = false,
                isConnectableReady = true,
            ),
        )

    private fun maybeAutoReconnectLastDevice(
        trigger: String,
        aclConnectedDeviceId: String? = null,
    ) {
        if (!_autoReconnectLastDevice.value || userExplicitDisconnect) return
        if (!transportManager.isAdapterEnabled() || _otaState.value.isTransferActive) return
        if (_connectionPhase.value == ConnectionPhase.Connected ||
            _connectionPhase.value == ConnectionPhase.Connecting ||
            _transportKind.value != TransportKind.None
        ) {
            return
        }
        val last = lastDeviceRecord
        if (last == null) {
            // First launch / upgrade before any LastDeviceRecord is saved: if a bonded confirmed
            // Stock Haylou headset (e.g. S35/S30/S40) is actively connected over A2DP/HFP, connect it.
            val connectedStock = hardwareDevices.value.firstOrNull { dev ->
                dev.firmwareFlavor == FirmwareFlavor.StockHaylou &&
                    dev.isBonded &&
                    !dev.isSimulated &&
                    dev.modelLabel != "Paired Bluetooth audio" &&
                    ((aclConnectedDeviceId == dev.id) || transportManager.isDeviceClassicConnected(dev.id))
            } ?: return
            if (autoConnectingDeviceId == connectedStock.id) return
            autoConnectingDeviceId = connectedStock.id
            autoConnectToDevice(connectedStock)
            return
        }
        when (last.firmwareFlavor) {
            FirmwareFlavor.StockHaylou -> {
                val directMatch = hardwareDevices.value.firstOrNull { it.id == last.stableId }
                val candidate = if (directMatch != null) {
                    val isDirectReady = (aclConnectedDeviceId == directMatch.id) ||
                        transportManager.isDeviceClassicConnected(directMatch.id)
                    if (isDirectReady) directMatch else null
                } else {
                    // Fallback for dual-MAC Stock headsets (e.g. Haylou S35 where BLE discovery MAC != Classic MAC):
                    // match a connected bonded Stock Haylou device with the same saved display name.
                    val savedName = last.displayName.trim()
                    if (savedName.isNotEmpty()) {
                        hardwareDevices.value.firstOrNull { dev ->
                            dev.firmwareFlavor == FirmwareFlavor.StockHaylou &&
                                dev.isBonded &&
                                dev.name.trim().equals(savedName, ignoreCase = true) &&
                                ((aclConnectedDeviceId == dev.id) || transportManager.isDeviceClassicConnected(dev.id))
                        }
                    } else {
                        null
                    }
                } ?: return
                if (autoConnectingDeviceId == candidate.id) return
                autoConnectingDeviceId = candidate.id
                autoConnectToDevice(candidate)
            }
            FirmwareFlavor.Phon -> {
                val discovered = hardwareDevices.value.firstOrNull {
                    it.id == last.stableId && (it.phonBeacon?.isConnectableReady != false)
                }
                if (discovered != null) {
                    if (autoConnectingDeviceId != discovered.id) {
                        autoConnectingDeviceId = discovered.id
                        autoConnectToDevice(discovered)
                    }
                    return
                }
                if (aclConnectedDeviceId == last.stableId && transportManager.hasDeviceHandle(last.stableId)) {
                    val synthetic = syntheticPhonDeviceFromRecord(last)
                    if (autoConnectingDeviceId != synthetic.id) {
                        autoConnectingDeviceId = synthetic.id
                        autoConnectToDevice(synthetic)
                    }
                    return
                }
                if (phonAutoReconnectJob?.isActive != true && transportManager.hasDeviceHandle(last.stableId)) {
                    schedulePassivePhonLastDeviceWatch(last)
                }
            }
        }
    }

    private fun resetActiveSessionUiStateLocked(bannerMessage: String? = null) {
        _transportKind.value = TransportKind.None
        _connectionPhase.value = ConnectionPhase.Disconnected
        _activeDevice.value = null
        _capabilities.value = DeviceCapabilities()
        _telemetry.value = DeviceTelemetryState()
        _phonCapabilities.value = null
        _auracastSources.value = emptyList()
        _isScanningAuracast.value = false
        _peqStudio.value = PeqStudioState.initial()
        _psychoacoustics.value = PsychoacousticsState()
        _convolver.value = ConvolverState()
        _peripherals.value = PeripheralsConfigState()
        _multipointState.value = MultipointState()
        _pairingProtoState.value = PairingProtoState()
        _findMyState.value = FindMyState()
        _crashDump.value = CrashDumpSummary()
        _diagnosticsState.value = PhonDiagnosticsState()
        if (bannerMessage != null) {
            _statusBanner.value = bannerMessage
        }
    }

    fun connectToDevice(device: DiscoveredDevice) {
        userExplicitDisconnect = false
        autoConnectingDeviceId = null
        cancelPhonAutoReconnect()
        connectToDeviceInternal(device, useAutoConnect = false)
    }

    private fun autoConnectToDevice(device: DiscoveredDevice): Job {
        cancelPhonAutoReconnect()
        return connectToDeviceInternal(device, useAutoConnect = false)
    }

    private fun connectToPhonDeviceInternal(
        device: DiscoveredDevice,
        useAutoConnect: Boolean,
    ): Job = connectToDeviceInternal(
        device = device,
        useAutoConnect = useAutoConnect,
    )

    private fun connectToDeviceInternal(
        device: DiscoveredDevice,
        useAutoConnect: Boolean,
    ): Job {
        val previousConnect = connectJob
        if (_transportKind.value == TransportKind.ClassicRfcomm ||
            _transportKind.value == TransportKind.BlePhonGatt ||
            _connectionPhase.value == ConnectionPhase.Connecting) {
            transportManager.disconnectExplicitly()
        }

        val launched = scope.launch {
            try {
            previousConnect?.cancelAndJoin()
            sessionMutex.withLock {
                _connectionPhase.value = ConnectionPhase.Connecting
                _statusBanner.value = null
                _otaState.value = OtaUiState()
                _diagnosticsState.value = PhonDiagnosticsState()
                _phonCapabilities.value = null
                _auracastSources.value = emptyList()
                pendingLdacReconnect = false

                val oldHandle = sessionHandle
                sessionHandle = 0L
                if (oldHandle != 0L) {
                    withContext(Dispatchers.IO) {
                        coreEngine.closeSession(oldHandle)
                    }
                }

                val caps = withContext(Dispatchers.IO) {
                    coreEngine.capabilitiesForPid(device.pid)
                }
                val initialMarketingName = if (device.firmwareFlavor == FirmwareFlavor.Phon) {
                    if (BluetoothTransportManager.isConfirmedS40PhonDevice(device.modelId, device.name, device.phonBeacon)) {
                        "Haylou S40"
                    } else {
                        device.name.ifBlank { "Phon Device" }
                    }
                } else {
                    caps.marketingName
                }
                val initialCaps = if (device.firmwareFlavor == FirmwareFlavor.Phon) {
                    caps.copy(marketingName = initialMarketingName)
                } else {
                    caps
                }
                _activeDevice.value = device
                _capabilities.value = initialCaps
                _telemetry.value = DeviceTelemetryState(
                    localBluetoothName = device.name.ifBlank { initialMarketingName },
                    firmwareFlavor = device.firmwareFlavor,
                    phonModelId = if (device.firmwareFlavor == FirmwareFlavor.Phon) device.modelId else null,
                )

                val prevFwName = lastInspectedFirmwareName
                val prevFwBytes = lastInspectedFirmwareBytes
                if (prevFwName != null && prevFwBytes != null) {
                    val reeval = evaluateFirmwarePackage(
                        fileName = prevFwName,
                        bytes = prevFwBytes,
                        activeFlavor = device.firmwareFlavor,
                        stockMarketingName = initialCaps.marketingName,
                        phonDisplayName = device.name.ifBlank { initialMarketingName },
                    )
                    stagedUfwBytes = if (reeval.isValid) prevFwBytes else null
                    _ufwReport.value = reeval
                    _otaState.value = OtaUiState(phase = OtaPhase.Idle, detail = reeval.userMessage)
                } else {
                    stagedUfwBytes = null
                    _ufwReport.value = null
                }

                if (device.firmwareFlavor == FirmwareFlavor.Phon && device.isSimulated) {
                    transportManager.stopDiscoveryScan()
                    resetMutationGuards()
                    cancelAutoSaveProPeq()
                    val cachedStudio = perDeviceStudioCache[device.id]
                        ?: loadPersistedPeqStudio(device.id)
                        ?: PeqStudioState.initial()
                    _peqStudio.value = cachedStudio
                    _psychoacoustics.value = PsychoacousticsState()
                    _convolver.value = ConvolverState()
                    _peripherals.value = PeripheralsConfigState()
                    _multipointState.value = MultipointState()
                    _pairingProtoState.value = PairingProtoState()
                    _findMyState.value = FindMyState()
                    val (handle, ofCaps, rawKv) = withContext(Dispatchers.IO) {
                        val created = coreEngine.openPhonSession(
                            modelId = device.modelId,
                            simulatedDevice = true,
                            callbacks = nativeCallbacks,
                        )
                        val negotiated = coreEngine.negotiatePhonCapabilities(
                            handle = created,
                            fallbackModelId = device.modelId,
                            cacheKey = device.id,
                        )
                        coreEngine.syncInitialState(created)
                        Triple(created, negotiated, OpenHaylouNativeBridge.nativeGetStateSnapshot(created))
                    }
                    val snap = coreEngine.decodeTelemetrySnapshot(rawKv)
                    sessionHandle = handle
                    _phonCapabilities.value = ofCaps
                    _capabilities.value = coreEngine.applyPhonCapabilities(
                        base = initialCaps,
                        ofCaps = ofCaps,
                        deviceName = device.name,
                        modelName = snap.phonModelName,
                    )
                    _transportKind.value = TransportKind.SimulatedDevice
                    _telemetry.value = resolveDisplayNameFallback(snap, device.name)
                    hydratePhonStatesFromKv(rawKv, fromAsyncCallback = false, syncSavedFlashBands = true)
                    _connectionPhase.value = ConnectionPhase.Connected
                    probeSilentCrashDump(handle)
                } else if (device.firmwareFlavor == FirmwareFlavor.Phon) {
                    resetMutationGuards()
                    cancelAutoSaveProPeq()
                    val cachedStudio = perDeviceStudioCache[device.id]
                        ?: loadPersistedPeqStudio(device.id)
                        ?: PeqStudioState.initial()
                    _peqStudio.value = cachedStudio
                    _psychoacoustics.value = PsychoacousticsState()
                    _convolver.value = ConvolverState()
                    _peripherals.value = PeripheralsConfigState()
                    _multipointState.value = MultipointState()
                    _pairingProtoState.value = PairingProtoState()
                    _findMyState.value = FindMyState()
                    val handle = withContext(Dispatchers.IO) {
                        coreEngine.openPhonSession(
                            modelId = device.modelId,
                            simulatedDevice = false,
                            callbacks = nativeCallbacks,
                        )
                    }
                    sessionHandle = handle
                    _transportKind.value = TransportKind.BlePhonGatt

                    val result = try {
                        transportManager.connectPhonGatt(
                            deviceId = device.id,
                            onInboundBytes = { bytes -> coreEngine.feedPhonGattBytes(handle, bytes) },
                            autoConnect = useAutoConnect,
                            onDisconnected = {
                                if (sessionHandle == handle && !userExplicitDisconnect) {
                                    // Unblock any pending 3s GATT write BEFORE acquiring sessionMutex
                                    transportManager.closePhonGatt()
                                    scope.launch {
                                        sessionMutex.withLock {
                                            if (sessionHandle == handle && !userExplicitDisconnect) {
                                                sessionHandle = 0L
                                                autoConnectingDeviceId = null
                                                _transportKind.value = TransportKind.None
                                                _connectionPhase.value = ConnectionPhase.Disconnected
                                                _diagnosticsState.value = PhonDiagnosticsState()
                                                withContext(Dispatchers.IO) {
                                                    coreEngine.closeSession(handle)
                                                }
                                                if (transportManager.isAdapterEnabled() && _autoReconnectLastDevice.value) {
                                                    _statusBanner.value = "Reconnecting to ${device.name}..."
                                                    schedulePhonAutoReconnect(device)
                                                } else {
                                                    _statusBanner.value = if (transportManager.isAdapterEnabled()) {
                                                        "Headphones disconnected"
                                                    } else {
                                                        "Bluetooth turned off"
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    } catch (ce: CancellationException) {
                        sessionHandle = 0L
                        if (autoConnectingDeviceId == device.id) autoConnectingDeviceId = null
                        withContext(Dispatchers.IO) { coreEngine.closeSession(handle) }
                        _transportKind.value = TransportKind.None
                        _connectionPhase.value = ConnectionPhase.Disconnected
                        _diagnosticsState.value = PhonDiagnosticsState()
                        throw ce
                    }

                    if (result.isSuccess && sessionHandle == handle) {
                        val syncResult = withContext(Dispatchers.IO) {
                            val initialNegotiated = coreEngine.negotiatePhonCapabilities(
                                handle = handle,
                                fallbackModelId = device.modelId,
                                cacheKey = device.id,
                            )
                            val ok = coreEngine.syncInitialState(handle)
                            val finalCaps = if (ok && initialNegotiated.synthesizedFallback) {
                                coreEngine.negotiatePhonCapabilities(
                                    handle = handle,
                                    fallbackModelId = device.modelId,
                                    cacheKey = device.id,
                                )
                            } else {
                                initialNegotiated
                            }
                            Triple(ok, finalCaps, OpenHaylouNativeBridge.nativeGetStateSnapshot(handle))
                        }
                        val (syncOk, ofCaps, rawKv) = syncResult
                        if (sessionHandle == handle && syncOk) {
                            val snap = coreEngine.decodeTelemetrySnapshot(rawKv)
                            _phonCapabilities.value = ofCaps
                            _capabilities.value = coreEngine.applyPhonCapabilities(
                                base = initialCaps,
                                ofCaps = ofCaps,
                                deviceName = device.name,
                                modelName = snap.phonModelName,
                            )
                            val resolvedTel = resolveDisplayNameFallback(
                                snap,
                                device.name.ifBlank { snap.phonModelName.ifBlank { initialMarketingName } },
                            )
                            _telemetry.value = resolvedTel
                            hydratePhonStatesFromKv(rawKv, fromAsyncCallback = false, syncSavedFlashBands = true)
                            _connectionPhase.value = ConnectionPhase.Connected
                            persistLastDeviceRecord(
                                LastDeviceRecord(
                                    stableId = device.id,
                                    displayName = resolvedTel.localBluetoothName.ifBlank { device.name.ifBlank { initialMarketingName } },
                                    firmwareFlavor = FirmwareFlavor.Phon,
                                    transportKind = TransportKind.BlePhonGatt,
                                    pid = device.pid,
                                    modelId = ofCaps.modelId.takeIf { it > 0 } ?: device.modelId,
                                )
                            )
                            probeSilentCrashDump(handle)
                            if (appContext != null && !checkedPhonFwThisSession) {
                                maybeCheckFirmwareUpdateOnConnect()
                            }
                        } else if (sessionHandle == handle) {
                            sessionHandle = 0L
                            if (autoConnectingDeviceId == device.id) autoConnectingDeviceId = null
                            withContext(Dispatchers.IO) { coreEngine.closeSession(handle) }
                            transportManager.closePhonGatt()
                            _transportKind.value = TransportKind.None
                            _connectionPhase.value = ConnectionPhase.Disconnected
                            _diagnosticsState.value = PhonDiagnosticsState()
                            _statusBanner.value = "Failed to hydrate state from ${device.name}"
                        }
                    } else {
                        sessionHandle = 0L
                        if (autoConnectingDeviceId == device.id) autoConnectingDeviceId = null
                        withContext(Dispatchers.IO) { coreEngine.closeSession(handle) }
                        _transportKind.value = TransportKind.None
                        _connectionPhase.value = ConnectionPhase.Disconnected
                        _diagnosticsState.value = PhonDiagnosticsState()
                        _statusBanner.value = result.exceptionOrNull()?.message ?: "Couldn't connect to ${device.name}"
                    }
                } else if (device.isSimulated) {
                    transportManager.stopDiscoveryScan()
                    val (handle, snap) = withContext(Dispatchers.IO) {
                        val created = coreEngine.openSession(
                            pid = device.pid,
                            simulatedDevice = true,
                            callbacks = nativeCallbacks,
                        )
                        coreEngine.syncInitialState(created)
                        created to coreEngine.readStateSnapshot(created)
                    }
                    sessionHandle = handle
                    _transportKind.value = TransportKind.SimulatedDevice
                    _telemetry.value = restoreStockCustomCurveIfNeeded(snap, device.id)
                    _connectionPhase.value = ConnectionPhase.Connected
                } else {
                    val handle = withContext(Dispatchers.IO) {
                        coreEngine.openSession(
                            pid = device.pid,
                            simulatedDevice = false,
                            callbacks = nativeCallbacks,
                        )
                    }
                    sessionHandle = handle
                    _transportKind.value = TransportKind.ClassicRfcomm

                    val result = try {
                        transportManager.connectControlRfcomm(
                            deviceId = device.id,
                            capabilities = caps,
                            onInboundBytes = { bytes -> coreEngine.feedControlBytes(handle, bytes) },
                        )
                    } catch (ce: CancellationException) {
                        sessionHandle = 0L
                        withContext(Dispatchers.IO) {
                            coreEngine.closeSession(handle)
                        }
                        _transportKind.value = TransportKind.None
                        _connectionPhase.value = ConnectionPhase.Disconnected
                        _diagnosticsState.value = PhonDiagnosticsState()
                        throw ce
                    }

                    if (result.isSuccess && sessionHandle == handle) {
                        // Deterministically mark Connected as soon as control link + 1500 ms settle succeed
                        pendingLdacReconnect = false
                        _connectionPhase.value = ConnectionPhase.Connected

                        val snap = withContext(Dispatchers.IO) {
                            val synced = coreEngine.syncInitialState(handle)
                            if (!synced) {
                                delay(500L)
                                coreEngine.syncInitialState(handle)
                            }
                            coreEngine.readStateSnapshot(handle)
                        }
                        if (sessionHandle == handle && _transportKind.value == TransportKind.ClassicRfcomm) {
                            val restored = restoreStockCustomCurveIfNeeded(snap, device.id)
                            val resolvedTel = resolveDisplayNameFallback(
                                restored,
                                device.name.ifBlank { caps.marketingName },
                            )
                            _telemetry.value = resolvedTel
                            persistLastDeviceRecord(
                                LastDeviceRecord(
                                    stableId = device.id,
                                    displayName = resolvedTel.localBluetoothName.ifBlank { device.name.ifBlank { caps.marketingName } },
                                    firmwareFlavor = FirmwareFlavor.StockHaylou,
                                    transportKind = TransportKind.ClassicRfcomm,
                                    pid = device.pid,
                                    modelId = device.modelId,
                                )
                            )
                        }
                    } else {
                        sessionHandle = 0L
                        withContext(Dispatchers.IO) {
                            coreEngine.closeSession(handle)
                        }
                        _transportKind.value = TransportKind.None
                        _connectionPhase.value = ConnectionPhase.Disconnected
                        _diagnosticsState.value = PhonDiagnosticsState()
                        val errMsg = result.exceptionOrNull()?.message
                        if (errMsg != BluetoothTransportManager.CONNECTION_CANCELLED_MESSAGE) {
                            _statusBanner.value = errMsg ?: "Couldn't connect to ${device.name}"
                        }
                    }
                }
            }
            } finally {
                if (autoConnectingDeviceId == device.id) {
                    autoConnectingDeviceId = null
                }
            }
        }
        connectJob = launched
        return launched
    }

    fun disconnect() {
        if (_otaState.value.isTransferActive) {
            _statusBanner.value = "Please wait until the firmware update finishes"
            return
        }
        userExplicitDisconnect = true
        autoConnectingDeviceId = null
        cancelPhonAutoReconnect()
        cancelAutoSaveProPeq()
        OpenHaylouConnectionService.sync(appContext, null)
        // Unblock any blocking BluetoothSocket.connect() BEFORE acquiring sessionMutex
        transportManager.disconnectExplicitly()
        val inFlight = connectJob
        connectJob = null
        inFlight?.cancel()
        pendingLdacReconnect = false

        scope.launch {
            inFlight?.join()
            sessionMutex.withLock {
                val oldHandle = sessionHandle
                sessionHandle = 0L
                if (oldHandle != 0L) {
                    withContext(Dispatchers.IO) {
                        coreEngine.closeSession(oldHandle)
                    }
                }
                resetActiveSessionUiStateLocked()
            }
        }
    }

    fun setAncMode(mode: AncMode) {
        if (_otaState.value.isTransferActive) return
        ancEditGeneration.incrementAndGet()
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(ancMode = mode)
        ancModeTxChannel.trySend(mode)
    }

    fun setAncDepth(depth: AncDepth) {
        if (_otaState.value.isTransferActive) return
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(ancDepth = depth)
        runCoreCommand { h ->
            coreEngine.setAncDepth(h, depth)
        }
    }

    fun setWindNoiseReduction(enabled: Boolean) {
        markMutation(lastTelemetryMutationNs)
        val cur = _telemetry.value
        val syncedWindMode = if (enabled) {
            if (cur.phonSmartAncConfig.windMode == PhonWindMode.Off) PhonWindMode.Auto
            else cur.phonSmartAncConfig.windMode
        } else {
            PhonWindMode.Off
        }
        _telemetry.value = cur.copy(
            windNoiseReduction = enabled,
            phonSmartAncConfig = cur.phonSmartAncConfig.copy(windMode = syncedWindMode),
        )
        runCoreCommand { h ->
            coreEngine.setWindNoiseReduction(h, enabled)
        }
    }

    fun selectBuiltInEqPreset(preset: BuiltInEqPreset) {
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon &&
            _phonCapabilities.value?.hasFeature(27) != false
        ) {
            markMutation(lastTelemetryMutationNs)
            val customGains = _telemetry.value.customEqGainsDb
            val gains = presetTenBandGainsDb(preset, customGains)
            _telemetry.value = _telemetry.value.copy(
                activeEqPreset = preset,
                activeSoundMarketPreset = null,
            )
            sessionHandle.takeIf { it != 0L }?.let { h ->
                coreEngine.cachePhonQuickEq(h, preset.wireMode, customGains)
            }
            setPeqStudioForActiveDevice(applyTenBandCurveToStudio(_peqStudio.value, gains))
            commitProPeqRam()
            return
        }
        runCoreCommand { h ->
            if (preset == BuiltInEqPreset.Custom) {
                coreEngine.applyCustomEq(h, _telemetry.value.customEqGainsDb)
            } else {
                coreEngine.selectBuiltInEq(h, preset)
            }
        }
    }

    fun updateCustomEqBands(gainsDb: List<Int>) {
        val clamped = List(10) { idx ->
            (gainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
        }
        persistDeviceCustomCurve(_activeDevice.value?.id, clamped)
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon &&
            _phonCapabilities.value?.hasFeature(27) != false
        ) {
            markMutation(lastTelemetryMutationNs)
            _telemetry.value = _telemetry.value.copy(
                activeEqPreset = BuiltInEqPreset.Custom,
                activeSoundMarketPreset = null,
                customEqGainsDb = clamped,
            )
            sessionHandle.takeIf { it != 0L }?.let { h ->
                coreEngine.cachePhonQuickEq(h, BuiltInEqPreset.Custom.wireMode, clamped)
            }
            setPeqStudioForActiveDevice(applyTenBandCurveToStudio(_peqStudio.value, clamped))
            commitProPeqRam()
            return
        }
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(
            activeEqPreset = BuiltInEqPreset.Custom,
            activeSoundMarketPreset = null,
            customEqGainsDb = clamped,
        )
        runCoreCommand { h ->
            coreEngine.applyCustomEq(h, clamped)
        }
    }

    fun saveCustomEqPreset(name: String, gainsDb: List<Int>) {
        val cleanName = name.trim().replace("\n", " ").replace("\t", " ").ifEmpty { "My sound" }
        val clamped = List(10) { idx ->
            (gainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
        }
        val current = _savedCustomPresets.value
        val existingIdx = current.indexOfFirst {
            it.id.startsWith("user-") && it.name.equals(cleanName, ignoreCase = true)
        }
        val updated = if (existingIdx >= 0) {
            current.toMutableList().also { list ->
                list[existingIdx] = list[existingIdx].copy(name = cleanName, gainsDb = clamped)
            }
        } else {
            val id = "user-${System.currentTimeMillis()}"
            current + CustomEqPreset(id = id, name = cleanName, gainsDb = clamped)
        }
        _savedCustomPresets.value = updated
        persistUserCustomPresets(updated)
        updateCustomEqBands(clamped)
    }

    fun deleteCustomEqPreset(id: String) {
        if (!id.startsWith("user-")) return
        val updated = _savedCustomPresets.value.filterNot { it.id == id }
        _savedCustomPresets.value = updated
        persistUserCustomPresets(updated)
    }

    fun selectSoundMarketPreset(preset: SoundMarketPreset) {
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon &&
            _phonCapabilities.value?.hasFeature(27) != false
        ) {
            markMutation(lastTelemetryMutationNs)
            val gains = soundMarketTenBandGainsDb(preset)
            _telemetry.value = _telemetry.value.copy(
                activeEqPreset = BuiltInEqPreset.Custom,
                activeSoundMarketPreset = preset,
                customEqGainsDb = gains,
            )
            sessionHandle.takeIf { it != 0L }?.let { h ->
                coreEngine.cachePhonQuickEq(h, BuiltInEqPreset.Custom.wireMode, gains)
            }
            setPeqStudioForActiveDevice(applyTenBandCurveToStudio(_peqStudio.value, gains))
            commitProPeqRam()
            return
        }
        runCoreCommand { h ->
            coreEngine.selectSoundMarketPreset(h, preset)
        }
    }

    fun setLdacEnabled(enabled: Boolean) {
        if (_otaState.value.isTransferActive) return
        scope.launch {
            sessionMutex.withLock {
                if (_otaState.value.isTransferActive) return@withLock
                val h = sessionHandle
                if (h == 0L) return@withLock
                pendingLdacReconnect = _transportKind.value == TransportKind.ClassicRfcomm
                withContext(Dispatchers.IO) {
                    coreEngine.setLdac(h, enabled)
                    if (_transportKind.value == TransportKind.SimulatedDevice) {
                        _connectionPhase.value = ConnectionPhase.ReconnectingCodecChange
                        delay(300L)
                        coreEngine.syncInitialState(h)
                        _telemetry.value = coreEngine.readStateSnapshot(h)
                        _connectionPhase.value = ConnectionPhase.Connected
                    } else {
                        _telemetry.value = coreEngine.readStateSnapshot(h)
                    }
                }
            }
        }
    }

    fun setSpatialAudioMode(mode: SpatialAudioMode) = runCoreCommand { h ->
        coreEngine.setSpatialMode(h, mode)
    }

    fun setSpatialAudioScene(scene: SpatialAudioScene) = runCoreCommand { h ->
        coreEngine.setSpatialScene(h, scene)
    }

    fun setGameMode(enabled: Boolean) = runCoreCommand { h ->
        coreEngine.setGameMode(h, enabled)
    }

    fun setMultipoint(enabled: Boolean) = runCoreCommand { h ->
        coreEngine.setMultipoint(h, enabled)
    }

    fun setGesture(side: EarSide, trigger: TouchTrigger, action: GestureAction) = runCoreCommand { h ->
        coreEngine.setGesture(h, side, trigger, action)
    }

    fun setTouchSleepMode(enabled: Boolean) {
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(touchSleepModeEnabled = enabled)
        runCoreCommand { h ->
            coreEngine.setTouchSleepMode(h, enabled)
        }
    }

    fun setFindHeadsetRing(ringing: Boolean) = runCoreCommand { h ->
        coreEngine.setFindRing(h, ringing)
    }

    fun renameBluetooth(newName: String) {
        val maxBytes = if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) 28 else 31
        val sanitized = newName.filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }.trim()
        val clean = truncateUtf8Safe(sanitized, maxBytes).trim()
        if (clean.isEmpty() || clean == _telemetry.value.localBluetoothName) return
        _telemetry.value = _telemetry.value.copy(localBluetoothName = clean)
        runCoreCommand { h ->
            coreEngine.renameBluetooth(h, clean)
        }
    }

    fun setWearDetection(enabled: Boolean) {
        _telemetry.value = _telemetry.value.copy(wearDetectionEnabled = enabled)
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) {
            markMutation(lastPeripheralsMutationNs)
            _peripherals.value = _peripherals.value.copy(imuWearEnabled = enabled)
        }
        runCoreCommand { h ->
            coreEngine.setWearDetection(h, enabled)
        }
    }

    fun setAutoOffMinutes(minutes: Int) = runCoreCommand { h ->
        coreEngine.setAutoOffMinutes(h, minutes)
    }

    fun factoryReset() = runCoreCommand { h ->
        coreEngine.factoryReset(h)
    }

    private suspend fun evaluateFirmwarePackage(
        fileName: String,
        bytes: ByteArray,
        activeFlavor: FirmwareFlavor?,
        stockMarketingName: String,
        phonDisplayName: String = "Phon Device",
    ): UfwValidationReport {
        val targetFlavor = activeFlavor ?: if (isPhonOtaContainer(fileName, bytes)) {
            FirmwareFlavor.Phon
        } else {
            FirmwareFlavor.StockHaylou
        }
        val mismatchReport = checkOtaContainerMismatch(
            activeFlavor = targetFlavor,
            fileName = fileName,
            bytes = bytes,
            stockMarketingName = stockMarketingName,
            phonDisplayName = phonDisplayName,
        )
        return mismatchReport ?: withContext(Dispatchers.IO) {
            if (targetFlavor == FirmwareFlavor.Phon) {
                coreEngine.validatePhonOta(fileName, bytes)
            } else {
                coreEngine.validateUfw(fileName, bytes)
            }
        }
    }

    fun inspectLocalUfw(fileName: String, bytes: ByteArray) {
        lastInspectedFirmwareName = fileName
        lastInspectedFirmwareBytes = bytes
        scope.launch {
            val activeFlavor = if (_activeDevice.value != null) _telemetry.value.firmwareFlavor else null
            val report = evaluateFirmwarePackage(
                fileName = fileName,
                bytes = bytes,
                activeFlavor = activeFlavor,
                stockMarketingName = _capabilities.value.marketingName,
                phonDisplayName = _telemetry.value.phonModelName
                    .ifBlank { _activeDevice.value?.name.orEmpty() }
                    .ifBlank { "Phon Device" },
            )
            stagedUfwBytes = if (report.isValid) bytes else null
            _ufwReport.value = report
            _otaState.value = OtaUiState(
                phase = OtaPhase.Idle,
                detail = report.userMessage,
            )
        }
    }

    fun setPhonAudioMode(mode: PhonAudioMode) {
        if (_otaState.value.isTransferActive) return
        if (_telemetry.value.phonAudioMode == mode) return
        audioModeEditGeneration.incrementAndGet()
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(
            phonAudioMode = mode,
            ldacEnabled = (mode == PhonAudioMode.ClassicLdac),
        )
        audioModeTxChannel.trySend(mode)
    }

    fun setPhonCueConfig(config: PhonCueConfig) {
        if (_otaState.value.isTransferActive) return
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(phonCueConfig = config)
        cueConfigTxChannel.trySend(config)
    }

    fun setPhonFactoryComp(enabled: Boolean) {
        markMutation(lastPeqMutationNs)
        markMutation(lastTelemetryMutationNs)
        val cur = _peqStudio.value
        val nextLayers = if (enabled) cur.enabledLayers + PeqLayerKind.Base else cur.enabledLayers - PeqLayerKind.Base
        setPeqStudioForActiveDevice(cur.copy(enabledLayers = nextLayers).withRecomputedPreamp())
        _telemetry.value = _telemetry.value.copy(phonFactoryCompEnabled = enabled)
        runCoreCommand { h ->
            coreEngine.setPhonFactoryComp(h, enabled)
        }
    }

    fun setPhonSmartAncConfig(config: PhonSmartAncConfig) {
        markMutation(lastTelemetryMutationNs)
        _telemetry.value = _telemetry.value.copy(
            phonSmartAncConfig = config,
            windNoiseReduction = config.windMode != PhonWindMode.Off,
        )
        runCoreCommand { h ->
            coreEngine.setPhonSmartAncConfig(h, config)
        }
    }

    fun refreshPhonSmartAncTelemetry() = runCoreCommand { h ->
        coreEngine.refreshPhonSmartAncTelemetry(h)
    }

    fun runPhonFitCalibration(
        action: PhonFitCalibAction,
        compEnabled: Boolean,
        maxBoostDbX10: Int,
    ) = runCoreCommand { h ->
        coreEngine.runPhonFitCalibration(h, action, compEnabled, maxBoostDbX10)
    }

    fun refreshAuracastSources() {
        val h = sessionHandle
        if (h == 0L || _telemetry.value.firmwareFlavor != FirmwareFlavor.Phon) return
        _isScanningAuracast.value = true
        scope.launch {
            try {
                val (sources, snap) = withContext(Dispatchers.IO) {
                    val found = coreEngine.auracastScanAndGetSources(h)
                    val snapshot = coreEngine.readStateSnapshot(h)
                    found to snapshot
                }
                _auracastSources.value = sources
                _telemetry.value = resolveDisplayNameFallback(snap, _activeDevice.value?.name)
            } finally {
                _isScanningAuracast.value = false
            }
        }
    }

    fun joinAuracastSource(broadcastId: Long, broadcastCode: ByteArray? = null) = runCoreCommand { h ->
        coreEngine.auracastJoin(h, broadcastId, broadcastCode)
    }

    fun stopAuracast() = runCoreCommand { h ->
        coreEngine.auracastStop(h)
    }

    fun startOtaWorkflow(dryRunOnly: Boolean) {
        if (_otaState.value.isTransferActive) {
            return
        }
        val bytes = stagedUfwBytes
        val report = _ufwReport.value
        if (bytes == null || report == null || !report.isValid) {
            _statusBanner.value = "Choose a verified update file first"
            return
        }
        val batteryPct = _telemetry.value.battery.primaryAvailablePercent ?: 0
        if (batteryPct < 50) {
            _statusBanner.value = "Charge your headphones to at least 50% before updating"
            return
        }
        if (_telemetry.value.connectedPeers.size > 1) {
            _statusBanner.value = "Disconnect your second device before starting the update"
            return
        }

        val h = sessionHandle
        val device = _activeDevice.value
        if (h == 0L || device == null) return

        otaCancelledByUser = false
        lastNativeOtaDetail = ""
        OpenHaylouOtaLog.resetSessionTrace()
        _otaState.value = OtaUiState(
            phase = OtaPhase.Authenticating,
            detail = OtaPhase.Authenticating.label,
            isTransferActive = true,
        )
        otaJob = scope.launch(Dispatchers.IO) {
            val stillValid = sessionMutex.withLock { sessionHandle == h && !otaCancelledByUser }
            if (!stillValid) {
                _otaState.value = OtaUiState(phase = OtaPhase.Idle, detail = report.userMessage, isTransferActive = false)
                return@launch
            }
            if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) {
                val recheck = coreEngine.validatePhonOta(report.fileName, bytes)
                if (!recheck.isValid) {
                    _otaState.value = OtaUiState(
                        phase = OtaPhase.Failed,
                        detail = recheck.userMessage,
                        isTransferActive = false,
                    )
                    return@launch
                }
                if (dryRunOnly) {
                    val liveSnap = coreEngine.readStateSnapshot(h)
                    val liveBat = liveSnap.battery.primaryAvailablePercent ?: batteryPct
                    if (liveBat < 50) {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Failed,
                            detail = "Charge your headphones to at least 50% before updating",
                            isTransferActive = false,
                        )
                    } else {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.DryRunPassed,
                            progressFraction = 1f,
                            totalBytes = bytes.size.toLong(),
                            detail = "Ready to update",
                            isTransferActive = false,
                        )
                    }
                    if (sessionHandle == h) {
                        _telemetry.value = resolveDisplayNameFallback(liveSnap, _activeDevice.value?.name)
                    }
                    return@launch
                }
                if (!device.isSimulated) {
                    transportManager.setPhonConnectionPriorityHigh(true)
                }
                val rc = try {
                    coreEngine.startPhonOta(
                        handle = h,
                        phonotaBytes = bytes,
                        maxAttWriteLimit = if (device.isSimulated) 508 else transportManager.maxPhonAttWriteLimit(),
                    )
                } finally {
                    if (!device.isSimulated) {
                        transportManager.setPhonConnectionPriorityHigh(false)
                    }
                }
                if (rc != 0) {
                    if (otaCancelledByUser || rc == 13) {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Idle,
                            detail = report.userMessage,
                            isTransferActive = false,
                        )
                    } else {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Failed,
                            detail = coreEngine.friendlyOtaFailureMessage(rc, lastNativeOtaDetail),
                            isTransferActive = false,
                        )
                    }
                }
                if (sessionHandle == h) {
                    val postSnap = coreEngine.readStateSnapshot(h)
                    _telemetry.value = resolveDisplayNameFallback(postSnap, _activeDevice.value?.name)
                }
                return@launch
            }
            try {
                if (!dryRunOnly && !device.isSimulated) {
                    _otaState.value = OtaUiState(
                        phase = OtaPhase.PrimingSppSlot,
                        detail = OtaPhase.PrimingSppSlot.label,
                        isTransferActive = true,
                    )
                    val primeRes = transportManager.primeAndConnectRcspOtaSpp(
                        deviceId = device.id,
                        onRcspInboundBytes = { chunk -> coreEngine.feedRcspBytes(h, chunk) },
                        onRcspDisconnected = { coreEngine.cancelRcspOta(h) },
                    )
                    if (primeRes.isFailure) {
                        val msg = primeRes.exceptionOrNull()?.message ?: OtaPhase.Failed.label
                        OpenHaylouOtaLog.logOutcome(3, msg)
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Failed,
                            detail = msg,
                            isTransferActive = false,
                        )
                        return@launch
                    }
                }

                val recheck = coreEngine.validateUfw(report.fileName, bytes)
                if (!recheck.isValid) {
                    _otaState.value = OtaUiState(
                        phase = OtaPhase.Failed,
                        detail = recheck.userMessage,
                        isTransferActive = false,
                    )
                    return@launch
                }
                val rc = coreEngine.startRcspOta(
                    handle = h,
                    ufwBytes = bytes,
                    dryRunOnly = dryRunOnly,
                )
                OpenHaylouOtaLog.logOutcome(rc, lastNativeOtaDetail)
                if (rc != 0) {
                    if (otaCancelledByUser || rc == 13) {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Idle,
                            detail = report.userMessage,
                            isTransferActive = false,
                        )
                    } else {
                        _otaState.value = OtaUiState(
                            phase = OtaPhase.Failed,
                            detail = coreEngine.friendlyOtaFailureMessage(rc, lastNativeOtaDetail),
                            isTransferActive = false,
                        )
                    }
                }
                if (sessionHandle == h) {
                    _telemetry.value = coreEngine.readStateSnapshot(h)
                }
            } finally {
                if (!dryRunOnly && !device.isSimulated) {
                    transportManager.closeRcspOtaStream()
                }
            }
        }
    }

    fun cancelOtaWorkflow() {
        val currentPhase = _otaState.value.phase
        val isPhon = _telemetry.value.firmwareFlavor == FirmwareFlavor.Phon
        if (currentPhase == OtaPhase.VerifyingBankCrc ||
            currentPhase == OtaPhase.RebootingDevice ||
            (!isPhon && currentPhase == OtaPhase.TransferringBlocks)
        ) {
            // Never interrupt bank commit or non-cooperative RCSP mid-transfer
            return
        }
        otaCancelledByUser = true
        val h = sessionHandle
        if (h != 0L) {
            coreEngine.cancelRcspOta(h)
        }
        if (!isPhon) {
            transportManager.closeRcspOtaStream()
            otaJob?.cancel()
            otaJob = null
        }
        _otaState.value = OtaUiState(
            phase = OtaPhase.Idle,
            detail = _ufwReport.value?.userMessage.orEmpty(),
            isTransferActive = false,
        )
    }

    fun refreshTelemetry() = runCoreCommand { h ->
        val ok = coreEngine.syncInitialState(h)
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) {
            hydratePhonStatesFromKv(OpenHaylouNativeBridge.nativeGetStateSnapshot(h), fromAsyncCallback = false)
        }
        ok
    }

    // --- 64-Band Pro PEQ Studio (B4), Psychoacoustics (C1-C3) & Silent Crash Dump (F3) ---

    fun selectProPeqBand(bandId: Long?) {
        setPeqStudioForActiveDevice(_peqStudio.value.copy(selectedBandId = bandId))
    }

    fun addProPeqBand(freqHz: Float = 1000f, gainDb: Float = 2f, type: PeqFilterType = PeqFilterType.Peaking) {
        val cur = _peqStudio.value
        val next = applyAddBand(cur, freqHz, gainDb, type)
        if (next == null) {
            val baseSlots = if (PeqLayerKind.Base in cur.enabledLayers) PeqStudioState.StockBaseProfile.size else 0
            _statusBanner.value = if (baseSlots > 0) {
                "64-band hardware limit reached (Base uses $baseSlots)"
            } else {
                "64-band hardware limit reached"
            }
            return
        }
        setPeqStudioForActiveDevice(next)
        commitProPeqRam()
    }

    fun dragProPeqBand(bandId: Long, freqHz: Float, gainDb: Float) {
        val cur = _peqStudio.value
        val updated = cur.bands.map { b ->
            if (b.id == bandId) {
                b.copy(
                    frequencyHz = freqHz.coerceIn(20f, 20000f),
                    gainDb = (kotlin.math.round(gainDb * 10f) / 10f).coerceIn(-15f, 15f),
                )
            } else b
        }
        setPeqStudioForActiveDevice(
            cur.copy(bands = updated, selectedBandId = bandId, ramDirty = true).withRecomputedPreamp()
        )
        commitProPeqRam()
    }

    fun adjustProPeqBandQ(bandId: Long, q: Float) {
        val cur = _peqStudio.value
        val updated = cur.bands.map { b ->
            if (b.id == bandId) b.copy(q = (kotlin.math.round(q * 100f) / 100f).coerceIn(0.1f, 24f)) else b
        }
        setPeqStudioForActiveDevice(cur.copy(bands = updated, ramDirty = true).withRecomputedPreamp())
        commitProPeqRam()
    }

    fun setProPeqBandType(bandId: Long, type: PeqFilterType) {
        val cur = _peqStudio.value
        val updated = cur.bands.map { b -> if (b.id == bandId) b.copy(type = type) else b }
        setPeqStudioForActiveDevice(cur.copy(bands = updated, ramDirty = true).withRecomputedPreamp())
        commitProPeqRam()
    }

    fun toggleProPeqBandEnabled(bandId: Long) {
        val cur = _peqStudio.value
        val updated = cur.bands.map { b -> if (b.id == bandId) b.copy(enabled = !b.enabled) else b }
        setPeqStudioForActiveDevice(cur.copy(bands = updated, ramDirty = true).withRecomputedPreamp())
        commitProPeqRam()
    }

    fun deleteProPeqBand(bandId: Long) {
        val cur = _peqStudio.value
        val remaining = cur.bands.filterNot { it.id == bandId }
        setPeqStudioForActiveDevice(
            cur.copy(
                bands = remaining,
                selectedBandId = if (cur.selectedBandId == bandId) remaining.lastOrNull()?.id else cur.selectedBandId,
                soloBandId = if (cur.soloBandId == bandId) null else cur.soloBandId,
                ramDirty = true,
            ).withRecomputedPreamp()
        )
        commitProPeqRam()
    }

    fun toggleProPeqSolo(bandId: Long?) {
        val cur = _peqStudio.value
        val nextSolo = if (bandId != null && cur.soloBandId != bandId) bandId else null
        setPeqStudioForActiveDevice(cur.copy(soloBandId = nextSolo).withRecomputedPreamp())
        commitProPeqRam()
    }

    fun toggleProPeqLayer(layer: PeqLayerKind) {
        val cur = _peqStudio.value
        val next = applyToggleLayer(cur, layer)
        markMutation(lastPeqMutationNs)
        setPeqStudioForActiveDevice(next)
        if (layer == PeqLayerKind.Base && _telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) {
            markMutation(lastTelemetryMutationNs)
            val baseEnabled = PeqLayerKind.Base in next.enabledLayers
            _telemetry.value = _telemetry.value.copy(phonFactoryCompEnabled = baseEnabled)
            runCoreCommand { h -> coreEngine.setPhonFactoryComp(h, baseEnabled) }
            return
        }
        commitProPeqRam()
    }

    fun toggleProPeqAutoPreamp(enabled: Boolean) {
        setPeqStudioForActiveDevice(applyToggleAutoPreamp(_peqStudio.value, enabled))
        commitProPeqRam()
    }

    fun setProPeqManualPreamp(db: Float) {
        setPeqStudioForActiveDevice(applyManualPreamp(_peqStudio.value, db))
        commitProPeqRam()
    }

    fun toggleProPeqBypass(bypass: Boolean) {
        setPeqStudioForActiveDevice(_peqStudio.value.copy(globalBypass = bypass).withRecomputedPreamp())
        commitProPeqRam()
    }

    fun importAutoEqText(rawText: String) {
        val cur = _peqStudio.value
        val others = cur.bands.filterNot { it.layer == PeqLayerKind.AutoEq }
        val maxTotal = if (PeqLayerKind.Base in cur.enabledLayers) 54 else PeqStudioState.MAX_BANDS
        val budget = (maxTotal - others.size).coerceAtLeast(0)
        val parsed = coreEngine.parseAutoEqPresetWithPreamp(rawText, budget, cur.nextBandId)
        val imported = parsed.bands
        if (imported.isEmpty()) {
            _statusBanner.value = "No valid AutoEQ filters found"
            return
        }
        val nextManualPreamp = if (!cur.autoPreampEnabled && parsed.preampDb != null) {
            parsed.preampDb.coerceIn(-24f, 0f)
        } else {
            cur.manualPreampDb
        }
        setPeqStudioForActiveDevice(
            cur.copy(
                bands = others + imported,
                enabledLayers = cur.enabledLayers + PeqLayerKind.AutoEq,
                manualPreampDb = nextManualPreamp,
                activeAutoEqName = "AutoEQ (${imported.size})",
                selectedBandId = imported.last().id,
                ramDirty = true,
                nextBandId = cur.nextBandId + imported.size,
            ).withRecomputedPreamp()
        )
        _statusBanner.value = "Imported ${imported.size} AutoEQ filters"
        commitProPeqRam()
    }

    fun applyTargetEmulation(preset: TargetEmulationPreset) {
        val cur = _peqStudio.value
        val others = cur.bands.filterNot { it.layer == PeqLayerKind.Emulation }
        if (cur.activeEmulationName == preset.name) {
            setPeqStudioForActiveDevice(
                cur.copy(bands = others, activeEmulationName = null, ramDirty = true).withRecomputedPreamp()
            )
            commitProPeqRam()
            return
        }
        val budget = (PeqStudioState.MAX_BANDS - others.size).coerceAtLeast(0)
        var nextId = cur.nextBandId
        val fresh = preset.bands.take(budget).map { it.copy(id = nextId++) }
        setPeqStudioForActiveDevice(
            cur.copy(
                bands = others + fresh,
                enabledLayers = cur.enabledLayers + PeqLayerKind.Emulation,
                activeEmulationName = preset.name,
                ramDirty = true,
                nextBandId = nextId,
            ).withRecomputedPreamp()
        )
        _statusBanner.value = "Applied target: ${preset.name}"
        commitProPeqRam()
    }

    fun clearProPeqLayer(layer: PeqLayerKind) {
        val cur = _peqStudio.value
        setPeqStudioForActiveDevice(
            cur.copy(
                bands = cur.bands.filterNot { it.layer == layer },
                activeAutoEqName = if (layer == PeqLayerKind.AutoEq) null else cur.activeAutoEqName,
                activeEmulationName = if (layer == PeqLayerKind.Emulation) null else cur.activeEmulationName,
                ramDirty = true,
            ).withRecomputedPreamp()
        )
        commitProPeqRam()
    }

    fun commitProPeqRam() {
        val studio = _peqStudio.value.withRecomputedPreamp()
        markMutation(lastPeqMutationNs)
        setPeqStudioForActiveDevice(studio)
        val txBands = txBandsForStudio(studio)
        val (soloMode, soloSlot) = soloWireForStudio(studio, txBands)
        peqTxChannel.trySend(
            PendingPeqTx(
                preampDb = studio.effectivePreampDb,
                globalBypass = studio.globalBypass,
                autoPreamp = studio.autoPreampEnabled,
                soloMode = soloMode,
                soloSlot = soloSlot,
                txBands = txBands,
            )
        )
        if (studio.ramDirty) {
            scheduleAutoSaveProPeqToFlash()
        }
    }

    fun saveProPeqToFlash(silent: Boolean = false) {
        cancelAutoSaveProPeq()
        val cur = _peqStudio.value.withRecomputedPreamp()
        val saved = cur.copy(savedFlashBands = cur.bands, ramDirty = false)
        markMutation(lastPeqMutationNs)
        setPeqStudioForActiveDevice(saved)
        if (!silent) {
            _statusBanner.value = "PEQ profile saved to flash"
        }
        peqTxChannel.tryReceive()
        val preampDb = saved.effectivePreampDb
        val txBands = txBandsForStudio(saved)
        val (soloMode, soloSlot) = soloWireForStudio(saved, txBands)
        runCoreCommand { h ->
            markMutation(lastPeqMutationNs)
            val applied = coreEngine.applyPhonProPeq(
                handle = h,
                preampDb = preampDb,
                globalBypass = saved.globalBypass,
                autoPreamp = saved.autoPreampEnabled,
                soloMode = soloMode,
                soloSlot = soloSlot,
                bands = txBands,
            )
            if (applied) coreEngine.savePhonProPeqToFlash(h) else false
        }
    }

    fun revertProPeqToSaved() {
        cancelAutoSaveProPeq()
        val cur = _peqStudio.value
        val reverted = cur.copy(
            bands = cur.savedFlashBands,
            soloBandId = null,
            ramDirty = false,
        ).withRecomputedPreamp()
        markMutation(lastPeqMutationNs)
        setPeqStudioForActiveDevice(reverted)
        _statusBanner.value = "Reverted to saved flash profile"
        peqTxChannel.tryReceive()
        val preampDb = reverted.effectivePreampDb
        val txBands = txBandsForStudio(reverted)
        runCoreCommand { h ->
            markMutation(lastPeqMutationNs)
            val revertedOk = coreEngine.revertPhonProPeq(h)
            if (!revertedOk) {
                coreEngine.applyPhonProPeq(
                    handle = h,
                    preampDb = preampDb,
                    globalBypass = reverted.globalBypass,
                    autoPreamp = reverted.autoPreampEnabled,
                    soloMode = 0,
                    soloSlot = 0,
                    bands = txBands,
                )
            } else {
                true
            }
        }
    }

    fun updatePsychoacoustics(next: PsychoacousticsState) {
        markMutation(lastPsychoMutationNs)
        _psychoacoustics.value = next
        psychoTxChannel.trySend(next)
    }

    fun selectConvolverBuiltinPreset(
        preset: ConvolverBuiltinPreset,
        wetPct: Int = _convolver.value.wetPct,
        gainDbX10: Int = _convolver.value.gainDbX10,
    ) {
        updateConvolverParams(
            enabled = true,
            wetPct = preset.encodePresetWetArg(wetPct),
            gainDbX10 = gainDbX10,
        )
    }

    fun updateConvolverParams(enabled: Boolean, wetPct: Int, gainDbX10: Int) {
        val (presetOrNull, clampedWet) = ConvolverBuiltinPreset.decodePresetWetArg(wetPct)
        val clampedGain = gainDbX10.coerceIn(-120, 60)
        val cur = _convolver.value
        val effectiveEnabled = enabled || presetOrNull != null
        val optimisticName = when {
            presetOrNull != null -> presetOrNull.label
            effectiveEnabled && cur.loadedTaps == 0 && cur.loadedIrName.isNullOrBlank() ->
                ConvolverBuiltinPreset.StudioNearfield.label
            else -> cur.loadedIrName
        }
        val optimisticTaps = when {
            presetOrNull != null -> presetOrNull.tapsHint
            effectiveEnabled && cur.loadedTaps == 0 -> ConvolverBuiltinPreset.StudioNearfield.tapsHint
            else -> cur.loadedTaps
        }
        markMutation(lastConvolverMutationNs)
        _convolver.value = cur.copy(
            enabled = effectiveEnabled,
            wetPct = clampedWet,
            gainDbX10 = clampedGain,
            loadedTaps = optimisticTaps,
            loadedIrName = optimisticName,
        )
        val wireWetArg = presetOrNull?.encodePresetWetArg(clampedWet) ?: clampedWet
        val needsStatusRefresh = presetOrNull != null || (effectiveEnabled && cur.loadedTaps == 0)
        convolverTxChannel.trySend(
            PendingConvolverTx(
                enabled = effectiveEnabled,
                wireWetArg = wireWetArg,
                gainDbX10 = clampedGain,
                needsStatusRefresh = needsStatusRefresh,
                optimisticName = optimisticName,
            )
        )
    }

    fun uploadConvolverWav(fileName: String, wavBytes: ByteArray) {
        if (wavBytes.isEmpty()) return
        markMutation(lastConvolverMutationNs)
        scope.launch {
            val h = sessionHandle
            if (h == 0L) return@launch
            val status = sessionMutex.withLock {
                withContext(Dispatchers.IO) {
                    coreEngine.uploadPhonConvolverWav(h, wavBytes, fileName)
                }
            }
            markMutation(lastConvolverMutationNs)
            if (status != null) {
                _convolver.value = status
                _statusBanner.value = "Loaded IR: $fileName (${status.loadedTaps} taps)"
            } else {
                _statusBanner.value = "Could not load impulse response file"
            }
        }
    }

    fun clearConvolverIr() {
        markMutation(lastConvolverMutationNs)
        convolverTxChannel.tryReceive()
        _convolver.value = _convolver.value.copy(enabled = false, loadedTaps = 0, loadedIrName = null)
        runCoreCommand { h ->
            markMutation(lastConvolverMutationNs)
            coreEngine.clearPhonConvolverIr(h)
        }
    }

    fun updatePeripherals(next: PeripheralsConfigState) {
        markMutation(lastPeripheralsMutationNs)
        _peripherals.value = next
        if (_telemetry.value.firmwareFlavor == FirmwareFlavor.Phon) {
            _telemetry.value = _telemetry.value.copy(wearDetectionEnabled = next.imuWearEnabled)
        }
        peripheralsTxChannel.trySend(next)
    }

    // Wave 3 Ecosystem: D1 Multipoint (0x25), D2 Fast/Swift Pair (0x26), D3 Find-My Siren & Beacons (0x27)
    fun setPhonMultipointConfig(enabled: Boolean, policy: MultipointPolicy) {
        markMutation(lastMultipointMutationNs)
        _multipointState.value = _multipointState.value.copy(enabled = enabled, policy = policy)
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonMultipointConfig(h, enabled, policy)
                }
            }
            markMutation(lastMultipointMutationNs)
            if (updated != null) _multipointState.value = updated
        }
    }

    fun switchPhonMultipointActive(slotIndex: Int) {
        markMutation(lastMultipointMutationNs)
        _multipointState.value = _multipointState.value.copy(
            activeSlot = slotIndex,
            hosts = _multipointState.value.hosts.map { it.copy(activeAudioSource = it.slot == slotIndex) },
        )
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.switchPhonMultipointActive(h, slotIndex)
                }
            }
            markMutation(lastMultipointMutationNs)
            if (updated != null) _multipointState.value = updated
        }
    }

    fun disconnectPhonMultipointHost(slotIndex: Int) {
        markMutation(lastMultipointMutationNs)
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.disconnectPhonMultipointHost(h, slotIndex)
                }
            }
            markMutation(lastMultipointMutationNs)
            if (updated != null) _multipointState.value = updated
        }
    }

    fun updatePairingProto(next: PairingProtoState) {
        markMutation(lastPairingMutationNs)
        val wasLoaded = _pairingProtoState.value.fastPairKeyLoaded
        _pairingProtoState.value = next.copy(fastPairKeyLoaded = wasLoaded)
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonPairingProto(h, next)
                }
            }
            markMutation(lastPairingMutationNs)
            if (updated != null) _pairingProtoState.value = updated
        }
    }

    fun setFastPairKey(key32OrNull: ByteArray?) {
        markMutation(lastPairingMutationNs)
        scope.launch {
            var blockedReason: String? = null
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L) {
                    blockedReason = "Connect to headset before updating Fast Pair key"
                    return@withLock null
                }
                if (_otaState.value.isTransferActive) {
                    blockedReason = "Cannot update Fast Pair key during firmware update"
                    return@withLock null
                }
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonFastPairKey(h, key32OrNull)
                }
            }
            markMutation(lastPairingMutationNs)
            if (updated != null) {
                _pairingProtoState.value = updated
                _statusBanner.value = if (updated.fastPairKeyLoaded) {
                    "Fast Pair key saved to headset (write-only)"
                } else {
                    "Fast Pair key cleared on headset"
                }
            } else {
                _statusBanner.value = blockedReason
                    ?: "Failed to write Fast Pair key to headset"
            }
        }
    }

    fun setFindMySiren(active: Boolean, volumePct: Int = _findMyState.value.sirenVolumePct, timeoutSec: Int = 60) {
        markMutation(lastFindMyMutationNs)
        val safeVol = volumePct.coerceIn(10, 100)
        _findMyState.value = _findMyState.value.copy(
            sirenActive = active,
            sirenVolumePct = safeVol,
            sirenRemainingSec = if (active) timeoutSec else 0,
        )
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonFindMySiren(h, active, safeVol, timeoutSec)
                }
            }
            markMutation(lastFindMyMutationNs)
            if (updated != null) _findMyState.value = updated
        }
    }

    fun updateFindMyBeaconConfig(next: FindMyState) {
        markMutation(lastFindMyMutationNs)
        val cur = _findMyState.value
        _findMyState.value = next.copy(
            appleKeyLoaded = cur.appleKeyLoaded,
            googleKeyLoaded = cur.googleKeyLoaded,
        )
        scope.launch {
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _otaState.value.isTransferActive) return@withLock null
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonFindMyBeaconConfig(h, next)
                }
            }
            markMutation(lastFindMyMutationNs)
            if (updated != null) _findMyState.value = updated
        }
    }

    fun setFindMyBeaconKey(network: FindMyNetwork, keyOrNull: ByteArray?) {
        markMutation(lastFindMyMutationNs)
        scope.launch {
            var blockedReason: String? = null
            val updated = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L) {
                    blockedReason = "Connect to headset before updating ${network.label} key"
                    return@withLock null
                }
                if (_otaState.value.isTransferActive) {
                    blockedReason = "Cannot update ${network.label} key during firmware update"
                    return@withLock null
                }
                withContext(Dispatchers.IO) {
                    coreEngine.setPhonFindMyBeaconKey(h, network, keyOrNull)
                }
            }
            markMutation(lastFindMyMutationNs)
            if (updated != null) {
                _findMyState.value = updated
                val loaded = if (network == FindMyNetwork.AppleHaystack) {
                    updated.appleKeyLoaded
                } else {
                    updated.googleKeyLoaded
                }
                _statusBanner.value = "${network.label} key " + if (loaded) "saved to headset (write-only)" else "cleared on headset"
            } else {
                _statusBanner.value = blockedReason
                    ?: "Failed to write ${network.label} key to headset"
            }
        }
    }

    fun dismissCrashDump() {
        val fp = _crashDump.value.fingerprint
        if (fp.isNotBlank()) {
            writeCustomEqPref(KEY_DISMISSED_CRASH_FINGERPRINT, fp)
        }
        _crashDump.value = _crashDump.value.copy(dismissed = true)
    }

    internal fun applyCrashDumpReport(report: String) {
        _crashDump.value = evaluateCrashDumpReport(
            report = report,
            dismissedFingerprint = readCustomEqPref(KEY_DISMISSED_CRASH_FINGERPRINT),
        )
    }

    private fun probeSilentCrashDump(handle: Long) {
        _crashDump.value = CrashDumpSummary()
        scope.launch {
            val (report, stateKv) = sessionMutex.withLock {
                if (sessionHandle != handle || _otaState.value.isTransferActive) {
                    return@withLock "" to ""
                }
                withContext(Dispatchers.IO) {
                    coreEngine.readPhonCrashDumpReport(handle) to OpenHaylouNativeBridge.nativeGetStateSnapshot(handle)
                }
            }
            if (sessionHandle != handle) return@launch
            if (stateKv.isNotBlank()) {
                hydratePhonStatesFromKv(stateKv, fromAsyncCallback = true)
            }
            if (report.isNotBlank()) {
                applyCrashDumpReport(report)
            }
        }
    }

    fun switchPhonBank(targetBank: Int) {
        if (targetBank != 1 && targetBank != 2) return
        if (_otaState.value.isTransferActive) return
        scope.launch {
            val rc = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _telemetry.value.firmwareFlavor != FirmwareFlavor.Phon) return@withLock 2
                withContext(Dispatchers.IO) {
                    coreEngine.switchPhonBank(h, targetBank)
                }
            }
            if (rc == 0) {
                _statusBanner.value = "Switching to Bank $targetBank…"
            } else {
                _statusBanner.value = "Couldn't switch to Bank $targetBank (code $rc)"
            }
        }
    }

    fun rebootPhonMaskromDfu() {
        if (_otaState.value.isTransferActive) return
        scope.launch {
            val rc = sessionMutex.withLock {
                val h = sessionHandle
                if (h == 0L || _telemetry.value.firmwareFlavor != FirmwareFlavor.Phon) return@withLock 2
                withContext(Dispatchers.IO) {
                    coreEngine.rebootPhonMaskromDfu(h)
                }
            }
            if (rc == 0) {
                _statusBanner.value = "Headphones rebooting into USB DFU mode"
            } else {
                _statusBanner.value = "Couldn't reboot into USB DFU mode (code $rc)"
            }
        }
    }

    fun loadPhonDiagnostics() {
        val h = sessionHandle
        if (h == 0L || _telemetry.value.firmwareFlavor != FirmwareFlavor.Phon || _otaState.value.isTransferActive) {
            return
        }
        _diagnosticsState.value = _diagnosticsState.value.copy(
            isLoading = true,
            crashError = null,
            logsError = null,
        )
        scope.launch {
            val (crashRes, logRes) = sessionMutex.withLock {
                if (sessionHandle != h || _otaState.value.isTransferActive) {
                    return@withLock Result.failure<List<PhonCrashSlot>>(
                        IllegalStateException("Busy")
                    ) to Result.failure<String>(IllegalStateException("Busy"))
                }
                withContext(Dispatchers.IO) {
                    val crashes = coreEngine.readAllPhonCrashDumps(h)
                    val logs = coreEngine.readPhonDeviceLogs(h)
                    crashes to logs
                }
            }
            if (sessionHandle != h) return@launch
            val nowMs = System.currentTimeMillis()
            val rawCrashSlots = crashRes.getOrDefault(emptyList())
            val resolvedCrashSlots = if (rawCrashSlots.isNotEmpty()) {
                val existingMap = deserializeCrashFirstSeenMap(readCustomEqPref(KEY_CRASH_FIRST_SEEN_MAP))
                val (stamped, updatedMap) = resolveCrashSlotTimestamps(rawCrashSlots, existingMap, nowMs)
                if (updatedMap != existingMap) {
                    writeCustomEqPref(KEY_CRASH_FIRST_SEEN_MAP, serializeCrashFirstSeenMap(updatedMap))
                }
                stamped
            } else {
                emptyList()
            }
            _diagnosticsState.value = PhonDiagnosticsState(
                isLoading = false,
                capturedAtMs = nowMs,
                crashSlots = resolvedCrashSlots,
                runtimeLogs = logRes.getOrDefault(""),
                crashError = crashRes.exceptionOrNull()?.message,
                logsError = logRes.exceptionOrNull()?.message,
            )
        }
    }

    private fun loadPersistedUpdateSettings() {
        val interval = UpdateCheckInterval.fromStorageKey(readCustomEqPref(KEY_UPDATE_CHECK_INTERVAL))
        val lastChecked = readCustomEqPref(KEY_LAST_UPDATE_CHECK_MS)?.toLongOrNull() ?: 0L
        val dismissedPair = readCustomEqPref(KEY_DISMISSED_UPDATE_PAIR).orEmpty()
        _updateState.value = _updateState.value.copy(
            checkInterval = interval,
            lastCheckedAtMs = lastChecked,
            dismissedPairKey = dismissedPair,
        )
    }

    fun setUpdateCheckInterval(interval: UpdateCheckInterval) {
        writeCustomEqPref(KEY_UPDATE_CHECK_INTERVAL, interval.storageKey)
        _updateState.value = _updateState.value.copy(checkInterval = interval)
    }

    fun skipCurrentUpdateVersion() {
        val pair = _updateState.value.currentPairKey
        if (pair.isBlank() || pair == "|") return
        writeCustomEqPref(KEY_DISMISSED_UPDATE_PAIR, pair)
        _updateState.value = _updateState.value.copy(dismissedPairKey = pair)
    }

    private fun maybeRunScheduledUpdateCheck() {
        val state = _updateState.value
        if (!shouldRunAutoUpdateCheck(state.checkInterval, state.lastCheckedAtMs, System.currentTimeMillis())) {
            return
        }
        checkForUpdates(manual = false)
    }

    private fun maybeCheckFirmwareUpdateOnConnect() {
        val interval = _updateState.value.checkInterval
        if (interval == UpdateCheckInterval.Off || interval == UpdateCheckInterval.ManualOnly) return
        checkedPhonFwThisSession = true
        scope.launch(Dispatchers.IO) {
            val tel = _telemetry.value
            if (_connectionPhase.value != ConnectionPhase.Connected || tel.firmwareFlavor != FirmwareFlavor.Phon) {
                return@launch
            }
            val modelId = _phonCapabilities.value?.modelId ?: _activeDevice.value?.modelId
            val fwRes = releaseUpdater.checkFirmwareUpdate(tel, modelId = modelId)
            if (fwRes.isSuccess) {
                _updateState.value = _updateState.value.copy(firmwareUpdate = fwRes.getOrNull())
            }
        }
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (!manual && !shouldRunAutoUpdateCheck(
                _updateState.value.checkInterval,
                _updateState.value.lastCheckedAtMs,
                System.currentTimeMillis(),
            )
        ) {
            return
        }
        if (updateCheckJob?.isActive == true) return
        updateCheckJob = scope.launch(Dispatchers.IO) {
            _updateState.value = _updateState.value.copy(isChecking = true, lastError = null)
            val appRes = releaseUpdater.checkAppUpdate(BuildConfig.VERSION_NAME)
            val tel = _telemetry.value
            val checkFw = _connectionPhase.value == ConnectionPhase.Connected &&
                tel.firmwareFlavor == FirmwareFlavor.Phon
            val fwRes = if (checkFw) {
                checkedPhonFwThisSession = true
                val modelId = _phonCapabilities.value?.modelId ?: _activeDevice.value?.modelId
                releaseUpdater.checkFirmwareUpdate(tel, modelId = modelId)
            } else {
                Result.success<FirmwareReleaseInfo?>(null)
            }
            val now = System.currentTimeMillis()
            writeCustomEqPref(KEY_LAST_UPDATE_CHECK_MS, now.toString())
            val err = when {
                !manual -> null
                appRes.isFailure -> appRes.exceptionOrNull()?.message ?: "Failed to check app updates"
                fwRes.isFailure -> fwRes.exceptionOrNull()?.message ?: "Failed to check firmware updates"
                else -> null
            }
            _updateState.value = _updateState.value.copy(
                isChecking = false,
                lastCheckedAtMs = now,
                lastError = err,
                appUpdate = appRes.getOrElse { _updateState.value.appUpdate },
                firmwareUpdate = if (checkFw) {
                    fwRes.getOrElse { _updateState.value.firmwareUpdate }
                } else {
                    null
                },
            )
        }
    }

    fun installSelectedUpdates(target: UpdateInstallTarget) {
        if (updateInstallJob?.isActive == true || _otaState.value.isTransferActive) return
        val snapshot = _updateState.value
        val installFw = target == UpdateInstallTarget.FirmwareOnly || target == UpdateInstallTarget.Both
        val installApp = target == UpdateInstallTarget.AppOnly || target == UpdateInstallTarget.Both
        val fwRelease = if (installFw) snapshot.firmwareUpdate else null
        val appRelease = if (installApp) snapshot.appUpdate else null
        if (fwRelease == null && appRelease == null) return

        updateInstallJob = scope.launch(Dispatchers.IO) {
            try {
                if (fwRelease != null) {
                    if (_connectionPhase.value != ConnectionPhase.Connected ||
                        _telemetry.value.firmwareFlavor != FirmwareFlavor.Phon
                    ) {
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = "Connect your Phon headphones before installing firmware",
                        )
                        return@launch
                    }
                    val batteryPct = _telemetry.value.battery.primaryAvailablePercent ?: 0
                    if (batteryPct < 50) {
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = "Charge your headphones to at least 50% before updating",
                        )
                        return@launch
                    }
                    _updateState.value = _updateState.value.copy(
                        isInstalling = true,
                        installStatus = "Downloading & verifying ${fwRelease.assetName}…",
                        lastError = null,
                    )
                    val fwBytes = releaseUpdater.downloadAndVerifyFirmware(fwRelease).getOrElse { err ->
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = err.message ?: "Firmware SHA-256 verification failed",
                        )
                        return@launch
                    }
                    val report = evaluateFirmwarePackage(
                        fileName = fwRelease.assetName,
                        bytes = fwBytes,
                        activeFlavor = FirmwareFlavor.Phon,
                        stockMarketingName = _capabilities.value.marketingName,
                    )
                    if (!report.isValid) {
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = report.userMessage,
                        )
                        return@launch
                    }
                    stagedUfwBytes = fwBytes
                    _ufwReport.value = report
                    _updateState.value = _updateState.value.copy(
                        installStatus = "Installing ${fwRelease.tagName} on headphones…",
                    )
                    startOtaWorkflow(dryRunOnly = false)
                    otaJob?.join()
                    if (_otaState.value.phase != OtaPhase.Completed) {
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = _otaState.value.detail.ifBlank { "Firmware update did not complete" },
                        )
                        return@launch
                    }
                    _updateState.value = _updateState.value.copy(firmwareUpdate = null)
                }

                if (appRelease != null) {
                    val ctx = appContext
                    if (ctx == null) {
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = "Android application context unavailable",
                        )
                        return@launch
                    }
                    _updateState.value = _updateState.value.copy(
                        isInstalling = true,
                        installStatus = "Downloading ${appRelease.assetName}…",
                        lastError = null,
                    )
                    val apkFile = releaseUpdater.downloadApkToCache(ctx, appRelease).getOrElse { err ->
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = err.message ?: "Failed to download APK",
                        )
                        return@launch
                    }
                    releaseUpdater.launchApkInstaller(ctx, apkFile).getOrElse { err ->
                        _updateState.value = _updateState.value.copy(
                            isInstalling = false,
                            installStatus = "",
                            lastError = err.message ?: "Couldn't launch package installer",
                        )
                        return@launch
                    }
                }

                _updateState.value = _updateState.value.copy(
                    isInstalling = false,
                    installStatus = "",
                    lastError = null,
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _updateState.value = _updateState.value.copy(
                    isInstalling = false,
                    installStatus = "",
                    lastError = t.message ?: "Update failed",
                )
            }
        }
    }

    data class LastDeviceRecord(
        val stableId: String,
        val displayName: String,
        val firmwareFlavor: FirmwareFlavor,
        val transportKind: TransportKind,
        val pid: Int = 0x22,
        val modelId: Int = 18,
    )

    companion object {
        private const val ASYNC_GUARD_WINDOW_NS = 450_000_000L
        private const val PREFS_PRO_EQ_NAME = "openhaylou_pro_eq_v1"
        private const val PREFS_AUTO_RECONNECT_NAME = "openhaylou_reconnect_v1"
        private const val KEY_AUTO_RECONNECT_LAST_DEVICE = "auto_reconnect_last_device"
        private const val KEY_LAST_DEVICE_RECORD = "last_device_record_v1"
        private const val AUTO_SAVE_PEQ_DELAY_MS = 1_800L
        private const val KEY_DISMISSED_CRASH_FINGERPRINT = "dismissed_crash_fingerprint"
        private const val KEY_CRASH_FIRST_SEEN_MAP = "phon_crash_first_seen_v1"
        private const val MAX_CRASH_FIRST_SEEN_ENTRIES = 64
        private const val KEY_UPDATE_CHECK_INTERVAL = "update_check_interval"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_DISMISSED_UPDATE_PAIR = "dismissed_update_pair"

        internal fun serializeLastDeviceRecord(record: LastDeviceRecord): String =
            listOf(
                record.stableId.trim(),
                record.displayName.replace('\t', ' ').replace('\n', ' ').trim(),
                record.firmwareFlavor.name,
                record.transportKind.name,
                record.pid.toString(),
                record.modelId.toString(),
            ).joinToString("\t")

        internal fun deserializeLastDeviceRecord(raw: String?): LastDeviceRecord? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('\t')
            if (parts.size < 4) return null
            val stableId = parts[0].trim()
            if (!stableId.startsWith("bt:") ||
                stableId.length <= 3 ||
                stableId.substring(3).any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }
            ) {
                return null
            }
            val displayName = parts[1].trim().ifEmpty { "Headphones" }
            val flavor = runCatching { FirmwareFlavor.valueOf(parts[2].trim()) }.getOrNull() ?: return null
            val transport = runCatching { TransportKind.valueOf(parts[3].trim()) }.getOrNull() ?: return null
            val pid = parts.getOrNull(4)?.trim()?.toIntOrNull() ?: 0x22
            val modelId = parts.getOrNull(5)?.trim()?.toIntOrNull() ?: 18
            return LastDeviceRecord(
                stableId = stableId,
                displayName = displayName,
                firmwareFlavor = flavor,
                transportKind = transport,
                pid = pid,
                modelId = modelId,
            )
        }

        internal fun computeCrashFingerprint(report: String): String =
            GitHubReleaseUpdater.sha256Hex(report.trim().toByteArray(Charsets.UTF_8))

        internal fun computeCrashSlotFingerprint(slot: PhonCrashSlot): String {
            val payload = slot.formatted.ifBlank { slot.logTail }
            val digest = GitHubReleaseUpdater.sha256Hex(payload.toByteArray(Charsets.UTF_8)).take(16)
            return "${slot.slotIndex}:${slot.bank}:${slot.uptimeMs}:${if (slot.crcValid) 1 else 0}:${slot.crc16.trim()}:$digest"
        }

        internal fun deserializeCrashFirstSeenMap(raw: String?): Map<String, Long> {
            if (raw.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, Long>()
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val sep = trimmed.indexOf('\t')
                if (sep <= 0) continue
                val fp = trimmed.substring(0, sep).trim()
                val ts = trimmed.substring(sep + 1).trim().toLongOrNull() ?: continue
                if (fp.isNotEmpty() && ts > 0L) {
                    out[fp] = ts
                }
            }
            return out
        }

        internal fun serializeCrashFirstSeenMap(entries: Map<String, Long>): String {
            if (entries.isEmpty()) return ""
            val sb = StringBuilder()
            entries.entries
                .sortedByDescending { it.value }
                .take(MAX_CRASH_FIRST_SEEN_ENTRIES)
                .forEach { (fp, ts) ->
                    val safeFp = fp.replace("\t", "").replace("\n", "").trim()
                    if (safeFp.isNotEmpty() && ts > 0L) {
                        sb.append(safeFp).append('\t').append(ts).append('\n')
                    }
                }
            return sb.toString()
        }

        internal fun resolveCrashSlotTimestamps(
            slots: List<PhonCrashSlot>,
            existingMap: Map<String, Long>,
            nowMs: Long,
        ): Pair<List<PhonCrashSlot>, Map<String, Long>> {
            val updatedMap = LinkedHashMap(existingMap)
            val resolvedSlots = slots.map { slot ->
                val fp = computeCrashSlotFingerprint(slot)
                val firstSeen = existingMap[fp]?.takeIf { it > 0L } ?: nowMs
                updatedMap[fp] = firstSeen
                slot.copy(firstSeenAtMs = firstSeen)
            }
            val prunedMap = if (updatedMap.size > MAX_CRASH_FIRST_SEEN_ENTRIES) {
                updatedMap.entries
                    .sortedByDescending { it.value }
                    .take(MAX_CRASH_FIRST_SEEN_ENTRIES)
                    .associateTo(LinkedHashMap()) { it.key to it.value }
            } else {
                updatedMap
            }
            return resolvedSlots to prunedMap
        }

        internal fun evaluateCrashDumpReport(
            report: String,
            dismissedFingerprint: String?,
        ): CrashDumpSummary {
            if (report.isBlank()) return CrashDumpSummary()
            val fp = computeCrashFingerprint(report)
            val crcValid = report.contains("crc_valid: true", ignoreCase = true) ||
                report.contains("CRC: VALID", ignoreCase = true)
            return CrashDumpSummary(
                present = true,
                dismissed = (dismissedFingerprint == fp),
                crcValid = crcValid,
                summary = if (crcValid) {
                    "Silent recovery log captured (CRC verified)"
                } else {
                    "Silent recovery log captured"
                },
                formattedReport = report,
                fingerprint = fp,
            )
        }

        internal fun shouldRunAutoUpdateCheck(
            interval: UpdateCheckInterval,
            lastCheckedAtMs: Long,
            nowMs: Long,
        ): Boolean {
            val minElapsed = interval.minElapsedMs ?: return false
            if (minElapsed > 0L && lastCheckedAtMs > 0L && (nowMs - lastCheckedAtMs) < minElapsed) {
                return false
            }
            return true
        }

        private val ISO_TEN_BAND_HZ = floatArrayOf(
            31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
        )

        private fun parseKvMap(lines: String): Map<String, String> {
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

        internal fun txBandsForStudio(studio: PeqStudioState): List<ProPeqBand> {
            // Firmware owns stock Base driver compensation in slots 54..63; never transmit Base bands here.
            // Keep all enabled Studio bands intact; GlobalBypass and Solo are sent as explicit 0x14 flags/fields.
            return studio.bands
                .filter { b -> b.enabled && b.layer != PeqLayerKind.Base && b.layer in studio.enabledLayers }
                .take(PeqStudioState.MAX_BANDS)
        }

        internal fun applyAddBand(
            cur: PeqStudioState,
            freqHz: Float = 1000f,
            gainDb: Float = 2f,
            type: PeqFilterType = PeqFilterType.Peaking,
        ): PeqStudioState? {
            val baseSlots = if (PeqLayerKind.Base in cur.enabledLayers) {
                PeqStudioState.StockBaseProfile.size
            } else {
                0
            }
            val maxEditable = PeqStudioState.MAX_BANDS - baseSlots
            if (cur.bands.size >= maxEditable) return null
            val targetLayer = if (
                cur.activeEditLayer == PeqLayerKind.Base || cur.activeEditLayer !in cur.enabledLayers
            ) {
                PeqLayerKind.User
            } else {
                cur.activeEditLayer
            }
            val band = ProPeqBand(
                id = cur.nextBandId,
                layer = targetLayer,
                enabled = true,
                type = type,
                frequencyHz = freqHz.coerceIn(20f, 20000f),
                q = 1.41f,
                gainDb = (kotlin.math.round(gainDb * 10f) / 10f).coerceIn(-15f, 15f),
            )
            return cur.copy(
                bands = cur.bands + band,
                enabledLayers = cur.enabledLayers + targetLayer,
                activeEditLayer = targetLayer,
                selectedBandId = band.id,
                ramDirty = true,
                nextBandId = cur.nextBandId + 1,
            ).withRecomputedPreamp()
        }

        internal fun applyToggleLayer(cur: PeqStudioState, layer: PeqLayerKind): PeqStudioState {
            val nextLayers = if (layer in cur.enabledLayers) {
                cur.enabledLayers - layer
            } else {
                cur.enabledLayers + layer
            }
            val nextActiveEdit = when {
                layer == PeqLayerKind.Base -> {
                    if (cur.activeEditLayer == PeqLayerKind.Base || cur.activeEditLayer !in nextLayers) {
                        nextLayers.firstOrNull { it != PeqLayerKind.Base } ?: PeqLayerKind.User
                    } else {
                        cur.activeEditLayer
                    }
                }
                layer in nextLayers -> layer
                cur.activeEditLayer == layer || cur.activeEditLayer !in nextLayers -> {
                    nextLayers.firstOrNull { it != PeqLayerKind.Base } ?: PeqLayerKind.User
                }
                else -> cur.activeEditLayer
            }
            return cur.copy(
                enabledLayers = nextLayers,
                activeEditLayer = nextActiveEdit,
                ramDirty = if (layer == PeqLayerKind.Base) cur.ramDirty else true,
            ).withRecomputedPreamp()
        }

        internal fun applyToggleAutoPreamp(cur: PeqStudioState, enabled: Boolean): PeqStudioState =
            cur.copy(
                autoPreampEnabled = enabled,
                manualPreampDb = 0f,
                ramDirty = true,
            ).withRecomputedPreamp()

        internal fun applyManualPreamp(cur: PeqStudioState, db: Float): PeqStudioState {
            val snapped = (kotlin.math.round(db * 10f) / 10f).coerceIn(-24f, 0f)
            return cur.copy(
                autoPreampEnabled = false,
                manualPreampDb = snapped,
                ramDirty = true,
            ).withRecomputedPreamp()
        }

        internal fun soloWireForStudio(studio: PeqStudioState, txBands: List<ProPeqBand>): Pair<Int, Int> {
            val soloId = studio.soloBandId ?: return 0 to 0
            val idx = txBands.indexOfFirst { it.id == soloId }
            return if (idx >= 0) 2 /* Isolate */ to idx else 0 to 0
        }

        internal fun presetTenBandGainsDb(
            preset: BuiltInEqPreset,
            customGainsDb: List<Int> = CustomEqPreset.Flat.gainsDb,
        ): List<Int> = when (preset) {
            BuiltInEqPreset.Default -> List(10) { 0 }
            BuiltInEqPreset.Subwoofer -> listOf(6, 5, 3, 1, 0, 0, 0, 1, 1, 1)
            BuiltInEqPreset.Rock -> listOf(4, 3, 1, -1, -2, 0, 2, 3, 4, 3)
            BuiltInEqPreset.Soft -> listOf(1, 1, 0, 0, -1, -1, -2, -2, -1, 0)
            BuiltInEqPreset.Classical -> listOf(3, 2, 0, 0, 0, 0, 1, 2, 3, 4)
            BuiltInEqPreset.Vocal -> listOf(-2, -1, 0, 1, 3, 4, 3, 1, 0, -1)
            BuiltInEqPreset.Pop -> listOf(2, 3, 2, 0, -1, 1, 2, 2, 2, 1)
            BuiltInEqPreset.Custom -> List(10) { idx ->
                (customGainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
            }
        }

        internal fun soundMarketTenBandGainsDb(preset: SoundMarketPreset): List<Int> = when (preset) {
            SoundMarketPreset.StudioMonitor -> List(10) { 0 }
            SoundMarketPreset.VocalClarity -> listOf(-2, -1, 0, 1, 3, 4, 3, 2, 1, 0)
            SoundMarketPreset.CinemaSub -> listOf(6, 5, 3, 1, -1, 0, 1, 2, 2, 1)
            SoundMarketPreset.AcousticAir -> listOf(1, 1, 0, 0, 0, 1, 2, 3, 4, 4)
        }

        internal fun applyTenBandCurveToStudio(
            base: PeqStudioState,
            gainsDb: List<Int>,
        ): PeqStudioState {
            val nonUser = base.bands.filterNot { it.layer == PeqLayerKind.User }
            val budget = (PeqStudioState.MAX_BANDS - nonUser.size).coerceAtLeast(0)
            var nextId = base.nextBandId
            val userBands = buildList {
                for (i in 0 until minOf(10, budget)) {
                    val g = (gainsDb.getOrNull(i) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
                    if (g != 0) {
                        add(
                            ProPeqBand(
                                id = nextId++,
                                layer = PeqLayerKind.User,
                                enabled = true,
                                type = PeqFilterType.Peaking,
                                frequencyHz = ISO_TEN_BAND_HZ[i],
                                q = 1.41f,
                                gainDb = g.toFloat(),
                            )
                        )
                    }
                }
            }
            val combined = nonUser + userBands
            val selectedId = userBands.firstOrNull()?.id
                ?: combined.firstOrNull { it.id == base.selectedBandId }?.id
                ?: combined.firstOrNull()?.id
            return base.copy(
                bands = combined,
                enabledLayers = base.enabledLayers + PeqLayerKind.User,
                activeEditLayer = PeqLayerKind.User,
                globalBypass = false,
                soloBandId = null,
                selectedBandId = selectedId,
                ramDirty = true,
                nextBandId = nextId,
            ).withRecomputedPreamp()
        }

        internal fun parsePeqBandsWire(raw: String): List<ProPeqBand> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            val out = mutableListOf<ProPeqBand>()
            var nextId = 1L
            for (entry in trimmed.split(';')) {
                val item = entry.trim()
                if (item.isEmpty()) continue
                val parts = item.split(':')
                if (parts.size < 8) continue
                val slot = parts[0].trim().toIntOrNull() ?: continue
                if (slot !in 0..63) continue
                val ch = parts[1].trim().toIntOrNull() ?: 3
                if (ch !in 1..3) continue
                val enabled = (parts[2].trim().toIntOrNull() ?: 1) != 0
                val layer = when (parts[3].trim().toIntOrNull() ?: 1) {
                    0 -> continue // Base is read-only on firmware
                    2 -> PeqLayerKind.AutoEq
                    3 -> PeqLayerKind.Emulation
                    else -> PeqLayerKind.User
                }
                val typeCode = parts[4].trim().toIntOrNull() ?: 0
                val ftype = PeqFilterType.entries.firstOrNull { it.wireCode == typeCode } ?: PeqFilterType.Peaking
                val freq = parts[5].trim().toFloatOrNull()?.coerceIn(20f, 20000f) ?: continue
                val q = parts[6].trim().toFloatOrNull()?.coerceIn(0.1f, 24f) ?: 1.41f
                val gain = parts[7].trim().toFloatOrNull()?.coerceIn(-15f, 15f) ?: 0f
                out.add(
                    ProPeqBand(
                        id = nextId++,
                        layer = layer,
                        enabled = enabled,
                        type = ftype,
                        frequencyHz = freq,
                        q = q,
                        gainDb = gain,
                    )
                )
            }
            return out
        }

        internal fun serializePeqStudioForPrefs(state: PeqStudioState): String {
            val sb = StringBuilder()
            sb.append("v=1\n")
            sb.append("auto=").append(if (state.autoPreampEnabled) 1 else 0).append('\n')
            sb.append("man=").append(String.format(Locale.US, "%.2f", state.manualPreampDb)).append('\n')
            sb.append("layers=").append(state.enabledLayers.joinToString(",") { it.name }).append('\n')
            state.activeAutoEqName?.takeIf { it.isNotBlank() }?.let {
                sb.append("autoeq_name=").append(it.replace('\n', ' ')).append('\n')
            }
            state.activeEmulationName?.takeIf { it.isNotBlank() }?.let {
                sb.append("emu_name=").append(it.replace('\n', ' ')).append('\n')
            }
            val wireBands = state.bands
                .filter { it.layer != PeqLayerKind.Base }
                .mapIndexed { idx, b ->
                    val layerTag = OpenHaylouCoreEngine.layerTagFor(b.layer)
                    String.format(
                        Locale.US,
                        "%d:3:%d:%d:%d:%.2f:%.4f:%.2f",
                        idx,
                        if (b.enabled) 1 else 0,
                        layerTag,
                        b.type.wireCode,
                        b.frequencyHz,
                        b.q,
                        b.gainDb,
                    )
                }
                .joinToString(";")
            sb.append("bands=").append(wireBands).append('\n')
            return sb.toString()
        }

        internal fun deserializePeqStudioFromPrefs(raw: String): PeqStudioState? {
            if (raw.isBlank()) return null
            val kv = parseKvMap(raw)
            if (kv["v"] != "1") return null
            val autoPre = kv["auto"] != "0"
            val manPre = kv["man"]?.toFloatOrNull()?.coerceIn(-24f, 0f) ?: 0f
            val layers = kv["layers"]
                ?.split(',')
                ?.mapNotNull { token -> PeqLayerKind.entries.firstOrNull { it.name == token.trim() } }
                ?.toSet()
                ?.takeIf { it.isNotEmpty() }
                ?: PeqLayerKind.entries.toSet()
            val bands = parsePeqBandsWire(kv["bands"].orEmpty())
            val autoEqName = kv["autoeq_name"]?.takeIf { it.isNotBlank() }
            val emuName = kv["emu_name"]?.takeIf { it.isNotBlank() }
            return PeqStudioState(
                bands = bands,
                savedFlashBands = bands,
                enabledLayers = layers,
                activeEditLayer = layers.firstOrNull { it != PeqLayerKind.Base } ?: PeqLayerKind.User,
                autoPreampEnabled = autoPre,
                manualPreampDb = manPre,
                activeAutoEqName = if (bands.any { it.layer == PeqLayerKind.AutoEq }) autoEqName else null,
                activeEmulationName = if (bands.any { it.layer == PeqLayerKind.Emulation }) emuName else null,
                ramDirty = false,
                nextBandId = (bands.maxOfOrNull { it.id } ?: 0L) + 1L,
            ).withRecomputedPreamp()
        }

        internal fun parsePeqStudioSnapshotKv(
            lines: String,
            base: PeqStudioState = PeqStudioState.initial(),
        ): PeqStudioState? {
            val kv = parseKvMap(lines)
            if (kv["peq_has"] != "1") return null
            val flags = kv["peq_flags"]?.toIntOrNull() ?: 0
            val soloMode = kv["peq_solo_mode"]?.toIntOrNull() ?: 0
            val soloSlot = kv["peq_solo_slot"]?.toIntOrNull() ?: 0
            val activeBandCount = kv["peq_active_bands"]?.toIntOrNull() ?: 0
            val preampL = kv["peq_preamp_l"]?.toFloatOrNull() ?: 0f
            val factoryComp = kv["peq_factory_comp"]?.let { it == "1" } ?: ((flags and 0x08) != 0)
            val updatedLayers = if (factoryComp) {
                base.enabledLayers + PeqLayerKind.Base
            } else {
                base.enabledLayers - PeqLayerKind.Base
            }

            val bandsHydratedFlag = kv["peq_bands_hydrated"] == "1" || kv.containsKey("peq_bands")
            val rawBandsStr = kv["peq_bands"].orEmpty().trim()
            val parsedBands = if (rawBandsStr.isNotEmpty()) parsePeqBandsWire(rawBandsStr) else emptyList()

            val bandsAreAuthoritative: Boolean
            val resolvedBands: List<ProPeqBand>
            val bandsUnknown: Boolean
            when {
                parsedBands.isNotEmpty() -> {
                    resolvedBands = parsedBands
                    bandsAreAuthoritative = true
                    bandsUnknown = false
                }
                bandsHydratedFlag && activeBandCount == 0 -> {
                    resolvedBands = emptyList()
                    bandsAreAuthoritative = true
                    bandsUnknown = false
                }
                else -> {
                    // Older firmware without 0x14 ACT_GET_BANDS or snapshot summary without bands:
                    // preserve locally cached bands instead of wiping to emptyList().
                    resolvedBands = base.bands
                    bandsAreAuthoritative = false
                    bandsUnknown = activeBandCount > 0 && base.bands.isEmpty()
                }
            }

            val resolvedLayers = if (bandsAreAuthoritative) {
                updatedLayers + resolvedBands.map { it.layer }
            } else {
                updatedLayers
            }
            val resolvedNextId = if (bandsAreAuthoritative) {
                (resolvedBands.maxOfOrNull { it.id } ?: 0L) + 1L
            } else {
                base.nextBandId
            }
            val resolvedSelectedId = if (bandsAreAuthoritative) {
                base.selectedBandId?.takeIf { id -> resolvedBands.any { it.id == id } }
            } else {
                base.selectedBandId
            }
            val autoEqCount = resolvedBands.count { it.layer == PeqLayerKind.AutoEq }
            val resolvedAutoEqName = if (bandsAreAuthoritative) {
                if (autoEqCount > 0) base.activeAutoEqName ?: "AutoEQ ($autoEqCount)" else null
            } else {
                base.activeAutoEqName
            }
            val resolvedEmuName = if (bandsAreAuthoritative) {
                if (resolvedBands.any { it.layer == PeqLayerKind.Emulation }) base.activeEmulationName else null
            } else {
                base.activeEmulationName
            }

            // Fresh/uninitialized simulator or headset before any Studio delta: sync Base layer & empty hydrated bands
            if (activeBandCount == 0 && (flags and 0x07) == 0 && preampL == 0f) {
                return base.copy(
                    bands = resolvedBands,
                    savedFlashBands = if (bandsAreAuthoritative) resolvedBands else base.savedFlashBands,
                    enabledLayers = resolvedLayers,
                    selectedBandId = resolvedSelectedId,
                    activeAutoEqName = resolvedAutoEqName,
                    activeEmulationName = resolvedEmuName,
                    nextBandId = resolvedNextId,
                    ramDirty = false,
                ).withRecomputedPreamp()
            }
            val bypass = (flags and 0x01) != 0
            val autoPre = (flags and 0x02) != 0
            val dirty = (flags and 0x04) != 0
            val activeLayerBands = resolvedBands
                .filter { b -> b.enabled && b.layer != PeqLayerKind.Base && b.layer in resolvedLayers }
                .take(PeqStudioState.MAX_BANDS)
            val soloId = if (soloMode != 0) {
                activeLayerBands.getOrNull(soloSlot)?.id
                    ?: resolvedBands.getOrNull(soloSlot)?.id
                    ?: base.soloBandId
            } else {
                null
            }
            val manualPre = if (!autoPre) preampL.coerceIn(-24f, 0f) else base.manualPreampDb
            val next = base.copy(
                bands = resolvedBands,
                savedFlashBands = if (bandsAreAuthoritative && !dirty) resolvedBands else base.savedFlashBands,
                enabledLayers = resolvedLayers,
                globalBypass = bypass,
                autoPreampEnabled = autoPre,
                manualPreampDb = manualPre,
                effectivePreampDb = if (bypass) 0f else preampL.coerceIn(-24f, 6f),
                soloBandId = soloId,
                selectedBandId = resolvedSelectedId,
                activeAutoEqName = resolvedAutoEqName,
                activeEmulationName = resolvedEmuName,
                nextBandId = resolvedNextId,
                ramDirty = dirty,
            )
            // When Auto-Preamp is active and bands are known, recompute strictly from Studio bands.
            // If firmware has active bands that weren't hydrated (legacy FW), preserve wire preampL instead of 0 dB.
            return if (autoPre && !bandsUnknown) next.withRecomputedPreamp() else next
        }

        internal fun parsePsychoacousticsSnapshotKv(
            lines: String,
            base: PsychoacousticsState = PsychoacousticsState(),
        ): PsychoacousticsState? {
            val kv = parseKvMap(lines)
            if (kv["psycho_has"] != "1") return null
            val bs2bIdx = (kv["psycho_bs2b"]?.toIntOrNull() ?: base.bs2bPreset.ordinal).coerceIn(0, 3)
            return base.copy(
                fletcherMunsonEnabled = kv["psycho_loud_en"] == "1",
                referenceSplDb = (kv["psycho_ref_spl"]?.toIntOrNull() ?: base.referenceSplDb).coerceIn(60, 95),
                loudnessStrengthPct = (kv["psycho_loud_pct"]?.toIntOrNull() ?: base.loudnessStrengthPct).coerceIn(0, 100),
                bs2bPreset = Bs2bPreset.entries.getOrElse(bs2bIdx) { Bs2bPreset.Off },
                midSideWidthPct = (kv["psycho_ms_width_pct"]?.toIntOrNull() ?: base.midSideWidthPct).coerceIn(50, 150),
                warmTubeEnabled = kv["psycho_tube_en"] == "1",
                warmTubeDrivePct = (kv["psycho_tube_drive_pct"]?.toIntOrNull() ?: base.warmTubeDrivePct).coerceIn(0, 100),
                psychoBassEnabled = kv["psycho_pbass_en"] == "1",
                psychoBassBlendPct = (kv["psycho_pbass_blend_pct"]?.toIntOrNull() ?: base.psychoBassBlendPct).coerceIn(0, 100),
                psychoBassCutoffHz = (kv["psycho_pbass_cutoff_hz"]?.toIntOrNull() ?: base.psychoBassCutoffHz).coerceIn(40, 160),
            )
        }

        internal fun parseConvolverSnapshotKv(
            lines: String,
            base: ConvolverState = ConvolverState(),
        ): ConvolverState? {
            val kv = parseKvMap(lines)
            if (kv["conv_has"] != "1") return null
            val loadedTaps = (kv["conv_loaded_taps"]?.toIntOrNull() ?: base.loadedTaps).coerceAtLeast(0)
            val irName = when {
                loadedTaps == 0 -> null
                !base.loadedIrName.isNullOrBlank() -> base.loadedIrName
                loadedTaps == ConvolverBuiltinPreset.StudioNearfield.tapsHint ->
                    ConvolverBuiltinPreset.StudioNearfield.label
                loadedTaps == ConvolverBuiltinPreset.WarmRoom.tapsHint ->
                    ConvolverBuiltinPreset.WarmRoom.label
                else -> "Headset IR ($loadedTaps taps)"
            }
            return base.copy(
                enabled = kv["conv_en"] == "1",
                channels = (kv["conv_ch"]?.toIntOrNull() ?: base.channels).coerceIn(1, 2),
                wetPct = (kv["conv_wet_pct"]?.toIntOrNull() ?: base.wetPct).coerceIn(0, 100),
                gainDbX10 = (kv["conv_gain_db_x10"]?.toIntOrNull() ?: base.gainDbX10).coerceIn(-120, 60),
                loadedTaps = loadedTaps,
                maxTaps = (kv["conv_max_taps"]?.toIntOrNull() ?: base.maxTaps).coerceAtLeast(1),
                sampleRateHz = (kv["conv_sr_hz"]?.toIntOrNull() ?: base.sampleRateHz).coerceAtLeast(8000),
                loadedIrName = irName,
            )
        }

        internal fun parsePeripheralsSnapshotKv(
            lines: String,
            base: PeripheralsConfigState = PeripheralsConfigState(),
        ): PeripheralsConfigState? {
            val kv = parseKvMap(lines)
            if (kv["periph_has"] != "1") return null
            val touchFlags = kv["periph_touch_flags"]?.toIntOrNull() ?: 0x0F
            val palmHoldMsX10 = kv["periph_palm_hold_ms_x10"]?.toIntOrNull() ?: (base.palmHoldMs / 10)
            val ledMode = LedIndicatorMode.fromWire(kv["periph_led_mode"]?.toIntOrNull() ?: base.ledMode.wireCode)
            val rawBrightness = kv["periph_led_brightness_pct"]?.toIntOrNull() ?: base.ledBrightnessPct
            val safeBrightness = if (ledMode != LedIndicatorMode.OffSilent && rawBrightness == 0) {
                40
            } else {
                rawBrightness.coerceIn(0, 100)
            }
            val rawColorMask = kv["periph_led_color_mask"]?.toIntOrNull() ?: 0x03
            val healedMask = if (rawColorMask and 0x03 == 0) 0x03 else (rawColorMask and 0x03)
            val imuFlags = kv["periph_imu_flags"]?.toIntOrNull() ?: 0x0F
            return base.copy(
                idleToStandbySec = (kv["periph_idle_to_standby_sec"]?.toIntOrNull() ?: base.idleToStandbySec).coerceIn(5, 3600),
                layflatToDeepSec = (kv["periph_layflat_to_deep_sec"]?.toIntOrNull() ?: base.layflatToDeepSec).coerceIn(30, 7200),
                womThresholdMg = (kv["periph_wom_threshold_mg"]?.toIntOrNull() ?: base.womThresholdMg).coerceIn(1, 255),
                gesturesMask = (kv["periph_gestures_mask"]?.toIntOrNull() ?: base.gesturesMask) and 0xFF,
                touchEnabled = (touchFlags and 0x01) != 0,
                palmTransparencyEnabled = (touchFlags and 0x02) != 0,
                tapEnabled = (touchFlags and 0x04) != 0,
                palmDuckMedia = (touchFlags and 0x08) != 0,
                palmHoldMs = (palmHoldMsX10 * 10).coerceIn(100, 2000),
                palmDuckPct = (kv["periph_palm_duck_pct"]?.toIntOrNull() ?: base.palmDuckPct).coerceIn(0, 100),
                ledMode = ledMode,
                ledBrightnessPct = safeBrightness,
                ledRedEnabled = (healedMask and 0x01) != 0,
                ledWhiteEnabled = (healedMask and 0x02) != 0,
                imuWearEnabled = (imuFlags and 0x01) != 0,
                imuWearPause = (imuFlags and 0x02) != 0,
                imuWearAnc = (imuFlags and 0x04) != 0,
                imuHeadShakeStcGate = (imuFlags and 0x08) != 0,
                autoOffMinutes = (kv["periph_auto_off_minutes"]?.toIntOrNull() ?: base.autoOffMinutes).coerceIn(0, 240),
            )
        }

        internal fun parseMultipointSnapshotKv(lines: String): MultipointState? {
            val kv = parseKvMap(lines)
            if (kv["mp_has"] != "1") return null
            val hostCount = (kv["mp_host_count"]?.toIntOrNull() ?: 0).coerceIn(0, 2)
            val hosts = buildList {
                for (i in 0 until hostCount) {
                    val entry = kv["mp_host_$i"] ?: continue
                    val parts = entry.split("|", limit = 3)
                    if (parts.size == 3) {
                        val flags = parts[0].toIntOrNull() ?: 0
                        val rssi = parts[1].toIntOrNull() ?: 0
                        val name = parts[2].ifBlank { "Device ${i + 1}" }
                        add(
                            MultipointHostSlot(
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
            val activeRaw = kv["mp_active_slot"]?.toIntOrNull() ?: 255
            return MultipointState(
                enabled = kv["mp_enabled"] == "1",
                policy = MultipointPolicy.fromWire(kv["mp_policy"]?.toIntOrNull() ?: 0),
                activeSlot = if (activeRaw in 0..1) activeRaw else null,
                hosts = hosts,
            )
        }

        internal fun parsePairingProtoSnapshotKv(
            lines: String,
            base: PairingProtoState = PairingProtoState(),
        ): PairingProtoState? {
            val kv = parseKvMap(lines)
            if (kv["pair_has"] != "1") return null
            val fpEn = kv["pair_fp_en"] == "1"
            val fpMid = (kv["pair_fp_mid"] ?: base.fastPairModelIdHex).uppercase().padStart(6, '0').take(6)
            val rawTx = kv["pair_fp_tx"]?.toIntOrNull() ?: base.fastPairTxPowerDbm
            val normalizedTx = if (rawTx == -60 && !fpEn && fpMid == "000000") {
                -22
            } else {
                rawTx.coerceIn(-40, 4)
            }
            return base.copy(
                fastPairEnabled = fpEn,
                swiftPairEnabled = kv["pair_sp_en"] == "1",
                fastPairKeyLoaded = kv["pair_fp_key"] == "1",
                fastPairDiscoverableOnly = kv["pair_fp_disc"] == "1",
                fastPairModelIdHex = fpMid,
                fastPairTxPowerDbm = normalizedTx,
                swiftPairIntervalMs = (kv["pair_sp_int"]?.toIntOrNull() ?: base.swiftPairIntervalMs).coerceIn(100, 2000),
                swiftPairName = (kv["pair_sp_name"] ?: base.swiftPairName).ifBlank { "Phon Device" },
            )
        }

        internal fun parseFindMySnapshotKv(
            lines: String,
            base: FindMyState = FindMyState(),
        ): FindMyState? {
            val kv = parseKvMap(lines)
            if (kv["fm_has"] != "1") return null
            return base.copy(
                sirenActive = kv["fm_siren"] == "1",
                sirenVolumePct = (kv["fm_siren_vol"]?.toIntOrNull() ?: base.sirenVolumePct).coerceIn(10, 100),
                sirenRemainingSec = (kv["fm_siren_rem"]?.toIntOrNull() ?: 0).coerceAtLeast(0),
                appleHaystackEnabled = kv["fm_apple_en"] == "1",
                googleFmdnEnabled = kv["fm_google_en"] == "1",
                periodicWakeEnabled = kv["fm_wake_en"] == "1",
                appleKeyLoaded = kv["fm_apple_key"] == "1",
                googleKeyLoaded = kv["fm_google_key"] == "1",
                wakeIntervalSec = (kv["fm_wake_s"]?.toIntOrNull() ?: base.wakeIntervalSec).coerceIn(30, 3600),
                burstDurationSec = (kv["fm_burst_s"]?.toIntOrNull() ?: base.burstDurationSec).coerceIn(1, 15),
                beaconTxPowerDbm = (kv["fm_tx_dbm"]?.toIntOrNull() ?: base.beaconTxPowerDbm).coerceIn(-40, 8),
                keyRotationMin = kv["fm_rot_min"]?.toIntOrNull() ?: base.keyRotationMin,
            )
        }

        private const val PREFS_CUSTOM_EQ_NAME = "openhaylou_custom_eq_v1"

        internal fun defaultBuiltInCustomPresets(): List<CustomEqPreset> = listOf(
            CustomEqPreset.Flat,
            CustomEqPreset.WarmSmooth,
            CustomEqPreset.ClearTreble,
        )

        internal fun serializeTenBandCurve(gainsDb: List<Int>): String =
            List(10) { idx ->
                (gainsDb.getOrNull(idx) ?: 0).coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB)
            }.joinToString(",")

        internal fun deserializeTenBandCurve(raw: String): List<Int>? {
            val parts = raw.trim().split(",")
            if (parts.size != 10) return null
            val out = ArrayList<Int>(10)
            for (p in parts) {
                val v = p.trim().toIntOrNull() ?: return null
                out.add(v.coerceIn(CustomEqPreset.MIN_GAIN_DB, CustomEqPreset.MAX_GAIN_DB))
            }
            return out
        }

        internal fun serializeCustomEqPresets(presets: List<CustomEqPreset>): String {
            val sb = StringBuilder()
            for (p in presets) {
                val safeId = p.id.replace("\t", "").replace("\n", "").ifBlank { "user-preset" }
                val safeName = p.name.replace("\t", " ").replace("\n", " ").trim().ifBlank { "My sound" }
                sb.append(safeId).append('\t')
                    .append(safeName).append('\t')
                    .append(serializeTenBandCurve(p.gainsDb)).append('\n')
            }
            return sb.toString()
        }

        internal fun deserializeCustomEqPresets(raw: String): List<CustomEqPreset> {
            if (raw.isBlank()) return emptyList()
            val out = ArrayList<CustomEqPreset>()
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val cols = trimmed.split('\t')
                if (cols.size < 3) continue
                val id = cols[0].trim().ifEmpty { continue }
                val name = cols[1].trim().ifEmpty { continue }
                val gains = deserializeTenBandCurve(cols[2]) ?: continue
                out.add(CustomEqPreset(id = id, name = name, gainsDb = gains))
            }
            return out
        }

        internal fun isPhonOtaContainer(fileName: String, bytes: ByteArray): Boolean =
            fileName.endsWith(".phonota", ignoreCase = true) ||
                (bytes.size >= 8 &&
                    bytes[0] == 0x50.toByte() &&
                    bytes[1] == 0x48.toByte() &&
                    bytes[2] == 0x4F.toByte() &&
                    bytes[3] == 0x4E.toByte() &&
                    bytes[4] == 0x4F.toByte() &&
                    bytes[5] == 0x54.toByte() &&
                    bytes[6] == 0x41.toByte() &&
                    bytes[7] == 0x01.toByte())

        internal fun resolveDisplayNameFallback(
            snap: DeviceTelemetryState,
            fallbackName: String?,
        ): DeviceTelemetryState {
            val cleanFallback = fallbackName?.takeIf { it.isNotBlank() } ?: return snap
            val isGeneric = snap.localBluetoothName.isBlank() ||
                snap.localBluetoothName == "Haylou Audio" ||
                snap.localBluetoothName == "Phon Device"
            return if (isGeneric) snap.copy(localBluetoothName = cleanFallback) else snap
        }

        internal fun checkOtaContainerMismatch(
            activeFlavor: FirmwareFlavor,
            fileName: String,
            bytes: ByteArray,
            stockMarketingName: String = "Haylou S40",
            phonDisplayName: String = "Phon Device",
        ): UfwValidationReport? {
            val looksLikePhonOta = isPhonOtaContainer(fileName, bytes)
            return if (activeFlavor == FirmwareFlavor.Phon) {
                if (!looksLikePhonOta && fileName.endsWith(".ufw", ignoreCase = true)) {
                    UfwValidationReport(
                        isValid = false,
                        fileName = fileName,
                        fileSizeBytes = bytes.size.toLong(),
                        targetDeviceName = phonDisplayName.ifBlank { "Phon Device" },
                        preservesCalibration = false,
                        userMessage = "Phon headphones require a signed .phonota update package (not a stock .ufw file)",
                    )
                } else {
                    null
                }
            } else {
                if (looksLikePhonOta) {
                    UfwValidationReport(
                        isValid = false,
                        fileName = fileName,
                        fileSizeBytes = bytes.size.toLong(),
                        targetDeviceName = stockMarketingName,
                        preservesCalibration = false,
                        userMessage = "Stock Haylou headphones require a .ufw firmware file (not a Phon .phonota package)",
                    )
                } else {
                    null
                }
            }
        }
    }

    fun close() {
        otaCancelledByUser = true
        cancelPhonAutoReconnect()
        cancelAutoSaveProPeq()
        updateCheckJob?.cancel()
        updateCheckJob = null
        updateInstallJob?.cancel()
        updateInstallJob = null
        otaJob?.cancel()
        otaJob = null
        connectJob?.cancel()
        connectJob = null
        peqTxChannel.close()
        ancModeTxChannel.close()
        psychoTxChannel.close()
        convolverTxChannel.close()
        peripheralsTxChannel.close()
        cueConfigTxChannel.close()
        audioModeTxChannel.close()
        transportManager.release()
        val oldHandle = sessionHandle
        sessionHandle = 0L
        if (oldHandle != 0L) {
            coreEngine.closeSession(oldHandle)
        }
        scope.cancel()
    }

    private fun runCoreCommand(block: (Long) -> Boolean) {
        if (_otaState.value.isTransferActive) return
        markMutation(lastTelemetryMutationNs)
        scope.launch {
            sessionMutex.withLock {
                if (_otaState.value.isTransferActive) return@withLock
                val h = sessionHandle
                if (h == 0L) return@withLock
                val ok = withContext(Dispatchers.IO) {
                    markMutation(lastTelemetryMutationNs)
                    val res = block(h)
                    val snap = restoreStockCustomCurveIfNeeded(
                        coreEngine.readStateSnapshot(h),
                        _activeDevice.value?.id.orEmpty(),
                    )
                    _telemetry.value = resolveDisplayNameFallback(snap, _activeDevice.value?.name)
                    markMutation(lastTelemetryMutationNs)
                    res
                }
                if (!ok) {
                    _statusBanner.value = "Couldn't apply setting right now"
                }
            }
        }
    }
}

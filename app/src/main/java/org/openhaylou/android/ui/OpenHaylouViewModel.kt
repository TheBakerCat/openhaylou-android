/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import org.openhaylou.android.BuildConfig
import org.openhaylou.android.core.UpdateAvailabilityState
import org.openhaylou.android.core.UpdateCheckInterval
import org.openhaylou.android.core.UpdateInstallTarget
import org.openhaylou.android.data.DeviceRepository
import org.openhaylou.android.domain.AncDepth
import org.openhaylou.android.domain.AncMode
import org.openhaylou.android.domain.BuiltInEqPreset
import org.openhaylou.android.domain.ConnectionPhase
import org.openhaylou.android.domain.ConvolverState
import org.openhaylou.android.domain.CrashDumpSummary
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceTelemetryState
import org.openhaylou.android.domain.DiscoveredDevice
import org.openhaylou.android.domain.EarSide
import org.openhaylou.android.domain.FindMyNetwork
import org.openhaylou.android.domain.FindMyState
import org.openhaylou.android.domain.GestureAction
import org.openhaylou.android.domain.MultipointPolicy
import org.openhaylou.android.domain.MultipointState
import org.openhaylou.android.domain.PhonAudioMode
import org.openhaylou.android.domain.PhonAuracastSource
import org.openhaylou.android.domain.PhonCapabilities
import org.openhaylou.android.domain.PhonCueConfig
import org.openhaylou.android.domain.OtaUiState
import org.openhaylou.android.domain.PairingProtoState
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.PeripheralsConfigState
import org.openhaylou.android.domain.PhonDiagnosticsState
import org.openhaylou.android.domain.PsychoacousticsState
import org.openhaylou.android.domain.SoundMarketPreset
import org.openhaylou.android.domain.SpatialAudioMode
import org.openhaylou.android.domain.SpatialAudioScene
import org.openhaylou.android.domain.TargetEmulationPreset
import org.openhaylou.android.domain.TouchTrigger
import org.openhaylou.android.domain.TransportKind
import org.openhaylou.android.domain.UfwValidationReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class OpenHaylouTab(val label: String) {
    Control("Device"),
    Sound("Sound"),
    Connect("Controls"),
    Firmware("Update"),
}

data class OpenHaylouUiState(
    val selectedTab: OpenHaylouTab = OpenHaylouTab.Control,
    val connectionPhase: ConnectionPhase = ConnectionPhase.Disconnected,
    val transportKind: TransportKind = TransportKind.None,
    val activeDevice: DiscoveredDevice? = null,
    val hardwareDevices: List<DiscoveredDevice> = emptyList(),
    val demoModels: List<DiscoveredDevice> = if (BuildConfig.DEBUG) listOf(DiscoveredDevice.DefaultSimulatedS40) else emptyList(),
    val isScanning: Boolean = false,
    val capabilities: DeviceCapabilities = DeviceCapabilities(),
    val telemetry: DeviceTelemetryState = DeviceTelemetryState(),
    val savedCustomPresets: List<CustomEqPreset> = emptyList(),
    val ufwReport: UfwValidationReport? = null,
    val otaState: OtaUiState = OtaUiState(),
    val statusBanner: String? = null,
    val phonCapabilities: PhonCapabilities? = null,
    val auracastSources: List<PhonAuracastSource> = emptyList(),
    val isScanningAuracast: Boolean = false,
    val peqStudio: PeqStudioState = PeqStudioState.initial(),
    val psychoacoustics: PsychoacousticsState = PsychoacousticsState(),
    val convolver: ConvolverState = ConvolverState(),
    val peripherals: PeripheralsConfigState = PeripheralsConfigState(),
    val multipointState: MultipointState = MultipointState(),
    val pairingProtoState: PairingProtoState = PairingProtoState(),
    val findMyState: FindMyState = FindMyState(),
    val crashDump: CrashDumpSummary = CrashDumpSummary(),
    val diagnosticsState: PhonDiagnosticsState = PhonDiagnosticsState(),
    val updateState: UpdateAvailabilityState = UpdateAvailabilityState(),
    val autoReconnectLastDevice: Boolean = true,
)

class OpenHaylouViewModel(
    private val repository: DeviceRepository,
) : ViewModel() {

    private val selectedTab = MutableStateFlow(OpenHaylouTab.Control)

    val uiState: StateFlow<OpenHaylouUiState> = combine(
        combine(
            selectedTab,
            repository.connectionPhase,
            repository.transportKind,
            repository.activeDevice,
        ) { tab, phase, kind, dev -> Quad(tab, phase, kind, dev) },
        combine(
            repository.hardwareDevices,
            repository.demoModels,
            repository.isScanning,
            repository.capabilities,
        ) { hw, demos, scanning, caps -> Quad(hw, demos, scanning, caps) },
        combine(
            repository.telemetry,
            repository.savedCustomPresets,
            repository.ufwReport,
            repository.otaState,
            repository.statusBanner,
        ) { tel, presets, ufw, ota, banner -> Quint(tel, presets, ufw, ota, banner) },
        combine(
            combine(
                repository.phonCapabilities,
                repository.auracastSources,
                repository.isScanningAuracast,
            ) { ofCaps, auraSrc, auraScan -> Triple(ofCaps, auraSrc, auraScan) },
            combine(
                repository.multipointState,
                repository.pairingProtoState,
                repository.findMyState,
            ) { mp, pp, fm -> Triple(mp, pp, fm) },
        ) { ofBase, eco -> Pair(ofBase, eco) },
        combine(
            repository.peqStudio,
            repository.psychoacoustics,
            repository.convolver,
            repository.peripherals,
            repository.crashDump,
        ) { studio, psy, conv, per, crash -> Quint(studio, psy, conv, per, crash) },
        combine(
            repository.diagnosticsState,
            repository.updateState,
            repository.autoReconnectLastDevice,
        ) { diag, upd, autoRec -> Triple(diag, upd, autoRec) },
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val connGroup = values[0] as Quad<OpenHaylouTab, ConnectionPhase, TransportKind, DiscoveredDevice?>
        @Suppress("UNCHECKED_CAST")
        val devGroup = values[1] as Quad<List<DiscoveredDevice>, List<DiscoveredDevice>, Boolean, DeviceCapabilities>
        @Suppress("UNCHECKED_CAST")
        val fwGroup = values[2] as Quint<DeviceTelemetryState, List<CustomEqPreset>, UfwValidationReport?, OtaUiState, String?>
        @Suppress("UNCHECKED_CAST")
        val ofGroup = values[3] as Pair<Triple<PhonCapabilities?, List<PhonAuracastSource>, Boolean>, Triple<MultipointState, PairingProtoState, FindMyState>>
        @Suppress("UNCHECKED_CAST")
        val studioGroup = values[4] as Quint<PeqStudioState, PsychoacousticsState, ConvolverState, PeripheralsConfigState, CrashDumpSummary>
        @Suppress("UNCHECKED_CAST")
        val diagUpdGroup = values[5] as Triple<PhonDiagnosticsState, UpdateAvailabilityState, Boolean>
        OpenHaylouUiState(
            selectedTab = connGroup.first,
            connectionPhase = connGroup.second,
            transportKind = connGroup.third,
            activeDevice = connGroup.fourth,
            hardwareDevices = devGroup.first,
            demoModels = devGroup.second,
            isScanning = devGroup.third,
            capabilities = devGroup.fourth,
            telemetry = fwGroup.first,
            savedCustomPresets = fwGroup.second,
            ufwReport = fwGroup.third,
            otaState = fwGroup.fourth,
            statusBanner = fwGroup.fifth,
            phonCapabilities = ofGroup.first.first,
            auracastSources = ofGroup.first.second,
            isScanningAuracast = ofGroup.first.third,
            multipointState = ofGroup.second.first,
            pairingProtoState = ofGroup.second.second,
            findMyState = ofGroup.second.third,
            peqStudio = studioGroup.first,
            psychoacoustics = studioGroup.second,
            convolver = studioGroup.third,
            peripherals = studioGroup.fourth,
            crashDump = studioGroup.fifth,
            diagnosticsState = diagUpdGroup.first,
            updateState = diagUpdGroup.second,
            autoReconnectLastDevice = diagUpdGroup.third,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = OpenHaylouUiState(),
    )

    fun selectTab(tab: OpenHaylouTab) {
        selectedTab.value = tab
    }

    fun dismissBanner() = repository.clearStatusBanner()

    fun refreshBondedDevices() = repository.refreshBondedOnly()

    fun scanDevices() = repository.refreshPairedAndScan()

    fun connectDevice(device: DiscoveredDevice) = repository.connectToDevice(device)

    fun connectDefaultDemo() {
        if (BuildConfig.DEBUG) repository.connectDefaultDemo()
    }

    fun disconnect() = repository.disconnect()

    fun setAutoReconnectLastDevice(enabled: Boolean) = repository.setAutoReconnectLastDevice(enabled)

    fun refreshTelemetry() = repository.refreshTelemetry()

    fun setAncMode(mode: AncMode) = repository.setAncMode(mode)

    fun setAncDepth(depth: AncDepth) = repository.setAncDepth(depth)

    fun setWindNoiseReduction(enabled: Boolean) = repository.setWindNoiseReduction(enabled)

    fun selectBuiltInEq(preset: BuiltInEqPreset) = repository.selectBuiltInEqPreset(preset)

    fun applyCustomEq(gainsDb: List<Int>) = repository.updateCustomEqBands(gainsDb)

    fun saveCustomEqPreset(name: String, gainsDb: List<Int>) = repository.saveCustomEqPreset(name, gainsDb)

    fun deleteCustomEqPreset(id: String) = repository.deleteCustomEqPreset(id)

    fun selectSoundMarketPreset(preset: SoundMarketPreset) = repository.selectSoundMarketPreset(preset)

    fun setLdac(enabled: Boolean) = repository.setLdacEnabled(enabled)

    fun setSpatialMode(mode: SpatialAudioMode) = repository.setSpatialAudioMode(mode)

    fun setSpatialScene(scene: SpatialAudioScene) = repository.setSpatialAudioScene(scene)

    fun setGameMode(enabled: Boolean) = repository.setGameMode(enabled)

    fun setMultipoint(enabled: Boolean) = repository.setMultipoint(enabled)

    fun setGesture(side: EarSide, trigger: TouchTrigger, action: GestureAction) =
        repository.setGesture(side, trigger, action)

    fun setTouchSleepMode(enabled: Boolean) = repository.setTouchSleepMode(enabled)

    fun setFindRing(ringing: Boolean) = repository.setFindHeadsetRing(ringing)

    fun renameBluetooth(name: String) = repository.renameBluetooth(name)

    fun setWearDetection(enabled: Boolean) = repository.setWearDetection(enabled)

    fun setAutoOffMinutes(minutes: Int) = repository.setAutoOffMinutes(minutes)

    fun factoryReset() = repository.factoryReset()

    fun inspectUfwBytes(fileName: String, bytes: ByteArray) = repository.inspectLocalUfw(fileName, bytes)

    fun runOtaPreflight() = repository.startOtaWorkflow(dryRunOnly = true)

    fun startLiveOta() = repository.startOtaWorkflow(dryRunOnly = false)

    fun cancelOta() = repository.cancelOtaWorkflow()

    fun setPhonAudioMode(mode: PhonAudioMode) = repository.setPhonAudioMode(mode)

    fun setPhonCueConfig(config: PhonCueConfig) = repository.setPhonCueConfig(config)

    fun setPhonFactoryComp(enabled: Boolean) = repository.setPhonFactoryComp(enabled)

    fun setPhonSmartAncConfig(config: org.openhaylou.android.domain.PhonSmartAncConfig) =
        repository.setPhonSmartAncConfig(config)

    fun refreshPhonSmartAncTelemetry() = repository.refreshPhonSmartAncTelemetry()

    fun runPhonFitCalibration(
        action: org.openhaylou.android.domain.PhonFitCalibAction,
        compEnabled: Boolean,
        maxBoostDbX10: Int,
    ) = repository.runPhonFitCalibration(action, compEnabled, maxBoostDbX10)

    fun refreshAuracastSources() = repository.refreshAuracastSources()

    fun joinAuracastSource(broadcastId: Long, broadcastCode: ByteArray? = null) =
        repository.joinAuracastSource(broadcastId, broadcastCode)

    fun stopAuracast() = repository.stopAuracast()

    // 64-Band Pro PEQ Studio (B4), Psychoacoustics (C1-C3) & Silent Crash Dump (F3)
    fun selectProPeqBand(bandId: Long?) = repository.selectProPeqBand(bandId)
    fun addProPeqBand(freqHz: Float, gainDb: Float) = repository.addProPeqBand(freqHz, gainDb)
    fun dragProPeqBand(bandId: Long, freqHz: Float, gainDb: Float) = repository.dragProPeqBand(bandId, freqHz, gainDb)
    fun adjustProPeqBandQ(bandId: Long, q: Float) = repository.adjustProPeqBandQ(bandId, q)
    fun setProPeqBandType(bandId: Long, type: PeqFilterType) = repository.setProPeqBandType(bandId, type)
    fun toggleProPeqBandEnabled(bandId: Long) = repository.toggleProPeqBandEnabled(bandId)
    fun deleteProPeqBand(bandId: Long) = repository.deleteProPeqBand(bandId)
    fun toggleProPeqSolo(bandId: Long?) = repository.toggleProPeqSolo(bandId)
    fun toggleProPeqLayer(layer: PeqLayerKind) = repository.toggleProPeqLayer(layer)
    fun toggleProPeqAutoPreamp(enabled: Boolean) = repository.toggleProPeqAutoPreamp(enabled)
    fun setProPeqManualPreamp(db: Float) = repository.setProPeqManualPreamp(db)
    fun toggleProPeqBypass(bypass: Boolean) = repository.toggleProPeqBypass(bypass)
    fun commitProPeqRam() = repository.commitProPeqRam()
    fun saveProPeqToFlash() = repository.saveProPeqToFlash()
    fun revertProPeqToSaved() = repository.revertProPeqToSaved()
    fun importAutoEqText(rawText: String) = repository.importAutoEqText(rawText)
    fun applyTargetEmulation(preset: TargetEmulationPreset) = repository.applyTargetEmulation(preset)
    fun clearProPeqLayer(layer: PeqLayerKind) = repository.clearProPeqLayer(layer)
    fun updatePsychoacoustics(next: PsychoacousticsState) = repository.updatePsychoacoustics(next)
    fun updateConvolverParams(enabled: Boolean, wetPct: Int, gainDbX10: Int) =
        repository.updateConvolverParams(enabled, wetPct, gainDbX10)
    fun uploadConvolverWav(fileName: String, wavBytes: ByteArray) =
        repository.uploadConvolverWav(fileName, wavBytes)
    fun clearConvolverIr() = repository.clearConvolverIr()
    fun updatePeripherals(next: PeripheralsConfigState) = repository.updatePeripherals(next)
    fun setPhonMultipointConfig(enabled: Boolean, policy: MultipointPolicy) =
        repository.setPhonMultipointConfig(enabled, policy)
    fun switchPhonMultipointActive(slotIndex: Int) =
        repository.switchPhonMultipointActive(slotIndex)
    fun disconnectPhonMultipointHost(slotIndex: Int) =
        repository.disconnectPhonMultipointHost(slotIndex)
    fun updatePairingProto(next: PairingProtoState) = repository.updatePairingProto(next)
    fun setFastPairKey(key32OrNull: ByteArray?) = repository.setFastPairKey(key32OrNull)
    fun setFindMySiren(active: Boolean, volumePct: Int) = repository.setFindMySiren(active, volumePct)
    fun updateFindMyBeaconConfig(next: FindMyState) = repository.updateFindMyBeaconConfig(next)
    fun setFindMyBeaconKey(network: FindMyNetwork, keyOrNull: ByteArray?) =
        repository.setFindMyBeaconKey(network, keyOrNull)
    fun dismissCrashDump() = repository.dismissCrashDump()

    fun switchPhonBank(targetBank: Int) = repository.switchPhonBank(targetBank)
    fun rebootPhonMaskromDfu() = repository.rebootPhonMaskromDfu()
    fun loadPhonDiagnostics() = repository.loadPhonDiagnostics()
    fun setUpdateCheckInterval(interval: UpdateCheckInterval) = repository.setUpdateCheckInterval(interval)
    fun checkForUpdates(manual: Boolean = true) = repository.checkForUpdates(manual)
    fun skipCurrentUpdateVersion() = repository.skipCurrentUpdateVersion()
    fun installSelectedUpdates(target: UpdateInstallTarget) = repository.installSelectedUpdates(target)

    private data class Quad<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    private data class Quint<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E,
    )

    class Factory(private val repository: DeviceRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OpenHaylouViewModel(repository) as T
        }
    }
}

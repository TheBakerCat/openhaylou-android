/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.openhaylou.android.BuildConfig
import org.openhaylou.android.bluetooth.BluetoothPermissionHelper
import org.openhaylou.android.domain.ConnectionPhase
import org.openhaylou.android.domain.DiscoveredDevice
import org.openhaylou.android.ui.components.CrashDumpBanner
import org.openhaylou.android.ui.components.PhonDiagnosticsSheet
import org.openhaylou.android.ui.components.TelemetryHeader
import org.openhaylou.android.ui.components.UpdateAvailableBanner
import org.openhaylou.android.ui.components.UpdateAvailableSheet
import org.openhaylou.android.ui.components.heroIcon
import org.openhaylou.android.ui.screens.ConnectScreen
import org.openhaylou.android.ui.screens.ControlScreen
import org.openhaylou.android.ui.screens.DevicePickerSheet
import org.openhaylou.android.ui.screens.FirmwareScreen
import org.openhaylou.android.ui.screens.SoundScreen
import org.openhaylou.android.ui.theme.OpenHaylouIcons

@Composable
fun OpenHaylouApp(
    viewModel: OpenHaylouViewModel,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var hasBtPermissions by remember {
        mutableStateOf(BluetoothPermissionHelper.hasAllPermissions(context))
    }
    var showDevicePicker by remember { mutableStateOf(false) }
    var showUpdateSheet by remember { mutableStateOf(false) }
    var showDiagnosticsSheet by remember { mutableStateOf(false) }
    var bannerDismissedPairKey by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasBtPermissions = BluetoothPermissionHelper.hasAllPermissions(context)
        if (hasBtPermissions) {
            viewModel.refreshBondedDevices()
            viewModel.scanDevices()
        }
    }

    val ufwPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = resolveDisplayName(context, uri) ?: "update.ufw"
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null) {
                viewModel.inspectUfwBytes(fileName, bytes)
            }
        }
    }

    val convolverIrPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = resolveDisplayName(context, uri) ?: "impulse.wav"
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null) {
                viewModel.uploadConvolverWav(fileName, bytes)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, hasBtPermissions) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasBtPermissions = BluetoothPermissionHelper.hasAllPermissions(context)
                if (hasBtPermissions) {
                    viewModel.refreshBondedDevices()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(hasBtPermissions) {
        if (hasBtPermissions) {
            viewModel.refreshBondedDevices()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        val isExpandedLayout = maxWidth >= 680.dp
        val isActiveSession = state.connectionPhase == ConnectionPhase.Connected ||
            state.connectionPhase == ConnectionPhase.ReconnectingCodecChange

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!isExpandedLayout && isActiveSession) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        OpenHaylouTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = state.selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon(),
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (isExpandedLayout && isActiveSession) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        Spacer(modifier = Modifier.height(16.dp))
                        OpenHaylouTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = state.selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon(),
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 1120.dp)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = if (isExpandedLayout) 28.dp else 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        TelemetryHeader(
                            connectionPhase = state.connectionPhase,
                            transportKind = state.transportKind,
                            capabilities = state.capabilities,
                            telemetry = state.telemetry,
                            onOpenDevicePicker = { showDevicePicker = true },
                            onCancelConnect = viewModel::disconnect,
                            onRefreshTelemetry = viewModel::refreshTelemetry,
                            onRenameBluetooth = viewModel::renameBluetooth,
                        )

                        AnimatedVisibility(
                            visible = state.crashDump.present && !state.crashDump.dismissed,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(140)),
                        ) {
                            CrashDumpBanner(
                                crash = state.crashDump,
                                onDismiss = viewModel::dismissCrashDump,
                                onViewLogs = {
                                    viewModel.loadPhonDiagnostics()
                                    showDiagnosticsSheet = true
                                },
                            )
                        }

                        AnimatedVisibility(
                            visible = state.updateState.shouldShowBanner &&
                                state.updateState.currentPairKey != bannerDismissedPairKey,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(140)),
                        ) {
                            UpdateAvailableBanner(
                                updateState = state.updateState,
                                onReviewClick = { showUpdateSheet = true },
                                onDismiss = { bannerDismissedPairKey = state.updateState.currentPairKey },
                            )
                        }

                        state.statusBanner?.let { bannerText ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.large,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = bannerText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = viewModel::dismissBanner) {
                                        Text("OK")
                                    }
                                }
                            }
                        }

                        if (!isActiveSession) {
                            WelcomeConnectCard(
                                phase = state.connectionPhase,
                                demoModels = if (BuildConfig.DEBUG) state.demoModels.take(4) else emptyList(),
                                onOpenHardwarePicker = {
                                    if (!hasBtPermissions) {
                                        permissionLauncher.launch(
                                            BluetoothPermissionHelper.requiredPermissions().toTypedArray()
                                        )
                                    }
                                    showDevicePicker = true
                                },
                                onCancelConnect = viewModel::disconnect,
                                onSelectDemoModel = viewModel::connectDevice,
                                onBrowseAllModels = { showDevicePicker = true },
                            )
                        } else if (isExpandedLayout && state.selectedTab == OpenHaylouTab.Control) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                ControlScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    onSelectAncMode = viewModel::setAncMode,
                                    onSelectAncDepth = viewModel::setAncDepth,
                                    onToggleWindReduction = viewModel::setWindNoiseReduction,
                                    onToggleFindRing = viewModel::setFindRing,
                                    onSelectAutoOffMinutes = viewModel::setAutoOffMinutes,
                                    onToggleWearDetection = viewModel::setWearDetection,
                                    onFactoryReset = viewModel::factoryReset,
                                    onUpdateSmartAncConfig = viewModel::setPhonSmartAncConfig,
                                    onRefreshSmartAncTelemetry = viewModel::refreshPhonSmartAncTelemetry,
                                    onRunFitCalibration = viewModel::runPhonFitCalibration,
                                    modifier = Modifier.weight(1f),
                                )
                                SoundScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    savedCustomPresets = state.savedCustomPresets,
                                    peqStudio = state.peqStudio,
                                    psychoacoustics = state.psychoacoustics,
                                    convolver = state.convolver,
                                    peripherals = state.peripherals,
                                    onSelectBuiltInPreset = viewModel::selectBuiltInEq,
                                    onApplyCustomBands = viewModel::applyCustomEq,
                                    onSaveCustomPreset = viewModel::saveCustomEqPreset,
                                    onDeleteCustomPreset = viewModel::deleteCustomEqPreset,
                                    onSelectSoundMarketPreset = viewModel::selectSoundMarketPreset,
                                    onToggleFactoryComp = viewModel::setPhonFactoryComp,
                                    onSelectProBand = viewModel::selectProPeqBand,
                                    onAddProBand = viewModel::addProPeqBand,
                                    onDragProBand = viewModel::dragProPeqBand,
                                    onAdjustProQ = viewModel::adjustProPeqBandQ,
                                    onSetProBandType = viewModel::setProPeqBandType,
                                    onToggleProBandEnabled = viewModel::toggleProPeqBandEnabled,
                                    onDeleteProBand = viewModel::deleteProPeqBand,
                                    onToggleProSolo = viewModel::toggleProPeqSolo,
                                    onToggleProLayer = viewModel::toggleProPeqLayer,
                                    onToggleProAutoPreamp = viewModel::toggleProPeqAutoPreamp,
                                    onSetProManualPreamp = viewModel::setProPeqManualPreamp,
                                    onToggleProBypass = viewModel::toggleProPeqBypass,
                                    onCommitProRam = viewModel::commitProPeqRam,
                                    onSaveProFlash = viewModel::saveProPeqToFlash,
                                    onRevertProSaved = viewModel::revertProPeqToSaved,
                                    onImportAutoEq = viewModel::importAutoEqText,
                                    onApplyEmulation = viewModel::applyTargetEmulation,
                                    onClearProLayer = viewModel::clearProPeqLayer,
                                    onUpdatePsychoacoustics = viewModel::updatePsychoacoustics,
                                    onUpdateConvolverParams = viewModel::updateConvolverParams,
                                    onPickConvolverIrFile = { convolverIrPickerLauncher.launch(arrayOf("audio/*", "*/*")) },
                                    onClearConvolverIr = viewModel::clearConvolverIr,
                                    onUpdatePeripherals = viewModel::updatePeripherals,
                                    modifier = Modifier.weight(1.06f),
                                )
                            }
                        } else {
                            AnimatedContent(
                                targetState = state.selectedTab,
                                transitionSpec = {
                                    fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                                },
                                label = "tabTransition",
                            ) { activeTab ->
                            when (activeTab) {
                                OpenHaylouTab.Control -> ControlScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    onSelectAncMode = viewModel::setAncMode,
                                    onSelectAncDepth = viewModel::setAncDepth,
                                    onToggleWindReduction = viewModel::setWindNoiseReduction,
                                    onToggleFindRing = viewModel::setFindRing,
                                    onSelectAutoOffMinutes = viewModel::setAutoOffMinutes,
                                    onToggleWearDetection = viewModel::setWearDetection,
                                    onFactoryReset = viewModel::factoryReset,
                                    onUpdateSmartAncConfig = viewModel::setPhonSmartAncConfig,
                                    onRefreshSmartAncTelemetry = viewModel::refreshPhonSmartAncTelemetry,
                                    onRunFitCalibration = viewModel::runPhonFitCalibration,
                                )
                                OpenHaylouTab.Sound -> SoundScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    savedCustomPresets = state.savedCustomPresets,
                                    peqStudio = state.peqStudio,
                                    psychoacoustics = state.psychoacoustics,
                                    convolver = state.convolver,
                                    peripherals = state.peripherals,
                                    onSelectBuiltInPreset = viewModel::selectBuiltInEq,
                                    onApplyCustomBands = viewModel::applyCustomEq,
                                    onSaveCustomPreset = viewModel::saveCustomEqPreset,
                                    onDeleteCustomPreset = viewModel::deleteCustomEqPreset,
                                    onSelectSoundMarketPreset = viewModel::selectSoundMarketPreset,
                                    onToggleFactoryComp = viewModel::setPhonFactoryComp,
                                    onSelectProBand = viewModel::selectProPeqBand,
                                    onAddProBand = viewModel::addProPeqBand,
                                    onDragProBand = viewModel::dragProPeqBand,
                                    onAdjustProQ = viewModel::adjustProPeqBandQ,
                                    onSetProBandType = viewModel::setProPeqBandType,
                                    onToggleProBandEnabled = viewModel::toggleProPeqBandEnabled,
                                    onDeleteProBand = viewModel::deleteProPeqBand,
                                    onToggleProSolo = viewModel::toggleProPeqSolo,
                                    onToggleProLayer = viewModel::toggleProPeqLayer,
                                    onToggleProAutoPreamp = viewModel::toggleProPeqAutoPreamp,
                                    onSetProManualPreamp = viewModel::setProPeqManualPreamp,
                                    onToggleProBypass = viewModel::toggleProPeqBypass,
                                    onCommitProRam = viewModel::commitProPeqRam,
                                    onSaveProFlash = viewModel::saveProPeqToFlash,
                                    onRevertProSaved = viewModel::revertProPeqToSaved,
                                    onImportAutoEq = viewModel::importAutoEqText,
                                    onApplyEmulation = viewModel::applyTargetEmulation,
                                    onClearProLayer = viewModel::clearProPeqLayer,
                                    onUpdatePsychoacoustics = viewModel::updatePsychoacoustics,
                                    onUpdateConvolverParams = viewModel::updateConvolverParams,
                                    onPickConvolverIrFile = { convolverIrPickerLauncher.launch(arrayOf("audio/*", "*/*")) },
                                    onClearConvolverIr = viewModel::clearConvolverIr,
                                    onUpdatePeripherals = viewModel::updatePeripherals,
                                )
                                OpenHaylouTab.Connect -> ConnectScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    onToggleLdac = viewModel::setLdac,
                                    onSelectSpatialMode = viewModel::setSpatialMode,
                                    onSelectSpatialScene = viewModel::setSpatialScene,
                                    onToggleGameMode = viewModel::setGameMode,
                                    onToggleMultipoint = viewModel::setMultipoint,
                                    onUpdateGesture = viewModel::setGesture,
                                    onToggleTouchSleepMode = viewModel::setTouchSleepMode,
                                    auracastSources = state.auracastSources,
                                    isScanningAuracast = state.isScanningAuracast,
                                    onSelectPhonAudioMode = viewModel::setPhonAudioMode,
                                    onUpdatePhonCueConfig = viewModel::setPhonCueConfig,
                                    onScanAuracast = viewModel::refreshAuracastSources,
                                    onJoinAuracast = viewModel::joinAuracastSource,
                                    onStopAuracast = viewModel::stopAuracast,
                                    multipointState = state.multipointState,
                                    pairingProtoState = state.pairingProtoState,
                                    findMyState = state.findMyState,
                                    onSetPhonMultipointConfig = viewModel::setPhonMultipointConfig,
                                    onSwitchPhonMultipointActive = viewModel::switchPhonMultipointActive,
                                    onDisconnectPhonMultipointHost = viewModel::disconnectPhonMultipointHost,
                                    onUpdatePairingProto = viewModel::updatePairingProto,
                                    onSetFastPairKey = viewModel::setFastPairKey,
                                    onSetFindMySiren = viewModel::setFindMySiren,
                                    onUpdateFindMyBeaconConfig = viewModel::updateFindMyBeaconConfig,
                                    onSetFindMyBeaconKey = viewModel::setFindMyBeaconKey,
                                )
                                OpenHaylouTab.Firmware -> FirmwareScreen(
                                    telemetry = state.telemetry,
                                    capabilities = state.capabilities,
                                    ufwReport = state.ufwReport,
                                    otaState = state.otaState,
                                    onPickUfwFile = { ufwPickerLauncher.launch(arrayOf("*/*")) },
                                    onRunDryPreflight = viewModel::runOtaPreflight,
                                    onStartLiveOta = viewModel::startLiveOta,
                                    onCancelOta = viewModel::cancelOta,
                                    updateState = state.updateState,
                                    onSwitchPhonBank = viewModel::switchPhonBank,
                                    onRebootPhonMaskromDfu = viewModel::rebootPhonMaskromDfu,
                                    onOpenDeviceLogs = {
                                        viewModel.loadPhonDiagnostics()
                                        showDiagnosticsSheet = true
                                    },
                                    onCheckUpdatesNow = { viewModel.checkForUpdates(manual = true) },
                                    onSelectUpdateInterval = viewModel::setUpdateCheckInterval,
                                    onOpenUpdateSheet = { showUpdateSheet = true },
                                )
                            }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }
            }
        }
    }

    if (showDevicePicker) {
        DevicePickerSheet(
            hardwareDevices = state.hardwareDevices,
            demoModels = if (BuildConfig.DEBUG) state.demoModels else emptyList(),
            activeDeviceId = state.activeDevice?.id,
            connectionPhase = state.connectionPhase,
            isScanning = state.isScanning,
            hasBluetoothPermissions = hasBtPermissions,
            autoReconnectLastDevice = state.autoReconnectLastDevice,
            onToggleAutoReconnect = viewModel::setAutoReconnectLastDevice,
            onRequestPermissions = {
                permissionLauncher.launch(
                    BluetoothPermissionHelper.requiredPermissions().toTypedArray()
                )
            },
            onScanClicked = viewModel::scanDevices,
            onSelectDevice = viewModel::connectDevice,
            onDisconnect = viewModel::disconnect,
            onDismiss = { showDevicePicker = false },
        )
    }

    if (showUpdateSheet && state.updateState.hasAnyUpdate) {
        UpdateAvailableSheet(
            updateState = state.updateState,
            telemetry = state.telemetry,
            otaState = state.otaState,
            onInstall = viewModel::installSelectedUpdates,
            onDismiss = { showUpdateSheet = false },
            onSkipVersion = viewModel::skipCurrentUpdateVersion,
        )
    }

    if (showDiagnosticsSheet) {
        PhonDiagnosticsSheet(
            diagnostics = state.diagnosticsState,
            onRefresh = viewModel::loadPhonDiagnostics,
            onDismiss = { showDiagnosticsSheet = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeConnectCard(
    phase: ConnectionPhase,
    demoModels: List<DiscoveredDevice>,
    onOpenHardwarePicker: () -> Unit,
    onCancelConnect: () -> Unit,
    onSelectDemoModel: (DiscoveredDevice) -> Unit,
    onBrowseAllModels: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(modifier = Modifier.padding(24.dp)) {
            Text(
                text = "Connect your headphones or earbuds",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Customize noise cancellation, sound equalizer, touch controls, and dual-device connection across Haylou headphones and earbuds",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onOpenHardwarePicker,
                    enabled = phase != ConnectionPhase.Connecting,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(
                        imageVector = OpenHaylouIcons.BluetoothLink,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (phase == ConnectionPhase.Connecting) "Connecting..." else "Connect",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (phase == ConnectionPhase.Connecting) {
                    FilledTonalButton(
                        onClick = onCancelConnect,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else if (BuildConfig.DEBUG && demoModels.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = onBrowseAllModels,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(
                            text = "Try demo",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            if (BuildConfig.DEBUG && demoModels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = "Quick demo preview",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    demoModels.forEach { demo ->
                        AssistChip(
                            onClick = { onSelectDemoModel(demo) },
                            label = { Text(demo.name) },
                            leadingIcon = {
                                Icon(
                                    imageVector = demo.formFactor.heroIcon(),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            shape = CircleShape,
                        )
                    }
                }
            }
        }
    }
}

private fun OpenHaylouTab.icon(): ImageVector = when (this) {
    OpenHaylouTab.Control -> OpenHaylouIcons.Headphones
    OpenHaylouTab.Sound -> OpenHaylouIcons.Equalizer
    OpenHaylouTab.Connect -> OpenHaylouIcons.TouchPad
    OpenHaylouTab.Firmware -> OpenHaylouIcons.FirmwareUpdate
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
    }.getOrNull()
}

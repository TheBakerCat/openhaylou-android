/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import org.openhaylou.android.core.GitHubReleaseUpdater
import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.core.OpenHaylouOtaLog
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.DeviceFormFactor
import org.openhaylou.android.domain.DiscoveredDevice
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.PhonBeaconInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Universal Haylou Bluetooth Classic RFCOMM + BLE Discovery + RCSP SPP Slot Priming manager.
 *
 * Concurrency & lifecycle guarantees:
 * 1. Monotonic `activeGeneration` isolates socket readers, writers, and delayed disconnect
 *    notifications so tearing down an old socket can never clobber a new connection attempt.
 * 2. Every blocking `BluetoothSocket.connect()` runs under `connectSocketBounded(...)`, closing
 *    the socket immediately on timeout or user cancellation so `Connecting...` never hangs.
 * 3. Tries insecure RFCOMM (`0000fd3d-...`), SDP refresh + encrypted RFCOMM fallback, and
 *    model fallback UUID (`df21fe2c-...` on T021 / recreated insecure socket on S40), followed
 *    by the verified 1500 ms post-open staging settle before returning `Result.success`.
 * 4. Includes custom-named bonded `AUDIO_VIDEO` headphones/earbuds and refreshes SDP UUIDs via
 *    `ACTION_UUID` so user-renamed headphones are always discoverable.
 */
class BluetoothTransportManager(
    private val appContext: Context,
    private val coreEngine: OpenHaylouCoreEngine,
) {
    companion object {
        const val MANUFACTURER_ID_HAYLOU = 0x534C
        const val MANUFACTURER_ID_PHON = 0x464F
        const val CONNECTION_CANCELLED_MESSAGE = "Connection cancelled"

        val UUID_HAYLOU_CONTROL: UUID = UUID.fromString("0000fd3d-0000-1000-8000-00805f9b34fb")
        val UUID_T021_FALLBACK: UUID = UUID.fromString("df21fe2c-2515-4fdb-8886-f12c4d67927c")
        val UUID_JIELI_RCSP_SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        val UUID_PHON_SERVICE: UUID = UUID.fromString("50484F4E-5334-3000-0001-000000000000")
        val UUID_PHON_COMMAND: UUID = UUID.fromString("50484F4E-5334-3000-0002-000000000000")
        val UUID_PHON_TELEMETRY: UUID = UUID.fromString("50484F4E-5334-3000-0003-000000000000")
        val UUID_PHON_OTA: UUID = UUID.fromString("50484F4E-5334-3000-0004-000000000000")
        val UUID_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val PRIMARY_CONNECT_TIMEOUT_MS = 5_500L
        private const val FALLBACK_CONNECT_TIMEOUT_MS = 5_000L
        private const val SDP_SETTLE_DELAY_MS = 500L
        private const val POST_CONNECT_STAGE_DELAY_MS = 1_500L
        private const val HAYLOU_DEFAULT_RFCOMM_CHANNEL = 10
        private const val RCSP_PRIME_CONNECT_TIMEOUT_MS = 4_000L
        private const val RCSP_OTA_CONNECT_TIMEOUT_MS = 10_000L
        private const val RCSP_PRIME_HOLD_MS = 150L
        private const val RCSP_PRIME_SETTLE_MS = 1_200L
        private const val RCSP_POST_OPEN_SETTLE_MS = 120L
        private const val RCSP_RESET_SEPARATION_MS = 85L

        internal fun isLeAudioMediaEndpointName(rawName: String?): Boolean {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            return trimmed.contains("Phon-S40 LE", ignoreCase = true) ||
                trimmed.contains("Phon LE", ignoreCase = true) ||
                trimmed.endsWith(" LE", ignoreCase = true) ||
                trimmed.endsWith("-LE", ignoreCase = true) ||
                trimmed.endsWith("_LE", ignoreCase = true)
        }

        private val PHON_WORD_REGEX = Regex("(?i)\\bphon\\b")
        private val S40_TOKEN_REGEX = Regex("(?i)(^|[^a-z0-9])(phon[-_ ]?)?s40([^a-z0-9]|$)")

        internal fun isS40DeviceName(rawName: String?): Boolean {
            val trimmed = rawName?.trim().orEmpty()
            return trimmed.isNotEmpty() && S40_TOKEN_REGEX.containsMatchIn(trimmed)
        }

        internal fun isConfirmedS40PhonDevice(
            modelId: Int,
            rawName: String?,
            phonBeacon: PhonBeaconInfo?,
        ): Boolean {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                val slug = GitHubReleaseUpdater.resolvePhonOtaBoardSlug(modelId = null, modelName = trimmed)
                if (slug != null) {
                    return slug == "s40"
                }
            }
            if (phonBeacon != null) {
                return if (phonBeacon.hasManufacturerBeacon) {
                    phonBeacon.modelId == GitHubReleaseUpdater.PHON_MODEL_ID_S40
                } else {
                    isS40DeviceName(trimmed)
                }
            }
            return isS40DeviceName(trimmed)
        }

        internal fun isPhonEndpointName(rawName: String?): Boolean {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            return trimmed.contains("Phon-S40", ignoreCase = true) ||
                PHON_WORD_REGEX.containsMatchIn(trimmed)
        }

        internal suspend fun <S : Any> runBoundedSocketConnect(
            timeoutMs: Long,
            ioScope: CoroutineScope,
            isCancelled: () -> Boolean,
            hasConnectPermission: () -> Boolean,
            setConnecting: (S) -> Unit,
            clearConnecting: (S) -> Unit,
            createSocket: () -> S,
            connectSocket: (S) -> Unit,
            isSocketConnected: (S) -> Boolean,
            closeSocket: (S) -> Unit,
        ): S? {
            if (isCancelled()) return null
            if (!hasConnectPermission()) {
                throw SecurityException("Bluetooth permission is needed to connect")
            }
            val socket = try {
                createSocket()
            } catch (se: SecurityException) {
                throw se
            } catch (_: Throwable) {
                return null
            }
            setConnecting(socket)
            var connected = false
            val securityError = java.util.concurrent.atomic.AtomicReference<SecurityException?>(null)
            try {
                val connectTask = ioScope.async(Dispatchers.IO) {
                    try {
                        connectSocket(socket)
                        isSocketConnected(socket)
                    } catch (se: SecurityException) {
                        securityError.set(se)
                        false
                    } catch (_: Throwable) {
                        false
                    }
                }
                connected = withTimeoutOrNull(timeoutMs) {
                    connectTask.await()
                } == true
                securityError.get()?.let { throw it }
                return if (connected && !isCancelled()) socket else null
            } catch (ce: CancellationException) {
                connected = false
                throw ce
            } finally {
                clearConnecting(socket)
                if (!connected || isCancelled() || securityError.get() != null) {
                    runCatching { closeSocket(socket) }
                }
            }
        }
    }

    sealed interface LinkEvent {
        data class ControlDisconnected(val unexpected: Boolean) : LinkEvent
        data class AclConnected(val deviceId: String) : LinkEvent
        data object BondedDevicesRefreshed : LinkEvent
        data object AdapterOff : LinkEvent
        data object AdapterOn : LinkEvent
        data class Error(val message: String) : LinkEvent
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val activeGeneration = AtomicLong(0L)

    private val bluetoothManager: BluetoothManager? =
        runCatching { appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager }.getOrNull()
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val deviceHandleMap = ConcurrentHashMap<String, BluetoothDevice>()
    private val sdpRequestedIds = ConcurrentHashMap.newKeySet<String>()
    private val knownPhonIds = ConcurrentHashMap.newKeySet<String>()

    private val _hardwareDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val hardwareDevices: StateFlow<List<DiscoveredDevice>> = _hardwareDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _linkEvents = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 16)
    val linkEvents: SharedFlow<LinkEvent> = _linkEvents.asSharedFlow()

    @Volatile
    private var connectingSocket: BluetoothSocket? = null
    @Volatile
    private var controlSocket: BluetoothSocket? = null
    @Volatile
    private var rcspSocket: BluetoothSocket? = null
    @Volatile
    private var retainedDeviceId: String? = null
    @Volatile
    private var explicitDisconnectRequested: Boolean = false

    private var scanTimeoutJob: Job? = null
    private var controlReaderJob: Job? = null
    private var controlWriterJob: Job? = null
    private var controlTxChannel: Channel<ByteArray>? = null

    private var rcspReaderJob: Job? = null
    private var rcspWriterJob: Job? = null
    private var rcspTxChannel: Channel<ByteArray>? = null

    enum class PassiveWakeResult {
        Ready,
        TransientFailure,
        Unavailable,
    }

    @Volatile
    private var phonGatt: BluetoothGatt? = null
    @Volatile
    private var passiveWatchGatt: BluetoothGatt? = null
    @Volatile
    private var passiveWatchConnected: Boolean = false
    @Volatile
    private var passiveWakeTargetId: String? = null
    @Volatile
    private var passiveWakeDeferred: CompletableDeferred<PassiveWakeResult>? = null
    @Volatile
    private var phonCmdChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var phonOtaChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var phonMaxWriteLimit: Int = 180
    private val gattOpSemaphore = java.util.concurrent.Semaphore(1, true)
    private class PendingGattBool {
        val latch = java.util.concurrent.CountDownLatch(1)
        @Volatile var ok: Boolean = false
    }
    @Volatile
    private var pendingGattWriteOp: PendingGattBool? = null
    @Volatile
    private var pendingGattReadOp: PendingGattBool? = null
    @Volatile
    private var pendingGattCccdDeferred: CompletableDeferred<Boolean>? = null
    @Volatile
    private var pendingPhonReadyDeferred: CompletableDeferred<Result<Int>>? = null

    private val adapterAvailable = java.util.concurrent.atomic.AtomicBoolean(adapter?.isEnabled == true)
    private var aclReceiverRegistered = false
    private var adapterStateReceiverRegistered = false
    @Volatile
    private var a2dpProxy: BluetoothProfile? = null
    @Volatile
    private var headsetProxy: BluetoothProfile? = null
    private var a2dpProxyRequested = false
    private var headsetProxyRequested = false

    private val profileProxyListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy
                BluetoothProfile.HEADSET -> headsetProxy = proxy
            }
            _linkEvents.tryEmit(LinkEvent.BondedDevicesRefreshed)
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = null
                    a2dpProxyRequested = false
                }
                BluetoothProfile.HEADSET -> {
                    headsetProxy = null
                    headsetProxyRequested = false
                }
            }
        }
    }

    private fun ensureClassicProfileProxiesRegistered() {
        val btAdapter = adapter ?: return
        if (!btAdapter.isEnabled || !BluetoothPermissionHelper.hasConnectPermission(appContext)) return
        if (!a2dpProxyRequested && a2dpProxy == null) {
            a2dpProxyRequested = runCatching {
                btAdapter.getProfileProxy(appContext, profileProxyListener, BluetoothProfile.A2DP)
            }.getOrDefault(false)
        }
        if (!headsetProxyRequested && headsetProxy == null) {
            headsetProxyRequested = runCatching {
                btAdapter.getProfileProxy(appContext, profileProxyListener, BluetoothProfile.HEADSET)
            }.getOrDefault(false)
        }
    }

    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> handleBluetoothAdapterOff()
                BluetoothAdapter.STATE_ON -> handleBluetoothAdapterOn()
            }
        }
    }

    init {
        ensureAdapterStateReceiverRegistered()
    }

    private val aclBroadcastReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device: BluetoothDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return

            when (action) {
                BluetoothDevice.ACTION_FOUND -> {
                    if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return
                    val name = runCatching { device.name }.getOrNull().orEmpty()
                    val pid = coreEngine.inferPidFromName(name)
                    if (pid != null) {
                        val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                        registerHardwareDevice(device, name, pid, rssi = null, isBonded = bonded, isConfirmedHaylou = true)
                    }
                }
                BluetoothDevice.ACTION_UUID -> {
                    refreshBondedDevices()
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val activeId = retainedDeviceId ?: return
                    val genSnapshot = activeGeneration.get()
                    if (deviceHandleMap[activeId] == device && !explicitDisconnectRequested && controlSocket != null) {
                        handleStreamDrop(genSnapshot)
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val deviceId = opaqueIdFor(device)
                    if (!deviceHandleMap.containsKey(deviceId) &&
                        BluetoothPermissionHelper.hasConnectPermission(appContext) &&
                        runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                    ) {
                        refreshBondedDevices()
                    }
                    if (!explicitDisconnectRequested && controlSocket == null && connectingSocket == null) {
                        _linkEvents.tryEmit(LinkEvent.AclConnected(deviceId))
                    }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        val deviceId = opaqueIdFor(device)
                        if (!deviceHandleMap.containsKey(deviceId) &&
                            BluetoothPermissionHelper.hasConnectPermission(appContext) &&
                            runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                        ) {
                            refreshBondedDevices()
                        }
                        if (!explicitDisconnectRequested && controlSocket == null && connectingSocket == null) {
                            _linkEvents.tryEmit(LinkEvent.AclConnected(deviceId))
                        }
                    }
                }
            }
        }
    }

    private val leScanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val device = result.device ?: return
            val localName = record.deviceName
                ?: if (BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                    runCatching { device.name }.getOrNull()
                } else null
            val bonded = if (BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
            } else false

            val phonMfg = record.getManufacturerSpecificData(MANUFACTURER_ID_PHON)
            val svcUuids = record.serviceUuids?.map { it.uuid.toString() }.orEmpty()
            val phonBeacon = coreEngine.parsePhonAdvertisement(phonMfg, svcUuids, localName)
            if (phonBeacon != null) {
                val isConfirmedS40 = isConfirmedS40PhonDevice(
                    modelId = phonBeacon.modelId,
                    rawName = localName,
                    phonBeacon = phonBeacon,
                )
                val resolvedName = localName?.takeIf { it.isNotBlank() }
                    ?: if (isConfirmedS40) "Haylou S40 (Phon)" else "Phon Device"
                registerHardwareDevice(
                    device = device,
                    rawName = resolvedName,
                    pid = if (isConfirmedS40) 0x22 else 0,
                    rssi = result.rssi,
                    isBonded = bonded,
                    isConfirmedHaylou = true,
                    firmwareFlavor = FirmwareFlavor.Phon,
                    modelId = phonBeacon.modelId,
                    phonBeacon = phonBeacon,
                )
                if (phonBeacon.isConnectableReady && passiveWakeTargetId == opaqueIdFor(device)) {
                    passiveWakeDeferred?.complete(PassiveWakeResult.Ready)
                }
                return
            }

            val mfgBytes = record.getManufacturerSpecificData(MANUFACTURER_ID_HAYLOU)
            val pid = coreEngine.parseBleAdvertisementPid(mfgBytes, localName) ?: return
            knownPhonIds.remove(opaqueIdFor(device))

            registerHardwareDevice(
                device = device,
                rawName = localName ?: coreEngine.capabilitiesForPid(pid).marketingName,
                pid = pid,
                rssi = result.rssi,
                isBonded = bonded,
                isConfirmedHaylou = true,
                exactPidKnown = true,
            )
        }
    }

    private fun ensureAdapterStateReceiverRegistered() {
        if (adapterStateReceiverRegistered) return
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(adapterStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(adapterStateReceiver, filter)
            }
            adapterStateReceiverRegistered = true
        }
    }

    private fun handleBluetoothAdapterOff() {
        adapterAvailable.set(false)
        runCatching { coreEngine.setAdapterAvailable(false) }
        activeGeneration.incrementAndGet()
        stopDiscoveryScan()
        runCatching { connectingSocket?.close() }
        connectingSocket = null
        closeRcspOtaStream()
        cancelPassivePhonWatch(disconnectGatt = false)
        closePhonGatt()
        tearDownControlStreamsOnly()
        _linkEvents.tryEmit(LinkEvent.AdapterOff)
    }

    private fun handleBluetoothAdapterOn() {
        adapterAvailable.set(true)
        runCatching { coreEngine.setAdapterAvailable(true) }
        refreshBondedDevices()
        startPhonBleScan(5_000L)
        _linkEvents.tryEmit(LinkEvent.AdapterOn)
    }

    fun isAdapterEnabled(): Boolean = adapterAvailable.get() && (adapter?.isEnabled != false)

    fun ensureAclReceiverRegistered() {
        ensureAdapterStateReceiverRegistered()
        ensureClassicProfileProxiesRegistered()
        if (aclReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(aclBroadcastReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(aclBroadcastReceiver, filter)
            }
            aclReceiverRegistered = true
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedDevices() {
        ensureAclReceiverRegistered()
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return
        val btAdapter = adapter ?: return
        if (!btAdapter.isEnabled) {
            adapterAvailable.set(false)
            return
        }
        adapterAvailable.set(true)
        val bondedSet = runCatching { btAdapter.bondedDevices }.getOrNull().orEmpty()
        for (device in bondedSet) {
            val opaqueId = opaqueIdFor(device)
            val name = runCatching { device.name }.getOrNull().orEmpty()
            val matchedByNamePid = coreEngine.inferPidFromName(name)
            val cachedUuids = runCatching { device.uuids?.map { it.uuid }.orEmpty() }.getOrDefault(emptyList())
            val hasHaylouUuid = UUID_HAYLOU_CONTROL in cachedUuids || UUID_T021_FALLBACK in cachedUuids
            val btClass = runCatching { device.bluetoothClass }.getOrNull()
            val isAudioMajor = btClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
            val devClass = btClass?.deviceClass ?: 0
            val isHeadsetClass = isAudioMajor && (
                devClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES ||
                    devClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET ||
                    devClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE ||
                    devClass == BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO ||
                    devClass == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO ||
                    devClass == BluetoothClass.Device.Major.AUDIO_VIDEO
                )

            val isKnownPhon = knownPhonIds.contains(opaqueId) ||
                isPhonEndpointName(name) ||
                isLeAudioMediaEndpointName(name)
            if (isKnownPhon) {
                continue
            }
            if (isAudioMajor && cachedUuids.isEmpty() && sdpRequestedIds.add(opaqueId)) {
                runCatching { device.fetchUuidsWithSdp() }
            }

            val existing = _hardwareDevices.value.firstOrNull { it.id == opaqueId }
            val confirmedHaylou = matchedByNamePid != null || hasHaylouUuid || name.contains("Haylou", ignoreCase = true)
            val resolvedPid = when {
                matchedByNamePid != null -> matchedByNamePid
                existing != null && existing.firmwareFlavor == FirmwareFlavor.StockHaylou -> existing.pid
                UUID_T021_FALLBACK in cachedUuids -> 0x25
                hasHaylouUuid -> 0x22
                isAudioMajor && name.contains("Haylou", ignoreCase = true) -> 0x22
                else -> null
            } ?: continue

            registerHardwareDevice(
                device = device,
                rawName = name.ifBlank { coreEngine.capabilitiesForPid(resolvedPid).marketingName },
                pid = resolvedPid,
                rssi = if (confirmedHaylou) 0 else -90,
                isBonded = true,
                isConfirmedHaylou = confirmedHaylou,
                firmwareFlavor = FirmwareFlavor.StockHaylou,
                exactPidKnown = matchedByNamePid != null,
            )
        }

        val gattConnected = runCatching { bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty()
        for (device in gattConnected) {
            val gattName = runCatching { device.name }.getOrNull().orEmpty()
            val id = opaqueIdFor(device)
            val existing = _hardwareDevices.value.firstOrNull { it.id == id }
            // Never register LE Audio Unicast media endpoints ("Phon-S40 LE") as Phon GATT control endpoints
            // unless we actually observed a Phon beacon/service UUID on that address.
            val isConfirmedPhonControl = (existing?.firmwareFlavor == FirmwareFlavor.Phon && existing.phonBeacon != null) ||
                (isPhonEndpointName(gattName) && !isLeAudioMediaEndpointName(gattName))
            if (isConfirmedPhonControl) {
                val resolvedModelId = existing?.modelId
                    ?: if (isS40DeviceName(gattName)) GitHubReleaseUpdater.PHON_MODEL_ID_S40 else 0
                val resolvedBeacon = existing?.phonBeacon ?: PhonBeaconInfo(
                    modelId = resolvedModelId,
                    hasManufacturerBeacon = false,
                    isConnectableReady = true,
                )
                val isConfirmedS40 = isConfirmedS40PhonDevice(
                    modelId = resolvedModelId,
                    rawName = gattName.ifBlank { existing?.name },
                    phonBeacon = resolvedBeacon,
                )
                registerHardwareDevice(
                    device = device,
                    rawName = gattName.ifBlank {
                        existing?.name?.takeIf { it.isNotBlank() }
                            ?: if (isConfirmedS40) "Haylou S40 (Phon)" else "Phon Device"
                    },
                    pid = existing?.pid ?: if (isConfirmedS40) 0x22 else 0,
                    rssi = 0,
                    isBonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false),
                    isConfirmedHaylou = true,
                    firmwareFlavor = FirmwareFlavor.Phon,
                    modelId = resolvedModelId,
                    phonBeacon = resolvedBeacon,
                )
            }
        }
        if (_hardwareDevices.value.none { it.firmwareFlavor == FirmwareFlavor.Phon } && !_isScanning.value) {
            startPhonBleScan(4_000L)
        }
        _linkEvents.tryEmit(LinkEvent.BondedDevicesRefreshed)
    }

    private fun buildBleScanFilters(phonOnly: Boolean): List<ScanFilter> = buildList {
        add(ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID_PHON_SERVICE)).build())
        add(ScanFilter.Builder().setManufacturerData(MANUFACTURER_ID_PHON, ByteArray(0)).build())
        if (!phonOnly) {
            add(ScanFilter.Builder().setManufacturerData(MANUFACTURER_ID_HAYLOU, ByteArray(0)).build())
        }
    }

    @SuppressLint("MissingPermission")
    fun startPhonBleScan(durationMs: Long = 5_000L) {
        if (!BluetoothPermissionHelper.hasScanPermission(appContext)) return
        val btAdapter = adapter ?: return
        if (!btAdapter.isEnabled) return
        val scanner = btAdapter.bluetoothLeScanner ?: return
        stopDiscoveryScan()
        _isScanning.value = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters = buildBleScanFilters(phonOnly = true)
        runCatching { scanner.startScan(filters, settings, leScanCallback) }
        scanTimeoutJob = scope.launch {
            delay(durationMs)
            stopDiscoveryScan()
        }
    }

    @SuppressLint("MissingPermission")
    fun startDiscoveryScan() {
        refreshBondedDevices()
        if (!BluetoothPermissionHelper.hasScanPermission(appContext)) return
        val btAdapter = adapter ?: return
        if (!btAdapter.isEnabled) return

        stopDiscoveryScan()
        _isScanning.value = true

        val scanner = btAdapter.bluetoothLeScanner
        if (scanner != null) {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            val filters = buildBleScanFilters(phonOnly = false)
            runCatching { scanner.startScan(filters, settings, leScanCallback) }
        }
        if (_hardwareDevices.value.none { it.isBonded }) {
            runCatching { btAdapter.startDiscovery() }
        }

        scanTimeoutJob = scope.launch {
            delay(8_000L)
            stopDiscoveryScan()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDiscoveryScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        val wasScanning = _isScanning.value
        _isScanning.value = false
        if (!BluetoothPermissionHelper.hasScanPermission(appContext)) return
        val btAdapter = adapter ?: return
        if (wasScanning) {
            runCatching { btAdapter.bluetoothLeScanner?.stopScan(leScanCallback) }
        }
        runCatching { if (btAdapter.isDiscovering) btAdapter.cancelDiscovery() }
    }

    @SuppressLint("MissingPermission")
    suspend fun connectControlRfcomm(
        deviceId: String,
        capabilities: DeviceCapabilities,
        onInboundBytes: (ByteArray) -> Unit,
    ): Result<Unit> = connectMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                return@withContext Result.failure(SecurityException("Bluetooth permission is needed to connect"))
            }
            val btAdapter = adapter
            if (!isAdapterEnabled() || (btAdapter != null && !btAdapter.isEnabled)) {
                return@withContext Result.failure(IOException("Turn on Bluetooth to connect to your headphones"))
            }
            val device = deviceHandleMap[deviceId]
                ?: return@withContext Result.failure(IllegalArgumentException("Device is no longer available"))

            val gen = activeGeneration.incrementAndGet()
            stopDiscoveryScan()
            tearDownControlStreamsOnly()
            explicitDisconnectRequested = false
            retainedDeviceId = deviceId

            val primaryUuid = runCatching { UUID.fromString(capabilities.primaryRfcommUuid) }
                .getOrDefault(UUID_HAYLOU_CONTROL)
            val fallbackUuid = runCatching { UUID.fromString(capabilities.fallbackRfcommUuid) }
                .getOrDefault(primaryUuid)

            var connectedSocket: BluetoothSocket? = try {
                // Attempt 1: Verified standard insecure RFCOMM channel (e.g., JL_SPP 0xFD3D)
                var candidate = connectSocketBounded(PRIMARY_CONNECT_TIMEOUT_MS, gen) {
                    device.createInsecureRfcommSocketToServiceRecord(primaryUuid)
                }

                // Attempt 2: Refresh SDP service records, then try encrypted RFCOMM socket for strict bonded stacks
                if (candidate == null && !isCancelled(gen)) {
                    if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                        throw SecurityException("Bluetooth permission is needed to connect")
                    }
                    runCatching { device.fetchUuidsWithSdp() }
                    delayOrAbort(SDP_SETTLE_DELAY_MS, gen)
                    if (!isCancelled(gen)) {
                        candidate = connectSocketBounded(FALLBACK_CONNECT_TIMEOUT_MS, gen) {
                            device.createRfcommSocketToServiceRecord(primaryUuid)
                        }
                    }
                }

                // Attempt 3: Model fallback UUID or direct RFCOMM channel 10 bypass when SDP misses UUID16 0xFD3D
                if (candidate == null && !isCancelled(gen)) {
                    if (fallbackUuid != primaryUuid) {
                        candidate = connectSocketBounded(FALLBACK_CONNECT_TIMEOUT_MS, gen) {
                            device.createInsecureRfcommSocketToServiceRecord(fallbackUuid)
                        }
                    } else if (primaryUuid == UUID_HAYLOU_CONTROL) {
                        candidate = connectSocketBounded(FALLBACK_CONNECT_TIMEOUT_MS, gen) {
                            createDirectChannelSocket(device, HAYLOU_DEFAULT_RFCOMM_CHANNEL)
                                ?: device.createInsecureRfcommSocketToServiceRecord(fallbackUuid)
                        }
                    }
                }
                candidate
            } catch (_: SecurityException) {
                return@withContext Result.failure(SecurityException("Bluetooth permission is needed to connect"))
            }

            if (isCancelled(gen)) {
                runCatching { connectedSocket?.close() }
                return@withContext Result.failure(IOException(CONNECTION_CANCELLED_MESSAGE))
            }

            val socket = connectedSocket ?: return@withContext Result.failure(
                IOException(
                    "Couldn't connect. Make sure your headphones are on and close any other headphone or update app running in the background"
                )
            )

            controlSocket = socket
            val txChannel = Channel<ByteArray>(Channel.UNLIMITED)
            controlTxChannel = txChannel

            controlWriterJob = scope.launch {
                val out = runCatching { socket.outputStream }.getOrNull() ?: run {
                    handleStreamDrop(gen)
                    return@launch
                }
                for (packet in txChannel) {
                    try {
                        out.write(packet)
                        out.flush()
                    } catch (_: IOException) {
                        handleStreamDrop(gen)
                        break
                    }
                }
            }

            controlReaderJob = scope.launch {
                val input = runCatching { socket.inputStream }.getOrNull() ?: run {
                    handleStreamDrop(gen)
                    return@launch
                }
                val buffer = ByteArray(1024)
                while (isActive && activeGeneration.get() == gen) {
                    val readCount = try {
                        input.read(buffer)
                    } catch (_: IOException) {
                        handleStreamDrop(gen)
                        break
                    }
                    if (readCount <= 0) {
                        handleStreamDrop(gen)
                        break
                    }
                    if (activeGeneration.get() == gen) {
                        onInboundBytes(buffer.copyOfRange(0, readCount))
                    }
                }
            }

            // Mandatory 1500 ms post-open staging settle before sending initial control queries
            delayOrAbort(POST_CONNECT_STAGE_DELAY_MS, gen)
            if (isCancelled(gen) || controlSocket !== socket || !socket.isConnected) {
                if (activeGeneration.get() == gen) {
                    tearDownControlStreamsOnly()
                }
                return@withContext Result.failure(
                    IOException(
                        if (explicitDisconnectRequested) {
                            CONNECTION_CANCELLED_MESSAGE
                        } else {
                            "Connection closed by headphones, please try again"
                        }
                    )
                )
            }

            Result.success(Unit)
        }
    }

    fun writeControlBytes(bytes: ByteArray): Boolean {
        // Keep FD3D open and 100% silent whenever RCSP OTA SPP (00001101) is active
        if (rcspSocket != null) return false
        val ch = controlTxChannel ?: return false
        return ch.trySend(bytes).isSuccess
    }

    @SuppressLint("MissingPermission")
    suspend fun primeAndConnectRcspOtaSpp(
        deviceId: String,
        onRcspInboundBytes: (ByteArray) -> Unit,
        onRcspDisconnected: () -> Unit = {},
    ): Result<Unit> = connectMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                return@withContext Result.failure(SecurityException("Bluetooth permission is needed to update"))
            }
            val device = deviceHandleMap[deviceId]
                ?: return@withContext Result.failure(IllegalArgumentException("Device is no longer available"))

            val gen = activeGeneration.get()
            closeRcspOtaStream()
            OpenHaylouOtaLog.info("spp_prime_start")

            // Prime SPP slot (connect -> 150 ms hold -> close -> 400 ms settle) using secure socket first,
            // matching ConnectionSppThread.java and verified hardware priming behavior.
            var otaMode = "secure"
            val otaSocket = try {
                var primeMode = "secure"
                val primeSocket = connectSocketBounded(RCSP_PRIME_CONNECT_TIMEOUT_MS, gen) {
                    device.createRfcommSocketToServiceRecord(UUID_JIELI_RCSP_SPP)
                } ?: run {
                    primeMode = "insecure"
                    connectSocketBounded(RCSP_PRIME_CONNECT_TIMEOUT_MS, gen) {
                        device.createInsecureRfcommSocketToServiceRecord(UUID_JIELI_RCSP_SPP)
                    }
                }
                if (primeSocket != null) {
                    OpenHaylouOtaLog.info("spp_prime_connected mode=$primeMode hold_ms=$RCSP_PRIME_HOLD_MS")
                    try {
                        delayOrAbort(RCSP_PRIME_HOLD_MS, gen)
                    } finally {
                        runCatching { primeSocket.close() }
                        OpenHaylouOtaLog.info("spp_prime_closed settle_ms=$RCSP_PRIME_SETTLE_MS")
                    }
                } else {
                    OpenHaylouOtaLog.warn("spp_prime_skipped reason=connect_failed")
                }
                delayOrAbort(RCSP_PRIME_SETTLE_MS, gen)
                if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                    throw SecurityException("Bluetooth permission is needed to update")
                }

                OpenHaylouOtaLog.info("spp_ota_connect_start")
                connectSocketBounded(RCSP_OTA_CONNECT_TIMEOUT_MS, gen) {
                    device.createRfcommSocketToServiceRecord(UUID_JIELI_RCSP_SPP)
                } ?: run {
                    otaMode = "insecure"
                    connectSocketBounded(RCSP_OTA_CONNECT_TIMEOUT_MS, gen) {
                        device.createInsecureRfcommSocketToServiceRecord(UUID_JIELI_RCSP_SPP)
                    }
                }
            } catch (_: SecurityException) {
                return@withContext Result.failure(SecurityException("Bluetooth permission is needed to update"))
            } ?: run {
                OpenHaylouOtaLog.warn("spp_ota_connect_failed")
                return@withContext Result.failure(
                    IOException("Couldn't open update connection to headphones")
                )
            }
            val maxTx = runCatching { otaSocket.maxTransmitPacketSize }.getOrDefault(-1)
            val maxRx = runCatching { otaSocket.maxReceivePacketSize }.getOrDefault(-1)
            OpenHaylouOtaLog.info("spp_ota_connected mode=$otaMode max_tx=$maxTx max_rx=$maxRx")

            val input = runCatching { otaSocket.inputStream }.getOrElse {
                runCatching { otaSocket.close() }
                return@withContext Result.failure(IOException("Couldn't open update stream from headphones"))
            }
            val out = runCatching { otaSocket.outputStream }.getOrElse {
                runCatching { otaSocket.close() }
                return@withContext Result.failure(IOException("Couldn't open update stream to headphones"))
            }

            rcspSocket = otaSocket
            val tx = Channel<ByteArray>(Channel.UNLIMITED)
            rcspTxChannel = tx

            // Start reader BEFORE any outbound frame is sent so no early auth response byte can race
            rcspReaderJob = scope.launch {
                val buf = ByteArray(1024)
                while (isActive && rcspSocket === otaSocket) {
                    val n = try {
                        input.read(buf)
                    } catch (_: IOException) {
                        if (rcspSocket === otaSocket) {
                            OpenHaylouOtaLog.warn("spp_ota_rx_closed reason=io_exception")
                            onRcspDisconnected()
                        }
                        break
                    }
                    if (n <= 0) {
                        if (rcspSocket === otaSocket) {
                            OpenHaylouOtaLog.warn("spp_ota_rx_closed reason=eof")
                            onRcspDisconnected()
                        }
                        break
                    }
                    onRcspInboundBytes(buf.copyOfRange(0, n))
                }
            }

            rcspWriterJob = scope.launch {
                for (frame in tx) {
                    try {
                        out.write(frame)
                        out.flush()
                        // Enforce >= 85 ms gap after auth-reset frame so RFCOMM never coalesces reset + challenge
                        if (
                            frame.size == 10 &&
                            frame[0] == 0xFE.toByte() &&
                            frame[1] == 0xDC.toByte() &&
                            frame[2] == 0xBA.toByte() &&
                            frame[4] == 0x06.toByte()
                        ) {
                            OpenHaylouOtaLog.info("spp_ota_tx_reset sep_ms=$RCSP_RESET_SEPARATION_MS")
                            delay(RCSP_RESET_SEPARATION_MS)
                        }
                    } catch (_: IOException) {
                        if (rcspSocket === otaSocket) {
                            OpenHaylouOtaLog.warn("spp_ota_tx_closed reason=io_exception")
                            onRcspDisconnected()
                        }
                        break
                    }
                }
            }

            delayOrAbort(RCSP_POST_OPEN_SETTLE_MS, gen)
            if (rcspSocket !== otaSocket || !otaSocket.isConnected) {
                closeRcspOtaStream()
                return@withContext Result.failure(
                    IOException("Update connection closed immediately. Close other headphone apps and try again")
                )
            }

            Result.success(Unit)
        }
    }

    fun writeRcspBytes(bytes: ByteArray): Boolean {
        val ch = rcspTxChannel ?: return false
        return ch.trySend(bytes).isSuccess
    }

    private fun createDirectChannelSocket(device: BluetoothDevice, channel: Int): BluetoothSocket? {
        return runCatching {
            val method = device.javaClass.getMethod(
                "createInsecureRfcommSocket",
                Int::class.javaPrimitiveType,
            )
            method.invoke(device, channel) as? BluetoothSocket
        }.getOrNull() ?: runCatching {
            val method = device.javaClass.getMethod(
                "createRfcommSocket",
                Int::class.javaPrimitiveType,
            )
            method.invoke(device, channel) as? BluetoothSocket
        }.getOrNull()
    }

    fun closeRcspOtaStream() {
        rcspReaderJob?.cancel()
        rcspWriterJob?.cancel()
        rcspTxChannel?.close()
        rcspReaderJob = null
        rcspWriterJob = null
        rcspTxChannel = null
        runCatching { rcspSocket?.close() }
        rcspSocket = null
    }

    fun disconnectExplicitly() {
        explicitDisconnectRequested = true
        activeGeneration.incrementAndGet()
        retainedDeviceId = null
        runCatching { connectingSocket?.close() }
        connectingSocket = null
        closeRcspOtaStream()
        cancelPassivePhonWatch(disconnectGatt = true)
        closePhonGatt()
        tearDownControlStreamsOnly()
    }

    @SuppressLint("MissingPermission")
    fun isDeviceClassicConnected(deviceId: String): Boolean {
        if (!isAdapterEnabled() || !BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
        ensureClassicProfileProxiesRegistered()
        // 1. Official public Android SDK APIs (reliable on Android 12-16 OEM ROMs where hidden reflection fails)
        val a2dpHit = runCatching {
            a2dpProxy?.connectedDevices?.any { opaqueIdFor(it) == deviceId } == true
        }.getOrDefault(false)
        if (a2dpHit) return true
        val hfpHit = runCatching {
            headsetProxy?.connectedDevices?.any { opaqueIdFor(it) == deviceId } == true
        }.getOrDefault(false)
        if (hfpHit) return true
        val gattHit = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT)?.any { opaqueIdFor(it) == deviceId } == true
        }.getOrDefault(false)
        if (gattHit) return true
        // 2. Fallback hidden-API check when profile proxies are still binding
        val dev = deviceHandleMap[deviceId] ?: return false
        return runCatching {
            BluetoothDevice::class.java.getMethod("isConnected").invoke(dev) as? Boolean
        }.getOrNull() == true
    }

    @SuppressLint("MissingPermission")
    fun hasDeviceHandle(deviceId: String): Boolean {
        if (deviceHandleMap.containsKey(deviceId)) return true
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
        val btAdapter = adapter ?: return false
        val bonded = runCatching { btAdapter.bondedDevices }.getOrNull().orEmpty()
        for (dev in bonded) {
            if (opaqueIdFor(dev) == deviceId) {
                deviceHandleMap[deviceId] = dev
                return true
            }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    fun hasConnectedStockClassicDevice(): Boolean {
        if (!isAdapterEnabled() || !BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
        val stockEntries = _hardwareDevices.value.filter {
            it.firmwareFlavor == FirmwareFlavor.StockHaylou && it.isBonded && !it.isSimulated
        }
        for (entry in stockEntries) {
            if (isDeviceClassicConnected(entry.id)) return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    fun cancelPassivePhonWatch(disconnectGatt: Boolean = true) {
        passiveWatchConnected = false
        passiveWakeTargetId = null
        val def = passiveWakeDeferred
        passiveWakeDeferred = null
        def?.cancel()
        val pg = passiveWatchGatt
        passiveWatchGatt = null
        if (pg != null) {
            if (disconnectGatt) {
                runCatching { pg.disconnect() }
            }
            runCatching { pg.close() }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun awaitPassivePhonWake(deviceId: String): PassiveWakeResult = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
            return@withContext PassiveWakeResult.Unavailable
        }
        val btAdapter = adapter
        if (!isAdapterEnabled() || (btAdapter != null && !btAdapter.isEnabled)) {
            return@withContext PassiveWakeResult.Unavailable
        }
        val device = deviceHandleMap[deviceId] ?: run {
            if (hasDeviceHandle(deviceId)) deviceHandleMap[deviceId] else null
        } ?: return@withContext PassiveWakeResult.Unavailable

        cancelPassivePhonWatch(disconnectGatt = true)
        val wakeDeferred = CompletableDeferred<PassiveWakeResult>()
        passiveWatchConnected = false
        passiveWakeTargetId = deviceId
        passiveWakeDeferred = wakeDeferred

        val passiveCb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (passiveWatchGatt !== gatt) {
                    runCatching { gatt.close() }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    passiveWatchConnected = true
                    wakeDeferred.complete(PassiveWakeResult.Ready)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    passiveWatchConnected = false
                    passiveWatchGatt = null
                    runCatching { gatt.disconnect() }
                    runCatching { gatt.close() }
                    wakeDeferred.complete(PassiveWakeResult.TransientFailure)
                }
            }
        }

        val gatt = runCatching {
            device.connectGatt(appContext, true, passiveCb, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (gatt == null) {
            passiveWakeTargetId = null
            passiveWakeDeferred = null
            return@withContext PassiveWakeResult.TransientFailure
        }
        passiveWatchGatt = gatt
        startPhonBleScan(6_000L)

        try {
            wakeDeferred.await()
        } catch (ce: CancellationException) {
            cancelPassivePhonWatch(disconnectGatt = true)
            throw ce
        } finally {
            if (passiveWakeDeferred === wakeDeferred) {
                passiveWakeDeferred = null
                passiveWakeTargetId = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun connectPhonGatt(
        deviceId: String,
        onInboundBytes: (ByteArray) -> Unit,
        onDisconnected: () -> Unit,
        autoConnect: Boolean = false,
    ): Result<Int> = connectMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                return@withContext Result.failure(SecurityException("Bluetooth permission is needed to connect"))
            }
            val btAdapter = adapter
            if (!isAdapterEnabled() || (btAdapter != null && !btAdapter.isEnabled)) {
                return@withContext Result.failure(IOException("Turn on Bluetooth to connect to your headphones"))
            }
            val device = deviceHandleMap[deviceId]
                ?: return@withContext Result.failure(IllegalArgumentException("Device is no longer available"))

            val gen = activeGeneration.incrementAndGet()
            stopDiscoveryScan()
            tearDownControlStreamsOnly()
            closePhonGatt()
            explicitDisconnectRequested = false
            retainedDeviceId = deviceId

            val readyDeferred = CompletableDeferred<Result<Int>>()
            pendingPhonReadyDeferred = readyDeferred
            val discoveryStarted = java.util.concurrent.atomic.AtomicBoolean(false)
            val mtuFallbackJobRef = java.util.concurrent.atomic.AtomicReference<Job?>(null)
            val gattCallback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (activeGeneration.get() != gen) {
                        runCatching { gatt.close() }
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                        if (!runCatching { gatt.requestMtu(517) }.getOrDefault(false)) {
                            if (discoveryStarted.compareAndSet(false, true)) {
                                if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                                    readyDeferred.complete(Result.failure(IOException("Could not start service discovery")))
                                }
                            }
                        } else {
                            mtuFallbackJobRef.getAndSet(
                                scope.launch {
                                    delay(1_200L)
                                    if (activeGeneration.get() == gen &&
                                        !readyDeferred.isCompleted &&
                                        discoveryStarted.compareAndSet(false, true)
                                    ) {
                                        if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                                            readyDeferred.complete(Result.failure(IOException("Could not start service discovery")))
                                        }
                                    }
                                }
                            )?.cancel()
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                        mtuFallbackJobRef.getAndSet(null)?.cancel()
                        failPendingGattOperations()
                        if (!readyDeferred.isCompleted) {
                            readyDeferred.complete(Result.failure(IOException("Couldn't connect to Phon BLE device")))
                        } else {
                            onDisconnected()
                        }
                    }
                }

                override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                    if (activeGeneration.get() != gen) return
                    mtuFallbackJobRef.getAndSet(null)?.cancel()
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        phonMaxWriteLimit = maxOf(20, minOf(512, mtu - 3))
                    }
                    if (discoveryStarted.compareAndSet(false, true)) {
                        if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                            readyDeferred.complete(Result.failure(IOException("Could not start service discovery")))
                        }
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (activeGeneration.get() != gen) return
                    val svc = gatt.getService(UUID_PHON_SERVICE)
                    val cmd = svc?.getCharacteristic(UUID_PHON_COMMAND)
                    if (status != BluetoothGatt.GATT_SUCCESS || svc == null || cmd == null) {
                        readyDeferred.complete(Result.failure(IOException("Phon GATT service missing")))
                        return
                    }
                    phonCmdChar = cmd
                    phonOtaChar = svc.getCharacteristic(UUID_PHON_OTA)
                    val telem = svc.getCharacteristic(UUID_PHON_TELEMETRY)

                    scope.launch {
                        val c1 = runCatching { enableGattNotifications(gatt, cmd, gen) }.getOrDefault(false)
                        val c2 = if (c1 && telem != null) {
                            runCatching { enableGattNotifications(gatt, telem, gen) }.getOrDefault(false)
                        } else {
                            c1
                        }
                        if (c2) {
                            if (!readyDeferred.isCompleted) {
                                readyDeferred.complete(Result.success(phonMaxWriteLimit))
                            }
                        } else if (!readyDeferred.isCompleted) {
                            val err = if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                                SecurityException("Bluetooth permission is needed to connect")
                            } else {
                                IOException("Could not enable Phon notifications")
                            }
                            readyDeferred.complete(Result.failure(err))
                        }
                    }
                }

                override fun onDescriptorWrite(
                    gatt: BluetoothGatt,
                    descriptor: BluetoothGattDescriptor,
                    status: Int,
                ) {
                    if (activeGeneration.get() != gen) return
                    val def = pendingGattCccdDeferred
                    pendingGattCccdDeferred = null
                    def?.complete(status == BluetoothGatt.GATT_SUCCESS)
                }

                override fun onCharacteristicWrite(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    status: Int,
                ) {
                    if (activeGeneration.get() != gen) return
                    if (characteristic.uuid != UUID_PHON_COMMAND) return
                    val op = pendingGattWriteOp ?: return
                    pendingGattWriteOp = null
                    op.ok = (status == BluetoothGatt.GATT_SUCCESS)
                    op.latch.countDown()
                }

                override fun onCharacteristicChanged(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray,
                ) {
                    if (activeGeneration.get() == gen && value.isNotEmpty()) {
                        onInboundBytes(value)
                    }
                }

                @Suppress("DEPRECATION")
                @Deprecated("Deprecated in Java")
                override fun onCharacteristicChanged(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                ) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        val v = characteristic.value
                        if (activeGeneration.get() == gen && v != null && v.isNotEmpty()) {
                            onInboundBytes(v)
                        }
                    }
                }

                override fun onCharacteristicRead(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray,
                    status: Int,
                ) {
                    if (activeGeneration.get() == gen && status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) {
                        onInboundBytes(value)
                    }
                    pendingGattReadOp?.let { op ->
                        pendingGattReadOp = null
                        op.ok = (status == BluetoothGatt.GATT_SUCCESS)
                        op.latch.countDown()
                    }
                }

                @Suppress("DEPRECATION")
                @Deprecated("Deprecated in Java")
                override fun onCharacteristicRead(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    status: Int,
                ) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        if (status == BluetoothGatt.GATT_SUCCESS) {
                            val v = characteristic.value
                            if (activeGeneration.get() == gen && v != null && v.isNotEmpty()) {
                                onInboundBytes(v)
                            }
                        }
                        pendingGattReadOp?.let { op ->
                            pendingGattReadOp = null
                            op.ok = (status == BluetoothGatt.GATT_SUCCESS)
                            op.latch.countDown()
                        }
                    }
                }
            }

            // Only retain passiveWatchGatt across connectGatt() when its LE ACL is already connected;
            // if passiveWatchGatt is still pending (autoConnect=true accept list), close it FIRST so OEM
            // Fluoride/GD stacks never hit GATT_ERROR (133) on concurrent autoConnect + direct connectGatt.
            val handoffLivePassiveAcl = passiveWatchConnected && passiveWakeTargetId == deviceId
            if (!handoffLivePassiveAcl) {
                cancelPassivePhonWatch(disconnectGatt = true)
            }

            val gatt = runCatching {
                device.connectGatt(appContext, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }.getOrNull() ?: run {
                cancelPassivePhonWatch(disconnectGatt = true)
                return@withContext Result.failure(IOException("Could not open BLE GATT connection"))
            }
            phonGatt = gatt
            if (handoffLivePassiveAcl) {
                cancelPassivePhonWatch(disconnectGatt = false)
            }

            val waitMs = if (autoConnect) 15_000L else 10_000L
            val outcome = withTimeoutOrNull(waitMs) { readyDeferred.await() }
                ?: Result.failure(IOException("Timed out connecting to Phon headset"))
            mtuFallbackJobRef.getAndSet(null)?.cancel()
            if (pendingPhonReadyDeferred === readyDeferred) {
                pendingPhonReadyDeferred = null
            }
            if (outcome.isFailure || isCancelled(gen)) {
                closePhonGatt()
                return@withContext Result.failure(
                    outcome.exceptionOrNull() ?: IOException(CONNECTION_CANCELLED_MESSAGE)
                )
            }
            runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) }
            outcome
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun enableGattNotifications(
        gatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        gen: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
            return@withContext false
        }
        val acquired = runCatching {
            gattOpSemaphore.tryAcquire(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!acquired) return@withContext false
        try {
            if (isCancelled(gen) || phonGatt !== gatt || !isAdapterEnabled()) {
                return@withContext false
            }
            if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
                return@withContext false
            }
            if (!runCatching { gatt.setCharacteristicNotification(ch, true) }.getOrDefault(false)) {
                return@withContext false
            }
            val cccd = ch.getDescriptor(UUID_CCCD) ?: return@withContext true
            val deferred = CompletableDeferred<Boolean>()
            pendingGattCccdDeferred = deferred
            try {
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                    } else {
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(cccd)
                    }
                }.getOrDefault(false)
                if (!ok) {
                    return@withContext false
                }
                withTimeoutOrNull(3_000L) { deferred.await() } ?: false
            } finally {
                if (pendingGattCccdDeferred === deferred) {
                    pendingGattCccdDeferred = null
                }
            }
        } finally {
            gattOpSemaphore.release()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun writePhonCommandBytes(bytes: ByteArray): Boolean {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
        val acquired = runCatching {
            gattOpSemaphore.tryAcquire(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!acquired) return false
        try {
            if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
            val gatt = phonGatt ?: return false
            val ch = phonCmdChar ?: return false
            val op = PendingGattBool()
            pendingGattWriteOp = op
            try {
                val started = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
                    } else {
                        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        ch.value = bytes
                        gatt.writeCharacteristic(ch)
                    }
                }.getOrDefault(false)
                if (!started) {
                    return false
                }
                if (!runCatching { op.latch.await(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                    return false
                }
                return op.ok
            } finally {
                if (pendingGattWriteOp === op) {
                    pendingGattWriteOp = null
                }
            }
        } finally {
            gattOpSemaphore.release()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun writePhonOtaBytes(bytes: ByteArray): Boolean {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return false
        val gatt = phonGatt ?: return false
        val otaCh = phonOtaChar ?: return writePhonCommandBytes(bytes)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(otaCh, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                otaCh.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                otaCh.value = bytes
                gatt.writeCharacteristic(otaCh)
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun setPhonConnectionPriorityHigh(high: Boolean) {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return
        val gatt = phonGatt ?: return
        val prio = if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        runCatching { gatt.requestConnectionPriority(prio) }
    }

    @SuppressLint("MissingPermission")
    fun requestPhonCachedRead() {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return
        scope.launch(Dispatchers.IO) {
            val acquired = runCatching {
                gattOpSemaphore.tryAcquire(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (!acquired) return@launch
            try {
                if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) return@launch
                val gatt = phonGatt ?: return@launch
                val ch = phonCmdChar ?: return@launch
                val op = PendingGattBool()
                pendingGattReadOp = op
                try {
                    if (!runCatching { gatt.readCharacteristic(ch) }.getOrDefault(false)) {
                        return@launch
                    }
                    runCatching { op.latch.await(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                } finally {
                    if (pendingGattReadOp === op) {
                        pendingGattReadOp = null
                    }
                }
            } finally {
                gattOpSemaphore.release()
            }
        }
    }

    fun maxPhonAttWriteLimit(): Int = phonMaxWriteLimit

    private fun failPendingGattOperations() {
        pendingGattWriteOp?.let { op ->
            op.ok = false
            op.latch.countDown()
        }
        pendingGattWriteOp = null
        pendingGattReadOp?.let { op ->
            op.ok = false
            op.latch.countDown()
        }
        pendingGattReadOp = null
        pendingGattCccdDeferred?.complete(false)
        pendingGattCccdDeferred = null
    }

    @SuppressLint("MissingPermission")
    fun closePhonGatt() {
        failPendingGattOperations()
        pendingPhonReadyDeferred?.complete(Result.failure(IOException("Phon BLE disconnected")))
        pendingPhonReadyDeferred = null
        phonCmdChar = null
        phonOtaChar = null
        val g = phonGatt
        phonGatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    fun release() {
        stopDiscoveryScan()
        disconnectExplicitly()
        if (aclReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(aclBroadcastReceiver) }
            aclReceiverRegistered = false
        }
        if (adapterStateReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(adapterStateReceiver) }
            adapterStateReceiverRegistered = false
        }
        val btAdapter = adapter
        a2dpProxy?.let { proxy ->
            runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
        a2dpProxy = null
        a2dpProxyRequested = false
        headsetProxy?.let { proxy ->
            runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, proxy) }
        }
        headsetProxy = null
        headsetProxyRequested = false
        scope.cancel()
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectSocketBounded(
        timeoutMs: Long,
        gen: Long,
        createSocket: () -> BluetoothSocket,
    ): BluetoothSocket? = runBoundedSocketConnect(
        timeoutMs = timeoutMs,
        ioScope = scope,
        isCancelled = { isCancelled(gen) },
        hasConnectPermission = { BluetoothPermissionHelper.hasConnectPermission(appContext) },
        setConnecting = { connectingSocket = it },
        clearConnecting = { sock ->
            if (connectingSocket === sock) {
                connectingSocket = null
            }
        },
        createSocket = createSocket,
        connectSocket = { it.connect() },
        isSocketConnected = { it.isConnected },
        closeSocket = { it.close() },
    )

    private suspend fun delayOrAbort(ms: Long, gen: Long) {
        val step = 100L
        var remaining = ms
        while (remaining > 0L && !isCancelled(gen)) {
            val chunk = minOf(step, remaining)
            delay(chunk)
            remaining -= chunk
        }
    }

    private fun isCancelled(gen: Long): Boolean =
        explicitDisconnectRequested || activeGeneration.get() != gen

    private fun handleStreamDrop(gen: Long) {
        if (activeGeneration.get() != gen) return
        if (!activeGeneration.compareAndSet(gen, gen + 1L)) return
        val unexpected = !explicitDisconnectRequested
        tearDownControlStreamsOnly()
        if (unexpected) {
            scope.launch {
                delay(500L)
                _linkEvents.tryEmit(LinkEvent.ControlDisconnected(unexpected = true))
            }
        }
    }

    private fun tearDownControlStreamsOnly() {
        controlReaderJob?.cancel()
        controlWriterJob?.cancel()
        controlTxChannel?.close()
        controlReaderJob = null
        controlWriterJob = null
        controlTxChannel = null
        runCatching { controlSocket?.close() }
        controlSocket = null
    }

    private fun opaqueIdFor(device: BluetoothDevice): String =
        "bt:${device.hashCode().toUInt().toString(16)}"

    private fun registerHardwareDevice(
        device: BluetoothDevice,
        rawName: String,
        pid: Int,
        rssi: Int?,
        isBonded: Boolean,
        isConfirmedHaylou: Boolean,
        firmwareFlavor: FirmwareFlavor = FirmwareFlavor.StockHaylou,
        modelId: Int = 18,
        phonBeacon: PhonBeaconInfo? = null,
        exactPidKnown: Boolean = true,
    ) {
        val opaqueId = opaqueIdFor(device)
        deviceHandleMap[opaqueId] = device
        if (firmwareFlavor == FirmwareFlavor.Phon ||
            (isPhonEndpointName(rawName) && !isLeAudioMediaEndpointName(rawName))
        ) {
            knownPhonIds.add(opaqueId)
        }
        val isConfirmedS40 = firmwareFlavor == FirmwareFlavor.Phon &&
            isConfirmedS40PhonDevice(modelId, rawName, phonBeacon)
        val caps = if (firmwareFlavor != FirmwareFlavor.Phon || isConfirmedS40) {
            coreEngine.capabilitiesForPid(pid)
        } else {
            null
        }
        val subtitle = when {
            firmwareFlavor == FirmwareFlavor.Phon && isConfirmedS40 ->
                "Phon · ${caps?.marketingName ?: "Haylou S40"}"
            firmwareFlavor == FirmwareFlavor.Phon ->
                "Phon Device"
            isConfirmedHaylou -> caps?.marketingName ?: "Haylou Audio"
            else -> "Paired Bluetooth audio"
        }

        val item = DiscoveredDevice(
            id = opaqueId,
            name = rawName,
            redactedAddress = DiscoveredDevice.REDACTED_MAC,
            pid = pid,
            modelLabel = subtitle,
            formFactor = caps?.formFactor ?: DeviceFormFactor.HeadsetSingle,
            rssiDbm = rssi,
            isBonded = isBonded,
            isSimulated = false,
            firmwareFlavor = firmwareFlavor,
            modelId = modelId,
            phonBeacon = phonBeacon,
        )

        _hardwareDevices.update { current ->
            val existing = current.firstOrNull { it.id == opaqueId }
            val merged = if (existing != null && existing.firmwareFlavor == FirmwareFlavor.Phon && firmwareFlavor != FirmwareFlavor.Phon && !exactPidKnown) {
                val existingConfirmedS40 = isConfirmedS40PhonDevice(existing.modelId, rawName, existing.phonBeacon)
                item.copy(
                    firmwareFlavor = FirmwareFlavor.Phon,
                    modelId = existing.modelId,
                    phonBeacon = existing.phonBeacon,
                    modelLabel = if (existingConfirmedS40) "Phon · Haylou S40" else "Phon Device",
                )
            } else if (existing != null && existing.firmwareFlavor == FirmwareFlavor.StockHaylou && !exactPidKnown) {
                item.copy(pid = existing.pid, modelLabel = existing.modelLabel, formFactor = existing.formFactor)
            } else if (existing != null && existing.modelLabel != "Paired Bluetooth audio" && !isConfirmedHaylou) {
                item.copy(pid = existing.pid, modelLabel = existing.modelLabel, formFactor = existing.formFactor)
            } else {
                item
            }
            current
                .filterNot { it.id == opaqueId }
                .plus(merged)
                .sortedWith(
                    compareByDescending<DiscoveredDevice> { it.firmwareFlavor == FirmwareFlavor.Phon }
                        .thenByDescending { it.isBonded }
                        .thenByDescending { it.modelLabel != "Paired Bluetooth audio" }
                        .thenByDescending { it.rssiDbm ?: -100 }
                        .thenBy { it.name }
                )
        }
    }
}

/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import org.openhaylou.android.bluetooth.BluetoothTransportManager
import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.data.DeviceRepository
import org.openhaylou.android.domain.CustomEqPreset
import org.openhaylou.android.domain.DeviceCapabilities
import org.openhaylou.android.domain.FirmwareFlavor
import org.openhaylou.android.domain.PhonBeaconInfo
import org.openhaylou.android.domain.PhonCapabilities
import org.openhaylou.android.domain.PeqFilterType
import org.openhaylou.android.domain.PeqLayerKind
import org.openhaylou.android.domain.PeqStudioState
import org.openhaylou.android.domain.ProPeqBand
import org.openhaylou.android.domain.formatSampleRateHz
import org.openhaylou.android.ui.components.formatFastPairTxPowerDbm
import org.openhaylou.android.ui.components.formatStudioBandwidthQ
import org.openhaylou.android.ui.components.formatStudioFrequencyHz
import org.openhaylou.android.ui.components.formatStudioPreampLabel
import org.openhaylou.android.ui.components.formatStudioSignedDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class StockAndPhonSeparationTest {

    @Test
    fun customEqPresetsAndCurvesPersistAcrossAppRestarts() {
        val curve = listOf(4, 3, 1, 0, -2, -1, 2, 4, 5, 3)
        val user1 = CustomEqPreset(id = "user-101", name = "My V-Shape", gainsDb = curve)
        val user2 = CustomEqPreset(id = "user-102", name = "Podcast Voice", gainsDb = listOf(-4, -3, -1, 2, 4, 5, 3, 1, 0, -1))

        val encoded = DeviceRepository.serializeCustomEqPresets(listOf(user1, user2))
        val decoded = DeviceRepository.deserializeCustomEqPresets(encoded)
        assertEquals(2, decoded.size)
        assertEquals("My V-Shape", decoded[0].name)
        assertEquals(curve, decoded[0].gainsDb)
        assertEquals("Podcast Voice", decoded[1].name)

        val encodedCurve = DeviceRepository.serializeTenBandCurve(listOf(15, -20, 3, 0, 1, 2, -3, 4, 5, -6))
        val decodedCurve = DeviceRepository.deserializeTenBandCurve(encodedCurve)
        assertEquals(listOf(12, -12, 3, 0, 1, 2, -3, 4, 5, -6), decodedCurve)
        assertNull(DeviceRepository.deserializeTenBandCurve("1,2,3"))
    }

    @Test
    fun leAudioMediaEndpointNamesAreIsolatedFromControlEndpoints() {
        assertTrue(BluetoothTransportManager.isLeAudioMediaEndpointName("Phon-S40 LE"))
        assertTrue(BluetoothTransportManager.isLeAudioMediaEndpointName("Haylou S40-LE"))
        assertFalse(BluetoothTransportManager.isLeAudioMediaEndpointName("Phon-S40"))
        assertFalse(BluetoothTransportManager.isLeAudioMediaEndpointName("Haylou S40"))
    }

    @Test
    fun phonTelemetryDecodesChargingAndZeroPercentBatteryCleanly() {
        val engine = OpenHaylouCoreEngine()
        val chargingSnap = engine.decodeTelemetrySnapshot(
            """
            firmware_flavor=phon
            bt_name=Haylou S40 (Phon)
            battery_headset=0
            charging_left=1
            phon_vbus_present=1
            phon_battery_mv=3320
            """.trimIndent()
        )
        assertEquals(FirmwareFlavor.Phon, chargingSnap.firmwareFlavor)
        assertEquals(0, chargingSnap.battery.headsetPercent)
        assertTrue(chargingSnap.battery.leftCharging)
        assertTrue(chargingSnap.phonVbusPresent)

        val stockSnap = engine.decodeTelemetrySnapshot(
            """
            bt_name=Haylou S40
            battery_headset=0
            charging_left=0
            """.trimIndent()
        )
        assertEquals(FirmwareFlavor.StockHaylou, stockSnap.firmwareFlavor)
        // Stock Haylou 0x00 means battery unavailable per docs/COMMANDS.md:12
        assertNull(stockSnap.battery.headsetPercent)
    }

    @Test
    fun phonAdvertisementParserRejectsLeAudioMediaEndpointsAndEmptyBeacons() {
        val engine = OpenHaylouCoreEngine()
        assertNull(
            engine.parsePhonAdvertisement(
                byteArrayOf(1, 18, 0, 1, 1, 80, 0, 0, 0),
                listOf("50484F4E-5334-3000-0001-000000000000"),
                "Phon-S40 LE",
            )
        )
        assertNull(engine.parsePhonAdvertisement(null, emptyList(), "Haylou S40"))
        assertNull(engine.parsePhonAdvertisement(null, emptyList(), "Phon-S40"))
    }

    @Test
    fun genericPhonBoardsAreNotLabeledAsS40DuringDiscoveryOrCapabilityApply() {
        assertFalse(
            BluetoothTransportManager.isConfirmedS40PhonDevice(
                modelId = 18,
                rawName = "Phon-BR28",
                phonBeacon = PhonBeaconInfo(modelId = 18, hasManufacturerBeacon = false),
            )
        )
        assertFalse(
            BluetoothTransportManager.isConfirmedS40PhonDevice(
                modelId = 0,
                rawName = null,
                phonBeacon = PhonBeaconInfo(modelId = 0, hasManufacturerBeacon = false),
            )
        )
        assertTrue(
            BluetoothTransportManager.isConfirmedS40PhonDevice(
                modelId = 18,
                rawName = "Studio Cans",
                phonBeacon = PhonBeaconInfo(modelId = 18, hasManufacturerBeacon = true),
            )
        )
        assertTrue(
            BluetoothTransportManager.isConfirmedS40PhonDevice(
                modelId = 18,
                rawName = "Phon-S40",
                phonBeacon = PhonBeaconInfo(modelId = 18, hasManufacturerBeacon = false),
            )
        )

        val engine = OpenHaylouCoreEngine()
        val br28Caps = engine.applyPhonCapabilities(
            base = DeviceCapabilities(),
            ofCaps = PhonCapabilities(modelId = 0),
            deviceName = "Phon-BR28",
            modelName = "Phon Generic BR28",
        )
        assertEquals("Phon Generic BR28", br28Caps.marketingName)
        assertEquals("GENERIC-BR28", br28Caps.modelCode)

        val unknownCaps = engine.applyPhonCapabilities(
            base = DeviceCapabilities(),
            ofCaps = PhonCapabilities(modelId = 0),
            deviceName = "Phon Device",
            modelName = "",
        )
        assertEquals("Phon Device", unknownCaps.marketingName)
        assertEquals("PHON", unknownCaps.modelCode)
    }

    @Test
    fun otaContainerMismatchRejectsCrossFlavorPackagesStrictly() {
        val phonOtaMagicBytes = "PHONOTA\u0001_dummy_container".toByteArray(Charsets.US_ASCII)
        val ufwDummyBytes = ByteArray(64) { 0x5A }

        // Stock Haylou rejects .phonota by extension AND by PHONOTA\x01 magic even if renamed to .ufw
        val stockExtReject = DeviceRepository.checkOtaContainerMismatch(
            activeFlavor = FirmwareFlavor.StockHaylou,
            fileName = "s40_custom.phonota",
            bytes = ufwDummyBytes,
            stockMarketingName = "Haylou S40",
        )
        assertTrue(stockExtReject != null && !stockExtReject.isValid)

        val stockMagicReject = DeviceRepository.checkOtaContainerMismatch(
            activeFlavor = FirmwareFlavor.StockHaylou,
            fileName = "renamed.ufw",
            bytes = phonOtaMagicBytes,
            stockMarketingName = "Haylou S40",
        )
        assertTrue(stockMagicReject != null && !stockMagicReject.isValid)

        assertNull(
            DeviceRepository.checkOtaContainerMismatch(
                activeFlavor = FirmwareFlavor.StockHaylou,
                fileName = "update_s40_1030.ufw",
                bytes = ufwDummyBytes,
                stockMarketingName = "Haylou S40",
            )
        )

        // Phon rejects stock .ufw files and accepts .phonota for downstream cryptographic validation
        val phonUfwReject = DeviceRepository.checkOtaContainerMismatch(
            activeFlavor = FirmwareFlavor.Phon,
            fileName = "update_s40_1030.ufw",
            bytes = ufwDummyBytes,
        )
        assertTrue(phonUfwReject != null && !phonUfwReject.isValid)

        assertNull(
            DeviceRepository.checkOtaContainerMismatch(
                activeFlavor = FirmwareFlavor.Phon,
                fileName = "s40_custom.phonota",
                bytes = phonOtaMagicBytes,
            )
        )
        assertTrue(DeviceRepository.isPhonOtaContainer("s40_custom.phonota", ufwDummyBytes))
        assertTrue(DeviceRepository.isPhonOtaContainer("disguised.bin", phonOtaMagicBytes))
        assertFalse(DeviceRepository.isPhonOtaContainer("update_s40_1030.ufw", ufwDummyBytes))
    }

    @Test
    fun boundedSocketConnectPropagatesMidFlightPermissionRevocationAndClosesSocket() = runBlocking {
        class FakeSocket {
            val closed = AtomicBoolean(false)
            val connected = AtomicBoolean(false)
            val blockLatch = CountDownLatch(1)
        }

        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val tracked = AtomicReference<FakeSocket?>(null)
        try {
            // 1. Permission missing before createSocket -> throws SecurityException without creating socket
            var createCalled = false
            try {
                BluetoothTransportManager.runBoundedSocketConnect(
                    timeoutMs = 200L,
                    ioScope = ioScope,
                    isCancelled = { false },
                    hasConnectPermission = { false },
                    setConnecting = { tracked.set(it) },
                    clearConnecting = { if (tracked.get() === it) tracked.set(null) },
                    createSocket = {
                        createCalled = true
                        FakeSocket()
                    },
                    connectSocket = {},
                    isSocketConnected = { true },
                    closeSocket = { it.closed.set(true) },
                )
                fail("Expected SecurityException when permission is revoked before createSocket")
            } catch (_: SecurityException) {
                assertFalse(createCalled)
                assertNull(tracked.get())
            }

            // 2. TOCTOU: permission revoked right before createSocket() -> SecurityException rethrown
            try {
                BluetoothTransportManager.runBoundedSocketConnect<FakeSocket>(
                    timeoutMs = 200L,
                    ioScope = ioScope,
                    isCancelled = { false },
                    hasConnectPermission = { true },
                    setConnecting = { tracked.set(it) },
                    clearConnecting = { if (tracked.get() === it) tracked.set(null) },
                    createSocket = { throw SecurityException("BLUETOOTH_CONNECT revoked on create") },
                    connectSocket = {},
                    isSocketConnected = { true },
                    closeSocket = { it.closed.set(true) },
                )
                fail("Expected SecurityException from createSocket to propagate")
            } catch (_: SecurityException) {
                assertNull(tracked.get())
            }

            // 3. TOCTOU: permission revoked during socket.connect() on Dispatchers.IO -> closes socket & rethrows SecurityException
            val midFlightSock = FakeSocket()
            try {
                BluetoothTransportManager.runBoundedSocketConnect(
                    timeoutMs = 500L,
                    ioScope = ioScope,
                    isCancelled = { false },
                    hasConnectPermission = { true },
                    setConnecting = { tracked.set(it) },
                    clearConnecting = { if (tracked.get() === it) tracked.set(null) },
                    createSocket = { midFlightSock },
                    connectSocket = { throw SecurityException("BLUETOOTH_CONNECT revoked during connect") },
                    isSocketConnected = { it.connected.get() },
                    closeSocket = { it.closed.set(true) },
                )
                fail("Expected SecurityException from connectSocket to propagate")
            } catch (_: SecurityException) {
                assertTrue(midFlightSock.closed.get())
                assertNull(tracked.get())
            }

            // 4. Normal RFCOMM IOException -> returns null (allowing fallback UUID/channel) and closes socket
            val ioFailSock = FakeSocket()
            val ioRes = BluetoothTransportManager.runBoundedSocketConnect(
                timeoutMs = 500L,
                ioScope = ioScope,
                isCancelled = { false },
                hasConnectPermission = { true },
                setConnecting = { tracked.set(it) },
                clearConnecting = { if (tracked.get() === it) tracked.set(null) },
                createSocket = { ioFailSock },
                connectSocket = { throw IOException("RFCOMM connection refused") },
                isSocketConnected = { it.connected.get() },
                closeSocket = { it.closed.set(true) },
            )
            assertNull(ioRes)
            assertTrue(ioFailSock.closed.get())
            assertNull(tracked.get())

            // 5. Hung socket.connect() -> times out cleanly and closes socket to unblock native connect()
            val hungSock = FakeSocket()
            val hungRes = BluetoothTransportManager.runBoundedSocketConnect(
                timeoutMs = 80L,
                ioScope = ioScope,
                isCancelled = { false },
                hasConnectPermission = { true },
                setConnecting = { tracked.set(it) },
                clearConnecting = { if (tracked.get() === it) tracked.set(null) },
                createSocket = { hungSock },
                connectSocket = { it.blockLatch.await(2, TimeUnit.SECONDS) },
                isSocketConnected = { it.connected.get() },
                closeSocket = {
                    it.closed.set(true)
                    it.blockLatch.countDown()
                },
            )
            assertNull(hungRes)
            assertTrue(hungSock.closed.get())
            assertNull(tracked.get())
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun peqSerializationAndAcousticReadoutsRemainLocaleInvariant() {
        val originalLocale = Locale.getDefault()
        val studio = PeqStudioState(
            autoPreampEnabled = false,
            manualPreampDb = -3.5f,
            enabledLayers = setOf(PeqLayerKind.Base, PeqLayerKind.User),
            bands = PeqStudioState.StockBaseProfile + ProPeqBand(
                id = 77L,
                layer = PeqLayerKind.User,
                type = PeqFilterType.Peaking,
                frequencyHz = 1250.75f,
                gainDb = -2.5f,
                q = 1.41f,
                enabled = true,
            ),
        ).withRecomputedPreamp()

        val hostileLocales = listOf(
            Locale.FRANCE,
            Locale.forLanguageTag("tr-TR"),
            Locale.forLanguageTag("ar-SA"),
        )
        try {
            for (loc in hostileLocales) {
                Locale.setDefault(loc)
                assertEquals("+4 dBm", formatFastPairTxPowerDbm(4))
                assertEquals("-12 dBm", formatFastPairTxPowerDbm(-12))
                assertEquals("Auto-Preamp -4.2 dB", formatStudioPreampLabel(true, -4.2f))
                assertEquals("Preamp -3.5 dB", formatStudioPreampLabel(false, -3.5f))
                assertEquals("+2.5 dB", formatStudioSignedDb(2.5f))
                assertEquals("-3.5 dB", formatStudioSignedDb(-3.5f))
                assertEquals("1.25 kHz", formatStudioFrequencyHz(1250f))
                assertEquals("850 Hz", formatStudioFrequencyHz(850f))
                assertEquals("Q 1.41", formatStudioBandwidthQ(1.41f))
                assertEquals("44.1 kHz", formatSampleRateHz(44100))
                assertEquals("96 kHz", formatSampleRateHz(96000))

                val serialized = DeviceRepository.serializePeqStudioForPrefs(studio)
                assertTrue("Expected '.' decimal separator in $loc: $serialized", serialized.contains("man=-3.50"))
                val roundTripped = DeviceRepository.deserializePeqStudioFromPrefs(serialized)
                assertNotNull(roundTripped)
                assertEquals(-3.5f, roundTripped!!.manualPreampDb, 0.001f)
                val userBand = roundTripped.bands.first { it.layer == PeqLayerKind.User }
                assertEquals(1250.75f, userBand.frequencyHz, 0.01f)
                assertEquals(-2.5f, userBand.gainDb, 0.01f)
                assertEquals(1.41f, userBand.q, 0.001f)
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun phonCapabilitiesExposeDeviceRenameFromFeatureBit34() {
        val engine = OpenHaylouCoreEngine()
        val withRename = PhonCapabilities(featureFlags = 1L shl 34)
        val withoutRename = PhonCapabilities(featureFlags = 0L)
        assertTrue(withRename.supportsDeviceRename)
        assertFalse(withoutRename.supportsDeviceRename)
        assertTrue(engine.applyPhonCapabilities(DeviceCapabilities(), withRename).supportsRename)
        assertFalse(engine.applyPhonCapabilities(DeviceCapabilities(), withoutRename).supportsRename)
    }
}

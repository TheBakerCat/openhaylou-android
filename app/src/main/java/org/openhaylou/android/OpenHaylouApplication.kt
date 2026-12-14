/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import android.app.Application
import org.openhaylou.android.bluetooth.BluetoothTransportManager
import org.openhaylou.android.core.OpenHaylouCoreEngine
import org.openhaylou.android.data.DeviceRepository

class OpenHaylouApplication : Application() {

    lateinit var coreEngine: OpenHaylouCoreEngine
        private set

    lateinit var transportManager: BluetoothTransportManager
        private set

    lateinit var deviceRepository: DeviceRepository
        private set

    override fun onCreate() {
        super.onCreate()
        coreEngine = OpenHaylouCoreEngine()
        transportManager = BluetoothTransportManager(
            appContext = applicationContext,
            coreEngine = coreEngine,
        )
        deviceRepository = DeviceRepository(
            coreEngine = coreEngine,
            transportManager = transportManager,
            appContext = applicationContext,
        )
    }

    override fun onTerminate() {
        if (::deviceRepository.isInitialized) {
            deviceRepository.close()
        }
        super.onTerminate()
    }
}

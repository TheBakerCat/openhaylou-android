/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.bluetooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.openhaylou.android.MainActivity
import org.openhaylou.android.R

/**
 * Lightweight connected-device ForegroundService keeping active Bluetooth headphone
 * control/telemetry sessions (Phon BLE GATT and Stock Haylou RFCOMM) alive across
 * Android background app freezing and screen-off playback, stopping automatically on disconnect.
 */
class OpenHaylouConnectionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shouldStop = intent?.action == ACTION_STOP || !BluetoothPermissionHelper.hasConnectPermission(this)
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: "Headphones"
        ensureChannel()
        val notification = buildNotification(deviceName)

        // Android 8+ requires startForeground() within 5s whenever startForegroundService() was called,
        // even if we immediately tear the service down on a race with ACTION_STOP or revoked permission.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.recoverCatching {
            // Fallback on API 34+ if BLUETOOTH_CONNECT was revoked mid-flight right before onStartCommand
            startForeground(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)

        if (shouldStop || !started) {
            isRunning = false
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Active headphone connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps headphone controls and telemetry synced while playing in the background"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(deviceName: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(deviceName)
            .setContentText("Connected")
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "openhaylou_connected_device"
        private const val NOTIFICATION_ID = 4010
        private const val ACTION_START = "org.openhaylou.android.action.START_CONN_KEEPALIVE"
        private const val ACTION_STOP = "org.openhaylou.android.action.STOP_CONN_KEEPALIVE"
        private const val EXTRA_DEVICE_NAME = "device_name"

        @Volatile
        private var isRunning: Boolean = false

        fun sync(context: Context?, activeDeviceName: String?) {
            val appCtx = context?.applicationContext ?: return
            if (activeDeviceName != null && BluetoothPermissionHelper.hasConnectPermission(appCtx)) {
                val startIntent = Intent(appCtx, OpenHaylouConnectionService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_DEVICE_NAME, activeDeviceName)
                }
                runCatching {
                    appCtx.startForegroundService(startIntent)
                    isRunning = true
                }
            } else if (isRunning) {
                isRunning = false
                val stopIntent = Intent(appCtx, OpenHaylouConnectionService::class.java)
                runCatching {
                    appCtx.stopService(stopIntent)
                }
            }
        }
    }
}

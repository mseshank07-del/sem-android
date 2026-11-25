package com.mseshank.sem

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the shared BLE session alive while the user has an active connection. */
class CollectionService : Service() {
    private val session get() = (application as SemApplication).session
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
    private var observer: Job? = null
    private var ownsConnection = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        if (intent?.action == STOP || address == null) {
            if (ownsConnection) session.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Sensor collection", NotificationManager.IMPORTANCE_LOW))
        try {
            val notification = notification("Connecting to the sensor")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: SecurityException) {
            session.connectionStartFailed()
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            session.connectionStartFailed()
            stopSelf()
            return START_NOT_STICKY
        }

        observer?.cancel()
        ownsConnection = true
        session.connect(address)
        observer = scope.launch {
            session.connectionState.map { it.phase }.distinctUntilChanged().collect { phase ->
                when (phase) {
                    "Connecting", "Preparing", "Reconnecting" ->
                        manager.notify(NOTIFICATION_ID, notification("Connecting to the sensor"))
                    "Connected" ->
                        manager.notify(NOTIFICATION_ID, notification("Saving readings over Bluetooth"))
                    else -> stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (ownsConnection && session.connectionState.value.phase in
            listOf("Connecting", "Preparing", "Reconnecting", "Connected")) {
            session.disconnect()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stop = PendingIntent.getService(this, 0, Intent(this, CollectionService::class.java).setAction(STOP), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("SEM sensor collection")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop collection", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "sem-collection"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_ADDRESS = "sensor_address"
        private const val STOP = "com.mseshank.sem.STOP_COLLECTION"

        fun start(context: Context, address: String) {
            context.startForegroundService(Intent(context, CollectionService::class.java).putExtra(EXTRA_ADDRESS, address))
        }
    }
}

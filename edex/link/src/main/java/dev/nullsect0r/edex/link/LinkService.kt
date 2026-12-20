// SPDX-License-Identifier: AGPL-3.0-or-later
// Foreground service (type connectedDevice) that will hold the eDEX Link session while paired.
// Shell for now: the session and links arrive with PROTOCOL.md v1.
package dev.nullsect0r.edex.link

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        val n = notification(this, getString(if (LinkSettings.get(this).offer.value == null) R.string.link_status_unpaired else R.string.link_status_waiting))
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, n,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            _running.value = true
        } catch (e: Exception) {
            // Missing Bluetooth/nearby permission (Android 14+ requires one for connectedDevice) or
            // a background start that isn't allowed: report it to the settings page instead of crashing.
            _lastError.value = e.message ?: e.javaClass.simpleName
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        _running.value = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "edex_link"
        private const val NOTIFICATION_ID = 4782
        const val ACTION_STOP = "dev.nullsect0r.edex.link.STOP"
        private const val SETTINGS = "de.mm20.launcher2.ui.settings.SettingsActivity"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError

        fun start(context: Context) {
            _lastError.value = null
            ContextCompat.startForegroundService(context, Intent(context, LinkService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LinkService::class.java).setAction(ACTION_STOP))
        }

        private fun notification(context: Context, status: String): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.link_channel), NotificationManager.IMPORTANCE_MIN)
                    .apply { setShowBadge(false) }
            )
            val open = PendingIntent.getActivity(
                context, NOTIFICATION_ID, Intent().setClassName(context.packageName, SETTINGS)
                    .putExtra("de.mm20.launcher2.settings.ROUTE", "edex_link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(context.getString(R.string.link_name))
                .setContentText(status)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(open)
                .build()
        }
    }
}

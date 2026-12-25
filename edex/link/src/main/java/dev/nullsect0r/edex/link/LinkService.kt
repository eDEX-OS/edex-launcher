// SPDX-License-Identifier: AGPL-3.0-or-later
// Foreground service (type connectedDevice) that holds the eDEX Link session while paired, with a silent
// notification showing the connection state (and the laptop's battery once it reports it).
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        // Repeated starts (share, widget, launcher) re-post this: show the live state, not a placeholder.
        val n = notification(this, if (!LinkRuntime.paired(this)) getString(R.string.link_status_unpaired) else statusText(LinkRuntime.state.value))
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, n,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            _running.value = true
            // The runtime's setup (KeyStore, SQLite, system services) runs off the main thread; the state
            // watchers need its features, so they start once it's up.
            scope.launch {
                try {
                    withContext(LinkRuntime.lifecycle) { LinkRuntime.start(this@LinkService) }
                    watchState()
                } catch (e: Exception) {
                    android.util.Log.w("EdexLink", "runtime start", e)
                    _lastError.value = e.message ?: e.javaClass.simpleName
                    stopSelf()
                }
            }
        } catch (e: Exception) {
            // Missing Bluetooth/nearby permission (Android 14+ requires one for connectedDevice) or
            // a background start that isn't allowed: report it to the settings page instead of crashing.
            _lastError.value = e.message ?: e.javaClass.simpleName
            stopSelf()
        }
        return START_STICKY
    }

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EdexLink", "uncaught", e) })
    private var watching = false

    private fun statusText(st: dev.nullsect0r.edex.link.net.LinkState) = when (st) {
        is dev.nullsect0r.edex.link.net.LinkState.Unpaired -> getString(R.string.link_status_unpaired)
        is dev.nullsect0r.edex.link.net.LinkState.Offline -> getString(R.string.link_status_waiting)
        is dev.nullsect0r.edex.link.net.LinkState.Connecting -> "Connecting (${label(st.link)})…"
        is dev.nullsect0r.edex.link.net.LinkState.Connected ->
            listOf("Connected · " + label(st.active), LaptopStatus.state.value?.line.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /**
     * Keeps the persistent notification and the widget in step with the connection state and the laptop's
     * battery (status.laptop). Re-posted only when the text changes, and a "Connecting" that's over within
     * [CONNECTING_SHOWN_AFTER_MS] isn't shown at all: a failing dial pass flips the state several times, and
     * each post wakes SystemUI (and a swiped-away notification would pop back).
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun watchState() {
        if (watching) return
        watching = true
        scope.launch {
            combine(LinkRuntime.state, LaptopStatus.state) { st, _ -> st }
                .mapLatest { st -> if (st is dev.nullsect0r.edex.link.net.LinkState.Connecting) delay(CONNECTING_SHOWN_AFTER_MS); st }
                .map { st -> statusText(st) to st }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .collect { (text, st) ->
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(this@LinkService, text))
                    withContext(Dispatchers.IO) { runCatching { LinkWidget.refresh(this@LinkService, st) } }
                }
        }
        scope.launch {
            LinkRuntime.features?.find?.laptopRinging?.collect { withContext(Dispatchers.IO) { runCatching { LinkWidget.refresh(this@LinkService) } } }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        // Off the main thread, after a start that may still be running; it also resets the widget to offline.
        LinkRuntime.stopAsync()
        _running.value = false
        super.onDestroy()
    }

    companion object {
        fun label(link: String) = when (link) { "lan" -> "Wi-Fi"; "bt" -> "Bluetooth"; "tailnet" -> "Tailscale"; "relay" -> "Relay"; "p2p" -> "Wi-Fi Direct"; else -> link }

        /** Runs the service while paired (called when the launcher starts and after pairing). */
        fun startIfPaired(context: Context) {
            if (LinkRuntime.paired(context)) runCatching { start(context) }
        }

        private const val CHANNEL = "edex_link"
        private const val CONNECTING_SHOWN_AFTER_MS = 2_000L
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
                .addAction(0, "Send clipboard", PendingIntent.getActivity(context, NOTIFICATION_ID + 1,
                    Intent(context, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
                .build()
        }
    }
}

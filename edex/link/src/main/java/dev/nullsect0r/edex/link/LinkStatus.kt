// SPDX-License-Identifier: AGPL-3.0-or-later
// Status (PROTOCOL §9.1): status.battery and status.device go out on change only, and only while a link is
// up (state isn't queued for later: the current state goes out on reconnect); status.laptop from the
// laptop is kept in [LaptopStatus] for the connection notification and the widget while connected.
package dev.nullsect0r.edex.link

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The phone's status.device body. */
data class DeviceStatus(val network: String, val signal: Int, val carrier: String, val dnd: Boolean, val ringer: String) {
    fun toJson(): JsonObject = buildJsonObject {
        put("network", JsonPrimitive(network)); put("signal", JsonPrimitive(signal)); put("carrier", JsonPrimitive(carrier))
        put("dnd", JsonPrimitive(dnd)); put("ringer", JsonPrimitive(ringer))
    }

    companion object {
        /** Wi-Fi RSSI (dBm) → 0..4 bars (the thresholds Android's own Wi-Fi icon uses). */
        fun wifiLevel(rssi: Int?): Int = when {
            rssi == null || rssi == Int.MIN_VALUE || rssi >= 0 -> 0
            rssi >= -55 -> 4
            rssi >= -66 -> 3
            rssi >= -77 -> 2
            rssi >= -88 -> 1
            else -> 0
        }

        fun ringer(mode: Int): String = when (mode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }

        /** Any filter other than "all" (or unknown) is Do Not Disturb. */
        fun dnd(filter: Int): Boolean =
            filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

        /**
         * Builds the status. [wifi]/[cell] say which transport the default network uses (Wi-Fi wins); the
         * signal is the Wi-Fi level from [wifiRssi] or the cell level (0..4) from the telephony stack.
         */
        fun of(wifi: Boolean, cell: Boolean, wifiRssi: Int?, cellLevel: Int?, carrier: String?, filter: Int, ringerMode: Int) = DeviceStatus(
            network = when { wifi -> "wifi"; cell -> "cell"; else -> "none" },
            signal = when { wifi -> wifiLevel(wifiRssi); cell -> (cellLevel ?: 0).coerceIn(0, 4); else -> 0 },
            carrier = carrier.orEmpty(),
            dnd = dnd(filter),
            ringer = ringer(ringerMode),
        )
    }
}

/** The laptop's status.laptop, or null before it has sent one (or after the link went away). */
data class LaptopInfo(val battery: Int?, val charging: Boolean?, val locked: Boolean) {
    /** A short line for the notification / widget, e.g. "laptop 54 % charging"; empty without a battery. */
    val line: String get() = battery?.let { "laptop $it %" + if (charging == true) " charging" else "" } ?: ""

    companion object {
        fun parse(b: JsonObject) = LaptopInfo(
            battery = b["battery"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }?.coerceIn(0, 100),
            charging = b["charging"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.let { if (it == "null") null else it == "true" },
            locked = b["locked"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } == "true",
        )
    }
}

object LaptopStatus {
    private val _state = MutableStateFlow<LaptopInfo?>(null)
    val state: StateFlow<LaptopInfo?> = _state
    fun update(b: JsonObject) { _state.value = LaptopInfo.parse(b) }
    fun clear() { _state.value = null }
}

class LinkStatus(private val context: Context, private val session: LinkSession) {
    private var last: Triple<Int, Boolean, String>? = null
    private var lastDevice: DeviceStatus? = null
    private val main = Handler(Looper.getMainLooper())
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val tm = context.getSystemService(TelephonyManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val nm = context.getSystemService(NotificationManager::class.java)
    @Volatile private var caps: NetworkCapabilities? = null
    @Volatile private var cellLevel: Int? = null
    @Volatile private var signalCallback: Any? = null

    private fun on() = LinkFeature.Battery in LinkSettings.get(context).features.value

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = report(intent)
    }
    private val deviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = scheduleDevice()
    }
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) { caps = nc; scheduleDevice() }
        override fun onLost(network: Network) { caps = null; scheduleDevice() }
    }
    private val sendDevice = Runnable { reportDevice() }

    fun start() {
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { report(it) }
        ContextCompat.registerReceiver(context, deviceReceiver, IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction("android.intent.action.SERVICE_STATE") // carrier name changes
        }, ContextCompat.RECEIVER_NOT_EXPORTED) // system broadcasts only
        runCatching { cm.registerDefaultNetworkCallback(netCallback, main) }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val cb = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                    override fun onSignalStrengthsChanged(s: SignalStrength) { cellLevel = s.level; scheduleDevice() }
                }
                tm.registerTelephonyCallback(context.mainExecutor, cb); signalCallback = cb
            } else main.post {
                // Before Android 12 the listener binds to the constructing thread's looper: build it on main (the
                // runtime starts on a background thread). Posted, so a stop() queued after it still undoes it.
                runCatching {
                    @Suppress("DEPRECATION")
                    val l = object : PhoneStateListener() {
                        @Deprecated("Deprecated in Java")
                        override fun onSignalStrengthsChanged(s: SignalStrength) { cellLevel = s.level; scheduleDevice() }
                    }
                    @Suppress("DEPRECATION") tm.listen(l, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS); signalCallback = l
                }
            }
        }
        scheduleDevice()
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { context.unregisterReceiver(deviceReceiver) }
        runCatching { cm.unregisterNetworkCallback(netCallback) }
        // SDK check first: on Android 8-11 an `is TelephonyCallback` test throws NoClassDefFoundError.
        if (Build.VERSION.SDK_INT >= 31) { runCatching { SignalApi31.unregister(tm, signalCallback) }; signalCallback = null }
        else main.post {
            (signalCallback as? PhoneStateListener)?.let { @Suppress("DEPRECATION") runCatching { tm.listen(it, PhoneStateListener.LISTEN_NONE) } }
            signalCallback = null
        }
        main.removeCallbacks(sendDevice)
        LaptopStatus.clear()
    }

    private var connected = false

    /** Link up: send the current state. Link down: forget the laptop's (it sends a fresh one on reconnect). */
    fun onLinksChanged(isConnected: Boolean) {
        if (isConnected && !connected) main.post { resend() }
        if (!isConnected && connected) LaptopStatus.clear()
        connected = isConnected
    }

    /** Re-sends the current state (after a session reset or a reconnect). */
    fun resend() {
        last = null; lastDevice = null
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { report(it) }
        scheduleDevice()
    }

    // Signal strength can change every second; collapse bursts and send only real changes.
    private fun scheduleDevice() { main.removeCallbacks(sendDevice); main.postDelayed(sendDevice, 1500) }

    private fun currentDevice(): DeviceStatus {
        val nc = caps ?: runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val wifi = nc?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = !wifi && nc?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val rssi = if (Build.VERSION.SDK_INT >= 29) nc?.signalStrength else null
        val level = cellLevel ?: if (Build.VERSION.SDK_INT >= 28) runCatching { tm.signalStrength?.level }.getOrNull() else null
        return DeviceStatus.of(wifi, cell, rssi, level, runCatching { tm.networkOperatorName }.getOrNull(),
            nm.currentInterruptionFilter, audio.ringerMode)
    }

    private fun reportDevice() {
        if (!on() || session.active == null) return
        val now = runCatching { currentDevice() }.getOrNull() ?: return
        if (now == lastDevice) return
        lastDevice = now
        session.send("status.device", now.toJson())
    }

    private fun report(i: Intent) {
        if (!on() || session.active == null) return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level < 0) return else level * 100 / scale
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val plugged = when (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"; BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"; else -> "none"
        }
        val now = Triple(pct, charging, plugged)
        if (now == last) return
        last = now
        session.send("status.battery", buildJsonObject {
            put("level", JsonPrimitive(pct)); put("charging", JsonPrimitive(charging)); put("plugged", JsonPrimitive(plugged))
        })
    }
}

@androidx.annotation.RequiresApi(31)
private object SignalApi31 {
    fun unregister(tm: android.telephony.TelephonyManager, c: Any?) { (c as? android.telephony.TelephonyCallback)?.let(tm::unregisterTelephonyCallback) }
}

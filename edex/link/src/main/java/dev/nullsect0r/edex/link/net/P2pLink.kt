// SPDX-License-Identifier: AGPL-3.0-or-later
// The Android radio behind P2pController (PROTOCOL §6.4): joins the laptop's Wi-Fi Direct group with the
// credentials from link.p2p.offer (WifiP2pConfig.Builder, Android 10+, no user prompt) and raises the phone's
// LocalOnlyHotspot as the fallback. Both need Android 13 (NEARBY_WIFI_DEVICES): before that they need fine
// location with location services on, which eDEX Link doesn't ask for, so the manager reports p2p as off there.
package dev.nullsect0r.edex.link.net

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class AndroidP2pRadio(context: Context) : P2pRadio {
    private val context = context.applicationContext
    private val p2p: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    /**
     * The channel to the Wi-Fi Direct framework. The system drops it when Wi-Fi Direct restarts (Wi-Fi toggled,
     * framework crash); every call on a dead channel fails or never calls back, so the listener forgets it and
     * the next use initialises a fresh one.
     */
    @Volatile private var ch: WifiP2pManager.Channel? = null
    private val channelListener = WifiP2pManager.ChannelListener {
        Log.d("EdexLink", "Wi-Fi Direct channel disconnected")
        ch = null
    }
    private val channel: WifiP2pManager.Channel?
        get() = ch ?: synchronized(this) {
            ch ?: p2p?.let { runCatching { it.initialize(context, Looper.getMainLooper(), channelListener) }.getOrNull() }?.also { ch = it }
        }
    private val reservation = ReservationSlot<WifiManager.LocalOnlyHotspotReservation>()
    @Volatile override var onHotspotStopped: (() -> Unit)? = null
    @Volatile private var channelUsed = false

    private fun nearbyWifiGranted() = supported() &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?, groupOwner: String?): String? {
        if (!supported()) return "Wi-Fi Direct needs Android 13"
        if (!nearbyWifiGranted()) return "Nearby Wi-Fi permission missing"
        val mgr = p2p ?: return "no Wi-Fi Direct"
        val ch = channel ?: return "no Wi-Fi Direct"
        channelUsed = true
        // Still in an older group (ours or someone else's): leave it first, or "formed" below would be stale.
        if (connectionInfo(mgr, ch)?.groupFormed == true) { leaveGroup(); delay(1_000) }
        // The builder throws on a name that isn't DIRECT-xy… or a passphrase outside 8–63 characters.
        val config = try {
            WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(passphrase).apply {
                freqMhz?.takeIf { it > 0 }?.let { runCatching { setGroupOperatingFrequency(it) } }
            }.build()
        } catch (e: Exception) { return "bad Wi-Fi Direct offer: ${e.message}" }
        // A callback that never comes (dead channel) is bounded by the controller cancelling this join.
        val err = suspendCancellableCoroutine<String?> { cont ->
            try {
                mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { if (cont.isActive) cont.resume(null) }
                    override fun onFailure(reason: Int) { if (cont.isActive) cont.resume("Wi-Fi Direct failed ($reason)") }
                })
            } catch (e: Exception) { if (cont.isActive) cont.resume(e.message ?: "Wi-Fi Direct failed") }
        }
        if (err != null) return err
        // connect() only means "request accepted": wait until the group is formed (we're a client in it).
        val deadline = System.currentTimeMillis() + 20_000
        var formed = false
        while (System.currentTimeMillis() < deadline) {
            val info = connectionInfo(mgr, ch)
            if (info?.groupFormed == true && !info.isGroupOwner &&
                (groupOwner == null || info.groupOwnerAddress?.hostAddress == groupOwner)) { formed = true; break }
            delay(500)
        }
        if (!formed) { leaveGroup(); return "Wi-Fi Direct group didn't form" }
        return null
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectionInfo(mgr: WifiP2pManager, ch: WifiP2pManager.Channel): WifiP2pInfo? =
        // The callback never comes if the channel disconnected: don't hang the controller's lock on it.
        withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { cont ->
                try { mgr.requestConnectionInfo(ch) { info -> if (cont.isActive) cont.resume(info) } }
                catch (e: Exception) { if (cont.isActive) cont.resume(null) }
            }
        }

    @SuppressLint("MissingPermission")
    override fun leaveGroup() {
        val mgr = p2p ?: return
        val ch = channel ?: return
        channelUsed = true
        runCatching { mgr.removeGroup(ch, null) }
    }

    override fun release() {
        stopHotspot()
        if (channelUsed && Build.VERSION.SDK_INT >= 27) runCatching { ch?.close() }
        ch = null
    }

    @SuppressLint("MissingPermission")
    override suspend fun startHotspot(): HotspotResult {
        if (!nearbyWifiGranted()) return HotspotResult(error = "Nearby Wi-Fi permission missing")
        val wifi = context.getSystemService(WifiManager::class.java) ?: return HotspotResult(error = "no Wi-Fi")
        reservation.current?.let { return creds(it) }
        val r = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine<Any> { cont ->
                try {
                    wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                        // This start's reservation: a late onStopped from an older hotspot mustn't drop the newer one.
                        private var mine: WifiManager.LocalOnlyHotspotReservation? = null
                        override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                            if (cont.isActive) { mine = res; cont.resume(res) } else res.close()
                        }
                        override fun onStopped() {
                            if (reservation.stopped(mine)) runCatching { onHotspotStopped?.invoke() }
                        }
                        override fun onFailed(reason: Int) { if (cont.isActive) cont.resume("hotspot failed ($reason)") }
                    }, Handler(Looper.getMainLooper()))
                } catch (e: Exception) {
                    // SecurityException (permission / location off before Android 13), IllegalStateException (already on).
                    if (cont.isActive) cont.resume(e.message ?: e.javaClass.simpleName)
                }
            }
        } ?: return HotspotResult(error = "hotspot timed out")
        if (r !is WifiManager.LocalOnlyHotspotReservation) return HotspotResult(error = r.toString())
        reservation.set(r)
        return creds(r)
    }

    @Suppress("DEPRECATION")
    private fun creds(r: WifiManager.LocalOnlyHotspotReservation): HotspotResult = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = r.softApConfiguration
            HotspotResult(c.ssid?.trim('"'), c.passphrase)
        } else {
            val c = r.wifiConfiguration
            HotspotResult(c?.SSID?.trim('"'), c?.preSharedKey?.trim('"'))
        }
    }.getOrElse { HotspotResult(error = it.message ?: "hotspot") }.let {
        if (it.error == null && (it.ssid == null || it.passphrase == null)) HotspotResult(error = "hotspot has no credentials") else it
    }

    override fun stopHotspot() {
        reservation.take()?.let { runCatching { it.close() }.onFailure { e -> Log.d("EdexLink", "hotspot close", e) } }
    }
}

/**
 * The hotspot reservation that's current. Each start's callback knows its own reservation; when the system
 * reports one stopped, only the current one is cleared (and reported), so a late callback from an older
 * hotspot can't drop the handle to the newer one (which then could never be closed).
 */
class ReservationSlot<T : Any> {
    @Volatile var current: T? = null; private set
    fun set(r: T) { current = r }
    @Synchronized fun take(): T? = current.also { current = null }
    /** The system stopped [r]: true if it was the current reservation (now cleared). */
    @Synchronized fun stopped(r: T?): Boolean {
        if (r == null || current !== r) return false
        current = null
        return true
    }
}

object P2pLink {
    /** Wi-Fi Direct joins and the LocalOnlyHotspot without location permission: Android 13+. */
    fun supported() = Build.VERSION.SDK_INT >= 33

    /** A LocalOnlyHotspot would take the Wi-Fi radio away from the current Wi-Fi connection. */
    @Suppress("DEPRECATION") // allNetworks: still the simplest "is any Wi-Fi network up" check
    fun hotspotStopsWifi(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val wifi = context.getSystemService(WifiManager::class.java) ?: return false
        if (wifi.isStaApConcurrencySupported) return false
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
    }
}

private fun supported() = P2pLink.supported()

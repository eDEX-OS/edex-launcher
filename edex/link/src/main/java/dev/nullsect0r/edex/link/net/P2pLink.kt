// SPDX-License-Identifier: AGPL-3.0-or-later
// Wi-Fi Direct for bulk transfers (PROTOCOL §6.4): join the laptop's P2P group from link.p2p.offer, then the
// laptop's address arrives in link.candidates and the phone dials it as link "p2p".
package dev.nullsect0r.edex.link.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume

object P2pLink {
    /** Joins the group described by a `link.p2p.offer` body (mode p2p). Returns null on success, else the error. */
    @SuppressLint("MissingPermission")
    suspend fun join(context: Context, offer: JsonObject): String? {
        if (Build.VERSION.SDK_INT < 29) return "Wi-Fi Direct joining needs Android 10"
        val ssid = offer["ssid"]?.jsonPrimitive?.content ?: return "no ssid"
        val pass = offer["passphrase"]?.jsonPrimitive?.content ?: return "no passphrase"
        val mgr = context.getSystemService(WifiP2pManager::class.java) ?: return "no Wi-Fi Direct"
        val channel = mgr.initialize(context, Looper.getMainLooper(), null)
        val config = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).apply {
            offer["freq"]?.jsonPrimitive?.intOrNull?.let { setGroupOperatingFrequency(it) }
        }.build()
        return suspendCancellableCoroutine { cont ->
            try {
                mgr.connect(channel, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { if (cont.isActive) cont.resume(null) }
                    override fun onFailure(reason: Int) { if (cont.isActive) cont.resume("Wi-Fi Direct failed ($reason)") }
                })
            } catch (e: SecurityException) { if (cont.isActive) cont.resume("Nearby Wi-Fi permission missing") }
        }
    }

    @SuppressLint("MissingPermission")
    fun leave(context: Context) {
        val mgr = context.getSystemService(WifiP2pManager::class.java) ?: return
        val channel = mgr.initialize(context, Looper.getMainLooper(), null)
        runCatching { mgr.removeGroup(channel, null) }
    }
}

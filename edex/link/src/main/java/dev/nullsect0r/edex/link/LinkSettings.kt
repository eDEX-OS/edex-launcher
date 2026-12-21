// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Local eDEX Link settings. Keys and pairing secrets will live in the Keystore once pairing exists (PROTOCOL v1). */
class LinkSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("edex_link", Context.MODE_PRIVATE)

    private fun read(): Set<LinkFeature> {
        val stored = prefs.getStringSet("features", null) ?: return LinkFeature.entries.filter { it.defaultOn }.toSet()
        return stored.mapNotNull { n -> LinkFeature.entries.firstOrNull { it.name == n } }.toSet()
    }

    private val _features = MutableStateFlow(read())
    val features: StateFlow<Set<LinkFeature>> = _features

    fun setEnabled(feature: LinkFeature, enabled: Boolean) {
        val next = if (enabled) _features.value + feature else _features.value - feature
        prefs.edit().putStringSet("features", next.map { it.name }.toSet()).apply()
        _features.value = next
    }

    /** Transports the user switched off under Advanced (all are on by default; there are no "on" toggles). */
    enum class Transport(val label: String) { Lan("Local Wi-Fi"), Bluetooth("Bluetooth"), WifiDirect("Wi-Fi Direct / hotspot"), Tailnet("Tailscale"), Relay("Relay") }

    private val _disabled = MutableStateFlow(
        (prefs.getStringSet("disabled_transports", emptySet()) ?: emptySet())
            .mapNotNull { n -> Transport.entries.firstOrNull { it.name == n } }.toSet()
    )
    val disabledTransports: StateFlow<Set<Transport>> = _disabled

    fun setTransportDisabled(t: Transport, disabled: Boolean) {
        val next = if (disabled) _disabled.value + t else _disabled.value - t
        prefs.edit().putStringSet("disabled_transports", next.map { it.name }.toSet()).apply()
        _disabled.value = next
    }

    /** Apps whose notifications are NOT mirrored to the laptop (all others are). */
    private val _blockedApps = MutableStateFlow(prefs.getStringSet("blocked_apps", emptySet()) ?: emptySet())
    val blockedApps: StateFlow<Set<String>> = _blockedApps

    fun setAppMirrored(pkg: String, mirrored: Boolean) {
        val next = if (mirrored) _blockedApps.value - pkg else _blockedApps.value + pkg
        prefs.edit().putStringSet("blocked_apps", next).apply()
        _blockedApps.value = next
    }

    /** The laptop offer from the last scanned QR code (pairing itself waits for PROTOCOL v1). */
    private val _offer = MutableStateFlow(prefs.getString("offer", null)?.let { dev.nullsect0r.edex.link.proto.PairUri.parse(it) })
    val offer: StateFlow<dev.nullsect0r.edex.link.proto.PairUri?> = _offer

    fun setOffer(o: dev.nullsect0r.edex.link.proto.PairUri?) {
        prefs.edit().putString("offer", o?.toUri()).apply()
        _offer.value = o
    }

    var associationId: Int
        get() = prefs.getInt("cdm_association", -1)
        set(v) = prefs.edit().putInt("cdm_association", v).apply()

    companion object {
        @Volatile private var instance: LinkSettings? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: LinkSettings(context.applicationContext).also { instance = it }
        }
    }
}

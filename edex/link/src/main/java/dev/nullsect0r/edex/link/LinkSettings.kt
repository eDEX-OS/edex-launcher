// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Local eDEX Link settings (features, transports, notification apps). Keys and the pairing live in [dev.nullsect0r.edex.link.net.LinkStore]. */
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
    enum class Transport(val label: String) { Lan("Wi-Fi"), Bluetooth("Bluetooth"), WifiDirect("Wi-Fi Direct / hotspot"), Tailnet("Tailscale"), Relay("Relay") }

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

    /** Which notifications are mirrored: every app except blocked ones (default), or only allowed ones. */
    private val _notifMode = MutableStateFlow(NotifMode.entries.firstOrNull { it.name == prefs.getString("notif_mode", null) } ?: NotifMode.AllExceptBlocked)
    val notifMode: StateFlow<NotifMode> = _notifMode

    fun setNotifMode(mode: NotifMode) {
        prefs.edit().putString("notif_mode", mode.name).apply()
        _notifMode.value = mode
    }

    /** Apps whose notifications are NOT mirrored in [NotifMode.AllExceptBlocked]. */
    private val _blockedApps = MutableStateFlow(prefs.getStringSet("blocked_apps", emptySet()) ?: emptySet())
    val blockedApps: StateFlow<Set<String>> = _blockedApps

    /** Apps whose notifications ARE mirrored in [NotifMode.OnlyAllowed]. */
    private val _allowedApps = MutableStateFlow(prefs.getStringSet("allowed_apps", emptySet()) ?: emptySet())
    val allowedApps: StateFlow<Set<String>> = _allowedApps

    /** Switches [pkg] on or off in the list the current mode uses. */
    fun setAppMirrored(pkg: String, mirrored: Boolean) {
        if (_notifMode.value == NotifMode.OnlyAllowed) {
            val next = if (mirrored) _allowedApps.value + pkg else _allowedApps.value - pkg
            prefs.edit().putStringSet("allowed_apps", next).apply()
            _allowedApps.value = next
        } else {
            val next = if (mirrored) _blockedApps.value - pkg else _blockedApps.value + pkg
            prefs.edit().putStringSet("blocked_apps", next).apply()
            _blockedApps.value = next
        }
    }

    fun mirrors(pkg: String) = NotifFilter.mirrored(pkg, _notifMode.value, _blockedApps.value, _allowedApps.value)

    /** Also mirror secret-visibility and work-profile notifications (off: they stay on the phone). */
    private val _mirrorPrivate = MutableStateFlow(prefs.getBoolean("notif_private", false))
    val mirrorPrivate: StateFlow<Boolean> = _mirrorPrivate

    fun setMirrorPrivate(on: Boolean) {
        prefs.edit().putBoolean("notif_private", on).apply()
        _mirrorPrivate.value = on
    }

    /** Packages seen posting notifications, so the app picker can list apps without a launcher icon. */
    private var seen: Set<String> = prefs.getStringSet("notif_seen", emptySet()) ?: emptySet()
    val seenApps: Set<String> get() = seen

    fun noteNotifying(pkg: String) {
        if (pkg in seen) return
        seen = seen + pkg
        prefs.edit().putStringSet("notif_seen", seen).apply()
    }

    /** The laptop offer from the last scanned QR code (kept until pairing with it succeeds). */
    private val _offer = MutableStateFlow(prefs.getString("offer", null)?.let { dev.nullsect0r.edex.link.proto.PairUri.parse(it) })
    val offer: StateFlow<dev.nullsect0r.edex.link.proto.PairUri?> = _offer

    fun setOffer(o: dev.nullsect0r.edex.link.proto.PairUri?) {
        prefs.edit().putString("offer", o?.toUri()).apply()
        _offer.value = o
    }

    /**
     * The stored pairing was dropped because this phone's link key is missing (restored backup, new phone):
     * clear what was bound to it and keep a message for the settings page ([takeResetReason]).
     */
    fun onKeyLost(context: Context) {
        setOffer(null)
        runCatching { LinkCompanion.disassociateAll(context) }
        context.getSharedPreferences("edex_link_sms", Context.MODE_PRIVATE).edit().clear().apply()
        prefs.edit().putString("reset_reason", RESET_KEY_LOST).apply()
    }

    /** Why the pairing was reset behind the user's back, once (null: it wasn't). */
    fun takeResetReason(): String? = prefs.getString("reset_reason", null)?.also { prefs.edit().remove("reset_reason").apply() }

    var associationId: Int
        get() = prefs.getInt("cdm_association", -1)
        set(v) = prefs.edit().putInt("cdm_association", v).apply()

    companion object {
        const val RESET_KEY_LOST = "eDEX Link was reset: this phone's link key is missing (restored from a backup or moved " +
            "to a new phone). Remove the old pairing on the laptop and pair again with a new code."
        @Volatile private var instance: LinkSettings? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: LinkSettings(context.applicationContext).also { instance = it }
        }
    }
}

enum class NotifMode(val label: String) {
    AllExceptBlocked("Mirror all apps except the ones switched off"),
    OnlyAllowed("Only the apps switched on"),
}

object NotifFilter {
    /** Whether [pkg]'s notifications go to the laptop under [mode]. */
    fun mirrored(pkg: String, mode: NotifMode, blocked: Set<String>, allowed: Set<String>): Boolean = when (mode) {
        NotifMode.AllExceptBlocked -> pkg !in blocked
        NotifMode.OnlyAllowed -> pkg in allowed
    }

    /**
     * Whether a notification marked secret ([secret]) or posted in another profile ([otherProfile], e.g. the
     * work profile) may leave the phone: only with [mirrorPrivate] on. Ordinary notifications always may.
     */
    fun privacyAllows(secret: Boolean, otherProfile: Boolean, mirrorPrivate: Boolean): Boolean =
        mirrorPrivate || (!secret && !otherProfile)
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Call alerts (PROTOCOL §9.8): ringing / offhook / idle from the phone state, the caller's name from the
// dialer's call notification (no call-log permission). call.silence mutes the ringer for this call.
package dev.nullsect0r.edex.link.features

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import de.mm20.launcher2.notifications.NotificationHooks
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class CallAlerts(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    private val tm = context.getSystemService(TelephonyManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private var callback: Any? = null
    private var mutedRing = false

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 31) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = report(state)
            }
            tm.registerTelephonyCallback(context.mainExecutor, cb); callback = cb
        } else {
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = report(state)
            }
            @Suppress("DEPRECATION") tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE); callback = l
        }
    }

    fun stop() {
        when (val c = callback) {
            is TelephonyCallback -> if (Build.VERSION.SDK_INT >= 31) tm.unregisterTelephonyCallback(c)
            is PhoneStateListener -> @Suppress("DEPRECATION") tm.listen(c, PhoneStateListener.LISTEN_NONE)
        }
        callback = null
    }

    private fun callerName(): String? = NotificationHooks.active()
        .firstOrNull { it.notification.category == Notification.CATEGORY_CALL }
        ?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun report(state: Int) {
        if (state == TelephonyManager.CALL_STATE_IDLE && mutedRing) {
            runCatching { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0) }
            mutedRing = false
        }
        if (!enabled() || !session.peerSupports("calls")) return
        val s = when (state) { TelephonyManager.CALL_STATE_RINGING -> "ringing"; TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"; else -> "idle" }
        // The dialer posts its call notification (the caller's name) a moment after the state changes.
        if (s == "ringing") { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ sendState(s) }, 800); return }
        sendState(s)
    }

    private fun sendState(s: String) {
        session.send("call.state", buildJsonObject {
            put("state", JsonPrimitive(s)); put("name", callerName()?.let { JsonPrimitive(it) } ?: JsonNull); put("number", JsonNull)
        })
    }

    /** call.silence: mute the ringer until the call ends. */
    fun silence() {
        mutedRing = runCatching { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0); true }.getOrDefault(false)
    }
}

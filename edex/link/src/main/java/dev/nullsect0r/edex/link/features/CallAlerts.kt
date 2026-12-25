// SPDX-License-Identifier: AGPL-3.0-or-later
// Call alerts (PROTOCOL §9.8): ringing / offhook / idle from the phone state, the caller's name from the
// dialer's call notification. The number comes from the phone-state broadcast, which carries it only when
// READ_CALL_LOG is granted (declared in the GitHub build only; Play sends `number: null`); with READ_CONTACTS
// the number also gives a name when the dialer's notification has none. call.silence mutes the ringer while a
// call rings, until that call ends; the mute is remembered across restarts so the ringer is never left muted.
package dev.nullsect0r.edex.link.features

import android.Manifest
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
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
    @Volatile private var callback: Any? = null
    private val prefs = context.getSharedPreferences("edex_link_calls", Context.MODE_PRIVATE)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingRinging: Runnable? = null
    private var state = TelephonyManager.CALL_STATE_IDLE
    /** We muted STREAM_RING (call.silence) and haven't unmuted yet; persisted in case the process dies mid-call. */
    private var mutedRing: Boolean
        get() = prefs.getBoolean("muted_ring", false)
        set(v) { prefs.edit().putBoolean("muted_ring", v).apply() }
    @Volatile private var number: String? = null

    /** ACTION_PHONE_STATE_CHANGED: EXTRA_INCOMING_NUMBER is present only with READ_CALL_LOG. */
    private val numberReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            @Suppress("DEPRECATION")
            when (i.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                TelephonyManager.EXTRA_STATE_IDLE -> number = null
                else -> i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() }?.let { number = it }
            }
        }
    }
    private var numberRegistered = false

    fun start() {
        // A mute left over from a call that ended while we weren't running.
        if (mutedRing && runCatching { @Suppress("DEPRECATION") tm.callState }.getOrDefault(TelephonyManager.CALL_STATE_IDLE) == TelephonyManager.CALL_STATE_IDLE) unmute()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        if (granted(Manifest.permission.READ_CALL_LOG)) {
            ContextCompat.registerReceiver(context, numberReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            numberRegistered = true
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = report(state)
            }
            tm.registerTelephonyCallback(context.mainExecutor, cb); callback = cb
        } else main.post {
            // Before Android 12 the listener binds to the constructing thread's looper: build it on main (the
            // runtime starts on a background thread). Posted, so a stop() queued after it still undoes it.
            runCatching {
                @Suppress("DEPRECATION")
                val l = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = report(state)
                }
                @Suppress("DEPRECATION") tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE); callback = l
            }
        }
    }

    fun stop() {
        // The SDK check comes first: on Android 8-11 even an `is TelephonyCallback` test loads a class that
        // doesn't exist there (NoClassDefFoundError, crashing the launcher whenever the link service stops).
        if (Build.VERSION.SDK_INT >= 31) { runCatching { Api31.unregister(tm, callback) }; callback = null }
        else main.post {
            (callback as? PhoneStateListener)?.let { @Suppress("DEPRECATION") runCatching { tm.listen(it, PhoneStateListener.LISTEN_NONE) } }
            callback = null
        }
        if (numberRegistered) runCatching { context.unregisterReceiver(numberReceiver) }
        numberRegistered = false
        pendingRinging?.let { main.removeCallbacks(it) }; pendingRinging = null
        unmute()
    }

    private fun unmute() {
        if (!mutedRing) return
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0) }
        mutedRing = false
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** A contact's name for [n], only with READ_CONTACTS. */
    private fun contactName(n: String): String? = if (!granted(Manifest.permission.READ_CONTACTS)) null else runCatching {
        context.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(n)),
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun callerName(): String? = NotificationHooks.active()
        .firstOrNull { it.notification.category == Notification.CATEGORY_CALL }
        ?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun report(state: Int) {
        this.state = state
        // A "ringing" still waiting for the caller's name must not arrive after the call was answered or ended.
        pendingRinging?.let { main.removeCallbacks(it) }; pendingRinging = null
        if (state == TelephonyManager.CALL_STATE_IDLE) unmute()
        if (!enabled() || !session.peerSupports("calls")) return
        val s = when (state) { TelephonyManager.CALL_STATE_RINGING -> "ringing"; TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"; else -> "idle" }
        // The dialer posts its call notification (the caller's name) a moment after the state changes.
        if (s == "ringing") {
            val r = Runnable { pendingRinging = null; if (this.state == TelephonyManager.CALL_STATE_RINGING) sendState(s) }
            pendingRinging = r; main.postDelayed(r, 800); return
        }
        sendState(s)
    }

    private fun sendState(s: String) {
        val num = if (s == "idle") null else number
        val name = if (s == "idle") null else callerName() ?: num?.let { contactName(it) }
        session.send("call.state", buildJsonObject {
            put("state", JsonPrimitive(s)); put("name", name?.let { JsonPrimitive(it) } ?: JsonNull)
            put("number", num?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }

    /** call.silence: mute the ringer until the call ends; only while a call is actually ringing. */
    fun silence() = main.post {
        if (state != TelephonyManager.CALL_STATE_RINGING || callback == null) return@post
        if (runCatching { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0) }.isSuccess) mutedRing = true
    }
}

/** Kept out of [CallAlerts]' own bytecode paths that run on Android 8-11. */
@androidx.annotation.RequiresApi(31)
private object Api31 {
    fun unregister(tm: TelephonyManager, c: Any?) { (c as? TelephonyCallback)?.let(tm::unregisterTelephonyCallback) }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Media control (PROTOCOL §9.7): the phone's media sessions → media.state (via the launcher's notification
// listener, which grants access to active sessions); media.control from the laptop drives them. The
// laptop's players (media.state from the laptop) show as a notification with prev / play-pause / next.
package dev.nullsect0r.edex.link.features

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class MediaBridge(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private val msm = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context.packageName, "de.mm20.launcher2.notifications.NotificationService")
    private var controllers: List<MediaController> = emptyList()
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = schedule()
        override fun onMetadataChanged(metadata: MediaMetadata?) = schedule()
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> rebind(list ?: emptyList()) }
    private var lastSent: String? = null
    private val sendState = Runnable { send() }

    fun start() {
        instance = this
        runCatching {
            msm.addOnActiveSessionsChangedListener(sessionsListener, listener, main)
            rebind(msm.getActiveSessions(listener))
        } // fails without notification access: media just stays off
    }

    fun stop() {
        runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        controllers.forEach { it.unregisterCallback(callback) }
        controllers = emptyList()
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun rebind(list: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(callback) }
        controllers = list.filter { it.packageName != context.packageName }
        controllers.forEach { it.registerCallback(callback, main) }
        schedule()
    }

    fun refresh() { lastSent = null; schedule() }

    private fun schedule() { main.removeCallbacks(sendState); main.postDelayed(sendState, 400) }

    private fun send() {
        if (!enabled() || !session.peerSupports("media")) return
        val sessions = JsonArray(controllers.map { c ->
            val md = c.metadata; val st = c.playbackState
            val actions = st?.actions ?: 0L
            buildJsonObject {
                put("id", JsonPrimitive(c.packageName))
                put("app", JsonPrimitive(runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(c.packageName, 0)).toString() }.getOrDefault(c.packageName)))
                put("title", JsonPrimitive(md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""))
                put("artist", JsonPrimitive(md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""))
                put("album", JsonPrimitive(md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""))
                put("playing", JsonPrimitive(st?.state == PlaybackState.STATE_PLAYING))
                put("position_ms", JsonPrimitive(st?.position ?: 0))
                put("duration_ms", JsonPrimitive(md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0))
                put("can", JsonArray(buildList {
                    if (actions and PlaybackState.ACTION_PLAY != 0L) add("play")
                    if (actions and PlaybackState.ACTION_PAUSE != 0L) add("pause")
                    if (actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L) add("next")
                    if (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L) add("prev")
                    if (actions and PlaybackState.ACTION_SEEK_TO != 0L) add("seek")
                }.map { JsonPrimitive(it) }))
            }
        })
        val body = buildJsonObject { put("sessions", sessions) }
        // Position alone changes constantly; only send when something else changed.
        val key = JsonArray(sessions.map { s -> JsonObject(s.jsonObject.filterKeys { it != "position_ms" }) }).toString()
        if (key == lastSent) return
        lastSent = key
        session.send("media.state", body)
    }

    /** media.control from the laptop. */
    fun control(b: JsonObject) {
        val c = controllers.firstOrNull { it.packageName == b["id"]?.jsonPrimitive?.content } ?: controllers.firstOrNull() ?: return
        val t = c.transportControls
        when (b["action"]?.jsonPrimitive?.content) {
            "play" -> t.play(); "pause" -> t.pause(); "next" -> t.skipToNext(); "prev" -> t.skipToPrevious()
            "toggle" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            "seek" -> b["position_ms"]?.jsonPrimitive?.longOrNull?.let { t.seekTo(it) }
        }
    }

    /** The laptop's players → a compact notification with controls. */
    fun showLaptop(b: JsonObject) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val s = (b["sessions"] as? JsonArray)?.firstOrNull()?.jsonObject
        if (s == null || !enabled()) { nm.cancel(NOTIFICATION_ID); return }
        laptopSession = s["id"]?.jsonPrimitive?.content
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Laptop media", NotificationManager.IMPORTANCE_LOW))
        fun action(a: String, code: Int) = PendingIntent.getBroadcast(context, code,
            Intent(context, ControlReceiver::class.java).putExtra("action", a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val playing = s["playing"]?.jsonPrimitive?.content == "true"
        nm.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(s["title"]?.jsonPrimitive?.content ?: "Laptop")
            .setContentText(listOfNotNull(s["artist"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }, "on the laptop").joinToString(" · "))
            .setSilent(true).setOngoing(playing)
            .addAction(android.R.drawable.ic_media_previous, "Previous", action("prev", 11))
            .addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (playing) "Pause" else "Play", action("toggle", 12))
            .addAction(android.R.drawable.ic_media_next, "Next", action("next", 13))
            .build())
    }

    private var laptopSession: String? = null

    class ControlReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val me = instance ?: return
            me.session.send("media.control", buildJsonObject {
                put("id", me.laptopSession?.let { JsonPrimitive(it) } ?: JsonNull)
                put("action", JsonPrimitive(intent.getStringExtra("action") ?: "toggle")); put("position_ms", JsonNull)
            })
        }
    }

    companion object {
        private const val CHANNEL = "edex_link_media"
        private const val NOTIFICATION_ID = 4785
        @Volatile private var instance: MediaBridge? = null
    }
}

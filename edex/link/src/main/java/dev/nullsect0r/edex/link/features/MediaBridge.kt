// SPDX-License-Identifier: AGPL-3.0-or-later
// Media control (PROTOCOL §9.7): the phone's media sessions → media.state (via the launcher's notification
// listener, which grants access to active sessions); media.control from the laptop drives them. The
// laptop's players (media.state from the laptop) show as one MediaStyle notification backed by our own
// MediaSession (title, artist, prev / play-pause / next, seek when the player allows it); its buttons send
// media.control. Our session is skipped when the phone's sessions are reported, so nothing echoes back.
package dev.nullsect0r.edex.link.features

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    private var lastPositions: List<Long> = emptyList()
    private var lastSentAt = 0L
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
        main.removeCallbacks(sendState)
        if (instance === this) instance = null
        // Our own session is always released; the shared notification only if no newer bridge took over.
        main.post { hideLaptop(cancelNotification = instance == null) }
    }

    /** The link went down: drop the laptop's notification (it comes back with the next media.state). */
    fun onDisconnected() = main.post { laptopPrevious = emptyList(); hideLaptop() }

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
                put("position_ms", JsonPrimitive(positionNow(st)))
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
        // Position alone changes constantly; only send when something else changed or it jumped (a seek).
        val key = JsonArray(sessions.map { s -> JsonObject(s.jsonObject.filterKeys { it != "position_ms" }) }).toString()
        val now = SystemClock.elapsedRealtime()
        val positions = sessions.map { it.jsonObject["position_ms"]?.jsonPrimitive?.longOrNull ?: 0L }
        val playing = sessions.map { it.jsonObject["playing"]?.jsonPrimitive?.content == "true" }
        val jumped = positions.size != lastPositions.size || positions.indices.any { i ->
            kotlin.math.abs(positions[i] - (lastPositions[i] + if (playing[i]) now - lastSentAt else 0L)) > 2000
        }
        if (key == lastSent && !jumped) return
        lastSent = key; lastPositions = positions; lastSentAt = now
        session.send("media.state", body)
    }

    /** Where playback is now (the state's position is as of its last update; it moves on while playing). */
    private fun positionNow(st: PlaybackState?): Long {
        if (st == null) return 0
        if (st.state != PlaybackState.STATE_PLAYING || st.lastPositionUpdateTime <= 0) return st.position
        return st.position + ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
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

    // ---- laptop → phone: a MediaStyle notification backed by a MediaSession ---------------------------

    private var laptopSession: MediaSession? = null
    private var laptopPrevious: List<LaptopMediaModel> = emptyList()
    private var shown: LaptopMediaModel? = null

    private val laptopCallback = object : MediaSession.Callback() {
        override fun onPlay() = sendControl("play")
        override fun onPause() = sendControl("pause")
        override fun onSkipToNext() = sendControl("next")
        override fun onSkipToPrevious() = sendControl("prev")
        override fun onSeekTo(pos: Long) = sendControl("seek", pos)
        override fun onStop() = sendControl("pause")
    }

    private fun sendControl(action: String, position: Long? = null) {
        val id = shown?.id ?: return
        // Offline, a control would be queued and replayed on the laptop much later: drop it and the notification.
        if (session.active == null) { main.post { hideLaptop() }; return }
        session.send("media.control", buildJsonObject {
            put("id", JsonPrimitive(id)); put("action", JsonPrimitive(action))
            put("position_ms", position?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }

    /** media.state from the laptop: show the most recent playing session (one notification). */
    fun showLaptop(b: JsonObject) = main.post {
        if (instance !== this) return@post // stopped
        val now = LaptopMedia.parse(b)
        val pick = if (enabled()) LaptopMedia.pick(laptopPrevious, now, shown?.id) else null
        laptopPrevious = now
        if (pick == null) { hideLaptop(); return@post }
        shown = pick
        val ms = laptopSession ?: MediaSession(context, "edexlink-laptop").also { it.setCallback(laptopCallback, main); laptopSession = it }
        ms.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, pick.title.ifBlank { pick.app.ifBlank { "Laptop" } })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, pick.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, pick.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, if (pick.canSeek) pick.durationMs else -1L)
            .build())
        ms.setPlaybackState(PlaybackState.Builder()
            .setActions(pick.sessionActions)
            .setState(if (pick.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, pick.positionMs,
                if (pick.playing) 1f else 0f, SystemClock.elapsedRealtime())
            .build())
        ms.isActive = true

        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Laptop media", NotificationManager.IMPORTANCE_LOW))
        fun intent(a: String, code: Int) = PendingIntent.getBroadcast(context, code,
            Intent(context, ControlReceiver::class.java).putExtra("action", a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(pick.title.ifBlank { "Laptop" })
            .setContentText(pick.subtitle)
            .setSubText(pick.app.ifBlank { null })
            .setOngoing(pick.playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
        pick.buttons.forEachIndexed { i, a ->
            val (icon, label) = when (a) {
                "prev" -> android.R.drawable.ic_media_previous to "Previous"
                "next" -> android.R.drawable.ic_media_next to "Next"
                "pause" -> android.R.drawable.ic_media_pause to "Pause"
                else -> android.R.drawable.ic_media_play to "Play"
            }
            n.addAction(Notification.Action.Builder(Icon.createWithResource(context, icon), label, intent(a, 11 + i)).build())
        }
        n.setStyle(Notification.MediaStyle().setMediaSession(ms.sessionToken)
            .setShowActionsInCompactView(*pick.buttons.indices.toList().toIntArray()))
        nm.notify(NOTIFICATION_ID, n.build())
    }

    private fun hideLaptop(cancelNotification: Boolean = true) {
        shown = null
        if (cancelNotification) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        laptopSession?.run { isActive = false; release() }
        laptopSession = null
    }

    /** Notification buttons (Android 12 and older use these; newer ones drive the MediaSession). */
    class ControlReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            instance?.sendControl(intent.getStringExtra("action") ?: "toggle")
        }
    }

    companion object {
        private const val CHANNEL = "edex_link_media"
        private const val NOTIFICATION_ID = 4785
        @Volatile private var instance: MediaBridge? = null
    }
}

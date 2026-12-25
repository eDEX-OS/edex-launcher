// SPDX-License-Identifier: AGPL-3.0-or-later
// Background connection while the launcher process lives: device channel (notify requests) and,
// if enabled, notifications for questions, milestones and Aetheris deliveries from the stream. Both are held
// only while the screen is on (plus a grace); with the screen off a periodic catch-up replays the stream
// (AetherisLive.kt: the server's 15-s pings would otherwise wake the phone ~5,800 times a day per stream).
package dev.nullsect0r.edex.aetheris

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject

object AetherisRuntime {
    const val ACTION_CHAT = "dev.nullsect0r.edex.AETHERIS_CHAT"
    const val EXTRA_QUERY = "query"
    private const val TAG = "EdexAetheris"
    private const val CHANNEL = "aetheris"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO +
        CoroutineExceptionHandler { _, e -> Log.w(TAG, "runtime", e) })
    private var job: Job? = null

    /** Screen state and when it last went off (AetherisLivePolicy). */
    private data class Screen(val on: Boolean, val offAtMs: Long)
    private val screen = MutableStateFlow(Screen(true, 0L))
    /** A tick that re-evaluates [isLive] when the grace runs out. */
    private val graceTick = MutableStateFlow(0L)
    /** Whether the channel and the stream are held now (the catch-up job skips while true). */
    @Volatile var isLive = true; private set
    private var screenReceiver: android.content.BroadcastReceiver? = null

    private fun watchScreen(app: Context) {
        if (screenReceiver != null) return
        val interactive = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        screen.value = Screen(interactive, if (interactive) 0L else System.currentTimeMillis() - AetherisLivePolicy.GRACE_MS)
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_ON -> screen.value = Screen(true, 0L)
                    Intent.ACTION_SCREEN_OFF -> screen.value = Screen(false, System.currentTimeMillis())
                }
            }
        }
        ContextCompat.registerReceiver(app, r, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = r
    }

    fun chatIntent(context: Context, query: String? = null): Intent =
        Intent(ACTION_CHAT).setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { if (query != null) putExtra(EXTRA_QUERY, query) }

    /**
     * Idempotent, any thread. Runs the loops whenever the launcher is paired. The store (encrypted prefs, the
     * KeyStore) opens inside the coroutine, never on the caller's thread.
     */
    @Synchronized fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        runCatching { watchScreen(app) }.onFailure { Log.w(TAG, "screen receiver", it) }
        job = scope.launch {
            val store = AetherisStore.get(app)
            store.session.collectLatest {
                // Paired, unpaired or signed out: the widget shows it now, not at its next 30-minute update.
                launch { refreshWidget(app) }
                if (!store.paired.value) { AetherisCatchUpWorker.cancel(app); return@collectLatest }
                val client = AetherisClient.get(store)
                runCatching { client.rotateIfDue() }.onFailure { Log.w(TAG, "rotate", it) }
                AetherisCatchUpWorker.schedule(app)
                // The grace after screen-off runs out by itself: tick then so [live] re-evaluates.
                launch { screen.collectLatest { sc -> AetherisLivePolicy.msUntilNotLive(sc.on, sc.offAtMs, System.currentTimeMillis())?.let { delay(it + 50); graceTick.value++ } } }
                // The widget isn't visible with the screen off: refresh while it's on, and at once when it turns on.
                launch { screen.map { it.on }.distinctUntilChanged().collectLatest { on -> while (on && isActive) { refreshWidget(app); delay(15 * 60_000L) } } }
                combine(screen, graceTick) { sc, _ -> AetherisLivePolicy.live(sc.on, sc.offAtMs, System.currentTimeMillis()) }
                    .distinctUntilChanged()
                    .collectLatest { live ->
                        isLive = live
                        if (!live) { Log.d(TAG, "screen off: channel and stream closed until the screen is on"); return@collectLatest }
                        launch { loop("channel") { client.channel("notify") { onChannel(app, client, it) } } }
                        launch { streamLoop(app, store, client) }
                    }
            }
        }
    }

    private suspend fun refreshWidget(app: Context) {
        runCatching { AetherisWidget.refreshAll(app) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "widget", it) }
    }

    /**
     * The notification stream, only while it's worth anything: notifications on and the Aetheris app not
     * installed (the app gets the same events and notifies itself; everything here would be dropped). Each open
     * stream is pinged by the server every 15 s, which keeps the radio awake (so it runs only while live, see
     * AetherisLive.kt). After a pause the stream starts
     * from now rather than replaying what the app already showed.
     */
    private suspend fun CoroutineScope.streamLoop(app: Context, store: AetherisStore, client: AetherisClient) {
        var paused = false
        loop("stream") {
            if (!store.notifications || AetherisLinks.appInstalled(app)) { paused = true; delay(60_000) }
            else {
                val from = if (paused) null else store.lastEventId.takeIf { it > 0 }
                paused = false
                client.stream(from) { onStream(app, store, it) }
            }
        }
    }

    /**
     * Screen-off catch-up (AetherisCatchUpWorker): replays the stream since the last event seen into
     * notifications, then closes. Never replays history: without a last event it only records where now is.
     */
    suspend fun catchUp(app: Context, store: AetherisStore, client: AetherisClient) {
        val since = store.lastEventId
        if (since <= 0) { client.newestEventId()?.let { store.lastEventId = it }; return }
        withTimeoutOrNull(AetherisLivePolicy.CATCH_UP_MAX_MS) { client.replay(since) { onStream(app, store, it) } }
    }

    private suspend fun CoroutineScope.loop(name: String, block: suspend () -> Unit) {
        var backoff = 2_000L
        while (isActive) {
            try {
                block(); backoff = 2_000L
            } catch (e: AetherisException) {
                Log.w(TAG, "$name: ${e.status} ${e.message}")
                // A real sign-out bumps the session and cancels this loop; a 401 for a just-rotated
                // token is retried with the new one.
                if (e.status == 403) return
            } catch (e: Exception) {
                Log.w(TAG, "$name: ${e.message}")
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(120_000L)
        }
    }

    private suspend fun onChannel(context: Context, client: AetherisClient, ev: SseEvent) {
        if (ev.event != "request") return
        val d = ev.data["data"]?.jsonObject ?: return
        val rid = d.str("rid") ?: return
        val action = d.str("action")
        if (action == "notify") {
            val args = d["args"]?.jsonObject
            // The launcher's own device-channel requests always notify (the app doesn't get these).
            notify(context, rid.hashCode(), args?.str("title") ?: "Aetheris", args?.str("body") ?: "",
                high = args?.str("urgency") == "high", thread = AetherisLinks.normaliseThread(args?.str("thread")))
            client.result(rid, "approved")
        } else {
            client.result(rid, "error", "eDEX Launcher only accepts notify requests")
        }
    }

    private fun onStream(context: Context, store: AetherisStore, ev: SseEvent) {
        ev.id?.let { store.lastEventId = it }
        if (ev.id == null) return // live deltas
        val d = ev.data["data"]?.jsonObject ?: return
        val thread = ev.data.str("thread") ?: "main"
        // Stream notifications belong to the Aetheris app when it's installed (it gets the same stream as its
        // own device); checked at the moment of notifying, never cached.
        if (AetherisLinks.appInstalled(context)) return
        when (ev.data.str("kind")) {
            "question" -> notify(context, (d.str("qid") ?: thread).hashCode(),
                d.str("project") ?: "Aetheris", d.str("question") ?: "", high = true,
                thread = AetherisLinks.normaliseThread(d.str("project")?.let { "project:$it" } ?: thread))
            "notice" -> if (d.str("source") == "worker_note") notify(context, ev.id.hashCode(),
                thread.removePrefix("project:"), d.str("text") ?: "", high = d.str("urgency") in setOf("urgent", "critical"),
                thread = AetherisLinks.normaliseThread(thread))
            "message" -> if (d.str("role") == "assistant" && d.str("urgency") != null && thread == "main")
                notify(context, ev.id.hashCode(), store.instanceName, d.str("text") ?: "", high = false, thread = "main")
        }
    }

    fun notify(context: Context, id: Int, title: String, body: String, high: Boolean, thread: String = "main") {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED && android.os.Build.VERSION.SDK_INT >= 33) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.aetheris_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        // Tapping opens the conversation behind it: the app on that thread, else the launcher's sheet.
        // One request code per notification so each keeps its own target.
        val pi = PendingIntent.getActivity(
            context, id, AetherisLinks.openIntent(context, thread),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (high) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .setAutoCancel(true)
            // The lock screen shows only that something arrived, never the text.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("Aetheris: new message")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
            )
            .build()
        NotificationManagerCompat.from(context).notify(id, n)
    }
}

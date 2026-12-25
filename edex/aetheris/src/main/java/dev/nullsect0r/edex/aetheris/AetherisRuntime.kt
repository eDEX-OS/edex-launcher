// SPDX-License-Identifier: AGPL-3.0-or-later
// Background connection while the launcher process lives: device channel (notify requests) and,
// if enabled, notifications for questions, milestones and Aetheris deliveries from the stream.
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
import kotlinx.coroutines.flow.collectLatest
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
        job = scope.launch {
            val store = AetherisStore.get(app)
            store.session.collectLatest {
                // Paired, unpaired or signed out: the widget shows it now, not at its next 30-minute update.
                launch { refreshWidget(app) }
                if (!store.paired.value) return@collectLatest
                val client = AetherisClient.get(store)
                runCatching { client.rotateIfDue() }.onFailure { Log.w(TAG, "rotate", it) }
                launch { loop("channel") { client.channel("notify") { onChannel(app, client, it) } } }
                launch { streamLoop(app, store, client) }
                launch { while (isActive) { delay(15 * 60_000L); refreshWidget(app) } }
            }
        }
    }

    private suspend fun refreshWidget(app: Context) {
        runCatching { AetherisWidget.refreshAll(app) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "widget", it) }
    }

    /**
     * The notification stream, only while it's worth anything: notifications on and the Aetheris app not
     * installed (the app gets the same events and notifies itself; everything here would be dropped). Each open
     * stream is pinged by the server every 15 s, which keeps the radio awake. After a pause the stream starts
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

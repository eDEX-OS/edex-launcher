// SPDX-License-Identifier: AGPL-3.0-or-later
// When the launcher holds its Aetheris connections open, and the catch-up job that covers the rest.
//
// The server pings every open SSE response every 15 s (`: ping`, docs/protocol.md; `ping_s` in the channel's
// hello is informational, there is no parameter to lengthen it). Each ping is a packet that wakes the phone
// from suspend and the cellular radio with it: two held streams are ~11,500 wakeups a day. So both streams
// are held only while the screen is on (and for a short grace after it goes off); with the screen off the
// stream's notifications come from a periodic catch-up that replays the stream from the last event seen.
package dev.nullsect0r.edex.aetheris

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Pure decisions (unit-tested). */
object AetherisLivePolicy {
    /** Streams stay open this long after the screen went off (a glance at a notification, a short lock). */
    const val GRACE_MS = 2 * 60_000L
    /** The catch-up job's period (WorkManager's minimum; Doze batches it further). */
    const val CATCH_UP_MINUTES = 15L
    /** A catch-up stops at the first ping after the replay, or after this long. */
    const val CATCH_UP_MAX_MS = 25_000L

    /** Hold the device channel and the stream: screen on, or off for less than [GRACE_MS]. */
    fun live(screenOn: Boolean, screenOffAtMs: Long, nowMs: Long): Boolean =
        screenOn || nowMs - screenOffAtMs < GRACE_MS

    /** Milliseconds until [live] turns false by itself, or null when only the screen can change it. */
    fun msUntilNotLive(screenOn: Boolean, screenOffAtMs: Long, nowMs: Long): Long? =
        if (screenOn) null else (screenOffAtMs + GRACE_MS - nowMs).coerceAtLeast(0)

    /** The live stream at all (else paused): notifications on and the Aetheris app (which notifies itself) absent. */
    fun streamWanted(notifications: Boolean, appInstalled: Boolean): Boolean = notifications && !appInstalled

    /** The catch-up job does a replay now: paired, the stream wanted, and not live (the live stream covers it). */
    fun catchUpNow(paired: Boolean, streamWanted: Boolean, live: Boolean): Boolean = paired && streamWanted && !live
}

/** Every [AetherisLivePolicy.CATCH_UP_MINUTES] while paired: replays missed stream events into notifications. */
class AetherisCatchUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val store = AetherisStore.get(app)
        if (!store.paired.value) { cancel(app); return Result.success() }
        if (!AetherisLivePolicy.catchUpNow(true, AetherisLivePolicy.streamWanted(store.notifications, AetherisLinks.appInstalled(app)),
                AetherisRuntime.isLive)) return Result.success()
        runCatching { AetherisRuntime.catchUp(app, store, AetherisClient.get(store)) }
            .onFailure { Log.w("EdexAetheris", "catch-up: ${it.message}") }
        return Result.success()
    }

    companion object {
        private const val NAME = "edex-aetheris-catch-up"

        fun schedule(context: Context) = runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AetherisCatchUpWorker>(AetherisLivePolicy.CATCH_UP_MINUTES, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }

        fun cancel(context: Context) = runCatching { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
}

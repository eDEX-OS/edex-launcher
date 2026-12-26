// SPDX-License-Identifier: AGPL-3.0-or-later
// Periodically (RelayPolicy.periodicMinutes, PLAN §3.7): look at the relay when no other link is up, instead of
// holding its socket. The period follows charging and whether a link is up (LinkManager reschedules on changes).
package dev.nullsect0r.edex.link.net

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.nullsect0r.edex.link.LinkRuntime
import dev.nullsect0r.edex.link.LinkService
import java.util.concurrent.TimeUnit

class RelayCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!LinkRuntime.paired(applicationContext)) { cancel(applicationContext); return Result.success() }
        // The service normally runs; if Android stopped it, try to bring it back (may be refused in the background).
        // Waits for the check itself: the job's wakelock is what keeps the CPU up for it in Doze.
        if (!LinkRuntime.relayCheckAndWait(RelayPolicy.Trigger.Periodic, CHECK_TIMEOUT_MS)) runCatching { LinkService.startIfPaired(applicationContext) }
        return Result.success()
    }

    companion object {
        private const val NAME = "edex-link-relay-check"
        /** Register (if needed) + connect + auth + the look itself; bounded well under the job's 10 minutes. */
        private const val CHECK_TIMEOUT_MS = 45_000L

        /** The period last enqueued by this process (0: none), so unchanged states don't rewrite the job. */
        @Volatile private var scheduledMinutes = 0L

        /**
         * (Re)schedules with [minutes]. UPDATE keeps the job's last run, so a changed period applies from it
         * rather than restarting the count (a flapping link can't keep postponing the look).
         */
        @Synchronized fun schedule(context: Context, minutes: Long) = runCatching {
            if (minutes == scheduledMinutes) return@runCatching
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<RelayCheckWorker>(minutes, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
            scheduledMinutes = minutes
        }

        @Synchronized fun cancel(context: Context) = runCatching { scheduledMinutes = 0; WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
}

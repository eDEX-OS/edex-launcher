// SPDX-License-Identifier: AGPL-3.0-or-later
// Every 15 minutes (PLAN §3.7): look at the relay when no other link is up, instead of holding its socket.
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

        fun schedule(context: Context) = runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RelayCheckWorker>(RelayPolicy.PERIODIC_MINUTES, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }

        fun cancel(context: Context) = runCatching { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
}

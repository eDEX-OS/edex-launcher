// SPDX-License-Identifier: AGPL-3.0-or-later
// Bounds blocking I/O that has no timeout of its own (BluetoothSocket.connect, reads on a Bluetooth stream):
// after the deadline the resource is closed from a timer thread, which makes the blocked call throw.
package dev.nullsect0r.edex.link.net

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object Watchdog {
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "edex-link-watchdog").apply { isDaemon = true }
    }

    /**
     * Runs [block]; if it hasn't returned after [timeoutMs], calls [abort] (close the socket). A block that
     * then fails is reported as an IOException "[what] timed out".
     */
    fun <T> guard(timeoutMs: Long, what: String, abort: () -> Unit, block: () -> T): T {
        val fired = AtomicBoolean(false)
        val task = timer.schedule({ fired.set(true); runCatching(abort) }, timeoutMs, TimeUnit.MILLISECONDS)
        try {
            return block()
        } catch (e: Exception) {
            if (fired.get()) throw IOException("$what timed out after ${timeoutMs / 1000} s", e)
            throw e
        } finally { task.cancel(false) }
    }
}

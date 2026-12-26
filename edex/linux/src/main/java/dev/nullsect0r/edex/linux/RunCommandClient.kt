// SPDX-License-Identifier: AGPL-3.0-or-later
// Runs a command in Termux through its RUN_COMMAND service and waits for the result PendingIntent.
package dev.nullsect0r.edex.linux

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** One RUN_COMMAND invocation. [path] must be absolute (Termux doesn't search PATH). */
data class RunCommandSpec(
    val path: String,
    val arguments: List<String> = emptyList(),
    val background: Boolean = true,
    val workdir: String? = null,
    val stdin: String? = null,
    val label: String? = null,
) {
    /** The extras of the RUN_COMMAND intent, minus the PendingIntent (pure, so it is unit-testable). */
    fun extras(): Map<String, Any> = buildMap {
        put(Termux.EXTRA_COMMAND_PATH, path)
        if (arguments.isNotEmpty()) put(Termux.EXTRA_ARGUMENTS, arguments.toTypedArray())
        put(Termux.EXTRA_BACKGROUND, background)
        workdir?.let { put(Termux.EXTRA_WORKDIR, it) }
        stdin?.let { put(Termux.EXTRA_STDIN, it) }
        label?.let { put(Termux.EXTRA_COMMAND_LABEL, it) }
    }
}

/** What came back. [err] is Termux's own error (e.g. allow-external-apps off), separate from the exit code. */
data class RunCommandResult(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val err: Int = 0,
    val errmsg: String? = null,
    /** stdout was cut to fit the 100 KB result limit. */
    val truncated: Boolean = false,
) {
    val ok: Boolean get() = err <= 0 && exitCode == 0

    /** A one-line explanation for the UI. */
    fun describe(): String = when {
        ok -> "ok"
        errmsg != null && err > 0 -> errmsg.lineSequence().firstOrNull { it.isNotBlank() } ?: "Termux error $err"
        exitCode != null -> "exit $exitCode" + (stderr.lineSequence().lastOrNull { it.isNotBlank() }?.let { ": $it" } ?: "")
        else -> "no result"
    }

    companion object {
        /**
         * Parses the result bundle through a getter, so tests don't need android.os.Bundle. Termux sets "err" to
         * Errno.ERRNO_SUCCESS (-1) on success, a positive code on failure; exitCode is absent if it never ran.
         */
        fun parse(get: (String) -> Any?): RunCommandResult {
            val stdout = get(Termux.RESULT_STDOUT) as? String ?: ""
            val original = (get(Termux.RESULT_STDOUT_ORIGINAL_LENGTH) as? String)?.toIntOrNull()
            return RunCommandResult(
                stdout = stdout,
                stderr = get(Termux.RESULT_STDERR) as? String ?: "",
                exitCode = (get(Termux.RESULT_EXIT_CODE) as? Number)?.toInt(),
                err = (get(Termux.RESULT_ERR) as? Number)?.toInt() ?: 0,
                errmsg = (get(Termux.RESULT_ERRMSG) as? String)?.takeIf { it.isNotBlank() },
                truncated = original != null && original > stdout.length,
            )
        }

        fun fromBundle(bundle: Bundle?): RunCommandResult =
            if (bundle == null) RunCommandResult(err = 1, errmsg = "Termux sent no result")
            @Suppress("DEPRECATION") else parse { bundle.get(it) }

        fun failure(message: String) = RunCommandResult(err = 1, errmsg = message)
    }
}

class RunCommandClient(context: Context) {
    private val app = context.applicationContext

    /** Builds the RUN_COMMAND service intent (exposed for tests and for fire-and-forget callers). */
    fun buildIntent(spec: RunCommandSpec, result: PendingIntent?): Intent = Intent(Termux.ACTION_RUN_COMMAND).apply {
        component = ComponentName(Termux.PACKAGE, Termux.RUN_COMMAND_SERVICE)
        for ((k, v) in spec.extras()) when (v) {
            is String -> putExtra(k, v)
            is Boolean -> putExtra(k, v)
            is Array<*> -> putExtra(k, v.map { it.toString() }.toTypedArray())
        }
        if (result != null) putExtra(Termux.EXTRA_PENDING_INTENT, result)
    }

    /** Sends without waiting for a result. Returns an error message, or null when Termux accepted it. */
    fun fire(spec: RunCommandSpec): String? = start(buildIntent(spec, null))

    /**
     * Runs [spec] and suspends until Termux reports back or [timeoutMs] passes. Never throws for Termux problems:
     * a missing app, a missing permission or a timeout come back as a failed [RunCommandResult].
     */
    suspend fun run(spec: RunCommandSpec, timeoutMs: Long = DEFAULT_TIMEOUT_MS): RunCommandResult {
        val code = nextRequestCode()
        val action = "${app.packageName}.edex.linux.RESULT.$code"
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        runCatching { app.unregisterReceiver(this) }
                        if (cont.isActive) cont.resume(RunCommandResult.fromBundle(intent.getBundleExtra(Termux.EXTRA_PLUGIN_RESULT_BUNDLE)))
                    }
                }
                // Not exported: the PendingIntent is sent with our own identity, so it still reaches us.
                ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
                // Mutable: Termux fills in the result extras. Explicit (package set), as Android 14 requires for mutable ones.
                val pi = PendingIntent.getBroadcast(
                    app, code, Intent(action).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
                )
                cont.invokeOnCancellation { runCatching { app.unregisterReceiver(receiver) }; pi.cancel() }
                val error = start(buildIntent(spec, pi))
                if (error != null) {
                    runCatching { app.unregisterReceiver(receiver) }
                    pi.cancel()
                    if (cont.isActive) cont.resume(RunCommandResult.failure(error))
                }
            }
        } ?: RunCommandResult.failure("Termux didn't answer within ${timeoutMs / 1000} s")
    }

    private fun start(intent: Intent): String? = try {
        // Termux's RunCommandService calls startForeground() itself, so startForegroundService is the safe call
        // even when the launcher is briefly not in the foreground.
        val started = app.startForegroundService(intent)
        if (started == null) "Termux isn't installed" else null
    } catch (e: SecurityException) {
        "eDEX Launcher doesn't have Termux's Run commands permission"
    } catch (e: IllegalStateException) {
        "Android didn't let the launcher start Termux now (${e.message})"
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        // Distinct per process run, so a stale PendingIntent from a previous process never matches a new request.
        private val requestCodes = AtomicInteger(((System.currentTimeMillis() / 1000) % 100_000).toInt() * 1000)

        fun nextRequestCode(): Int = requestCodes.updateAndGet { if (it >= Int.MAX_VALUE - 1) 1 else it + 1 }
    }
}

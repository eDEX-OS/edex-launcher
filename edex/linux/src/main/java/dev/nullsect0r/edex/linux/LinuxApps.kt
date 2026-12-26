// SPDX-License-Identifier: AGPL-3.0-or-later
// The UI-agnostic entry point other parts of the launcher (settings, the eDEX desktop) call.
package dev.nullsect0r.edex.linux

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** What `edex-status --json` reports from inside Termux. */
data class LinuxSetupStatus(
    val setupDone: Boolean,
    val helpersVersion: Int = 0,
    val distro: String? = null,
    val modules: Map<String, Boolean> = emptyMap(),
    /** Tags of the X servers that are running. */
    val running: List<String> = emptyList(),
) {
    companion object {
        fun parse(text: String): LinuxSetupStatus {
            val o = runCatching { Json.parseToJsonElement(text.trim()).jsonObject }
                .getOrElse { throw IllegalArgumentException("edex-status printed no JSON object", it) }
            fun prim(k: String) = o[k] as? JsonPrimitive
            return LinuxSetupStatus(
                setupDone = prim("setup")?.booleanOrNull == true,
                helpersVersion = prim("helpers")?.intOrNull ?: 0,
                distro = prim("distro")?.contentOrNull?.takeIf { it.isNotBlank() },
                modules = (o["modules"] as? JsonObject)?.mapNotNull { (k, v) ->
                    (v as? JsonPrimitive)?.booleanOrNull?.let { k to it }
                }?.toMap() ?: emptyMap(),
                running = (o["running"] as? JsonArray)?.mapNotNull { e ->
                    ((e as? JsonObject)?.get("tag") as? JsonPrimitive)?.contentOrNull
                } ?: emptyList(),
            )
        }
    }
}

/**
 * Linux apps through Termux + Termux:X11 + proot-distro Debian. Call [init] once (any Context; the application
 * context is kept). Nothing here touches Compose or Activities, except [launch] starting Termux:X11's activity.
 */
@SuppressLint("StaticFieldLeak") // application context only
object LinuxApps {
    private lateinit var ctx: Context
    private val client by lazy { RunCommandClient(ctx) }
    private val repository by lazy { LinuxAppRepository(ctx, client) }

    fun init(context: Context): LinuxApps {
        if (!::ctx.isInitialized) ctx = context.applicationContext
        return this
    }

    /** The build can talk to Termux at all (false in the Play build). */
    fun supported(): Boolean = TermuxDetector.declaresRunCommand(ctx)

    fun status(): TermuxStatus = TermuxDetector.status(ctx)

    /** The cached list right away, then whatever later refreshes produce. Does not itself call Termux. */
    fun list(): Flow<List<LinuxApp>> = repository.apps.onStart { repository.loadCache() }.filterNotNull()

    /** Re-reads the list from Termux. Returns an error message, or null on success. */
    suspend fun refresh(): String? {
        if (!status().readyForCommands) return "Termux isn't set up for eDEX yet"
        return repository.refresh()
    }

    /**
     * Starts [app]'s X server + program in Termux (`edex-run <id>`), and opens its Termux:X11 window on
     * [displayId] within [bounds]. Call from a foreground UI action (Android's background-start rules).
     * Returns an error message, or null.
     */
    suspend fun launch(app: LinuxApp, displayId: Int? = null, bounds: Rect? = null): String? {
        val s = status()
        if (!s.readyForCommands) return "Termux isn't set up for eDEX yet"
        if (!s.x11.installed) return "Termux:X11 isn't installed"
        return coroutineScope {
            val run = async { client.run(RunCommandSpec(EdexHelpers.RUN, listOf(app.id), label = "eDEX: run ${app.id}"), 20_000) }
            // Open the window right away (still inside the user's tap): Termux:X11 keeps the X server's connection
            // pending until its window exists. edex-run itself returns within a second or two.
            yield()
            X11WindowLauncher.open(ctx, app.tag, displayId, bounds)?.let { run.cancel(); return@coroutineScope it }
            val r = run.await()
            if (r.ok) null else {
                X11WindowLauncher.close(ctx, app.tag)
                r.describe()
            }
        }
    }

    /** Closes one app's window and stops its X server. */
    suspend fun stop(app: LinuxApp): String? {
        X11WindowLauncher.close(ctx, app.tag)
        return client.run(RunCommandSpec(EdexHelpers.STOP, listOf(app.id), label = "eDEX: stop ${app.id}")).let {
            if (it.ok) null else it.describe()
        }
    }

    /** Stops every eDEX Linux app and X server and releases Termux's wake lock (e.g. on undock). */
    suspend fun stopAll(): String? {
        if (!status().readyForCommands) return null
        val r = client.run(RunCommandSpec(EdexHelpers.STOP, listOf("--all"), label = "eDEX: stop all"))
        repository.apps.value.orEmpty().forEach { X11WindowLauncher.close(ctx, it.tag) }
        return if (r.ok) null else r.describe()
    }

    /** `edex-status --json`; failure (helpers missing, allow-external-apps off, …) as Result.failure. */
    suspend fun setupStatus(): Result<LinuxSetupStatus> {
        val r = client.run(RunCommandSpec(EdexHelpers.STATUS, listOf("--json"), label = "eDEX: status"), 15_000)
        if (!r.ok) return Result.failure(IllegalStateException(r.describe()))
        return runCatching { LinuxSetupStatus.parse(r.stdout) }
    }

    /** Installs an optional module (`edex-linux-setup --add <module>`). Long: apt inside proot. */
    suspend fun addModule(module: String): String? {
        require(module in EdexHelpers.MODULES) { "unknown module $module" }
        val r = client.run(RunCommandSpec(EdexHelpers.SETUP, listOf("--add", module), label = "eDEX: add $module"),
            timeoutMs = 30 * 60_000L)
        return if (r.ok) null else r.describe()
    }

    /** Removes an optional module (`edex-linux-setup --remove <module>`). */
    suspend fun removeModule(module: String): String? {
        require(module in EdexHelpers.MODULES) { "unknown module $module" }
        val r = client.run(RunCommandSpec(EdexHelpers.SETUP, listOf("--remove", module), label = "eDEX: remove $module"),
            timeoutMs = 10 * 60_000L)
        return if (r.ok) null else r.describe()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// GitHub-build self-updater (modelled on Blindspot's): checks the latest eDEX-OS/edex-launcher release,
// compares versionCode, streams the APK into a PackageInstaller session while hashing it, refuses it unless
// the SHA-256 matches the release's SHA256SUMS, then lets the system installer confirm. Android itself rejects
// an APK signed with another key. Not compiled into the Play or F-Droid builds.
package dev.nullsect0r.edex.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import de.mm20.launcher2.BuildConfig
import de.mm20.launcher2.ui.edex.update.EdexUpdates
import de.mm20.launcher2.ui.edex.update.UpdateController
import de.mm20.launcher2.ui.edex.update.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object Updater : UpdateController {
    private const val LATEST = "https://api.github.com/repos/eDEX-OS/edex-launcher/releases/latest"
    private const val TAG = "EdexUpdater"
    private const val DAY = 24 * 60 * 60 * 1000L

    data class Release(val tag: String, val versionCode: Int?, val notes: String, val apkUrl: String, val apkName: String, val size: Long, val sumsUrl: String?) {
        val version get() = tag.removePrefix("v")
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state
    @Volatile private var release: Release? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context

    private val prefs by lazy { app.getSharedPreferences("edex_updater", Context.MODE_PRIVATE) }
    private val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    fun init(context: Context) { app = context.applicationContext; EdexUpdates.controller = this }

    override var autoCheck: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) = prefs.edit().putBoolean("auto", v).apply()

    private fun req(url: String, json: Boolean = false) = Request.Builder().url(url)
        .header("User-Agent", "eDEX-Launcher-Android")
        .apply { if (json) header("Accept", "application/vnd.github+json") }.build()

    /** True when [r] is newer than the installed build: by versionCode when the release states it, else by version. */
    internal fun isNewer(r: Release, installedCode: Int, installedName: String): Boolean =
        r.versionCode?.let { it > installedCode } ?: (compareVersions(r.version, installedName.substringBefore('-')) > 0)

    internal fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d }
        return 0
    }

    override fun dismiss() {
        if (_state.value is UpdateState.UpToDate || _state.value is UpdateState.Failed) _state.value = release?.let { UpdateState.Available(it.version, it.notes) } ?: UpdateState.Idle
    }

    override suspend fun check(context: Context, quiet: Boolean) {
        val s = _state.value
        if (s is UpdateState.Downloading || s is UpdateState.Installing || s is UpdateState.Checking) return
        _state.value = UpdateState.Checking
        _state.value = try {
            val r = latest()
            prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
            if (r != null && isNewer(r, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)) { release = r; UpdateState.Available(r.version, r.notes) }
            else { release = null; if (quiet) UpdateState.Idle else UpdateState.UpToDate }
        } catch (e: Exception) {
            Log.w(TAG, "check failed", e)
            if (quiet) UpdateState.Idle else UpdateState.Failed("Couldn't check for updates (${e.message ?: e.javaClass.simpleName})", true)
        }
    }

    override fun autoCheck(context: Context) {
        if (!autoCheck || System.currentTimeMillis() - prefs.getLong("last_check", 0) < DAY) return
        scope.launch {
            check(app, quiet = true)
            val r = release ?: return@launch
            if (prefs.getString("notified", null) == r.tag) return@launch // one quiet notification per version
            prefs.edit().putString("notified", r.tag).apply()
            notifyAvailable(r)
        }
    }

    private fun notifyAvailable(r: Release) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("edex_updates", "Updates", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, 7001,
            Intent().setClassName(app.packageName, "de.mm20.launcher2.ui.settings.SettingsActivity")
                .putExtra("de.mm20.launcher2.settings.ROUTE", "edex_about").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(7001, NotificationCompat.Builder(app, "edex_updates")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("eDEX Launcher ${r.version} is available")
            .setContentText("Tap to see what's new and install")
            .setSilent(true).setAutoCancel(true).setContentIntent(open).build())
    }

    private suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        http.newCall(req(LATEST, json = true)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub answered ${resp.code}")
            val j = JSONObject(resp.body.string())
            val tag = j.optString("tag_name")
            val assets = j.optJSONArray("assets")
            val byName = buildMap { for (i in 0 until (assets?.length() ?: 0)) assets!!.getJSONObject(i).let { put(it.getString("name"), it) } }
            val apk = byName.keys.firstOrNull { it.endsWith(".apk") && !it.contains("play", ignoreCase = true) } ?: return@withContext null
            val body = j.optString("body")
            Release(
                tag = tag,
                versionCode = Regex("""versionCode\s*(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull(),
                notes = cleanNotes(body),
                apkUrl = byName.getValue(apk).getString("browser_download_url"),
                apkName = apk,
                size = byName.getValue(apk).optLong("size"),
                sumsUrl = byName["SHA256SUMS"]?.getString("browser_download_url"),
            )
        }
    }

    /** Release notes as plain text: no download/checksum boilerplate, links or markdown marks. */
    private fun cleanNotes(md: String): String = md.lineSequence()
        .takeWhile { !it.startsWith("## Install") }
        .filterNot { it.contains("Full Changelog", true) || it.startsWith("**Download") || it.startsWith("**SHA-256") || it.startsWith("Verify:") }
        .map { it.replace(Regex("""^\s*[-*]\s+"""), "• ").replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1").replace(Regex("""\*|__|`"""), "").replace(Regex("""^#+\s*"""), "") }
        .joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()

    override fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    override fun openInstallPermission(context: Context) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun sha256For(sums: String, file: String): String? = sums.lineSequence()
        .map { it.trim().split(Regex("\\s+"), 2) }
        .firstOrNull { it.size == 2 && it[1].removePrefix("*") == file }?.get(0)?.lowercase()

    override suspend fun install(context: Context) {
        val r = release ?: return
        _state.value = UpdateState.Downloading(r.version, 0f)
        val installer = app.packageManager.packageInstaller
        var sessionId = -1
        try {
            val want = withContext(Dispatchers.IO) {
                val url = r.sumsUrl ?: throw IOException("The release has no SHA256SUMS; not installing")
                http.newCall(req(url)).execute().use { if (it.isSuccessful) sha256For(it.body.string(), r.apkName) else null }
                    ?: throw IOException("No checksum for ${r.apkName}; not installing")
            }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                if (r.size > 0) setSize(r.size)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            sessionId = installer.createSession(params)
            withContext(Dispatchers.IO) {
                installer.openSession(sessionId).use { session ->
                    val md = MessageDigest.getInstance("SHA-256")
                    http.newCall(req(r.apkUrl)).execute().use { resp ->
                        if (!resp.isSuccessful) throw IOException("Download failed (${resp.code})")
                        val total = resp.body.contentLength().takeIf { it > 0 } ?: r.size
                        session.openWrite(r.apkName, 0, if (total > 0) total else -1).use { out ->
                            val buf = ByteArray(256 * 1024); var done = 0L; var shown = 0f
                            resp.body.byteStream().use { inp ->
                                while (true) {
                                    val n = inp.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); md.update(buf, 0, n); done += n
                                    if (total > 0 && done.toFloat() / total - shown >= 0.01f) { shown = done.toFloat() / total; _state.value = UpdateState.Downloading(r.version, shown) }
                                }
                            }
                            session.fsync(out)
                        }
                    }
                    val got = md.digest().joinToString("") { "%02x".format(it) }
                    if (got != want) throw IOException("The download doesn't match the published SHA-256; not installing")
                    _state.value = UpdateState.Installing(r.version)
                    val pi = PendingIntent.getBroadcast(app, sessionId, Intent(app, UpdateInstallReceiver::class.java).setPackage(app.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(pi.intentSender)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "install failed", e)
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            _state.value = UpdateState.Failed(e.message ?: e.javaClass.simpleName, true)
        }
    }

    internal fun onInstallStatus(ctx: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateState.Idle
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                _state.value = UpdateState.Failed(when (status) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled"
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        "This copy is signed differently (installed from Google Play?). Uninstall it, then install the GitHub APK once."
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage for the update"
                    else -> "Install failed" + (msg?.let { ": $it" } ?: "")
                }, true)
            }
        }
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onInstallStatus(context, intent)
}

/** Registers the updater at process start (GitHub build only; declared in this flavor's manifest). */
class UpdaterInit : ContentProvider() {
    override fun onCreate(): Boolean { context?.let { Updater.init(it) }; return true }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

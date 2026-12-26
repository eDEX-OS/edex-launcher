// SPDX-License-Identifier: AGPL-3.0-or-later
// "Linux apps" settings: what's missing (Termux, Termux:X11, permission, setup, Android settings), the one-line setup
// command, optional modules and the installed Linux apps. All Termux work goes through dev.nullsect0r.edex.linux.
package de.mm20.launcher2.ui.edex.linux

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import android.view.Display
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.component.preferences.PreferenceCategory
import de.mm20.launcher2.ui.component.preferences.PreferenceScreen
import de.mm20.launcher2.ui.component.preferences.SwitchPreference
import dev.nullsect0r.edex.linux.EdexHelpers
import dev.nullsect0r.edex.linux.LinuxApp
import dev.nullsect0r.edex.linux.LinuxApps
import dev.nullsect0r.edex.linux.LinuxSetupStatus
import dev.nullsect0r.edex.linux.SigningFamily
import dev.nullsect0r.edex.linux.Termux
import dev.nullsect0r.edex.linux.TermuxStatus
import dev.nullsect0r.edex.linux.TermuxX11
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@kotlinx.serialization.Serializable
data object LinuxSettingsRoute : androidx.navigation3.runtime.NavKey

/** SettingsActivity route name (`--es de.mm20.launcher2.settings.ROUTE edex_linux`). */
const val LINUX_ROUTE = "edex_linux"

private const val TERMUX_FDROID_URL = "https://f-droid.org/packages/com.termux/"
private const val TERMUX_X11_URL = "https://github.com/termux/termux-x11/releases/tag/nightly"

private val MODULE_INFO = mapOf(
    "onlyoffice" to ("OnlyOffice" to "Office suite (native arm64 .deb)"),
    "brave" to ("Brave" to "Browser from Brave's apt repo; the Android app is usually the better choice"),
    "vesktop" to ("Vesktop" to "Discord client; the Android Discord app handles voice and notifications better"),
    "box64" to ("box64" to "Runs x86_64 Linux programs (advanced, slow)"),
)

/** Android-side settings the launcher can only read (best effort) and link to. */
private data class AndroidSteps(val phantomOff: Boolean?, val termuxUnrestricted: Boolean, val x11Unrestricted: Boolean)

private fun readAndroidSteps(context: Context): AndroidSteps {
    val pm = context.getSystemService(PowerManager::class.java)
    // Android 14+ "Disable child process restrictions" flips this global flag. Reading it may be refused: unknown then.
    val phantom = runCatching {
        Settings.Global.getString(context.contentResolver, "settings_enable_monitor_phantom_procs")
    }.getOrNull()?.let { it == "false" }
    return AndroidSteps(
        phantomOff = phantom,
        termuxUnrestricted = runCatching { pm.isIgnoringBatteryOptimizations(Termux.PACKAGE) }.getOrDefault(false),
        x11Unrestricted = runCatching { pm.isIgnoringBatteryOptimizations(TermuxX11.PACKAGE) }.getOrDefault(false),
    )
}

private fun openUrl(context: Context, url: String) =
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

private fun openAppDetails(context: Context, pkg: String) = runCatching {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
}

private fun decodeIcon(b64: String?): ImageBitmap? = b64?.let {
    runCatching {
        val bytes = Base64.decode(it, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

private fun currentDisplayId(context: Context): Int =
    if (Build.VERSION.SDK_INT >= 30) (context as? Activity)?.display?.displayId ?: Display.DEFAULT_DISPLAY
    else Display.DEFAULT_DISPLAY

@Composable
private fun StateIcon(done: Boolean?, warn: Boolean = false) {
    val (res, tint) = when {
        warn -> R.drawable.warning_24px to MaterialTheme.colorScheme.error
        done == true -> R.drawable.check_circle_24px to MaterialTheme.colorScheme.primary
        else -> R.drawable.radio_button_unchecked_24px to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(painterResource(res), contentDescription = when {
        warn -> "Problem"; done == true -> "Done"; else -> "To do"
    }, tint = tint)
}

@Composable
fun LinuxSettingsScreen() {
    val context = LocalContext.current
    val linux = remember { LinuxApps.init(context) }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    // PackageManager / PowerManager are binder calls: off the main thread.
    val status by produceState<TermuxStatus?>(null, refresh) { value = withContext(Dispatchers.IO) { linux.status() } }
    val steps by produceState<AndroidSteps?>(null, refresh) { value = withContext(Dispatchers.IO) { readAndroidSteps(context) } }
    // null = not asked / can't ask yet; failure = Termux answered with an error or didn't answer.
    var setup by remember { mutableStateOf<Result<LinuxSetupStatus>?>(null) }
    LaunchedEffect(status?.readyForCommands, refresh) {
        if (status?.readyForCommands == true) setup = linux.setupStatus()
    }
    val apps by remember { linux.list() }.collectAsState(initial = emptyList())
    val icons = remember(apps) { apps.associate { it.id to decodeIcon(it.iconPng) } }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refresh++
        if (!granted) message = "Without \"Run commands in Termux environment\" the launcher can't start Linux apps. " +
            "If Android doesn't ask any more, allow it in the launcher's app info > Permissions."
    }

    fun runBusy(label: String, block: suspend () -> String?) {
        if (busy != null) return
        busy = label
        scope.launch {
            val error = block()
            busy = null
            refresh++
            if (error != null) message = "$label: $error"
        }
    }

    message?.let { m ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(m) },
            confirmButton = { TextButton({ message = null }) { Text("OK") } })
    }

    val s = status
    val setupOk = setup?.getOrNull()?.setupDone == true
    PreferenceScreen(title = "Linux apps") {
        item {
            PreferenceCategory(title = "Checklist") {
                val termux = s?.termux
                Preference(
                    title = { Text("Termux") },
                    summary = {
                        Text(when {
                            termux == null -> "Checking…"
                            !termux.installed -> "Not installed. Get it from F-Droid or GitHub (not the Play Store build)."
                            termux.family == SigningFamily.GOOGLE_PLAY ->
                                "Play Store build ${termux.versionName}: too restricted. Uninstall it and install Termux from F-Droid or GitHub."
                            !s.termuxNewEnough -> "Version ${termux.versionName} is too old: ${Termux.MIN_VERSION} or newer needed."
                            else -> "Version ${termux.versionName}, ${termux.family.label} build"
                        })
                    },
                    icon = { StateIcon(s?.termuxNewEnough == true && termux?.family?.recommended != false,
                        warn = termux?.family == SigningFamily.GOOGLE_PLAY || (termux?.installed == true && !s.termuxNewEnough)) },
                    onClick = { if (termux?.installed == true) openAppDetails(context, Termux.PACKAGE) else openUrl(context, TERMUX_FDROID_URL) },
                )
                val x11 = s?.x11
                Preference(
                    title = { Text("Termux:X11") },
                    summary = {
                        Text(when {
                            x11 == null -> "Checking…"
                            !x11.installed -> "Not installed. Install the nightly APK from GitHub (shows Linux windows)."
                            !s.familiesMatch -> "Installed (${x11.family.label} build; Termux is ${s.termux.family.label}). Fine for normal use."
                            else -> "Installed (${x11.versionName})"
                        })
                    },
                    icon = { StateIcon(x11?.installed) },
                    onClick = { if (x11?.installed == true) openAppDetails(context, TermuxX11.PACKAGE) else openUrl(context, TERMUX_X11_URL) },
                )
                Preference(
                    title = { Text("Permission to run commands in Termux") },
                    summary = {
                        Text(when {
                            s == null -> "Checking…"
                            s.permissionGranted -> "Granted"
                            !s.termux.installed -> "Install Termux first"
                            else -> "Tap to allow"
                        })
                    },
                    icon = { StateIcon(s?.permissionGranted) },
                    enabled = s?.termux?.installed == true,
                    onClick = {
                        if (s?.permissionGranted == true) openAppDetails(context, context.packageName)
                        else permissionLauncher.launch(Termux.PERMISSION_RUN_COMMAND)
                    },
                )
                val st = setup
                Preference(
                    title = { Text("Linux environment") },
                    summary = {
                        Text(when {
                            s?.readyForCommands != true -> "Needs the steps above"
                            st == null -> "Asking Termux…"
                            st.isFailure -> "Not set up yet: copy the setup command below and paste it into Termux. " +
                                "(${st.exceptionOrNull()?.message})"
                            st.getOrNull()?.setupDone != true -> "Setup didn't finish: run the setup command again"
                            else -> "Ready (${st.getOrNull()?.distro ?: "debian"})"
                        })
                    },
                    icon = { StateIcon(setupOk) },
                    onClick = { refresh++ },
                )
                Preference(
                    title = { Text("Child process restrictions") },
                    summary = {
                        Text(when (steps?.phantomOff) {
                            true -> "Off: Android won't kill the X server and apps"
                            else -> "Android 14+: Developer options > \"Disable child process restrictions\". Otherwise " +
                                "Android kills Linux apps (\"signal 9\"). adb: settings put global " +
                                "settings_enable_monitor_phantom_procs false"
                        })
                    },
                    icon = { StateIcon(steps?.phantomOff) },
                    onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                            .onFailure { message = "Developer options are off. Settings > About phone > tap Build number 7 times." }
                    },
                )
                val battery = steps?.let { it.termuxUnrestricted && (it.x11Unrestricted || s?.x11?.installed != true) }
                Preference(
                    title = { Text("Battery: Termux and Termux:X11 unrestricted") },
                    summary = {
                        Text(if (battery == true) "Unrestricted" else
                            "Open each app's info > Battery > Unrestricted, so Android doesn't stop them in the background")
                    },
                    icon = { StateIcon(battery) },
                    onClick = {
                        openAppDetails(context, if (steps?.termuxUnrestricted == false) Termux.PACKAGE else TermuxX11.PACKAGE)
                    },
                )
            }
        }
        item {
            PreferenceCategory(title = "Setup") {
                Preference(
                    title = "Copy setup command",
                    summary = "Copies \"${EdexHelpers.SETUP_COMMAND}\". Paste it into Termux and press Enter: it installs " +
                        "Termux:X11's server, PulseAudio and a Debian container, and allows the launcher to send commands.",
                    icon = R.drawable.content_copy_24px,
                    onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("eDEX Linux setup", EdexHelpers.SETUP_COMMAND))
                        message = "Setup command copied. Open Termux, long-press, Paste, then Enter. Come back here when it says Done."
                    },
                )
                Preference(
                    title = "Open Termux",
                    icon = R.drawable.terminal_24px,
                    enabled = s?.termux?.installed == true,
                    onClick = {
                        context.packageManager.getLaunchIntentForPackage(Termux.PACKAGE)?.let { context.startActivity(it) }
                            ?: run { message = "Termux isn't installed" }
                    },
                )
            }
        }
        item {
            PreferenceCategory(title = "Optional modules") {
                val modules = setup?.getOrNull()?.modules.orEmpty()
                for (m in EdexHelpers.MODULES) {
                    val (title, summary) = MODULE_INFO[m] ?: (m to "")
                    val on = modules[m] == true
                    SwitchPreference(
                        title = title,
                        summary = if (busy == "Installing $title" || busy == "Removing $title") "$summary. Working… (minutes)" else summary,
                        value = on,
                        enabled = setupOk && busy == null,
                        onValueChanged = { want ->
                            if (want) runBusy("Installing $title") { linux.addModule(m) }
                            else runBusy("Removing $title") { linux.removeModule(m) }
                        },
                    )
                }
            }
        }
        item {
            PreferenceCategory(title = "Installed Linux apps") {
                Preference(
                    title = if (busy == "Reading the app list") "Reading the app list…" else "Refresh list",
                    summary = if (apps.isEmpty()) "No Linux apps yet. Add a module above or install apps in the container." else "${apps.size} apps",
                    icon = R.drawable.play_arrow_24px,
                    enabled = setupOk && busy == null,
                    onClick = { runBusy("Reading the app list") { linux.refresh() } },
                )
                for (app in apps) LinuxAppRow(app, icons[app.id], enabled = s?.readyForCommands == true) { a ->
                    scope.launch { linux.launch(a, currentDisplayId(context))?.let { message = "${a.name}: $it" } }
                }
                if (apps.isNotEmpty()) Preference(
                    title = "Stop all Linux apps",
                    icon = R.drawable.power_settings_new_24px,
                    enabled = s?.readyForCommands == true && busy == null,
                    onClick = { runBusy("Stopping") { linux.stopAll() } },
                )
            }
        }
    }
}

@Composable
private fun LinuxAppRow(app: LinuxApp, icon: ImageBitmap?, enabled: Boolean, onLaunch: (LinuxApp) -> Unit) {
    Preference(
        title = { Text(app.name) },
        summary = app.comment?.let { { Text(it) } },
        icon = {
            if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(32.dp))
            else Icon(painterResource(R.drawable.terminal_24px), contentDescription = null)
        },
        enabled = enabled,
        controls = { TextButton(onClick = { onLaunch(app) }, enabled = enabled) { Text("Launch") } },
    )
}

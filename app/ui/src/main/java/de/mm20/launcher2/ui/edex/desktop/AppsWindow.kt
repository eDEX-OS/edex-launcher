// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: the app launcher window — Android apps (opened as windows on this display) and a Linux hook.
package de.mm20.launcher2.ui.edex.desktop

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import dev.nullsect0r.edex.linux.LinuxApps
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DeskAppEntry(
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val icon: ImageBitmap?,
)

private enum class AppTab { Android, Linux }

suspend fun loadDeskApps(context: Context): List<DeskAppEntry> = withContext(Dispatchers.IO) {
    val la = context.getSystemService(LauncherApps::class.java)
    val um = context.getSystemService(UserManager::class.java)
    val size = (48 * context.resources.displayMetrics.density).toInt()
    um.userProfiles.flatMap { user ->
        runCatching { la.getActivityList(null, user) }.getOrDefault(emptyList()).map { info ->
            val icon = runCatching { info.getBadgedIcon(0).toBitmap(size, size).asImageBitmap() }.getOrNull()
            DeskAppEntry(info.label.toString(), info.componentName, user, icon)
        }
    }.filter { it.component.packageName != context.packageName }
        .sortedBy { it.label.lowercase() }
}

@Composable
fun AppsWindow(displayId: Int, wm: DeskWindowManager) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<DeskAppEntry>?>(null) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(AppTab.Android) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { apps = loadDeskApps(context) }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (t in AppTab.entries) {
                val sel = t == tab
                Box(
                    Modifier.padding(end = 6.dp)
                        .border(1.dp, if (sel) DeskStyle.accent else DeskStyle.line)
                        .clickable { tab = t }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) { BasicText(t.name.uppercase(), style = DeskStyle.label.copy(color = if (sel) DeskStyle.accent else DeskStyle.dim)) }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.weight(1f).border(1.dp, DeskStyle.line).padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                if (query.isEmpty()) BasicText("search…", style = DeskStyle.body.copy(color = DeskStyle.dim))
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = DeskStyle.body, cursorBrush = SolidColor(DeskStyle.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        when (tab) {
            AppTab.Android -> {
                val list = apps
                if (list == null) {
                    BasicText("loading…", style = DeskStyle.label)
                } else {
                    val shown = if (query.isBlank()) list else list.filter { it.label.contains(query.trim(), ignoreCase = true) }
                    LazyVerticalGrid(
                        GridCells.Adaptive(96.dp),
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(shown, key = { it.component.flattenToString() + it.user.hashCode() }) { app ->
                            AppCell(app) {
                                val dm = context.resources.displayMetrics
                                val ok = DesktopLaunch.startApp(
                                    context, app.component, app.user, displayId,
                                    DesktopLaunch.nextBounds(dm.widthPixels, dm.heightPixels),
                                )
                                if (ok) wm.noteLaunched(app)
                                status = if (ok) "started ${app.label}" else "system refused ${app.label}"
                            }
                        }
                    }
                }
            }
            AppTab.Linux -> LinuxTab(displayId, query) { status = it }
        }
        status?.let { BasicText(it, Modifier.padding(top = 4.dp), style = DeskStyle.label) }
    }
}

@Composable
private fun AppCell(app: DeskAppEntry, onClick: () -> Unit) {
    Column(
        Modifier.clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (app.icon != null) Image(app.icon, app.label, Modifier.size(44.dp))
        else Box(Modifier.size(44.dp).background(DeskStyle.accentFaint))
        Spacer(Modifier.height(4.dp))
        BasicText(
            app.label, style = DeskStyle.label.copy(color = DeskStyle.text, textAlign = TextAlign.Center),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Linux apps (edex/linux: Termux + Termux:X11 + proot Debian). Each app is its own Termux:X11 window, started on
 * this display; Termux:X11 relaunches tagged windows itself, so the bounds may not stick (the display does).
 */
@Composable
private fun LinuxTab(displayId: Int, query: String, onStatus: (String) -> Unit) {
    val context = LocalContext.current
    val linux = remember { LinuxApps.init(context) }
    val ready = remember { linux.supported() && linux.status().readyForCommands }
    if (!ready) {
        BasicText(
            if (!linux.supported()) "Linux apps aren't available in this build."
            else "Linux apps are not set up yet.\nSet them up in eDEX Launcher settings → Integrations → Linux apps " +
                "(Termux + Termux:X11 + Debian); each app then opens as a window on this display.",
            style = DeskStyle.body.copy(color = DeskStyle.dim),
        )
        return
    }
    val scope = rememberCoroutineScope()
    val entries by remember { linux.list() }.collectAsState(emptyList())
    LaunchedEffect(Unit) { linux.refresh()?.let(onStatus) }
    val shown = if (query.isBlank()) entries else entries.filter { it.name.contains(query.trim(), ignoreCase = true) }
    if (shown.isEmpty()) BasicText("no Linux apps found", style = DeskStyle.label)
    LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize()) {
        items(shown, key = { it.id }) { app ->
            val icon = remember(app.iconPng) {
                app.iconPng?.let { b64 ->
                    runCatching {
                        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    }.getOrNull()
                }
            }
            Column(
                Modifier.clickable {
                    val dm = context.resources.displayMetrics
                    val bounds = DesktopLaunch.nextBounds(dm.widthPixels, dm.heightPixels)
                    scope.launch {
                        val err = linux.launch(app, displayId, bounds)
                        onStatus(err ?: "started ${app.name}")
                    }
                }.padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (icon != null) Image(icon, app.name, Modifier.size(44.dp))
                else Box(Modifier.size(44.dp).background(DeskStyle.accentFaint))
                Spacer(Modifier.height(4.dp))
                BasicText(app.name, style = DeskStyle.label.copy(color = DeskStyle.text, textAlign = TextAlign.Center), maxLines = 2)
            }
        }
    }
}

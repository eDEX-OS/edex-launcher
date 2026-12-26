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

/**
 * Hook for "Linux apps": a source that can later list Linux .desktop entries (e.g. from a proot/chroot via Termux)
 * and launch them through Termux:X11 on this display. Not implemented here; [LinuxApps.source] stays null until a
 * Linux integration registers one.
 */
interface LinuxAppSource {
    data class Entry(val name: String, val exec: String, val iconPath: String?)
    /** Whether the integration is installed and ready (e.g. Termux + Termux:X11 present, distro set up). */
    fun available(context: Context): Boolean
    suspend fun list(context: Context): List<Entry>
    /** Launch [entry] so its X11 window appears on [displayId]. Returns false on failure. */
    fun launch(context: Context, entry: Entry, displayId: Int): Boolean
}

object LinuxApps {
    @Volatile var source: LinuxAppSource? = null
}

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
fun AppsWindow(displayId: Int) {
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
                                status = if (ok) "started ${app.label}" else "system refused ${app.label}"
                            }
                        }
                    }
                }
            }
            AppTab.Linux -> LinuxTab(displayId)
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

@Composable
private fun LinuxTab(displayId: Int) {
    val context = LocalContext.current
    val src = LinuxApps.source
    if (src == null || !src.available(context)) {
        BasicText(
            "Linux apps are not set up yet.\nThis tab will list desktop entries from a Linux environment " +
                "(Termux + Termux:X11) and open them on this display.",
            style = DeskStyle.body.copy(color = DeskStyle.dim),
        )
        return
    }
    var entries by remember { mutableStateOf<List<LinuxAppSource.Entry>>(emptyList()) }
    LaunchedEffect(src) { entries = runCatching { src.list(context) }.getOrDefault(emptyList()) }
    LazyVerticalGrid(GridCells.Adaptive(120.dp), Modifier.fillMaxSize()) {
        items(entries, key = { it.exec }) { e ->
            Box(Modifier.clickable { src.launch(context, e, displayId) }.padding(8.dp)) {
                BasicText(e.name, style = DeskStyle.body)
            }
        }
    }
}

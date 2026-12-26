// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: the home screen on external displays (SECONDARY_HOME), or the launch-on-display fallback.
package de.mm20.launcher2.ui.edex.desktop

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One instance per external display (the system starts it as that display's home when eDEX Launcher is the
 * default home app and the device lets the default home supply secondary homes). Never runs on the phone screen:
 * if it ever lands on the default display (e.g. someone starts it by hand) it finishes, so it can't shadow the
 * phone launcher.
 */
class EdexDesktopActivity : AppCompatActivity() {

    private val wm = DeskWindowManager()
    private var displayId = Display.DEFAULT_DISPLAY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayId = DesktopLaunch.displayIdOf(this)
        val fallback = intent?.getBooleanExtra(EXTRA_FALLBACK, false) == true
        Log.i(TAG, "desktop onCreate display=$displayId fallback=$fallback intent=$intent")
        if (displayId == Display.DEFAULT_DISPLAY || !DesktopPrefs.isEnabled(this)) {
            // Phone screen, or switched off: get out of the way (the system falls back to its own home next time).
            finish()
            return
        }
        // The theme is opaque, but after an in-place update the system can still judge it by the previous APK's
        // resources (its theme cache keeps the old package until reboot; in 0.3.1 this resource id was a
        // translucent style). A "translucent" home lets the app it covered keep the screen and the touches after
        // Back. Say so explicitly instead of relying on the theme lookup.
        if (Build.VERSION.SDK_INT >= 30) setTranslucent(false)
        DesktopDisplayWatcher.desktopsOn.add(displayId)
        setContent { Desktop(wm, displayId, fallback) }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) DesktopDisplayWatcher.desktopsOn.remove(displayId)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed on this display: bring the desktop forward; nothing else to reset.
    }

    @Deprecated("Home has nowhere to go back to")
    override fun onBackPressed() {
        // Back on the desktop: close the focused in-process window, never finish the home activity.
        wm.focused?.let { wm.close(it) }
    }

    companion object {
        const val TAG = "EdexDesktop"
        const val EXTRA_FALLBACK = "dev.nullsect0r.edexlauncher.desktop.FALLBACK"
    }
}

@Composable
private fun Desktop(wm: DeskWindowManager, displayId: Int, fallback: Boolean) {
    // System bars on this display (a navigation bar, or the system desktop taskbar on Pixel) are kept clear.
    Column(
        Modifier.fillMaxSize().background(DeskStyle.bg)
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.systemBars)
    ) {
        // Window mode inside a system desktop: the system's caption (back/min/max/close) is drawn over our top
        // edge and not always reported as an inset (Android 15 freeform), so leave room for it.
        if (fallback) {
            val captionTop = with(androidx.compose.ui.platform.LocalDensity.current) {
                androidx.compose.foundation.layout.WindowInsets.captionBar.getTop(this).toDp()
            }
            if (captionTop < 32.dp) Spacer(Modifier.height(32.dp - captionTop))
        }
        TopBar(displayId, fallback)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            wm.areaW = maxWidth.value
            wm.areaH = maxHeight.value
            GridBackdrop()
            // Minimized windows stay composed (a terminal keeps its shell) but are neither placed nor drawn.
            for (win in wm.windows) {
                androidx.compose.runtime.key(win.id) {
                    DeskWindowFrame(win, wm, focused = wm.focused === win) {
                        DeskAppContent(win.app, displayId, wm)
                    }
                }
            }
        }
        Taskbar(wm, displayId)
    }
}

@Composable
private fun TopBar(displayId: Int, fallback: Boolean) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
    val fmt = remember { SimpleDateFormat("EEE dd MMM  HH:mm:ss", Locale.getDefault()) }
    Row(
        Modifier.fillMaxWidth().height(30.dp).background(DeskStyle.title).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText("eDEX", style = DeskStyle.clock.copy(color = DeskStyle.accent))
        Spacer(Modifier.width(16.dp))
        BasicText(
            "DISPLAY $displayId" + if (fallback) "  ·  WINDOW MODE" else "",
            style = DeskStyle.label,
        )
        Spacer(Modifier.weight(1f))
        BasicText(fmt.format(now).uppercase(), style = DeskStyle.clock)
    }
}

@Composable
private fun Taskbar(wm: DeskWindowManager, displayId: Int) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(DeskStyle.title).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TaskButton("◈ APPS", highlighted = true) { wm.open(DeskApp.Apps) }
        TaskButton(">_ TERM") { wm.open(DeskApp.Terminal) }
        TaskButton("▤ FILES") { wm.open(DeskApp.Files) }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 8.dp).background(DeskStyle.line))
        Spacer(Modifier.width(8.dp))
        for (win in wm.windows) {
            androidx.compose.runtime.key(win.id) {
                TaskButton(
                    win.app.title,
                    active = !win.minimized && wm.focused === win,
                    dim = win.minimized,
                ) { wm.toggleFromTaskbar(win) }
            }
        }
        if (wm.recentApps.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 8.dp).background(DeskStyle.line))
            Spacer(Modifier.width(8.dp))
        }
        // Android apps started from this desktop: a click brings the app's task forward on this display.
        for (app in wm.recentApps) {
            androidx.compose.runtime.key(app.component.flattenToString() + app.user.hashCode()) {
                AppTaskIcon(app) {
                    val dm = context.resources.displayMetrics
                    DesktopLaunch.startApp(context, app.component, app.user, displayId, DesktopLaunch.nextBounds(dm.widthPixels, dm.heightPixels))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        TaskButton("ⓘ") { wm.open(DeskApp.About) }
    }
}

@Composable
private fun TaskButton(
    label: String,
    highlighted: Boolean = false,
    active: Boolean = false,
    dim: Boolean = false,
    onClick: () -> Unit,
) {
    val color = when {
        highlighted || active -> DeskStyle.accent
        dim -> DeskStyle.dim.copy(alpha = 0.6f)
        else -> DeskStyle.text
    }
    Box(
        Modifier
            .padding(horizontal = 3.dp, vertical = 6.dp)
            .fillMaxHeight()
            .then(if (active) Modifier.background(DeskStyle.accentFaint) else Modifier)
            .border(1.dp, if (active || highlighted) DeskStyle.accent else DeskStyle.line)
            .semantics { contentDescription = label }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(label, style = DeskStyle.label.copy(color = color)) }
}

/** Static eDEX grid: fine lines every 32 dp, brighter every 4th, a faint accent crosshair in the middle. */
@Composable
private fun GridBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        val step = 32.dp.toPx()
        var i = 0
        var x = 0f
        while (x < size.width) {
            drawLine(if (i % 4 == 0) DeskStyle.line else DeskStyle.line.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height), 1f)
            x += step; i++
        }
        i = 0
        var y = 0f
        while (y < size.height) {
            drawLine(if (i % 4 == 0) DeskStyle.line else DeskStyle.line.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), 1f)
            y += step; i++
        }
        val c = center
        val r = minOf(size.width, size.height) * 0.18f
        drawCircle(DeskStyle.accent.copy(alpha = 0.10f), r, c, style = Stroke(1.5f))
        drawCircle(DeskStyle.accent.copy(alpha = 0.05f), r * 1.5f, c, style = Stroke(1f))
        drawLine(DeskStyle.accent.copy(alpha = 0.12f), Offset(c.x - r * 1.7f, c.y), Offset(c.x + r * 1.7f, c.y), 1f)
        drawLine(DeskStyle.accent.copy(alpha = 0.12f), Offset(c.x, c.y - r * 1.7f), Offset(c.x, c.y + r * 1.7f), 1f)
    }
}

@Composable
private fun DeskAppContent(app: DeskApp, displayId: Int, wm: DeskWindowManager) {
    when (app) {
        DeskApp.Apps -> AppsWindow(displayId, wm)
        DeskApp.Terminal -> TerminalWindow(displayId)
        DeskApp.Files -> FilesWindow(displayId)
        DeskApp.About -> AboutWindow(displayId)
    }
}

@Composable
private fun AppTaskIcon(app: DeskAppEntry, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp, vertical = 4.dp).fillMaxHeight()
            .semantics { contentDescription = app.label }
            .clickable(onClick = onClick).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (app.icon != null) androidx.compose.foundation.Image(app.icon, null, Modifier.padding(2.dp).fillMaxHeight())
        else BasicText(app.label.take(2), style = DeskStyle.label.copy(color = DeskStyle.text))
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: our own in-process windows (terminal, files, apps) — model and window frame.
package de.mm20.launcher2.ui.edex.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class DeskApp(val title: String) { Terminal("TERMINAL"), Files("FILES"), Apps("APPS"), About("SYSTEM") }

/** One window. Geometry in dp, relative to the desktop area (between the top bar and the taskbar). */
class DeskWindow(val id: Int, val app: DeskApp, x: Float, y: Float, w: Float, h: Float) {
    var x by mutableStateOf(x)
    var y by mutableStateOf(y)
    var w by mutableStateOf(w)
    var h by mutableStateOf(h)
    var minimized by mutableStateOf(false)
    var maximized by mutableStateOf(false)
}

/** Window stack; last = topmost/focused. Pure state, no Android: unit-tested. */
class DeskWindowManager {
    val windows = mutableStateListOf<DeskWindow>()
    /** Android apps started from this desktop, newest first (no privileged recents API: just what we launched). */
    val recentApps = mutableStateListOf<DeskAppEntry>()
    private var nextId = 1
    var areaW = 1280f
    var areaH = 720f

    val focused: DeskWindow? get() = windows.lastOrNull { !it.minimized }

    fun open(app: DeskApp, single: Boolean = app != DeskApp.Terminal): DeskWindow {
        if (single) windows.firstOrNull { it.app == app }?.let { it.minimized = false; focus(it); return it }
        val n = windows.size % 6
        val w = (areaW * 0.5f).coerceIn(MIN_W, areaW)
        val h = (areaH * 0.6f).coerceIn(MIN_H, areaH)
        val win = DeskWindow(nextId++, app, 48f + n * 32f, 32f + n * 28f, w, h)
        clamp(win)
        windows.add(win)
        return win
    }

    fun focus(win: DeskWindow) {
        if (windows.lastOrNull() === win) return
        if (windows.remove(win)) windows.add(win)
    }

    fun close(win: DeskWindow) { windows.remove(win) }

    fun noteLaunched(app: DeskAppEntry) {
        recentApps.removeAll { it.component == app.component && it.user == app.user }
        recentApps.add(0, app)
        while (recentApps.size > MAX_RECENT) recentApps.removeAt(recentApps.lastIndex)
    }

    fun minimize(win: DeskWindow) { win.minimized = true }

    /** Taskbar click: restore + focus a minimized/background window, minimize the focused one. */
    fun toggleFromTaskbar(win: DeskWindow) {
        if (!win.minimized && focused === win) win.minimized = true
        else { win.minimized = false; focus(win) }
    }

    fun moveBy(win: DeskWindow, dx: Float, dy: Float) {
        if (win.maximized) return
        win.x += dx; win.y += dy
        clamp(win)
    }

    fun resizeBy(win: DeskWindow, dw: Float, dh: Float) {
        if (win.maximized) return
        win.w = (win.w + dw).coerceIn(MIN_W, areaW)
        win.h = (win.h + dh).coerceIn(MIN_H, areaH)
        clamp(win)
    }

    /** Keeps at least the title bar reachable: the window may hang off the right/bottom but not lose its grip. */
    fun clamp(win: DeskWindow) {
        win.w = win.w.coerceIn(MIN_W, maxOf(MIN_W, areaW))
        win.h = win.h.coerceIn(MIN_H, maxOf(MIN_H, areaH))
        win.x = win.x.coerceIn(-(win.w - GRIP), maxOf(0f, areaW - GRIP))
        win.y = win.y.coerceIn(0f, maxOf(0f, areaH - TITLE_H))
    }

    companion object {
        const val MAX_RECENT = 8
        const val MIN_W = 280f
        const val MIN_H = 180f
        const val GRIP = 96f
        const val TITLE_H = 28f
    }
}

/** The eDEX window chrome: thin accent border, mono title bar, _ □ × buttons, bottom-right resize grip. */
@Composable
fun DeskWindowFrame(
    win: DeskWindow,
    wm: DeskWindowManager,
    focused: Boolean,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val accent = if (focused) DeskStyle.accent else DeskStyle.line
    val geomMod = if (win.minimized) Modifier.layout { m, c ->
        m.measure(c.copy(minWidth = 0, minHeight = 0)); layout(0, 0) {}
    }
    else if (win.maximized) Modifier.fillMaxSize()
    else Modifier
        .offset { with(density) { IntOffset(win.x.dp.roundToPx(), win.y.dp.roundToPx()) } }
        .size(win.w.dp, win.h.dp)
    Box(
        geomMod
            .pointerInput(win.id) {
                // Focus on any press inside the window, without consuming it.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    wm.focus(win)
                }
            }
            .background(DeskStyle.panel)
            .border(1.dp, accent)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(DeskWindowManager.TITLE_H.dp)
                    .background(if (focused) DeskStyle.titleFocused else DeskStyle.title)
                    .pointerInput(win.id) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            with(density) { wm.moveBy(win, drag.x.toDp().value, drag.y.toDp().value) }
                        }
                    }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(win.app.title, style = DeskStyle.label.copy(color = if (focused) DeskStyle.accent else DeskStyle.dim))
                Spacer(Modifier.weight(1f))
                TitleButton("_", "Minimize") { wm.minimize(win) }
                TitleButton(if (win.maximized) "❐" else "□", "Maximize") { win.maximized = !win.maximized }
                TitleButton("×", "Close") { wm.close(win) }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
        }
        if (!win.maximized) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(18.dp)
                    .semantics { contentDescription = "Resize" }
                    .pointerInput(win.id) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            with(density) { wm.resizeBy(win, drag.x.toDp().value, drag.y.toDp().value) }
                        }
                    }
            ) {
                BasicText("◢", Modifier.align(Alignment.BottomEnd), style = DeskStyle.label.copy(color = accent))
            }
        }
    }
}

@Composable
private fun TitleButton(glyph: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(28.dp, DeskWindowManager.TITLE_H.dp)
            .semantics { contentDescription = label }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { BasicText(glyph, style = DeskStyle.label.copy(color = DeskStyle.text)) }
}

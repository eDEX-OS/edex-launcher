// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: a terminal window — a local /system/bin/sh (app sandbox, no tty), plus a Termux hand-off.
package de.mm20.launcher2.ui.edex.desktop

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.concurrent.thread

/**
 * A line-oriented shell session: one `sh` process, stdout+stderr merged, read on a daemon thread into [lines].
 * Runs as the launcher's own uid in its sandbox — the same thing `adb shell run-as` would give you, nothing more.
 */
class ShellSession(home: File) {
    val lines = mutableStateListOf<String>()
    private val process: Process? = runCatching {
        ProcessBuilder("/system/bin/sh")
            .directory(home)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = home.absolutePath; environment()["TERM"] = "dumb" }
            .start()
    }.onFailure { lines.add("sh failed to start: ${it.message}") }.getOrNull()
    private val writer = process?.outputStream?.let { OutputStreamWriter(it) }

    init {
        if (process != null) lines.add("eDEX terminal · /system/bin/sh in the launcher's sandbox (no root, no tty) · cwd ${home.absolutePath}")
    }

    init {
        process?.let { p ->
            thread(isDaemon = true, name = "edex-desk-sh") {
                val r = InputStreamReader(p.inputStream)
                val sb = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = runCatching { r.read(buf) }.getOrDefault(-1)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val c = buf[i]
                        if (c == '\n') { post(sb.toString()); sb.setLength(0) } else if (c != '\r') sb.append(c)
                    }
                    if (sb.isNotEmpty() && !r.ready()) { post(sb.toString()); sb.setLength(0) }
                }
                post("[process exited]")
            }
        }
    }

    private fun post(s: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            lines.add(s)
            if (lines.size > MAX_LINES) lines.removeRange(0, lines.size - MAX_LINES)
        }
    }

    fun send(cmd: String) {
        lines.add("$ $cmd")
        val w = writer ?: return
        runCatching { w.write(cmd + "\n"); w.flush() }.onFailure { lines.add("write failed: ${it.message}") }
    }

    fun close() { runCatching { writer?.close() }; process?.destroy() }

    companion object { const val MAX_LINES = 2000 }
}

private const val TERMUX = "com.termux"

private fun termuxInstalled(context: Context) =
    runCatching { context.packageManager.getPackageInfo(TERMUX, 0) }.isSuccess

@Composable
fun TerminalWindow(displayId: Int) {
    val context = LocalContext.current
    val session = remember { ShellSession(context.filesDir) }
    DisposableEffect(session) { onDispose { session.close() } }
    var input by remember { mutableStateOf("") }
    val history = remember { mutableStateListOf<String>() }
    var histPos by remember { mutableStateOf(-1) }
    val listState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(session.lines.size) { if (session.lines.isNotEmpty()) listState.scrollToItem(session.lines.size - 1) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun submit() {
        val cmd = input
        input = ""; histPos = -1
        if (cmd.isNotBlank()) history.add(cmd)
        if (cmd.trim() == "clear") session.lines.clear() else session.send(cmd)
    }

    Column(Modifier.fillMaxSize().padding(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("sh · app sandbox", style = DeskStyle.label)
            Spacer(Modifier.weight(1f))
            if (termuxInstalled(context)) {
                Box(
                    Modifier.border(1.dp, DeskStyle.line).clickable {
                        val i = context.packageManager.getLaunchIntentForPackage(TERMUX)
                        if (i != null) {
                            val dm = context.resources.displayMetrics
                            DesktopLaunch.startIntent(context, i, displayId, DesktopLaunch.nextBounds(dm.widthPixels, dm.heightPixels))
                        }
                    }.padding(horizontal = 8.dp, vertical = 2.dp)
                ) { BasicText("OPEN TERMUX", style = DeskStyle.label.copy(color = DeskStyle.accent)) }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            itemsIndexed(session.lines) { _, l -> BasicText(l, style = DeskStyle.term) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("❯", style = DeskStyle.term.copy(color = DeskStyle.accent))
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                input, { input = it },
                singleLine = true,
                textStyle = DeskStyle.term,
                cursorBrush = SolidColor(DeskStyle.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.Enter, Key.NumPadEnter -> { submit(); true }
                        Key.DirectionUp -> {
                            if (history.isNotEmpty()) {
                                histPos = if (histPos < 0) history.lastIndex else (histPos - 1).coerceAtLeast(0)
                                input = history[histPos]
                            }
                            true
                        }
                        Key.DirectionDown -> {
                            if (histPos >= 0) {
                                histPos++
                                input = if (histPos > history.lastIndex) { histPos = -1; "" } else history[histPos]
                            }
                            true
                        }
                        else -> false
                    }
                },
            )
        }
    }
}

/** Starts Termux's own UI on this display; RUN_COMMAND needs Termux's allow-external-apps + a runtime permission. */
@Suppress("unused")
fun termuxRunCommandIntent(command: String): Intent =
    Intent("com.termux.RUN_COMMAND").setClassName(TERMUX, "com.termux.app.RunCommandService")
        .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
        .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
        .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)

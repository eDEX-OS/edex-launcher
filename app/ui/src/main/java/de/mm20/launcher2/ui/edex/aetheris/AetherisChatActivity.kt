// SPDX-License-Identifier: AGPL-3.0-or-later
// Fallback chat sheet (surface `launcher-chat`), used when the Aetheris app isn't installed or for a quick
// follow-up. Mirrors the app's chat look: owner messages in a bordered ink block, Aetheris replies as plain
// text, mono labels and times.
package de.mm20.launcher2.ui.edex.aetheris

import androidx.compose.ui.text.withStyle
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.base.BaseActivity
import de.mm20.launcher2.ui.component.markdown.MarkdownText
import dev.nullsect0r.edex.aetheris.AetherisAssist
import dev.nullsect0r.edex.aetheris.AetherisClient
import dev.nullsect0r.edex.aetheris.AetherisStore
import dev.nullsect0r.edex.aetheris.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.text.DateFormat
import java.util.Date

class AetherisChatActivity : BaseActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A sheet over whatever was open: after an in-place update Android may still resolve the theme by the old
        // resource id until reboot, so state translucency explicitly (see EdexDesktopActivity).
        if (android.os.Build.VERSION.SDK_INT >= 30) setTranslucent(true)
        val thread = dev.nullsect0r.edex.aetheris.AetherisLinks.normaliseThread(intent.getStringExtra(EXTRA_THREAD))
        val initial = intent.getStringExtra(dev.nullsect0r.edex.aetheris.AetherisRuntime.EXTRA_QUERY)
        val store = AetherisStore.get(this)
        if (!store.paired.value) {
            startActivity(android.content.Intent(this, AetherisActivity::class.java))
            finish(); return
        }
        setContent {
            AeTheme {
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { finish() },
                    sheetState = sheet,
                    containerColor = Ae.ink,
                    contentColor = Ae.bone,
                    scrimColor = Ae.ink.copy(alpha = 0.6f),
                    dragHandle = { Box(Modifier.padding(vertical = 10.dp).width(36.dp).height(3.dp).background(Ae.lineStrong)) },
                ) {
                    ChatSheet(store, AetherisClient.get(store), thread, initial)
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // A notification for another thread while the sheet is open: show that thread.
        if (intent.getStringExtra(EXTRA_THREAD) != this.intent.getStringExtra(EXTRA_THREAD) ||
            intent.hasExtra(dev.nullsect0r.edex.aetheris.AetherisRuntime.EXTRA_QUERY)
        ) {
            setIntent(intent); recreate()
        }
    }

    companion object {
        const val EXTRA_THREAD = dev.nullsect0r.edex.aetheris.AetherisLinks.EXTRA_THREAD
    }
}

private data class Msg(
    val key: String,
    val role: String, // user · assistant · system · summary
    val text: String,
    val ts: Double?,
    val pending: Boolean = false,
)

private fun clock(ts: Double?): String =
    if (ts == null) "" else DateFormat.getTimeInstance(DateFormat.SHORT).format(Date((ts * 1000).toLong()))

/** "✓ Thought for 4 s, ran 3 tool calls and 1 bash script · 12 s · 14:05" from a turn_end event. */
private fun summary(d: JsonObject, ts: Double?): String {
    fun n(k: String) = d[k]?.jsonPrimitive?.doubleOrNull
    val parts = mutableListOf<String>()
    n("thinking_seconds")?.takeIf { it >= 1 }?.let { parts += "Thought for ${it.toInt()} s" }
    val tools = n("tool_calls")?.toInt() ?: 0
    val bash = n("bash_calls")?.toInt() ?: 0
    if (tools > 0 || bash > 0) {
        val t = listOfNotNull(
            if (tools > 0) "$tools tool call" + if (tools == 1) "" else "s" else null,
            if (bash > 0) "$bash bash script" + if (bash == 1) "" else "s" else null,
        ).joinToString(" and ")
        parts += if (parts.isEmpty()) "Ran $t" else "ran $t"
    }
    val head = parts.joinToString(", ").ifEmpty { "Done" }
    return listOfNotNull("✓ $head", n("seconds")?.let { "${it.toInt()} s" }, clock(ts).ifEmpty { null }).joinToString(" · ")
}

@Composable
private fun ChatSheet(store: AetherisStore, client: AetherisClient, thread: String, initial: String?) {
    val context = LocalContext.current
    val messages = remember { mutableStateListOf<Msg>() }
    val drafts = remember { mutableStateMapOf<String, String>() }
    val running = remember { mutableStateMapOf<String, Long>() } // turn → started (ms)
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sentInitial by rememberSaveable { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Read out by a hidden polite live region; changes only on transitions, never per streamed word.
    var liveStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val paired by store.paired.collectAsState()

    fun add(e: JsonObject) {
        val d = e["data"]?.jsonObject ?: return
        val key = e["id"]?.jsonPrimitive?.longOrNull?.toString() ?: return
        val ts = e["ts"]?.jsonPrimitive?.doubleOrNull
        when (e.str("kind")) {
            "message" -> {
                val role = d.str("role") ?: return
                if (role == "system" && d.str("source") != "events") return
                d.str("client_id")?.let { cid -> messages.removeAll { it.key == cid } }
                if (messages.none { it.key == key }) messages += Msg(key, role, d.str("text") ?: "", ts)
            }
            "turn_end" -> {
                e.str("turn")?.let { drafts.remove(it); running.remove(it) }
                if (messages.none { it.key == key }) messages += Msg(key, "summary", summary(d, ts), ts)
            }
        }
    }

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        scope.launch {
            try {
                val sent = withContext(Dispatchers.IO) { client.send(t, thread, AetherisAssist.SURFACE_CHAT) }
                if (messages.none { it.key == sent.clientId }) messages += Msg(sent.clientId, "user", t, null, pending = true)
                error = null
                liveStatus = "Asking Aetheris"
            } catch (e: Exception) {
                // Keep the text so the send button can try again.
                if (input.isBlank()) input = t
                error = "Not sent. Tap send to try again."
            }
        }
    }
    val sendInput: () -> Unit = { val t = input; input = ""; send(t) }

    LaunchedEffect(thread) {
        var since: Long? = null
        try {
            val events = withContext(Dispatchers.IO) { client.events(thread, 80) }
            events.filter { it.str("kind") == "message" || it.str("kind") == "turn_end" }.forEach(::add)
            since = events.mapNotNull { it["id"]?.jsonPrimitive?.longOrNull }.maxOrNull()
        } catch (e: Exception) { error = e.message }
        loaded = true
        if (messages.isNotEmpty()) list.scrollToItem(messages.size - 1)
        while (isActive && store.paired.value) {
            runCatching {
                withContext(Dispatchers.IO) {
                    client.stream(since) { ev ->
                        ev.id?.let { since = it }
                        if (ev.data.str("thread") != thread) return@stream
                        withContext(Dispatchers.Main) {
                            val turn = ev.data.str("turn")
                            when (ev.data.str("kind")) {
                                "message" -> add(ev.data)
                                "turn_end" -> { add(ev.data); liveStatus = "Aetheris replied" }
                                "turn_start" -> if (turn != null) running[turn] = System.currentTimeMillis()
                                "text_delta" -> if (turn != null) {
                                    if (turn !in running) running[turn] = System.currentTimeMillis()
                                    drafts[turn] = (drafts[turn] ?: "") + (ev.data["data"]?.jsonObject?.str("text") ?: "")
                                }
                            }
                        }
                    }
                }
            }
            delay(3000)
        }
    }
    LaunchedEffect(loaded) {
        if (loaded && initial != null && !sentInitial) { sentInitial = true; send(initial) }
    }
    // Pinned to the bottom as content arrives, unless the owner scrolled up.
    LaunchedEffect(messages.size, drafts.values.sumOf { it.length }, running.size) {
        val n = messages.size + drafts.size + if (running.isNotEmpty()) 1 else 0
        val atBottom = !list.canScrollForward || list.layoutInfo.totalItemsCount <= 1
        if (n > 0 && (atBottom || messages.lastOrNull()?.pending == true)) list.animateScrollToItem(n - 1)
    }
    // Presence while the sheet is in front: the phone's pushes wait meanwhile.
    var resumed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        resumed = false
        MainScope().launch(Dispatchers.IO) { client.presence(false) }
    }
    LaunchedEffect(resumed) {
        while (resumed && isActive) { withContext(Dispatchers.IO) { client.presence(true) }; delay(60_000) }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = if (paired) Ae.accent else Ae.danger)) { append("● ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = Ae.bone, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) {
                        append(store.instanceName.uppercase())
                    }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = Ae.label)) {
                        append(" · " + if (thread == "main") "main" else thread.removePrefix("project:"))
                    }
                },
                style = Ae.label12,
                modifier = Modifier.weight(1f).clearAndSetSemantics {
                    heading()
                    contentDescription = "Aetheris, " + store.instanceName + ", " +
                        (if (thread == "main") "main" else thread.removePrefix("project:")) +
                        if (paired) "" else ", not paired"
                },
            )
            if (AetherisOpen.appInstalled(context)) {
                Box(
                    Modifier.minimumInteractiveComponentSize()
                        .clickable(role = Role.Button) { if (AetherisOpen.openInApp(context, thread)) (context as? android.app.Activity)?.finish() }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("Open in app", style = Ae.monoSmall.copy(color = Ae.accentBright)) }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ae.line))
        error?.let { e ->
            Text("× $e", style = Ae.monoSmall.copy(color = Ae.danger), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                .clearAndSetSemantics { contentDescription = e; liveRegion = LiveRegionMode.Assertive })
        }
        Box(Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            if (liveStatus.isNotEmpty()) contentDescription = liveStatus
        })
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(messages, key = { it.key }) { m ->
                when (m.role) {
                    "user" -> OwnerBlock(m)
                    "summary" -> Text(m.text, style = Ae.monoSmall.copy(fontSize = 11.sp, letterSpacing = 0.04.em),
                        modifier = Modifier.clearAndSetSemantics { contentDescription = m.text.removePrefix("✓ ") })
                    "system" -> {
                        val line = "Worker events · " + clock(m.ts) + " · " + m.text.lineSequence().firstOrNull().orEmpty()
                        Text(
                            "※ $line",
                            style = Ae.monoSmall.copy(fontSize = 11.sp), maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = line },
                        )
                    }
                    else -> AssistantBlock(m.text)
                }
            }
            items(drafts.entries.toList(), key = { "d" + it.key }) { AssistantBlock(it.value, streaming = true) }
            if (running.isNotEmpty()) item(key = "live") { AeLiveLine(running.values.min()) }
        }
        // The prompt box: hairline above, a bordered field starting with ">", a send button; Enter on a
        // hardware keyboard sends (Shift+Enter: new line).
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ae.line))
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(
                Modifier.fillMaxWidth().border(1.dp, if (focused) Ae.accentBright else Ae.lineStrong)
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(">", style = Ae.control.copy(color = Ae.accentBright), modifier = Modifier.padding(end = 10.dp).clearAndSetSemantics {})
                Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    if (input.isEmpty()) Text("Message Aetheris", style = Ae.promptText.copy(color = Ae.label), modifier = Modifier.clearAndSetSemantics {})
                    BasicTextField(
                        input, { input = it }, textStyle = Ae.promptText, cursorBrush = SolidColor(Ae.accentBright),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendInput() }),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                            .onPreviewKeyEvent {
                                if (it.key == Key.Enter && !it.isShiftPressed) {
                                    if (it.type == KeyEventType.KeyDown) sendInput()
                                    true
                                } else false
                            }
                            .semantics { contentDescription = "Message Aetheris" },
                    )
                }
                IconButton(onClick = sendInput, enabled = input.isNotBlank()) {
                    Icon(
                        painterResource(R.drawable.arrow_forward_20px), "Send",
                        tint = if (input.isBlank()) Ae.label else Ae.accentBright,
                    )
                }
            }
            Text("→ to Aetheris", style = Ae.monoSmall.copy(fontSize = 11.sp), modifier = Modifier.padding(top = 6.dp).clearAndSetSemantics {})
        }
    }
}

@Composable
private fun OwnerBlock(m: Msg) {
    Row(
        Modifier.fillMaxWidth().background(Ae.ink2)
            .height(androidx.compose.foundation.layout.IntrinsicSize.Min),
    ) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(if (m.pending) Ae.label else Ae.lineStrong))
        Row(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
            Text(">", style = Ae.promptText.copy(color = Ae.accentBright, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics {})
            Text(m.text, style = Ae.promptText, modifier = Modifier.weight(1f))
            val meta = if (m.pending) "Sending…" else clock(m.ts)
            if (meta.isNotEmpty()) Text(meta, style = Ae.monoSmall.copy(fontSize = 11.sp), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun AssistantBlock(text: String, streaming: Boolean = false) {
    // No live region here: the growing text would be re-read on every word (the sheet announces transitions).
    Row(Modifier.fillMaxWidth()) {
        Text("●", style = Ae.reply.copy(color = Ae.bone, fontSize = 11.sp), modifier = Modifier.padding(top = 5.dp, end = 10.dp).clearAndSetSemantics {})
        // While streaming, read the plain text without the cursor glyph.
        Box(Modifier.weight(1f).then(if (streaming) Modifier.clearAndSetSemantics { contentDescription = text } else Modifier)) {
            androidx.compose.material3.ProvideTextStyle(Ae.reply) {
                if (text.isNotBlank()) MarkdownText(text + if (streaming) " ▍" else "", onTextChange = {})
            }
        }
    }
}

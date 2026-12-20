// SPDX-License-Identifier: AGPL-3.0-or-later
// Fallback chat sheet (surface `launcher-chat`), used when the Aetheris app isn't installed or for a quick
// follow-up. Mirrors the app's chat look: owner messages in a bordered ink block, Aetheris replies as plain
// text, mono labels and times.
package de.mm20.launcher2.ui.edex.aetheris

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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
        val thread = intent.getStringExtra(EXTRA_THREAD) ?: AetherisAssist.THREAD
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

    companion object {
        const val EXTRA_THREAD = "thread"
    }
}

private data class Msg(val key: String, val role: String, val text: String, val ts: Double?, val pending: Boolean = false)

private fun clock(ts: Double?): String =
    if (ts == null) "" else DateFormat.getTimeInstance(DateFormat.SHORT).format(Date((ts * 1000).toLong()))

@Composable
private fun ChatSheet(store: AetherisStore, client: AetherisClient, thread: String, initial: String?) {
    val context = LocalContext.current
    val messages = remember { mutableStateListOf<Msg>() }
    val drafts = remember { mutableStateMapOf<String, String>() }
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sentInitial by rememberSaveable { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val paired by store.paired.collectAsState()

    fun add(e: JsonObject) {
        val d = e["data"]?.jsonObject ?: return
        val role = d.str("role") ?: return
        if (role == "system") return
        val key = e["id"]?.jsonPrimitive?.longOrNull?.toString() ?: return
        d.str("client_id")?.let { cid -> messages.removeAll { it.key == cid } }
        if (messages.none { it.key == key }) {
            messages += Msg(key, role, d.str("text") ?: "", e["ts"]?.jsonPrimitive?.doubleOrNull)
        }
        e.str("turn")?.let { drafts.remove(it) }
    }

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        scope.launch {
            try {
                val sent = withContext(Dispatchers.IO) { client.send(t, thread, AetherisAssist.SURFACE_CHAT) }
                if (messages.none { it.key == sent.clientId }) messages += Msg(sent.clientId, "user", t, null, pending = true)
                error = null
            } catch (e: Exception) { error = e.message ?: "Not sent" }
        }
    }

    LaunchedEffect(thread) {
        var since: Long? = null
        try {
            val events = withContext(Dispatchers.IO) { client.events(thread, 60) }
            events.filter { it.str("kind") == "message" }.forEach(::add)
            since = events.mapNotNull { it["id"]?.jsonPrimitive?.longOrNull }.maxOrNull()
        } catch (e: Exception) { error = e.message }
        loaded = true
        while (isActive && store.paired.value) {
            runCatching {
                withContext(Dispatchers.IO) {
                    client.stream(since) { ev ->
                        ev.id?.let { since = it }
                        if (ev.data.str("thread") != thread) return@stream
                        withContext(Dispatchers.Main) {
                            when (ev.data.str("kind")) {
                                "message" -> add(ev.data)
                                "text_delta" -> ev.data.str("turn")?.let { t ->
                                    drafts[t] = (drafts[t] ?: "") + (ev.data["data"]?.jsonObject?.str("text") ?: "")
                                }
                                "turn_end" -> ev.data.str("turn")?.let { drafts.remove(it) }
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
    LaunchedEffect(messages.size, drafts.values.sumOf { it.length }) {
        val n = messages.size + drafts.size
        if (n > 0) list.animateScrollToItem(n - 1)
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
        // Header: name, thread, and the way into the real app.
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(store.instanceName, style = Ae.title)
                Text(if (thread == "main") "MAIN" else thread.removePrefix("project:").uppercase(), style = Ae.label12)
            }
            if (AetherisOpen.appInstalled(context)) {
                Text(
                    "OPEN IN APP", style = Ae.control, color = Ae.accent,
                    modifier = Modifier.clickable { if (AetherisOpen.openInApp(context, thread)) (context as? android.app.Activity)?.finish() }
                        .padding(8.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ae.line))
        if (!paired) Text("Not paired", style = Ae.small, color = Ae.danger, modifier = Modifier.padding(20.dp))
        error?.let { Text(it, style = Ae.monoSmall, color = Ae.danger, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(messages, key = { it.key }) { m ->
                if (m.role == "user") OwnerBlock(m) else AssistantBlock(m.text, clock(m.ts))
            }
            items(drafts.entries.toList(), key = { "d" + it.key }) { AssistantBlock(it.value + " ▍", null, streaming = true) }
        }
        // Composer: bordered field, mono SEND.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                .border(1.dp, Ae.lineStrong).background(Ae.ink2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp)) {
                if (input.isEmpty()) Text("Message Aetheris", style = Ae.body.copy(color = Ae.label))
                BasicTextField(
                    input, { input = it }, textStyle = Ae.body, cursorBrush = SolidColor(Ae.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send(input); input = "" }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                "SEND", style = Ae.control, color = if (input.isBlank()) Ae.label else Ae.accent,
                modifier = Modifier.clickable(enabled = input.isNotBlank()) { send(input); input = "" }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun OwnerBlock(m: Msg) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = maxWidth * 0.86f)) {
            Box(Modifier.border(1.dp, Ae.lineStrong).background(Ae.ink3).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(m.text, style = Ae.body)
            }
            val meta = if (m.pending) "Sending…" else clock(m.ts)
            if (meta.isNotEmpty()) Text(meta, style = Ae.monoSmall, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun AssistantBlock(text: String, time: String?, streaming: Boolean = false) {
    Column(Modifier.fillMaxWidth().semantics { if (streaming) liveRegion = LiveRegionMode.Polite }) {
        if (text.isNotBlank()) MarkdownText(text, onTextChange = {})
        if (!time.isNullOrEmpty()) Text(time, style = Ae.monoSmall, modifier = Modifier.padding(top = 6.dp))
    }
}

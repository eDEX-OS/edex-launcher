// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: pair with Aetheris (own device) and chat with it from the launcher.
package de.mm20.launcher2.ui.edex.aetheris

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.mm20.launcher2.searchactions.SearchActionService
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.base.BaseActivity
import de.mm20.launcher2.ui.component.markdown.MarkdownText
import de.mm20.launcher2.ui.theme.LauncherTheme
import dev.nullsect0r.edex.aetheris.AetherisClient
import dev.nullsect0r.edex.aetheris.AetherisRuntime
import dev.nullsect0r.edex.aetheris.AetherisStore
import dev.nullsect0r.edex.aetheris.AetherisWidget
import dev.nullsect0r.edex.aetheris.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.koin.android.ext.android.inject

class AetherisActivity : BaseActivity() {
    private val searchActions: SearchActionService by inject()
    private var intentState = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        intentState.value = intent
        val store = AetherisStore.get(this)
        val client = AetherisClient.get(store)
        setContent {
            LauncherTheme {
                val paired by store.paired.collectAsState()
                val i by intentState
                if (paired) {
                    ChatScreen(store, client, i?.getStringExtra(AetherisRuntime.EXTRA_QUERY), onUnpair = {
                        store.clear()
                        kotlinx.coroutines.MainScope().launch { AetherisSearchAction.set(this@AetherisActivity, searchActions, false) }
                    })
                } else {
                    PairScreen(i?.data?.getQueryParameter("server"), i?.data?.getQueryParameter("code")) { server, code ->
                        client.pair(server, code)
                        AetherisSearchAction.set(this@AetherisActivity, searchActions, true)
                        AetherisRuntime.start(this@AetherisActivity)
                        AetherisWidget.refreshAll(this@AetherisActivity)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentState.value = intent
    }
}

@Composable
private fun PairScreen(initialServer: String?, initialCode: String?, pair: suspend (String, String) -> Unit) {
    var server by rememberSaveable { mutableStateOf(initialServer ?: "") }
    var code by rememberSaveable { mutableStateOf(initialCode ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val doPair: () -> Unit = {
        busy = true; error = null
        scope.launch {
            try { withContext(Dispatchers.IO) { pair(server, code) } } catch (e: Exception) { error = e.message ?: "Pairing failed" }
            busy = false
        }
    }
    LaunchedEffect(initialServer, initialCode) {
        if (!initialServer.isNullOrBlank() && !initialCode.isNullOrBlank()) doPair()
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Aetheris") }) }) { pad ->
        Column(
            Modifier.padding(pad).padding(24.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Pair eDEX Launcher with your Aetheris as its own device. On the Aetheris website open " +
                    "Settings → Devices, add a phone, then scan the QR code with your camera or enter the code here.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(server, { server = it }, label = { Text("Instance address") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(code, { code = it }, label = { Text("Pairing code") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = doPair, enabled = !busy && server.isNotBlank() && code.isNotBlank()) {
                Text(if (busy) "Pairing…" else "Pair")
            }
        }
    }
}

private data class Msg(val key: String, val role: String, val text: String)

@Composable
private fun ChatScreen(store: AetherisStore, client: AetherisClient, query: String?, onUnpair: () -> Unit) {
    val context = LocalContext.current
    val messages = remember { mutableStateListOf<Msg>() }
    val drafts = remember { mutableStateMapOf<String, String>() } // turn → streaming text
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var notifications by remember { mutableStateOf(store.notifications) }
    var sentQuery by rememberSaveable { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun add(e: JsonObject) {
        val d = e["data"]?.jsonObject ?: return
        val role = d.str("role") ?: return
        if (role == "system") return
        val key = e["id"]?.jsonPrimitive?.longOrNull?.toString() ?: return
        val cid = d.str("client_id")
        if (cid != null) messages.removeAll { it.key == cid }
        if (messages.none { it.key == key }) messages += Msg(key, role, d.str("text") ?: "")
        e.str("turn")?.let { drafts.remove(it) }
    }

    fun send(text: String) {
        if (text.isBlank()) return
        scope.launch {
            try {
                val cid = withContext(Dispatchers.IO) { client.send(text) }
                if (messages.none { it.key == cid }) messages += Msg(cid, "user", text)
            } catch (e: Exception) { error = e.message }
        }
    }

    LaunchedEffect(Unit) {
        var since: Long? = null
        try {
            val events = withContext(Dispatchers.IO) { client.events("main", 120) }
            events.filter { it.str("kind") == "message" }.forEach(::add)
            since = events.mapNotNull { it["id"]?.jsonPrimitive?.longOrNull }.maxOrNull()
            error = null
        } catch (e: Exception) { error = e.message }
        loaded = true
        while (isActive) {
            try {
                withContext(Dispatchers.IO) {
                    client.stream(since) { ev ->
                        ev.id?.let { since = it }
                        if (ev.data.str("thread") != "main") return@stream
                        withContext(Dispatchers.Main) {
                            when (ev.data.str("kind")) {
                                "message" -> add(ev.data)
                                "text_delta" -> {
                                    val turn = ev.data.str("turn") ?: return@withContext
                                    drafts[turn] = (drafts[turn] ?: "") + (ev.data["data"]?.jsonObject?.str("text") ?: "")
                                }
                                "turn_end" -> ev.data.str("turn")?.let { drafts.remove(it) }
                            }
                        }
                    }
                }
            } catch (e: Exception) { if (!store.paired.value) return@LaunchedEffect }
            delay(3000)
        }
    }
    LaunchedEffect(query, loaded) {
        if (loaded && query != null && query != sentQuery) { sentQuery = query; send(query) }
    }
    LaunchedEffect(messages.size, drafts.values.sumOf { it.length }) {
        val n = messages.size + drafts.size
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    // Presence: hold phone pushes while chatting here.
    var resumed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        resumed = false
        kotlinx.coroutines.MainScope().launch(Dispatchers.IO) { client.presence(false) }
    }
    LaunchedEffect(resumed) {
        while (resumed && isActive) { withContext(Dispatchers.IO) { client.presence(true) }; delay(60_000) }
    }

    if (confirmUnpair) AlertDialog(
        onDismissRequest = { confirmUnpair = false },
        title = { Text("Unpair") },
        text = { Text("The launcher forgets its token. Also remove \"eDEX Launcher\" under Settings → Devices on the Aetheris website.") },
        confirmButton = { TextButton({ confirmUnpair = false; onUnpair() }) { Text("Unpair") } },
        dismissButton = { TextButton({ confirmUnpair = false }) { Text("Cancel") } },
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(store.instanceName, fontFamily = FontFamily.Monospace) },
                actions = {
                    Box {
                        IconButton({ menu = true }) { Icon(painterResource(R.drawable.more_vert_24px), null) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (notifications) "Notifications: on" else "Notifications: off") },
                                onClick = {
                                    notifications = !notifications; store.notifications = notifications
                                    if (notifications && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    menu = false
                                },
                            )
                            DropdownMenuItem(text = { Text("Rotate token") }, onClick = {
                                menu = false
                                scope.launch {
                                    error = try { withContext(Dispatchers.IO) { client.rotate(); client.me() }; null } catch (e: Exception) { e.message }
                                }
                            })
                            DropdownMenuItem(text = { Text("Unpair") }, onClick = { menu = false; confirmUnpair = true })
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp, 4.dp)) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                items(messages, key = { it.key }) { Bubble(it.role, it.text) }
                items(drafts.entries.toList(), key = { "d" + it.key }) { Bubble("assistant", it.value + " ▍") }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input, { input = it }, modifier = Modifier.weight(1f),
                    placeholder = { Text("Ask Aetheris…") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { send(input); input = "" }),
                )
                Spacer(Modifier.padding(4.dp))
                Button({ send(input); input = "" }, enabled = input.isNotBlank()) { Text("Send") }
            }
        }
    }
}

@Composable
private fun Bubble(role: String, text: String) {
    val mine = role == "user"
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(
            Modifier.widthIn(max = 320.dp)
                .background(
                    if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    MaterialTheme.shapes.medium,
                )
                .padding(12.dp)
        ) {
            if (mine) Text(text, color = MaterialTheme.colorScheme.onPrimaryContainer)
            else MarkdownText(text, onTextChange = {})
        }
    }
}

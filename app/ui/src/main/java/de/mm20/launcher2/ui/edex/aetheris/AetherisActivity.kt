// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: Aetheris pairing and status (the launcher is its own device). No chat here: questions go
// through the search bar (inline answers) and conversations open in the Aetheris app.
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.mm20.launcher2.searchactions.SearchActionService
import de.mm20.launcher2.ui.base.BaseActivity
import dev.nullsect0r.edex.aetheris.AetherisAssist
import dev.nullsect0r.edex.aetheris.AetherisClient
import dev.nullsect0r.edex.aetheris.AetherisException
import dev.nullsect0r.edex.aetheris.AetherisRuntime
import dev.nullsect0r.edex.aetheris.AetherisStore
import dev.nullsect0r.edex.aetheris.AetherisWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.io.IOException

class AetherisActivity : BaseActivity() {
    private val searchActions: SearchActionService by inject()
    private var intentState = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = AetherisStore.get(this)
        val client = AetherisClient.get(store)
        // The chat action (our own "Ask Aetheris" search action) goes to the app or the chat sheet. This
        // activity isn't exported, so only our process can send it; the public pair-link alias never routes it.
        if (intent?.action == AetherisRuntime.ACTION_CHAT && !viaPairLink(intent) && store.paired.value) {
            val q = intent.getStringExtra(AetherisRuntime.EXTRA_QUERY)?.take(MAX_QUERY)?.takeIf { it.isNotBlank() }
            if (q != null) {
                startActivity(Intent(this, AetherisChatActivity::class.java).putExtra(AetherisRuntime.EXTRA_QUERY, q))
            } else {
                AetherisOpen.open(this, AetherisAssist.THREAD)
            }
            finish(); return
        }
        intentState.value = intent
        // Tapjacking: any app can prefill the pair screen with a link, so an overlay drawn over this window
        // mustn't be able to press PAIR / REPLACE PAIRING for the user (Android < 12 doesn't block it).
        window.decorView.filterTouchesWhenObscured = true
        setContent {
            AeTheme {
                val paired by store.paired.collectAsState()
                val i by intentState
                Box(Modifier.fillMaxSize().background(Ae.ink).safeDrawingPadding()) {
                    // A pairing link (anyone can send one) only prefills the pair screen: pairing always takes
                    // a tap, and replacing an existing pairing says so first.
                    val pairLink = i?.data?.host == "pair" && !i?.data?.getQueryParameter("code").isNullOrBlank()
                    if (paired && !pairLink) {
                        StatusScreen(store, client, onUnpair = {
                            store.clear()
                            MainScope().launch { AetherisSearchAction.set(this@AetherisActivity, searchActions, false) }
                        })
                    } else key(i) {
                        PairScreen(
                            initialServer = i?.data?.getQueryParameter("server"),
                            initialCode = i?.data?.getQueryParameter("code"),
                            fromLink = pairLink,
                            replacing = if (paired) store.server?.let(::fullAddress) else null,
                            signedOut = !paired && store.signedOut,
                            onCancel = if (paired) ({ intentState.value = null }) else null,
                        ) { server, code ->
                            client.pair(server, code)
                            AetherisSearchAction.set(this@AetherisActivity, searchActions, true)
                            AetherisRuntime.start(this@AetherisActivity)
                            AetherisWidget.refreshAll(this@AetherisActivity)
                            intentState.value = null
                        }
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

    companion object {
        private const val MAX_QUERY = 4000

        /** True when launched through the exported `aetheris://pair` alias (anyone can send those). */
        private fun viaPairLink(intent: Intent) = intent.component?.className?.endsWith(".AetherisPairLink") == true
    }
}

@Composable
private fun SectionLabel(text: String) =
    Text(text, style = Ae.labelBold, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() })

/** [label] is the field's accessible name (the placeholder is only an example and isn't read). */
@Composable
private fun AeField(value: String, onChange: (String) -> Unit, placeholder: String, label: String) {
    Box(Modifier.fillMaxWidth().border(1.dp, Ae.lineStrong).background(Ae.ink2).padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty()) Text(placeholder, style = Ae.body.copy(color = Ae.label), modifier = Modifier.clearAndSetSemantics {})
        BasicTextField(value, onChange, textStyle = Ae.body, singleLine = true, cursorBrush = SolidColor(Ae.accent),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
    }
}

@Composable
private fun AeButton(text: String, enabled: Boolean = true, color: androidx.compose.ui.graphics.Color = Ae.accent, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).border(1.dp, if (enabled) color else Ae.line)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Ae.control, color = if (enabled) color else Ae.label) }
}

/** The full address the launcher would pair with (scheme, host, port and path: what the owner should check). */
private fun fullAddress(server: String): String =
    runCatching { AetherisClient.normalise(server) }.getOrNull()?.takeIf { it.isNotBlank() } ?: server.trim()

@Composable
private fun PairScreen(
    initialServer: String?,
    initialCode: String?,
    fromLink: Boolean,
    replacing: String?,
    signedOut: Boolean,
    onCancel: (() -> Unit)?,
    pair: suspend (String, String) -> Unit,
) {
    var server by rememberSaveable { mutableStateOf(initialServer ?: "") }
    var code by rememberSaveable { mutableStateOf(initialCode ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val doPair: () -> Unit = {
        busy = true; error = null
        scope.launch {
            error = try {
                withContext(Dispatchers.IO) { pair(server, code) }; null
            } catch (e: AetherisException) {
                e.message
            } catch (e: IOException) {
                "Couldn't reach that address. Check it and your connection."
            } catch (e: Exception) {
                "Pairing didn't work. Get a new code on the Aetheris website and try again."
            }
            busy = false
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("AETHERIS", style = Ae.labelBold, color = Ae.accent)
        Text("Pair eDEX Launcher", style = Ae.title, modifier = Modifier.padding(top = 4.dp))
        Text(
            "The launcher pairs as its own device. On the Aetheris website open Settings → Devices, add a phone, " +
                "then scan the QR code with your camera (choose eDEX Launcher) or enter the address and code here.",
            style = Ae.small, modifier = Modifier.padding(top = 12.dp),
        )
        if (signedOut) Text("Aetheris signed this launcher out. Pair again with a new code.",
            style = Ae.small, color = Ae.danger, modifier = Modifier.padding(top = 12.dp))
        SectionLabel("AETHERIS ADDRESS")
        AeField(server, { server = it }, "aetheris.example.com", label = "Aetheris address")
        SectionLabel("PAIRING CODE")
        AeField(code, { code = it }, "ABCD2345", label = "Pairing code")
        if (fromLink && server.isNotBlank()) {
            Text("Pair with ${fullAddress(server)}?", style = Ae.body, modifier = Modifier.padding(top = 20.dp))
        }
        if (replacing != null) {
            Text("This replaces your pairing with $replacing.", style = Ae.small, color = Ae.danger, modifier = Modifier.padding(top = 8.dp))
        }
        error?.let {
            Text(it, style = Ae.small, color = Ae.danger,
                modifier = Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Assertive })
        }
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AeButton(
                if (busy) "PAIRING…" else if (replacing != null) "REPLACE PAIRING" else "PAIR",
                enabled = !busy && server.isNotBlank() && code.isNotBlank(), onClick = doPair,
            )
            if (onCancel != null) AeButton("CANCEL", color = Ae.paper, onClick = onCancel)
        }
    }
}

@Composable
private fun StatusScreen(store: AetherisStore, client: AetherisClient, onUnpair: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notifications by remember { mutableStateOf(store.notifications) }
    var notificationNote by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            notifications = false; store.notifications = false
            notificationNote = "Allow notifications in system settings."
        }
    }
    val setNotifications: (Boolean) -> Unit = {
        notifications = it; store.notifications = it; notificationNote = null
        if (it && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (confirmUnpair) AlertDialog(
        onDismissRequest = { confirmUnpair = false },
        containerColor = Ae.ink2,
        title = { Text("Unpair from Aetheris?", style = Ae.title) },
        text = {
            Text("The launcher stops getting answers and notifications. Also remove eDEX Launcher under " +
                "Settings → Devices on the Aetheris website.", style = Ae.small)
        },
        confirmButton = { TextButton({ confirmUnpair = false; onUnpair() }) { Text("UNPAIR", style = Ae.control, color = Ae.danger) } },
        dismissButton = { TextButton({ confirmUnpair = false }) { Text("CANCEL", style = Ae.control, color = Ae.paper) } },
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("AETHERIS", style = Ae.labelBold, color = Ae.accent)
        Text(store.instanceName, style = Ae.title, modifier = Modifier.padding(top = 4.dp))
        Text("Paired as eDEX Launcher (its own device)" + (store.server?.let { " · " + it.removePrefix("https://") } ?: ""),
            style = Ae.small, modifier = Modifier.padding(top = 8.dp))

        SectionLabel("ASK FROM SEARCH")
        Text("Type a question in the launcher search bar and tap \"Ask Aetheris\": a short answer appears right in the results.",
            style = Ae.small)

        SectionLabel("CONVERSATIONS")
        val installed = AetherisOpen.appInstalled(context)
        Text(
            if (installed) "\"Open in app\" continues in the Aetheris app on the same thread."
            else "The Aetheris app isn't installed, so conversations open in a small chat sheet here.",
            style = Ae.small,
        )
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (installed) AeButton("OPEN AETHERIS APP") { AetherisOpen.openInApp(context, AetherisAssist.THREAD) }
            else AeButton("OPEN CHAT") { AetherisOpen.openSheet(context, AetherisAssist.THREAD) }
        }

        SectionLabel("NOTIFICATIONS")
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(value = notifications, role = Role.Switch, onValueChange = setNotifications),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Questions and updates from Aetheris. Turn this off if the Aetheris app already notifies you.",
                style = Ae.small, modifier = Modifier.weight(1f).padding(end = 12.dp))
            Switch(notifications, onCheckedChange = null)
        }
        notificationNote?.let {
            Text(it, style = Ae.small, color = Ae.danger,
                modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive })
        }

        SectionLabel("DEVICE")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AeButton("RENEW ACCESS KEY", color = Ae.paper) {
                scope.launch {
                    message = try {
                        withContext(Dispatchers.IO) { client.rotate(); client.me() }; "Done. The launcher has a new access key."
                    } catch (e: IOException) {
                        "Couldn't reach Aetheris. Check your connection and try again."
                    } catch (e: Exception) {
                        e.message
                    }
                }
            }
            AeButton("UNPAIR", color = Ae.danger) { confirmUnpair = true }
        }
        message?.let {
            Text(it, style = Ae.monoSmall, modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        Box(Modifier.height(24.dp))
    }
}

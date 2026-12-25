// SPDX-License-Identifier: AGPL-3.0-or-later
// Home-screen status card: active agents and weekly Claude usage, in the Aetheris app's look. Paired only.
package de.mm20.launcher2.ui.edex.aetheris

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import dev.nullsect0r.edex.aetheris.AetherisClient
import dev.nullsect0r.edex.aetheris.AetherisStore
import dev.nullsect0r.edex.aetheris.AetherisWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import org.koin.compose.koinInject

@Composable
fun AetherisStatusCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings: EdexLookSettings = koinInject()
    val enabled by settings.aetherisStatusWidget.collectAsState()
    val store = remember { AetherisStore.get(context) }
    val paired by store.paired.collectAsState()
    if (!enabled || !paired) return

    var line by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
    var offline by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false }
    LaunchedEffect(resumed) {
        // Refresh while the home screen is in front: every 60 s, nothing in the background.
        while (resumed && isActive) {
            try {
                val threads = withContext(Dispatchers.IO) { AetherisClient.get(store).threads().map { it.jsonObject } }
                line = AetherisWidget.summary(threads, store.instanceName)
                offline = false
            } catch (_: Exception) { offline = true }
            delay(60_000)
        }
    }

    val l = line
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = if (offline) Ae.label else Ae.accent)) { append("● ") }
            withStyle(SpanStyle(color = Ae.bone, fontWeight = FontWeight.Bold)) { append("AETHERIS") }
            withStyle(SpanStyle(color = Ae.label)) { append("  ") }
            when {
                offline -> withStyle(SpanStyle(color = Ae.label)) { append("offline") }
                l == null -> withStyle(SpanStyle(color = Ae.label)) { append("…") }
                else -> withStyle(SpanStyle(color = Color(l.third))) { append(l.second) }
            }
        },
        style = Ae.label12,
        modifier = modifier
            // 48 dp touch target around the (smaller) card; screen readers get one sentence.
            .clickable(role = Role.Button, onClickLabel = "Open Aetheris") { AetherisOpen.open(context, "main") }
            .minimumInteractiveComponentSize()
            .clearAndSetSemantics {
                contentDescription = when {
                    offline -> "Aetheris is offline."
                    l == null -> "Aetheris status is loading."
                    else -> "Aetheris status: ${l.second}."
                }
            }
            .border(1.dp, Ae.line)
            .background(Ae.ink2.copy(alpha = 0.82f))
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

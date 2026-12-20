// SPDX-License-Identifier: AGPL-3.0-or-later
// Search-assist card: "Ask Aetheris" answers inline in the launcher search results.
package de.mm20.launcher2.ui.edex.aetheris

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.withStyle
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.launcher.search.common.list.ListItemSurface
import dev.nullsect0r.edex.aetheris.AetherisAssist

/** Shows the assist card when an "Ask Aetheris" answer belongs to the current [query]. */
fun LazyListScope.AetherisAssistResult(query: String, reverse: Boolean) {
    item(key = "aetheris-assist") {
        val state by AetherisAssist.state.collectAsState()
        val s = state ?: return@item
        if (s.query.trim() != query.trim()) return@item
        ListItemSurface(isFirst = true, isLast = true, reverse = reverse) {
            AssistCardContent(s)
        }
    }
}

@Composable
private fun AssistCardContent(s: AetherisAssist.State) {
    val context = LocalContext.current
    val working = s.status == AetherisAssist.Status.Sending || s.status == AetherisAssist.Status.Working
    val startedAt = androidx.compose.runtime.remember(s.query) { System.currentTimeMillis() }
    val primary = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val meta = androidx.compose.ui.text.TextStyle(fontFamily = Ae.mono, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.04.em)
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = primary)) { append("● ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)) { append("AETHERIS") }
                },
                style = meta,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { AetherisAssist.dismiss() }) {
                Icon(painterResource(R.drawable.close_24px), "Dismiss", modifier = Modifier.size(18.dp), tint = dim)
            }
        }
        // The question, as in the app's transcript: ">" then the text.
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                withStyle(androidx.compose.ui.text.SpanStyle(color = primary, fontWeight = FontWeight.Bold)) { append("> ") }
                append(s.query)
            },
            style = androidx.compose.ui.text.TextStyle(fontFamily = Ae.mono, fontSize = 13.sp, lineHeight = 20.sp),
            color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp),
        )
        val body = when {
            s.status == AetherisAssist.Status.Failed -> "× " + (s.error ?: "Something went wrong")
            s.answer.isNotEmpty() -> s.answer + if (working) " ▍" else ""
            else -> null
        }
        if (body != null) {
            Text(
                body,
                style = androidx.compose.ui.text.TextStyle(fontFamily = Ae.sans, fontSize = 15.sp, lineHeight = 24.sp),
                color = if (s.status == AetherisAssist.Status.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 8, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, end = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (working) {
            AeLiveLine(startedAt, glyphColor = primary, wordColor = primary, metaColor = dim, modifier = Modifier.padding(top = 8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { AetherisOpen.open(context, s.thread) }) { Text("Open in app", style = meta, color = primary) }
            TextButton(onClick = { AetherisOpen.openSheet(context, s.thread) }) { Text("Full chat", style = meta, color = primary) }
        }
    }
}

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
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.sms_24px), null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "AETHERIS",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                color = MaterialTheme.colorScheme.primary,
            )
            if (working) {
                Spacer(Modifier.width(10.dp))
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (s.status == AetherisAssist.Status.Sending) "Asking…" else "Working…",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { AetherisAssist.dismiss() }) {
                Icon(painterResource(R.drawable.close_24px), "Dismiss", modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            s.query, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp),
        )
        val body = when {
            s.status == AetherisAssist.Status.Failed -> s.error ?: "Something went wrong"
            s.answer.isNotEmpty() -> s.answer + if (working) " ▍" else ""
            else -> null
        }
        if (body != null) {
            Text(
                body,
                style = MaterialTheme.typography.bodyLarge,
                color = if (s.status == AetherisAssist.Status.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 8, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, end = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { AetherisOpen.open(context, s.thread) }) { Text("Open in app") }
            TextButton(onClick = { AetherisOpen.openSheet(context, s.thread) }) { Text("Full chat") }
        }
    }
}

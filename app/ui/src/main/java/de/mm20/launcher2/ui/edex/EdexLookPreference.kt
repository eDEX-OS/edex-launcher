// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: Settings → Appearance → Look.
package de.mm20.launcher2.ui.edex

import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import de.mm20.launcher2.preferences.edex.EdexLook
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.ListPreference
import de.mm20.launcher2.ui.component.preferences.Preference
import org.koin.compose.koinInject

@Composable
fun edexLookName(look: EdexLook): String = stringResource(
    when (look) {
        EdexLook.Hybrid -> R.string.edex_look_hybrid
        EdexLook.Classic -> R.string.edex_look_classic
        EdexLook.Modern -> R.string.edex_look_modern
        EdexLook.Minimal -> R.string.edex_look_minimal
        EdexLook.Stock -> R.string.edex_look_stock
    }
)

@Composable
fun EdexLookPreferences() {
    val settings: EdexLookSettings = koinInject()
    val look by settings.look.collectAsState(null)
    val customized by settings.customized.collectAsState(false)
    val current = look ?: return
    val name = edexLookName(current)
    ListPreference(
        title = stringResource(R.string.edex_look),
        summary = if (customized) stringResource(R.string.edex_look_custom, name) else name,
        items = EdexLook.entries.map { edexLookName(it) to it },
        value = current,
        onValueChanged = { if (it != null) settings.setLook(it) },
    )
    var confirm by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    if (customized) {
        Preference(
            title = stringResource(R.string.edex_look_reset),
            summary = stringResource(R.string.edex_look_reset_summary, name),
            onClick = { confirm = true },
        )
    }
    val context = LocalContext.current
    undo?.let { u ->
        // Live region: TalkBack announces the Undo row when it appears.
        Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Preference(
                title = stringResource(R.string.edex_look_undo),
                summary = stringResource(R.string.edex_look_undo_summary),
                onClick = { u(); undo = null },
            )
        }
        LaunchedEffect(u) {
            // Honour the user's "Time to take action" accessibility setting.
            val timeout = if (Build.VERSION.SDK_INT >= 29) {
                context.getSystemService(AccessibilityManager::class.java)?.getRecommendedTimeoutMillis(
                    UNDO_TIMEOUT_MS,
                    AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT,
                ) ?: UNDO_TIMEOUT_MS
            } else UNDO_TIMEOUT_MS
            delay(timeout.toLong())
            if (undo === u) undo = null
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.edex_look_reset_confirm_title)) },
            text = { Text(stringResource(R.string.edex_look_reset_confirm_text, name)) },
            // Cancel is the prominent, safe choice; resetting is the quiet destructive one.
            confirmButton = { Button(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } },
            dismissButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch { undo = settings.reset() }
                }) { Text(stringResource(R.string.edex_look_reset_confirm_action), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

private const val UNDO_TIMEOUT_MS = 15_000

// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: Settings → Appearance → Look.
package de.mm20.launcher2.ui.edex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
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
    if (customized) {
        Preference(
            title = stringResource(R.string.edex_look_reset),
            summary = stringResource(R.string.edex_look_reset_summary, name),
            onClick = { settings.reset() },
        )
    }
}

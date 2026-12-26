// SPDX-License-Identifier: AGPL-3.0-or-later
// Settings → Home screen → eDEX desktop on external displays.
package de.mm20.launcher2.ui.edex.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.component.preferences.SwitchPreference

@Composable
fun EdexDesktopPreferences() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(DesktopPrefs.isEnabled(context)) }
    var auto by remember { mutableStateOf(DesktopPrefs.isFallbackAutoOpen(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    SwitchPreference(
        title = "eDEX desktop on external displays",
        summary = "When a monitor is connected, show the eDEX desktop on it instead of the system desktop",
        value = enabled,
        onValueChanged = { DesktopPrefs.setEnabled(context, it); enabled = it },
    )
    SwitchPreference(
        title = "Open it if the system doesn't",
        summary = "If the system keeps its own desktop on the monitor, open the eDEX desktop there as a window",
        value = auto,
        enabled = enabled,
        onValueChanged = { DesktopPrefs.setFallbackAutoOpen(context, it); auto = it },
    )
    Preference(
        title = "Open on connected display now",
        summary = status ?: "Opens the eDEX desktop on the first external display",
        enabled = enabled,
        onClick = {
            val d = DesktopDisplayWatcher.externalDisplays(context).firstOrNull()
            status = when {
                d == null -> "No external display connected"
                DesktopLaunch.openDesktopOn(context, d.displayId) -> "Opened on display ${d.displayId} (${d.name})"
                else -> "The system refused to open it on display ${d.displayId}"
            }
        },
    )
}

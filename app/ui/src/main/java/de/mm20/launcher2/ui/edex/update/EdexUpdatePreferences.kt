// SPDX-License-Identifier: AGPL-3.0-or-later
// Settings → About → Updates (GitHub build only).
package de.mm20.launcher2.ui.edex.update

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.component.preferences.PreferenceCategory
import de.mm20.launcher2.ui.component.preferences.SwitchPreference
import kotlinx.coroutines.launch

@Composable
fun EdexUpdatePreferences() {
    val c = EdexUpdates.controller ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by c.state.collectAsState()
    var auto by remember { mutableStateOf(c.autoCheck) }
    var showNotes by remember { mutableStateOf(false) }

    PreferenceCategory(title = "Updates") {
        SwitchPreference(
            title = "Check for updates automatically",
            summary = "Once a day in the background; a quiet notification when a new version is out. Never interrupts you.",
            value = auto,
            onValueChanged = { auto = it; c.autoCheck = it },
        )
        Preference(
            title = when (val s = state) {
                is UpdateState.Available -> "Update to ${s.version}"
                is UpdateState.Downloading -> "Downloading ${s.version}… ${(s.fraction * 100).toInt()} %"
                is UpdateState.Installing -> "Installing ${s.version}…"
                is UpdateState.Checking -> "Checking…"
                else -> "Check for updates"
            },
            summary = when (val s = state) {
                is UpdateState.UpToDate -> "You have the latest version"
                is UpdateState.Available -> "Tap to see what's new and install"
                is UpdateState.Failed -> s.message
                is UpdateState.Downloading, is UpdateState.Installing -> "Verified against the release's SHA-256 before installing"
                else -> "From GitHub releases (eDEX-OS/edex-launcher)"
            },
            onClick = {
                when (state) {
                    is UpdateState.Available -> showNotes = true
                    is UpdateState.Downloading, is UpdateState.Installing, is UpdateState.Checking -> {}
                    else -> scope.launch { c.check(context) }
                }
            },
        )
    }

    val s = state
    if (showNotes && s is UpdateState.Available) {
        AlertDialog(
            onDismissRequest = { showNotes = false },
            title = { Text("eDEX Launcher ${s.version}") },
            text = { Text(s.notes.ifBlank { "A new version is available." } +
                if (!c.canInstall(context)) "\n\nAndroid will first ask you to allow eDEX Launcher to install updates." else "") },
            confirmButton = {
                Button({
                    showNotes = false
                    if (!c.canInstall(context)) c.openInstallPermission(context)
                    else scope.launch { c.install(context) }
                }) { Text(if (c.canInstall(context)) "Install" else "Allow installs") }
            },
            dismissButton = { TextButton({ showNotes = false }) { Text("Later") } },
        )
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.linux

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.locals.LocalBackStack
import dev.nullsect0r.edex.linux.TermuxDetector

/** Settings → Integrations → "Linux apps". Not shown in the Play build (no RUN_COMMAND permission declared). */
@Composable
fun LinuxPreference() {
    val context = LocalContext.current
    val supported = remember { TermuxDetector.declaresRunCommand(context) }
    if (!supported) return
    val backStack = LocalBackStack.current
    Preference(
        title = "Linux apps",
        summary = "Desktop Linux apps through Termux, each in its own window",
        icon = R.drawable.terminal_24px,
        onClick = { backStack.add(LinuxSettingsRoute) },
    )
}

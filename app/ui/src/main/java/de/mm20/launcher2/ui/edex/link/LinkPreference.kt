// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.link

import androidx.compose.runtime.Composable
import de.mm20.launcher2.ui.locals.LocalBackStack
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.Preference

@Composable
fun LinkPreference() {
    val backStack = LocalBackStack.current
    Preference(
        title = "eDEX Link",
        summary = "Texts, notifications, files and clipboard with your eDEX laptop",
        icon = R.drawable.link_24px,
        onClick = { backStack.add(LinkSettingsRoute) },
    )
}

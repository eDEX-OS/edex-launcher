// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.SwitchPreference
import org.koin.compose.koinInject

/** Settings → Home screen → "Aetheris status widget". */
@Composable
fun EdexHomeWidgetPreference() {
    val settings: EdexLookSettings = koinInject()
    val enabled by settings.aetherisStatusWidget.collectAsState()
    SwitchPreference(
        title = stringResource(R.string.edex_status_widget),
        summary = stringResource(R.string.edex_status_widget_summary),
        value = enabled,
        onValueChanged = { settings.setAetherisStatusWidget(it) },
    )
    val position by settings.aetherisStatusWidgetPosition.collectAsState()
    val names = listOf("Top (under the clock)", "Upper middle", "Middle", "Lower middle", "Bottom (above the dock)")
    de.mm20.launcher2.ui.component.preferences.ListPreference(
        title = "Aetheris status widget position",
        items = names.mapIndexed { i, n -> n to i },
        value = position,
        enabled = enabled,
        onValueChanged = { settings.setAetherisStatusWidgetPosition(it) },
    )
}

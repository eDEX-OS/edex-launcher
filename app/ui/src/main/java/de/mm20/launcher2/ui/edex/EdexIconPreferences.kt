// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: quick icon-pack pick + theme tint in Settings → Appearance (general icon-pack support).
package de.mm20.launcher2.ui.edex

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import de.mm20.launcher2.icons.IconService
import de.mm20.launcher2.preferences.ui.IconSettings
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.component.preferences.ListPreference
import de.mm20.launcher2.ui.component.preferences.SliderPreference
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import androidx.compose.material3.Text
import de.mm20.launcher2.ui.component.preferences.SwitchPreference
import de.mm20.launcher2.ui.locals.LocalBackStack
import de.mm20.launcher2.ui.settings.icons.IconsSettingsRoute
import org.koin.compose.koinInject

@Composable
fun EdexIconPreferences() {
    val context = LocalContext.current
    val backStack = LocalBackStack.current
    val iconSettings: IconSettings = koinInject()
    val iconService: IconService = koinInject()
    val icons by iconSettings.collectAsState(null)
    val packs by remember { iconService.getInstalledIconPacks() }.collectAsState(emptyList())
    val current = packs.firstOrNull { it.packageName == icons?.iconPack }

    Preference(
        title = stringResource(R.string.preference_icon_pack),
        summary = when {
            packs.isEmpty() -> stringResource(R.string.edex_icon_pack_none)
            current != null -> current.name
            else -> stringResource(R.string.edex_icon_pack_system, packs.size)
        },
        onClick = {
            if (packs.isNotEmpty()) {
                backStack.add(IconsSettingsRoute)
            } else {
                val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=icon%20pack&c=apps"))
                try {
                    context.startActivity(market)
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=icon%20pack&c=apps"))
                    )
                }
            }
        },
    )
    val look: EdexLookSettings = koinInject()
    val bgOpacity by look.iconBackgroundOpacity.collectAsState()
    val mode = when {
        bgOpacity >= 0.999f -> 0
        bgOpacity <= 0.001f -> 2
        else -> 1
    }
    ListPreference(
        title = stringResource(R.string.edex_icon_bg),
        items = listOf(
            stringResource(R.string.edex_icon_bg_shape) to 0,
            stringResource(R.string.edex_icon_bg_translucent) to 1,
            stringResource(R.string.edex_icon_bg_none) to 2,
        ),
        value = mode,
        onValueChanged = {
            look.setIconBackgroundOpacity(
                when (it) { 0 -> 1f; 2 -> 0f; else -> if (mode == 1) bgOpacity else 0.4f }
            )
        },
    )
    if (mode == 1) {
        SliderPreference(
            title = stringResource(R.string.edex_icon_bg_opacity),
            value = (bgOpacity * 100).toInt(),
            min = 5,
            max = 95,
            step = 5,
            onValueChanged = { look.setIconBackgroundOpacity(it / 100f) },
            label = { Text("$it%") },
        )
    }
    SwitchPreference(
        title = stringResource(R.string.edex_icon_tint),
        summary = stringResource(R.string.edex_icon_tint_summary),
        value = icons?.themedIcons == true && icons?.forceThemed == true,
        onValueChanged = {
            iconSettings.setThemedIcons(it)
            iconSettings.setForceThemedIcons(it)
        },
    )
}

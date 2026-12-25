// SPDX-License-Identifier: AGPL-3.0-or-later
// Debug builds only: switch the eDEX look and colour palette from adb (screenshot tests).
//   adb shell am broadcast -n <pkg>/de.mm20.launcher2.ui.edex.DebugLook \
//       --es look Classic --es colors 1:8 --es scheme Dark
// look: Hybrid|Classic|Modern|Minimal|Stock. colors: "<msb>:<lsb>" theme id (0:0 = default,
// 1:N = eDEX palette N). scheme: Light|Dark|System. Look is applied first, then colors/scheme.
package de.mm20.launcher2.ui.edex

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import de.mm20.launcher2.preferences.ColorScheme
import de.mm20.launcher2.preferences.edex.EdexLook
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import de.mm20.launcher2.preferences.ui.UiSettings
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.UUID

class DebugLook : BroadcastReceiver(), KoinComponent {
    private val lookSettings: EdexLookSettings by inject()
    private val uiSettings: UiSettings by inject()

    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("look")?.let { n ->
            EdexLook.entries.firstOrNull { it.name.equals(n, true) }?.let { lookSettings.setLook(it) }
        }
        intent.getStringExtra("colors")?.split(":")?.takeIf { it.size == 2 }?.let { (a, b) ->
            uiSettings.setColorsId(UUID(a.toLong(), b.toLong()))
        }
        intent.getStringExtra("scheme")?.let { n ->
            ColorScheme.entries.firstOrNull { it.name.equals(n, true) }?.let { uiSettings.setColorScheme(it) }
        }
        Log.i("DebugLook", "applied ${intent.extras?.keySet()?.associateWith { intent.getStringExtra(it) }}")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Debug builds only: switch the eDEX desktop's SECONDARY_HOME alias on/off WITHOUT touching the setting, to simulate
// a device that forces its own secondary home (config_useSystemProvidedLauncherForSecondary) and test the fallback:
//   adb shell am broadcast -n <pkg>/de.mm20.launcher2.ui.edex.DebugDesktopAlias --ez enabled false
package de.mm20.launcher2.ui.edex

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import de.mm20.launcher2.ui.edex.desktop.DesktopPrefs

class DebugDesktopAlias : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val on = intent.getBooleanExtra("enabled", true)
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context.packageName, DesktopPrefs.ALIAS),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        Log.i("EdexDesktop", "debug: SECONDARY_HOME alias enabled=$on")
    }
}

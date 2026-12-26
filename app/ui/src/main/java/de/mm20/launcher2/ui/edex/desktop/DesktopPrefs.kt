// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop on external displays: the on/off setting.
package de.mm20.launcher2.ui.edex.desktop

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit

/**
 * "eDEX desktop on external displays". On by default. Switching it off disables the SECONDARY_HOME alias,
 * so the system falls back to its own secondary-display launcher (on Pixel: the desktop-mode Pixel Launcher /
 * taskbar), and stops the launch-on-display fallback. The phone-screen launcher never reads this.
 */
object DesktopPrefs {
    private const val FILE = "edex_desktop"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_FALLBACK = "fallback_auto_open"
    const val ALIAS = "de.mm20.launcher2.ui.edex.desktop.EdexSecondaryHome"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context.packageName, ALIAS),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    /**
     * Fallback for devices that ignore our SECONDARY_HOME (config_useSystemProvidedLauncherForSecondary): when an
     * external display appears, the phone launcher opens the desktop activity on it with setLaunchDisplayId.
     * On by default: it only acts if no eDEX desktop appeared on the display within a grace period, so where
     * SECONDARY_HOME works it does nothing.
     */
    fun isFallbackAutoOpen(context: Context): Boolean = prefs(context).getBoolean(KEY_FALLBACK, true)

    fun setFallbackAutoOpen(context: Context, on: Boolean) = prefs(context).edit { putBoolean(KEY_FALLBACK, on) }
}

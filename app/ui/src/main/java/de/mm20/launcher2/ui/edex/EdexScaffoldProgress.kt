// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: how far the launcher scaffold has moved off the home page (0 = home, 1 = search, drawer or
// widgets fully open). Written by LauncherScaffold, read by the eDEX chrome drawn next to it.
package de.mm20.launcher2.ui.edex

import androidx.compose.runtime.mutableFloatStateOf

object EdexScaffoldProgress {
    private val state = mutableFloatStateOf(0f)
    var value: Float
        get() = state.floatValue
        set(v) { state.floatValue = v }

    /** The HUD strip's opacity: fades out over the first half of the transition, gone while a page is open. */
    fun hudAlpha(progress: Float): Float = (1f - progress * 2f).coerceIn(0f, 1f)
}

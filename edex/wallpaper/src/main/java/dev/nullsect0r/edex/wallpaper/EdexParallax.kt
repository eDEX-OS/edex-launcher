// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.app.WallpaperManager
import android.view.View

/** Feeds launcher gestures (fraction of screen dragged) to the wallpaper as offsets. */
object EdexParallax {
    private var lastX = -1f
    private var lastY = -1f

    fun update(wm: WallpaperManager, view: View, dragX: Float, dragY: Float) {
        val token = view.windowToken ?: return
        val x = (0.5f - dragX * 0.5f).coerceIn(0f, 1f)
        val y = (0.5f - dragY * 0.5f).coerceIn(0f, 1f)
        if (x == lastX && y == lastY) return
        lastX = x; lastY = y
        try {
            wm.setWallpaperOffsets(token, x, y)
        } catch (_: IllegalArgumentException) {
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.app.WallpaperManager
import android.view.View
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Launcher → wallpaper signals (same process). Gestures (fraction of screen dragged) go to the wallpaper as
 * the standard offsets; [setCovered] tells the renderer the home screen is behind the drawer or search.
 */
object EdexParallax {
    private var lastX = -1f
    private var lastY = -1f

    /** The launcher's own drawer/search sheet covers the home screen: animation would be wasted. */
    @Volatile var covered = false
        private set
    private val coverListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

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

    /** Main thread (launcher UI). Listeners run synchronously and must only post to their own thread. */
    fun setCovered(value: Boolean) {
        if (value == covered) return
        covered = value
        coverListeners.forEach { it(value) }
    }

    internal fun addCoverListener(l: (Boolean) -> Unit) { coverListeners += l }
    internal fun removeCoverListener(l: (Boolean) -> Unit) { coverListeners -= l }
}

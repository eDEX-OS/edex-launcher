// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop fallback: open the desktop on a newly connected display if the system didn't make it the home there.
package de.mm20.launcher2.ui.edex.desktop

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import java.util.Collections

object DesktopDisplayWatcher : DisplayManager.DisplayListener {
    private const val TAG = "EdexDesktop"
    /** Grace period for the system to start its (or our) secondary home before we step in. */
    private const val GRACE_MS = 2500L

    /** Displays that currently have an EdexDesktopActivity (home or fallback). */
    val desktopsOn: MutableSet<Int> = Collections.synchronizedSet(HashSet())

    private var appContext: Context? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Called from the phone launcher's onCreate; idempotent. Never throws (must not break the phone launcher). */
    fun register(context: Context) {
        if (appContext != null) return
        runCatching {
            val app = context.applicationContext
            val dm = app.getSystemService(DisplayManager::class.java)
            dm.registerDisplayListener(this, handler)
            appContext = app
            Log.i(TAG, "display watcher registered")
            // A monitor that was already connected when the launcher (re)started: same check as for a new one.
            for (d in dm.displays) if (isExternal(d)) onDisplayAdded(d.displayId)
        }.onFailure { Log.w(TAG, "display listener not registered", it) }
    }

    /**
     * External = a wired monitor (USB-C/DP/HDMI) or a developer overlay display; not the built-in screen, not a
     * private display (screen recording, Android Auto), not a Wi-Fi/cast display, unless it asks for system
     * decorations.
     */
    fun isExternal(d: Display?): Boolean {
        if (d == null || d.displayId == Display.DEFAULT_DISPLAY) return false
        if ((d.flags and Display.FLAG_PRIVATE) != 0 || d.state == Display.STATE_OFF) return false
        // A display that asks for system decorations wants a home/desktop, whatever its type (e.g. the
        // emulator's multi-display screens are virtual ones with this flag).
        if ((d.flags and FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS) != 0) return true
        val type = displayType(d) ?: return true
        return type == TYPE_EXTERNAL || type == TYPE_OVERLAY
    }

    /** Display.FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS (@hide, 1 << 6). */
    private const val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 6

    // Display.getType() is @hide; read it reflectively, and if that's blocked fall back to the flag checks above.
    private const val TYPE_EXTERNAL = 2
    private const val TYPE_OVERLAY = 4
    private fun displayType(d: Display): Int? =
        runCatching { Display::class.java.getMethod("getType").invoke(d) as Int }.getOrNull()

    fun externalDisplays(context: Context): List<Display> =
        context.getSystemService(DisplayManager::class.java).displays.filter { isExternal(it) }

    override fun onDisplayAdded(displayId: Int) {
        val ctx = appContext ?: return
        Log.i(TAG, "display $displayId added")
        handler.postDelayed({ maybeOpen(ctx, displayId) }, GRACE_MS)
    }

    private fun maybeOpen(ctx: Context, displayId: Int) {
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        if (!isExternal(d)) { Log.i(TAG, "display $displayId is not an external monitor: ${d?.name} flags=${d?.flags}"); return }
        if (!DesktopPrefs.isEnabled(ctx) || !DesktopPrefs.isFallbackAutoOpen(ctx)) return
        if (displayId in desktopsOn) {
            Log.i(TAG, "display $displayId already has the eDEX desktop (SECONDARY_HOME took effect)")
            return
        }
        Log.i(TAG, "display $displayId has no eDEX desktop after ${GRACE_MS}ms: opening it as a window (fallback)")
        DesktopLaunch.openDesktopOn(ctx, displayId)
    }

    override fun onDisplayRemoved(displayId: Int) { desktopsOn.remove(displayId) }
    override fun onDisplayChanged(displayId: Int) {}
}

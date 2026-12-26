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
            app.getSystemService(DisplayManager::class.java).registerDisplayListener(this, handler)
            appContext = app
        }.onFailure { Log.w(TAG, "display listener not registered", it) }
    }

    /** External = public, not the built-in screen, not a private/virtual (cast, recording) display. */
    fun isExternal(d: Display?): Boolean =
        d != null && d.displayId != Display.DEFAULT_DISPLAY && (d.flags and Display.FLAG_PRIVATE) == 0 &&
            d.state != Display.STATE_OFF

    fun externalDisplays(context: Context): List<Display> =
        context.getSystemService(DisplayManager::class.java).displays.filter { isExternal(it) }

    override fun onDisplayAdded(displayId: Int) {
        val ctx = appContext ?: return
        handler.postDelayed({ maybeOpen(ctx, displayId) }, GRACE_MS)
    }

    private fun maybeOpen(ctx: Context, displayId: Int) {
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        if (!isExternal(d)) return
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

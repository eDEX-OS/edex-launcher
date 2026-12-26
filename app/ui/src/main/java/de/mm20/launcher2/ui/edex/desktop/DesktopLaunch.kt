// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: starting Android apps (and ourselves) on a given display, as windows where the display allows.
package de.mm20.launcher2.ui.edex.desktop

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Rect
import android.os.Build
import android.os.UserHandle
import android.util.Log
import android.view.Display

object DesktopLaunch {
    private const val TAG = "EdexDesktop"

    /** Cascade offset so successive windows don't stack exactly. */
    private var cascade = 0

    /**
     * Bounds for a new app window: ~60 % of the display, cascaded. Only honoured when the display's windowing mode
     * is freeform (desktop windowing); on a fullscreen display the system ignores them and the app fills it.
     */
    fun nextBounds(displayWidth: Int, displayHeight: Int): Rect =
        nextBoundsLtrb(displayWidth, displayHeight).let { Rect(it[0], it[1], it[2], it[3]) }

    /** [nextBounds] as left, top, right, bottom (no android.graphics, for tests). */
    fun nextBoundsLtrb(displayWidth: Int, displayHeight: Int): IntArray {
        val w = (displayWidth * 0.6f).toInt()
        val h = (displayHeight * 0.65f).toInt()
        val step = (displayWidth / 40).coerceAtLeast(24)
        val n = cascade++ % 6
        val left = displayWidth / 8 + n * step
        val top = displayHeight / 10 + n * step
        return intArrayOf(left, top, (left + w).coerceAtMost(displayWidth), (top + h).coerceAtMost(displayHeight))
    }

    fun options(displayId: Int, bounds: Rect?): ActivityOptions {
        val o = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        if (bounds != null) o.setLaunchBounds(bounds)
        return o
    }

    /** Starts an app's launcher activity on [displayId]. Returns false if the system refused. */
    fun startApp(
        context: Context,
        component: ComponentName,
        user: UserHandle,
        displayId: Int,
        bounds: Rect?,
    ): Boolean {
        val la = context.getSystemService(LauncherApps::class.java)
        return try {
            la.startMainActivity(component, user, bounds, options(displayId, bounds).toBundle())
            true
        } catch (e: Exception) {
            Log.w(TAG, "startMainActivity on display $displayId failed for $component", e)
            false
        }
    }

    /** Starts any intent on [displayId] (e.g. a file viewer, Settings, Termux). */
    fun startIntent(context: Context, intent: Intent, displayId: Int, bounds: Rect?): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        return try {
            context.startActivity(intent, options(displayId, bounds).toBundle())
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "startActivity on display $displayId refused", e)
            false
        }
    }

    /** The fallback path: open our desktop on [displayId] as a normal (non-home) activity. */
    fun openDesktopOn(context: Context, displayId: Int): Boolean {
        val i = Intent().setClassName(context, EdexDesktopActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EdexDesktopActivity.EXTRA_FALLBACK, true)
        return try {
            context.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
            true
        } catch (e: Exception) {
            Log.w(TAG, "fallback open on display $displayId failed", e)
            false
        }
    }

    fun displayIdOf(context: Context): Int =
        if (Build.VERSION.SDK_INT >= 30) context.display?.displayId ?: Display.DEFAULT_DISPLAY
        else Display.DEFAULT_DISPLAY
}

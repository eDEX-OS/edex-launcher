// SPDX-License-Identifier: AGPL-3.0-or-later
// Opens / closes a tagged Termux:X11 window (one X display per Linux app) on a given display.
package dev.nullsect0r.edex.linux

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri

object X11WindowLauncher {
    /**
     * The window tag for an app id. Must equal `edex_tag()` in edex/linux/scripts/edex-common.sh. Tags become the
     * host of a `termux-x11-window://` URI, so only lowercase letters, digits and '-' (max 63, a DNS label).
     */
    fun tagFor(appId: String): String {
        val body = appId.lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').ifEmpty { "app" }
        return ("edex-$body").take(63).trimEnd('-')
    }

    fun isValidTag(tag: String): Boolean = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$").matches(tag)

    /** The data URI Termux:X11's MainActivity reads the tag from (see [TermuxX11]). */
    fun windowUri(tag: String): String = "${TermuxX11.WINDOW_URI_SCHEME}://$tag"

    fun openIntent(tag: String): Intent = Intent(Intent.ACTION_MAIN).apply {
        component = ComponentName(TermuxX11.PACKAGE, TermuxX11.MAIN_ACTIVITY)
        data = Uri.parse(windowUri(tag))
        // MainActivity is documentLaunchMode="intoExisting" and keyed by the data URI, so each tag gets its own
        // task and re-opening a tag brings that window back. No MULTIPLE_TASK: it would stack duplicate
        // trampolines for the same tag.
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    }

    /**
     * Opens the window for [tag] on [displayId] (null = the caller's display) within [bounds] (display pixels,
     * freeform). Returns an error message or null.
     *
     * Caveat (needs a device check): Termux:X11 relaunches a tagged intent from the exported MainActivity into its
     * internal MainActivityTagged with its own ActivityOptions, so [displayId] applies to the trampoline and
     * Android puts the new task on the trampoline's display; [bounds] may not carry over.
     */
    fun open(context: Context, tag: String, displayId: Int? = null, bounds: Rect? = null): String? {
        val options = ActivityOptions.makeBasic()
        if (displayId != null) options.launchDisplayId = displayId
        if (bounds != null && !bounds.isEmpty) options.setLaunchBounds(bounds)
        return try {
            context.startActivity(openIntent(tag), options.toBundle())
            null
        } catch (e: android.content.ActivityNotFoundException) {
            "Termux:X11 isn't installed"
        } catch (e: SecurityException) {
            "Android refused to open Termux:X11 on that display (${e.message})"
        }
    }

    fun stopIntent(tag: String): Intent = Intent(TermuxX11.ACTION_STOP)
        .setPackage(TermuxX11.PACKAGE)
        .putExtra(TermuxX11.EXTRA_DOCUMENT_TAG, tag)

    /** Closes the Termux:X11 window for [tag] (the X server itself is stopped by `edex-stop`). */
    fun close(context: Context, tag: String) = context.sendBroadcast(stopIntent(tag))
}

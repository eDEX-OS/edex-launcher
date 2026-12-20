// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.aetheris

import android.content.Context
import dev.nullsect0r.edex.aetheris.AetherisLinks

/** Opens an Aetheris thread in the real Aetheris app, or in the launcher's minimal chat sheet. */
object AetherisOpen {
    fun appInstalled(context: Context): Boolean = AetherisLinks.appInstalled(context)

    /** Returns true if the Aetheris app opened. */
    fun openInApp(context: Context, thread: String): Boolean {
        val i = AetherisLinks.appIntent(context, thread) ?: return false
        return runCatching { context.startActivity(i) }.isSuccess
    }

    fun openSheet(context: Context, thread: String) {
        context.startActivity(AetherisLinks.sheetIntent(context, thread))
    }

    /** "Open in app": the app on that thread, else the fallback sheet. */
    fun open(context: Context, thread: String) {
        if (!openInApp(context, thread)) openSheet(context, thread)
    }
}

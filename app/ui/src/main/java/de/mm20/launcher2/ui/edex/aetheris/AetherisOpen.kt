// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.aetheris

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Opens an Aetheris thread in the real Aetheris app, or in the launcher's minimal chat sheet. */
object AetherisOpen {
    private const val APP = "dev.nullsect0r.aetheris"

    /**
     * Deep links tried in order: `aetheris://thread/<id>` (being added to the app), then the app's
     * existing `aetheris://open?thread=<id>`.
     */
    private fun appIntents(thread: String): List<Intent> = listOf(
        Uri.parse("aetheris://thread/" + Uri.encode(thread)),
        Uri.Builder().scheme("aetheris").authority("open").appendQueryParameter("thread", thread).build(),
    ).map { Intent(Intent.ACTION_VIEW, it).setPackage(APP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    fun appInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(APP, 0); true }.getOrDefault(false)

    /** Returns true if the Aetheris app opened. */
    fun openInApp(context: Context, thread: String): Boolean {
        if (!appInstalled(context)) return false
        for (i in appIntents(thread)) {
            if (i.resolveActivity(context.packageManager) != null &&
                runCatching { context.startActivity(i) }.isSuccess
            ) return true
        }
        return false
    }

    fun openSheet(context: Context, thread: String) {
        context.startActivity(
            Intent(context, AetherisChatActivity::class.java)
                .putExtra(AetherisChatActivity.EXTRA_THREAD, thread)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** "Open in app": the app on that thread, else the fallback sheet. */
    fun open(context: Context, thread: String) {
        if (!openInApp(context, thread)) openSheet(context, thread)
    }
}

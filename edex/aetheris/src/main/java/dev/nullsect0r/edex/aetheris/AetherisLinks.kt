// SPDX-License-Identifier: AGPL-3.0-or-later
// Where an Aetheris thread opens: the Aetheris app (aetheris://thread/<id>, falling back to
// aetheris://open?thread=<id>) when it's installed, otherwise the launcher's chat sheet.
package dev.nullsect0r.edex.aetheris

import android.content.Context
import android.content.Intent
import android.net.Uri

object AetherisLinks {
    const val APP_PACKAGE = "dev.nullsect0r.aetheris"
    private const val SHEET = "de.mm20.launcher2.ui.edex.aetheris.AetherisChatActivity"
    const val EXTRA_THREAD = "thread"

    /** Checked live every time (never cached): the app can be installed or removed at any moment. */
    fun appInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(APP_PACKAGE, 0); true }.getOrDefault(false)

    /** An explicit intent into the Aetheris app on [thread], or null if the app can't take one. */
    fun appIntent(context: Context, thread: String): Intent? {
        if (!appInstalled(context)) return null
        val uris = listOf(
            Uri.parse("aetheris://thread/" + Uri.encode(thread)),
            Uri.Builder().scheme("aetheris").authority("open").appendQueryParameter("thread", thread).build(),
        )
        return uris.map {
            Intent(Intent.ACTION_VIEW, it).setPackage(APP_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.firstOrNull { it.resolveActivity(context.packageManager) != null }
    }

    /** The launcher's own chat sheet on [thread] (explicit, so it can't resolve to the home activity). */
    fun sheetIntent(context: Context, thread: String): Intent =
        Intent().setClassName(context.packageName, SHEET)
            .putExtra(EXTRA_THREAD, thread)
            // Always a fresh sheet in its own task: reusing a backgrounded one (other thread) could leave it hidden.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    fun openIntent(context: Context, thread: String): Intent = appIntent(context, thread) ?: sheetIntent(context, thread)

    /** Only `main` and `project:<name>` are thread ids. */
    fun normaliseThread(thread: String?): String =
        thread?.takeIf { it == "main" || it.startsWith("project:") } ?: "main"
}

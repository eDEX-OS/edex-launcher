// SPDX-License-Identifier: AGPL-3.0-or-later
// Link actions offered by the launcher's search ("Send clipboard to laptop", "Ring laptop", "Send file to
// laptop") while paired. Matching is pure so it's unit-tested; the launcher wraps matches in search actions.
package dev.nullsect0r.edex.link

import android.content.Context
import android.content.Intent
import android.widget.Toast

enum class LinkQuickAction(val label: String, private val words: List<String>) {
    SendClipboard("Send clipboard to laptop", listOf("send", "clipboard", "clip", "copy", "paste", "laptop", "link", "edex")),
    RingLaptop("Ring laptop", listOf("ring", "find", "locate", "laptop", "link", "edex")),
    SendFile("Send file to laptop", listOf("send", "file", "files", "share", "upload", "laptop", "link", "edex"));

    /**
     * Every word of the query must start one of this action's words ("ring", "send fi", "laptop" …), and
     * the query needs 3+ letters so single keystrokes don't fill the results.
     */
    fun matches(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.count { it.isLetter() } < 3) return false
        val parts = q.split(Regex("\\s+")).filter { it.isNotEmpty() && it != "to" && it != "the" && it != "my" }
        return parts.isNotEmpty() && parts.all { p -> words.any { it.startsWith(p) } }
    }

    /** Runs the action (from the launcher's search). */
    fun run(context: Context) {
        when (this) {
            SendClipboard -> context.startActivity(Intent(context, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SendFile -> context.startActivity(Intent(context, SendFileActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            RingLaptop -> {
                val find = LinkRuntime.ensure(context)?.find
                if (find == null) Toast.makeText(context, "eDEX Link isn't running", Toast.LENGTH_SHORT).show()
                else { find.toggleLaptopRing(); Toast.makeText(context, if (find.laptopRinging.value) "Ringing the laptop" else "Stopped the laptop ringing", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    companion object {
        fun match(query: String): List<LinkQuickAction> = entries.filter { it.matches(query) }

        /** Matches for [query], or none when Link isn't paired. */
        fun forSearch(context: Context, query: String): List<LinkQuickAction> = if (LinkRuntime.paired(context)) match(query) else emptyList()
    }
}

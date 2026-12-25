// SPDX-License-Identifier: AGPL-3.0-or-later
// Sends the phone's clipboard to the laptop. Android only lets the focused app read the clipboard, so this
// invisible activity reads it once it has focus (from the quick-settings tile or the notification action).
package dev.nullsect0r.edex.link

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import dev.nullsect0r.edex.link.net.LinkState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class SendClipboardActivity : Activity() {
    private var done = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val text = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) { Toast.makeText(this, "The clipboard is empty", Toast.LENGTH_SHORT).show(); finish(); return }
        val app = applicationContext
        Thread {
            val msg = sendText(app, text)
            runOnUiThread { Toast.makeText(app, msg, Toast.LENGTH_SHORT).show(); finish() }
        }.start()
    }

    companion object {
        private const val MAX_BYTES = 256 * 1024

        /**
         * Sends [text] to the laptop's clipboard and returns what to tell the user. Blocking (starts the link if
         * needed and waits a few seconds for it): call off the main thread. The clipboard isn't queued while
         * offline, so it only reports success when a link is up.
         */
        fun sendText(context: Context, text: String): String {
            if (LinkFeature.Clipboard !in LinkSettings.get(context).features.value) return "Clipboard is off in eDEX Link settings"
            if (text.toByteArray().size > MAX_BYTES) return "That text is too long to send"
            val f = LinkRuntime.ensure(context) ?: return "eDEX Link isn't connected. Open eDEX Link in Settings to start it."
            val up = runBlocking { withTimeoutOrNull(8_000) { LinkRuntime.state.first { it is LinkState.Connected } } } != null
            if (!up) return "The laptop isn't connected right now. Try again when it is."
            return if (f.clip.send(text)) "Clipboard sent to the laptop" else "The laptop already has this text"
        }
    }
}

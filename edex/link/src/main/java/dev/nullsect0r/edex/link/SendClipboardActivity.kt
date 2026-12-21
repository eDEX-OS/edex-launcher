// SPDX-License-Identifier: AGPL-3.0-or-later
// Sends the phone's clipboard to the laptop. Android only lets the focused app read the clipboard, so this
// invisible activity reads it once it has focus (from the quick-settings tile or the notification action).
package dev.nullsect0r.edex.link

import android.app.Activity
import android.content.ClipboardManager
import android.widget.Toast

class SendClipboardActivity : Activity() {
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val text = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        val f = LinkRuntime.ensure(this)
        val msg = when {
            text.isNullOrEmpty() -> "The clipboard is empty"
            f == null -> "eDEX Link isn't running"
            f.clip.send(text) -> "Clipboard sent to the laptop"
            else -> "Clipboard sharing is off or the text is too long"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Clipboard (PROTOCOL §9.4): laptop → phone automatically; phone → laptop from the share sheet, the
// quick-settings tile or the connection notification (Android only lets a focused app read the clipboard).
package dev.nullsect0r.edex.link.features

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

class ClipSync(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    @Volatile private var lastFromLaptop: String? = null

    fun onSet(b: JsonObject) {
        if (!enabled()) return
        val text = b["text"]?.jsonPrimitive?.content ?: return
        lastFromLaptop = text
        Handler(Looper.getMainLooper()).post {
            // Marked sensitive (could be a password): Android 13+ then hides it from the clipboard preview.
            val clip = ClipData.newPlainText("eDEX Link", text).apply {
                description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }
    }

    /** Sends [text] to the laptop (≤ 256 KiB). Returns false if it's too big or the feature is off. */
    fun send(text: String): Boolean {
        if (!enabled() || text == lastFromLaptop) return false
        if (text.toByteArray().size > 256 * 1024) return false
        session.send("clip.set", buildJsonObject { put("text", JsonPrimitive(text)); put("time", JsonPrimitive(System.currentTimeMillis())) })
        return true
    }

    /** ClipDescription.EXTRA_IS_SENSITIVE (API 33); older versions ignore the extra. */
    private companion object { const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE" }
}

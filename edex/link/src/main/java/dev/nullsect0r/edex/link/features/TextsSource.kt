// SPDX-License-Identifier: AGPL-3.0-or-later
// Texts via the phone's SMS database (PROTOCOL §9.3) are a GitHub-build-only feature: the implementation
// and its permissions live in the app's `default` flavor, which registers a factory here at startup. The
// Play and F-Droid builds never register one, so they carry neither the code nor the permissions and
// texts stay "unsupported" (the laptop's primary text engine is Google Messages pairing anyway).
package dev.nullsect0r.edex.link.features

import android.content.Context
import android.net.Uri
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonObject

interface TextsSource {
    /** True when the build has the feature and the user granted READ_SMS. */
    val available: Boolean
    fun start()
    fun stop()
    /** text.threads.get / text.messages.get / text.send / text.read. */
    fun handle(t: String, b: JsonObject)
    /** file.get for an attachment id from a `<message>`; false when the ref isn't ours. */
    fun fileGet(xferId: String, ref: String): Boolean = false
    /** A link came up: send what arrived while it was down. */
    fun onConnected() {}
}

/** What a [TextsSource] gets from the link: the session, the feature switch and file offers. */
class TextsHost(
    val context: Context,
    val session: LinkSession,
    val enabled: () -> Boolean,
    /** Offers [uri] to the laptop under [xferId] (answering its file.get). */
    val offer: (uri: Uri, xferId: String, name: String, mime: String) -> Unit,
    /** Declines the laptop's file.get [xferId] (unknown or unreadable attachment). */
    val reject: (xferId: String) -> Unit = {},
)

object TextsRegistry {
    /** Set by the default flavor's initializer; null in builds without the SMS fallback. */
    @Volatile var factory: ((TextsHost) -> TextsSource)? = null

    fun create(host: TextsHost): TextsSource = factory?.invoke(host) ?: Unsupported

    private object Unsupported : TextsSource {
        override val available = false
        override fun start() {}
        override fun stop() {}
        override fun handle(t: String, b: JsonObject) {}
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Routes feature messages (PROTOCOL §9) and owns the feature parts while the link runs.
package dev.nullsect0r.edex.link.features

import android.content.Context
import dev.nullsect0r.edex.link.LinkFeature
import dev.nullsect0r.edex.link.LinkSettings
import dev.nullsect0r.edex.link.net.LinkSession
import dev.nullsect0r.edex.link.proto.Envelope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

class LinkFeatures(private val context: Context, private val session: LinkSession) {
    private fun on(f: LinkFeature) = f in LinkSettings.get(context).features.value

    val notif = NotifMirror(context, session) { on(LinkFeature.Notifications) }
    val calls = CallAlerts(context, session) { on(LinkFeature.Calls) }
    val find = FindPhone(context, session)
    val clip = ClipSync(context, session) { on(LinkFeature.Clipboard) }
    val files = FileTransfers(context, session) { on(LinkFeature.Files) }
    val media = MediaBridge(context, session) { on(LinkFeature.Media) }
    /** SMS-database texts: registered by the GitHub build only (see [TextsRegistry]). */
    val texts: TextsSource = TextsRegistry.create(TextsHost(context, session,
        enabled = { on(LinkFeature.Sms) },
        offer = { uri, id, name, mime -> files.share(uri, xferId = id, displayName = name, mimeType = mime, notify = false) },
        reject = { id -> files.reject(id, "declined") },
    ))

    /** What hello announces: implemented features the user has turned on. */
    fun announced(): List<String> = buildList {
        if (on(LinkFeature.Battery)) add("status")
        if (on(LinkFeature.Notifications)) add("notif")
        if (on(LinkFeature.Clipboard)) add("clip")
        if (on(LinkFeature.Files)) add("files")
        if (on(LinkFeature.FindPhone)) add("find")
        if (on(LinkFeature.Media)) add("media")
        if (on(LinkFeature.Calls)) add("calls")
        if (on(LinkFeature.Sms) && texts.available) add("texts")
    }

    fun start() { notif.start(); calls.start(); media.start(); texts.start() }
    fun stop() { notif.stop(); calls.stop(); media.stop(); texts.stop(); find.stop(); files.stop() }
    fun onReset() { notif.resync(); find.stop() }

    private var connected = false

    /**
     * On (re)connection: current notifications, media and texts that arrived meanwhile go out once the
     * laptop's features are known. On disconnect the laptop's media notification goes away (its buttons
     * would only queue controls that play hours later).
     */
    fun onLinksChanged(isConnected: Boolean) {
        files.onLinksChanged()
        if (isConnected && !connected) { notif.resync(); media.refresh(); texts.onConnected() }
        if (!isConnected && connected) media.onDisconnected()
        connected = isConnected
    }

    fun onMessage(env: Envelope) {
        val b = env.b
        when {
            env.t == "notif.action" || env.t == "notif.dismiss" -> notif.handle(env.t, b)
            env.t == "call.silence" -> if (on(LinkFeature.Calls)) calls.silence()
            env.t == "find.ring" -> if (on(LinkFeature.FindPhone)) find.set(b["on"]?.jsonPrimitive?.content == "true")
            env.t == "find.state" -> find.onLaptopState(b["ringing"]?.jsonPrimitive?.content == "true")
            env.t == "clip.set" -> clip.onSet(b)
            env.t == "file.get" -> {
                val id = b["xfer_id"]?.jsonPrimitive?.content; val ref = b["ref"]?.jsonPrimitive?.content
                // The id names a file in app storage: only the protocol's 128-bit hex goes further.
                if (!FileChecks.xferId(id)) return
                if (ref == null || !texts.fileGet(id!!, ref)) files.reject(id!!, "declined")
            }
            env.t.startsWith("file.") -> files.handle(env.t, b)
            env.t == "media.state" -> media.showLaptop(b)
            env.t == "media.control" -> if (on(LinkFeature.Media)) media.control(b)
            env.t.startsWith("text.") -> texts.handle(env.t, b)
            env.t == "status.laptop" -> dev.nullsect0r.edex.link.LaptopStatus.update(b)
            else -> {}
        }
    }

    fun onBinary(header: JsonObject, data: ByteArray) = files.onChunk(header, data)
}

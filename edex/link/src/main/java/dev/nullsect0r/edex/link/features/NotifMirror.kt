// SPDX-License-Identifier: AGPL-3.0-or-later
// Notifications to the laptop (PROTOCOL §9.2) through the launcher's existing notification listener:
// notif.posted / notif.removed out, notif.action (incl. inline reply) and notif.dismiss in.
package dev.nullsect0r.edex.link.features

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Base64
import de.mm20.launcher2.notifications.NotificationHooks
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

class NotifMirror(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) :
    NotificationHooks.Listener {

    /** Apps never mirrored: ourselves, and Google Messages (texts reach the laptop through its own pairing). */
    private val excluded = setOf(context.packageName, "com.google.android.apps.messaging", "android", "com.android.systemui")
    private val actions = ConcurrentHashMap<String, List<Notification.Action>>()
    private val icons = ConcurrentHashMap<String, String>()
    private val sent = ConcurrentHashMap<String, Int>() // key → hash of the last sent content (skip no-op updates)

    fun start() {
        NotificationHooks.listener = this
        if (enabled()) NotificationHooks.active().forEach { onPosted(it) }
    }

    fun stop() { if (NotificationHooks.listener === this) NotificationHooks.listener = null }

    /** After a session reset: send the current set again. */
    fun resync() { sent.clear(); if (enabled()) NotificationHooks.active().forEach { onPosted(it) } }

    private fun mirrored(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (sbn.packageName in excluded) return false
        val settings = dev.nullsect0r.edex.link.LinkSettings.get(context)
        settings.noteNotifying(sbn.packageName)
        if (!settings.mirrors(sbn.packageName)) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.category == Notification.CATEGORY_SERVICE || n.category == Notification.CATEGORY_TRANSPORT) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        // Private by the app's or the user's choice: secret notifications and the work profile stay on the phone.
        if (n.visibility == Notification.VISIBILITY_SECRET) return false
        if (sbn.user != android.os.Process.myUserHandle()) return false
        return true
    }

    override fun onPosted(sbn: StatusBarNotification) {
        if (!enabled() || !mirrored(sbn) || !session.peerSupports("notif")) return
        val n = sbn.notification
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val acts = n.actions?.toList() ?: emptyList()
        actions[sbn.key] = acts
        val hash = listOf(title, text, acts.map { it.title.toString() }, n.flags).hashCode()
        if (sent[sbn.key] == hash) return
        sent[sbn.key] = hash
        session.send("notif.posted", buildJsonObject {
            put("key", JsonPrimitive(sbn.key)); put("pkg", JsonPrimitive(sbn.packageName))
            put("app", JsonPrimitive(appName(sbn.packageName))); put("title", JsonPrimitive(title)); put("text", JsonPrimitive(text))
            put("time", JsonPrimitive(sbn.postTime)); put("group", sbn.groupKey?.let { JsonPrimitive(it) } ?: JsonNull)
            put("ongoing", JsonPrimitive(sbn.isOngoing)); put("silent", JsonPrimitive(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0))
            put("icon", icon(sbn.packageName)?.let { JsonPrimitive(it) } ?: JsonNull)
            put("actions", JsonArray(acts.mapIndexed { i, a ->
                buildJsonObject {
                    put("id", JsonPrimitive(i.toString())); put("title", JsonPrimitive(a.title?.toString() ?: ""))
                    put("input", JsonPrimitive(a.remoteInputs?.any { it.allowFreeFormInput } == true))
                }
            }))
        })
    }

    override fun onRemoved(sbn: StatusBarNotification) {
        actions.remove(sbn.key)
        if (sent.remove(sbn.key) == null || !enabled()) return
        session.send("notif.removed", buildJsonObject { put("key", JsonPrimitive(sbn.key)) })
    }

    /** notif.action / notif.dismiss from the laptop: only while mirroring is on, and only for keys we mirrored. */
    fun handle(t: String, b: JsonObject) {
        if (!enabled()) return
        val key = b["key"]?.jsonPrimitive?.content ?: return
        if (!sent.containsKey(key)) return
        when (t) {
            "notif.dismiss" -> runCatching { NotificationHooks.service?.cancelNotification(key) }
            "notif.action" -> {
                val a = actions[key]?.getOrNull(b["action"]?.jsonPrimitive?.content?.toIntOrNull() ?: return) ?: return
                val reply = b["text"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
                val inputs = a.remoteInputs?.filter { it.allowFreeFormInput }
                if (reply != null && !inputs.isNullOrEmpty()) {
                    val intent = Intent()
                    RemoteInput.addResultsToIntent(inputs.toTypedArray(), intent, Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, reply) } })
                    runCatching { a.actionIntent.send(context, 0, intent) }
                } else runCatching { a.actionIntent.send() }
            }
        }
    }

    private fun appName(pkg: String): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** App icon as a base64 PNG, at most 64×64 (cached per package). */
    private fun icon(pkg: String): String? = icons[pkg] ?: runCatching {
        val d = context.packageManager.getApplicationIcon(pkg)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 64, 64); d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()?.also { icons[pkg] = it }
}

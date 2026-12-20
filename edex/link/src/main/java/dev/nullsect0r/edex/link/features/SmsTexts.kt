// SPDX-License-Identifier: AGPL-3.0-or-later
// Texts from the phone's SMS database (PROTOCOL §9.3), GitHub build only: the permissions exist only in
// that build's manifest, and nothing here runs without them. SMS only in this version (no MMS parts).
package dev.nullsect0r.edex.link.features

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class SmsTexts(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    private fun can(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    val available get() = can(Manifest.permission.READ_SMS)
    private val prefs = context.getSharedPreferences("edex_link_sms", Context.MODE_PRIVATE)

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) { pushNew() }
    }

    fun start() {
        if (!available) return
        if (prefs.getLong("last_id", -1) < 0) prefs.edit().putLong("last_id", maxId()).apply()
        context.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
    }

    fun stop() = runCatching { context.contentResolver.unregisterContentObserver(observer) }

    private fun maxId(): Long = context.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("max(_id)"), null, null, null)
        ?.use { if (it.moveToFirst()) it.getLong(0) else 0 } ?: 0

    private fun message(c: android.database.Cursor): JsonObject {
        val type = c.getInt(c.getColumnIndexOrThrow(Telephony.Sms.TYPE))
        return buildJsonObject {
            put("id", JsonPrimitive("sms:" + c.getLong(c.getColumnIndexOrThrow(Telephony.Sms._ID))))
            put("thread", JsonPrimitive(c.getLong(c.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)).toString()))
            put("from_me", JsonPrimitive(type != Telephony.Sms.MESSAGE_TYPE_INBOX))
            put("address", JsonPrimitive(c.getString(c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)) ?: ""))
            put("body", JsonPrimitive(c.getString(c.getColumnIndexOrThrow(Telephony.Sms.BODY)) ?: ""))
            put("time", JsonPrimitive(c.getLong(c.getColumnIndexOrThrow(Telephony.Sms.DATE))))
            put("status", JsonPrimitive(when (type) {
                Telephony.Sms.MESSAGE_TYPE_INBOX -> if (c.getInt(c.getColumnIndexOrThrow(Telephony.Sms.READ)) == 1) "read" else "received"
                Telephony.Sms.MESSAGE_TYPE_OUTBOX, Telephony.Sms.MESSAGE_TYPE_QUEUED -> "sending"
                Telephony.Sms.MESSAGE_TYPE_FAILED -> "failed"
                else -> "sent"
            }))
            put("attachments", JsonArray(emptyList()))
        }
    }

    private val cols = arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.TYPE, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.READ)

    private fun pushNew() {
        if (!enabled() || !available || !session.peerSupports("texts")) return
        val last = prefs.getLong("last_id", 0)
        var max = last
        context.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, "_id > ? AND type IN (1, 2)", arrayOf(last.toString()), "_id ASC")?.use { c ->
            while (c.moveToNext()) {
                max = maxOf(max, c.getLong(0))
                session.send("text.received", buildJsonObject { put("message", message(c)) })
            }
        }
        if (max != last) prefs.edit().putLong("last_id", max).apply()
    }

    fun handle(t: String, b: JsonObject) {
        if (!enabled() || !available) return
        when (t) {
            "text.threads.get" -> threads(b)
            "text.messages.get" -> messages(b)
            "text.send" -> send(b)
            "text.read" -> {} // marking read needs the default SMS app role; the phone's own app does it
        }
    }

    private fun threads(b: JsonObject) {
        val before = b["before"]?.jsonPrimitive?.longOrNull
        val limit = (b["limit"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 200)
        // Latest message per thread from the SMS table (simple and permission-light).
        val seen = LinkedHashMap<Long, JsonObject>()
        val sel = if (before != null) "date < ?" else null
        context.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, sel, before?.let { arrayOf(it.toString()) }, "date DESC")?.use { c ->
            while (c.moveToNext() && seen.size <= limit) {
                val tid = c.getLong(1)
                if (tid in seen) continue
                val m = message(c)
                seen[tid] = buildJsonObject {
                    put("id", JsonPrimitive(tid.toString())); put("addresses", JsonArray(listOf(m["address"]!!)))
                    put("names", JsonArray(emptyList())); put("snippet", m["body"]!!); put("time", m["time"]!!)
                    put("unread", JsonPrimitive(unread(tid)))
                }
            }
        }
        val list = seen.values.toList()
        session.send("text.threads", buildJsonObject { put("threads", JsonArray(list.take(limit))); put("more", JsonPrimitive(list.size > limit)) })
    }

    private fun unread(tid: Long) = context.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("count(*)"),
        "thread_id = ? AND read = 0 AND type = 1", arrayOf(tid.toString()), null)?.use { if (it.moveToFirst()) it.getInt(0) else 0 } ?: 0

    private fun messages(b: JsonObject) {
        val thread = b["thread"]?.jsonPrimitive?.content ?: return
        val before = b["before"]?.jsonPrimitive?.longOrNull
        val limit = (b["limit"]?.jsonPrimitive?.intOrNull ?: 50).coerceIn(1, 500)
        val out = mutableListOf<JsonObject>()
        val sel = "thread_id = ?" + if (before != null) " AND date < ?" else ""
        val args = listOfNotNull(thread, before?.toString()).toTypedArray()
        context.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, sel, args, "date DESC")?.use { c ->
            while (c.moveToNext() && out.size <= limit) out += message(c)
        }
        session.send("text.messages", buildJsonObject {
            put("thread", JsonPrimitive(thread)); put("messages", JsonArray(out.take(limit).reversed())); put("more", JsonPrimitive(out.size > limit))
        })
    }

    private fun send(b: JsonObject) {
        val clientId = b["client_id"]?.jsonPrimitive?.content ?: return
        val to = (b["addresses"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        val body = b["body"]?.jsonPrimitive?.content ?: ""
        val result = runCatching {
            require(can(Manifest.permission.SEND_SMS)) { "SMS permission missing" }
            require(to.isNotEmpty() && body.isNotEmpty()) { "empty" }
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            to.forEach { addr -> sms.sendMultipartTextMessage(addr, null, sms.divideMessage(body), null, null) }
        }
        session.send("text.send.result", buildJsonObject {
            put("client_id", JsonPrimitive(clientId)); put("ok", JsonPrimitive(result.isSuccess)); put("message", JsonNull)
            put("error", result.exceptionOrNull()?.message?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }
}

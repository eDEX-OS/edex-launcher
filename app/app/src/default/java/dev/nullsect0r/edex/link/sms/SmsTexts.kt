// SPDX-License-Identifier: AGPL-3.0-or-later
// Texts from the phone's SMS/MMS database (PROTOCOL §9.3). GitHub (default) build only: this file and the
// READ_SMS / SEND_SMS permissions exist only in that flavor, and nothing here runs without READ_SMS.
//
// New messages are found with a ContentObserver on the SMS and MMS providers (the default SMS app writes
// incoming messages there; the system writes the ones we send), so no RECEIVE_SMS receiver is needed.
// text.read: marking a thread read is a provider write, which Android only allows the default SMS app. We
// try it; for any other app the write is ignored (0 rows) and the phone's own messaging app stays the
// source of truth for read state.
package dev.nullsect0r.edex.link.sms

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.features.TextAttachment
import dev.nullsect0r.edex.link.features.TextRow
import dev.nullsect0r.edex.link.features.TextsHost
import dev.nullsect0r.edex.link.features.TextsJson
import dev.nullsect0r.edex.link.features.TextsSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

class SmsTexts(private val host: TextsHost) : TextsSource {
    private val context = host.context
    private val session = host.session
    private val cr = context.contentResolver
    private fun can(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    override val available get() = can(Manifest.permission.READ_SMS)
    private val prefs = context.getSharedPreferences("edex_link_sms", android.content.Context.MODE_PRIVATE)

    // Provider queries and MMS part reads stay off the main thread.
    private val thread = HandlerThread("edexlink-texts").apply { start() }
    private val worker = Handler(thread.looper)
    private val observer = object : ContentObserver(worker) {
        override fun onChange(selfChange: Boolean, uri: Uri?) { worker.removeCallbacks(push); worker.postDelayed(push, 300) }
    }
    private val push = Runnable { runCatching { pushNew() }.onFailure { Log.w(TAG, "push", it) } }
    private val names = ConcurrentHashMap<String, String>()

    private class CursorRow(val c: Cursor) : TextRow {
        override fun long(col: String) = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) 0L else c.getLong(it) }
        override fun str(col: String): String? = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) null else c.getString(it) }
    }

    override fun start() {
        if (!available) return
        worker.post {
            if (prefs.getLong("last_id", -1) < 0) prefs.edit().putLong("last_id", maxId(SMS)).apply()
            if (prefs.getLong("last_mms_id", -1) < 0) prefs.edit().putLong("last_mms_id", maxId(MMS)).apply()
        }
        cr.registerContentObserver(SMS, true, observer)
        cr.registerContentObserver(MMS, true, observer)
    }

    override fun stop() {
        runCatching { cr.unregisterContentObserver(observer) }
        thread.quitSafely()
    }

    private fun maxId(uri: Uri): Long = runCatching {
        cr.query(uri, arrayOf("max(_id)"), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    // ---- new messages ----------------------------------------------------------------------------------

    private fun pushNew() {
        if (!host.enabled() || !available || !session.peerSupports("texts")) return
        val last = prefs.getLong("last_id", 0)
        var max = last
        cr.query(SMS, SMS_COLS, "_id > ? AND type IN (1, 2)", arrayOf(last.toString()), "_id ASC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext()) {
                max = maxOf(max, r.long("_id"))
                session.send("text.received", buildJsonObject { put("message", TextsJson.sms(r)) })
            }
        }
        if (max != last) prefs.edit().putLong("last_id", max).apply()
        val lastMms = prefs.getLong("last_mms_id", 0)
        var maxMms = lastMms
        cr.query(MMS, MMS_COLS, "_id > ? AND msg_box IN (1, 2)", arrayOf(lastMms.toString()), "_id ASC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext()) {
                maxMms = maxOf(maxMms, r.long("_id"))
                session.send("text.received", buildJsonObject { put("message", mms(r)) })
            }
        }
        if (maxMms != lastMms) prefs.edit().putLong("last_mms_id", maxMms).apply()
    }

    // ---- requests --------------------------------------------------------------------------------------

    override fun handle(t: String, b: JsonObject) {
        if (!host.enabled() || !available) return
        worker.post {
            runCatching {
                when (t) {
                    "text.threads.get" -> threads(b)
                    "text.messages.get" -> messages(b)
                    "text.send" -> send(b)
                    "text.read" -> markRead(b)
                }
            }.onFailure { Log.w(TAG, t, it) }
        }
    }

    private fun threads(b: JsonObject) {
        val before = b["before"]?.jsonPrimitive?.longOrNull
        val limit = (b["limit"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 200)
        val out = mutableListOf<JsonObject>()
        // The conversations table covers SMS and MMS; recipient ids resolve through canonical addresses.
        cr.query(THREADS, arrayOf("_id", "date", "snippet", "recipient_ids", "message_count"),
            if (before != null) "date < ? AND message_count > 0" else "message_count > 0",
            before?.let { arrayOf(it.toString()) }, "date DESC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext() && out.size <= limit) {
                val id = r.long("_id")
                val addresses = (r.str("recipient_ids") ?: "").split(' ').mapNotNull { it.toLongOrNull() }.map { canonical(it) }.filter { it.isNotBlank() }
                out += TextsJson.thread(id, addresses, addresses.map { contactName(it) ?: "" }, r.str("snippet") ?: "", r.long("date"), unread(id))
            }
        }
        session.send("text.threads", buildJsonObject {
            put("threads", JsonArray(out.take(limit))); put("more", JsonPrimitive(out.size > limit))
        })
    }

    private fun canonical(id: Long): String = runCatching {
        cr.query(Uri.parse("content://mms-sms/canonical-addresses"), arrayOf("_id", "address"), "_id = ?", arrayOf(id.toString()), null)
            ?.use { if (it.moveToFirst()) it.getString(1) ?: "" else "" } ?: ""
    }.getOrDefault("")

    /** The contact's name for [address], only when READ_CONTACTS is granted; otherwise null. */
    private fun contactName(address: String): String? {
        if (address.isBlank() || !can(Manifest.permission.READ_CONTACTS)) return null
        names[address]?.let { return it.ifEmpty { null } }
        val n = runCatching {
            cr.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        names[address] = n ?: ""
        return n
    }

    private fun count(uri: Uri, sel: String, args: Array<String>) = runCatching {
        cr.query(uri, arrayOf("count(*)"), sel, args, null)?.use { if (it.moveToFirst()) it.getInt(0) else 0 } ?: 0
    }.getOrDefault(0)

    private fun unread(tid: Long) = count(SMS, "thread_id = ? AND read = 0 AND type = 1", arrayOf(tid.toString())) +
        count(MMS, "thread_id = ? AND read = 0 AND msg_box = 1", arrayOf(tid.toString()))

    private fun messages(b: JsonObject) {
        val thread = b["thread"]?.jsonPrimitive?.content ?: return
        val before = b["before"]?.jsonPrimitive?.longOrNull
        val limit = (b["limit"]?.jsonPrimitive?.intOrNull ?: 50).coerceIn(1, 500)
        val sms = mutableListOf<JsonObject>()
        cr.query(SMS, SMS_COLS, "thread_id = ?" + if (before != null) " AND date < ?" else "",
            listOfNotNull(thread, before?.toString()).toTypedArray(), "date DESC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext() && sms.size <= limit) sms += TextsJson.sms(r)
        }
        val mms = mutableListOf<JsonObject>()
        // MMS dates are in seconds.
        cr.query(MMS, MMS_COLS, "thread_id = ?" + if (before != null) " AND date < ?" else "",
            listOfNotNull(thread, before?.let { (it / 1000).toString() }).toTypedArray(), "date DESC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext() && mms.size <= limit) mms += mms(r)
        }
        val (page, more) = TextsJson.page(sms, mms, limit)
        session.send("text.messages", buildJsonObject {
            put("thread", JsonPrimitive(thread)); put("messages", JsonArray(page)); put("more", JsonPrimitive(more))
        })
    }

    /** An MMS row with its parts: text parts make the body, the rest become attachments with ids. */
    private fun mms(r: TextRow): JsonObject {
        val id = r.long("_id")
        val body = StringBuilder()
        val attachments = mutableListOf<TextAttachment>()
        cr.query(Uri.parse("content://mms/part"), arrayOf("_id", "ct", "text", "name", "fn", "cl"), "mid = ?", arrayOf(id.toString()), "seq ASC")?.use { c ->
            val p = CursorRow(c)
            while (c.moveToNext()) {
                val partId = p.long("_id"); val ct = p.str("ct") ?: continue
                when {
                    TextsJson.isTextPart(ct) -> p.str("text")?.let { if (body.isNotEmpty()) body.append('\n'); body.append(it) }
                    TextsJson.isAttachmentPart(ct) -> attachments += TextAttachment(TextsJson.attachmentId(partId), ct, partSize(partId),
                        TextsJson.partName(partId, ct, p.str("name"), p.str("fn"), p.str("cl")))
                }
            }
        }
        val addrs = mutableListOf<Pair<Int, String>>()
        cr.query(Uri.parse("content://mms/$id/addr"), arrayOf("address", "type"), null, null, null)?.use { c ->
            while (c.moveToNext()) addrs += c.getInt(1) to (c.getString(0) ?: "")
        }
        val fromMe = r.int("msg_box") != TextsJson.INBOX
        return TextsJson.mms(r, TextsJson.mmsAddress(fromMe, addrs), body.toString(), attachments)
    }

    private fun partSize(partId: Long): Long = runCatching {
        cr.openInputStream(Uri.parse("content://mms/part/$partId"))?.use { s ->
            var n = 0L; val buf = ByteArray(64 * 1024)
            while (true) { val k = s.read(buf); if (k < 0) break; n += k }
            n
        } ?: 0L
    }.getOrDefault(0L)

    /** file.get with an attachment id: offer that MMS part under the laptop's xfer_id. */
    override fun fileGet(xferId: String, ref: String): Boolean {
        val partId = TextsJson.partId(ref) ?: return false
        if (!host.enabled() || !available) return false
        worker.post {
            runCatching {
                val found = cr.query(Uri.parse("content://mms/part"), arrayOf("_id", "ct", "name", "fn", "cl"), "_id = ?", arrayOf(partId.toString()), null)?.use { c ->
                    if (!c.moveToFirst()) return@use false
                    val p = CursorRow(c); val ct = p.str("ct") ?: "application/octet-stream"
                    host.offer(Uri.parse("content://mms/part/$partId"), xferId, TextsJson.partName(partId, ct, p.str("name"), p.str("fn"), p.str("cl")), ct)
                    true
                } ?: false
                if (!found) host.reject(xferId)
            }.onFailure { Log.w(TAG, "file.get $ref", it); host.reject(xferId) }
        }
        return true
    }

    private fun send(b: JsonObject) {
        val clientId = b["client_id"]?.jsonPrimitive?.content ?: return
        val to = (b["addresses"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        val body = b["body"]?.jsonPrimitive?.content ?: ""
        val attachments = (b["attachments"] as? JsonArray)?.size ?: 0
        val started = System.currentTimeMillis()
        val result = runCatching {
            require(can(Manifest.permission.SEND_SMS)) { "SMS permission missing" }
            require(attachments == 0) { "Sending MMS attachments isn't supported by the SMS fallback" }
            require(to.isNotEmpty() && body.isNotEmpty()) { "empty" }
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            to.forEach { addr -> sms.sendMultipartTextMessage(addr, null, sms.divideMessage(body), null, null) }
        }
        // The system writes what we sent to the provider (we aren't the default SMS app); report that row.
        val message = if (result.isSuccess) sentRow(to.first(), body, started) else null
        session.send("text.send.result", buildJsonObject {
            put("client_id", JsonPrimitive(clientId)); put("ok", JsonPrimitive(result.isSuccess))
            put("message", message ?: JsonNull)
            put("error", result.exceptionOrNull()?.message?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }

    private fun sentRow(address: String, body: String, since: Long): JsonObject? {
        repeat(10) {
            cr.query(SMS, SMS_COLS, "type IN (2, 4, 5, 6) AND body = ? AND date >= ?", arrayOf(body, (since - 5000).toString()), "_id DESC")?.use { c ->
                val r = CursorRow(c)
                while (c.moveToNext()) if (sameNumber(r.str("address") ?: "", address)) return TextsJson.sms(r)
            }
            Thread.sleep(300)
        }
        return null
    }

    private fun sameNumber(a: String, b: String): Boolean {
        val da = a.filter { it.isDigit() }; val db = b.filter { it.isDigit() }
        return a == b || (da.isNotEmpty() && db.isNotEmpty() && (da.endsWith(db.takeLast(9)) || db.endsWith(da.takeLast(9))))
    }

    private fun markRead(b: JsonObject) {
        val thread = b["thread"]?.jsonPrimitive?.content ?: return
        val values = ContentValues().apply { put("read", 1); put("seen", 1) }
        // Only effective when eDEX is the default SMS app; otherwise Android ignores the write (see top).
        val n = runCatching { cr.update(SMS, values, "thread_id = ? AND read = 0", arrayOf(thread)) + cr.update(MMS, values, "thread_id = ? AND read = 0", arrayOf(thread)) }
            .getOrDefault(0)
        if (n == 0) Log.i(TAG, "text.read: not the default SMS app, read state unchanged")
    }

    companion object {
        private const val TAG = "EdexLink"
        private val SMS: Uri = Telephony.Sms.CONTENT_URI
        private val MMS: Uri = Telephony.Mms.CONTENT_URI
        private val THREADS: Uri = Uri.parse("content://mms-sms/conversations?simple=true")
        private val SMS_COLS = arrayOf("_id", "thread_id", "type", "address", "body", "date", "read")
        private val MMS_COLS = arrayOf("_id", "thread_id", "msg_box", "date", "read")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Texts from the phone's SMS/MMS database (PROTOCOL §9.3). GitHub (default) build only: this file and the
// READ_SMS / SEND_SMS permissions exist only in that flavor, and nothing here runs without READ_SMS.
//
// New messages are found with a ContentObserver on the SMS and MMS providers (the default SMS app writes
// incoming messages there; the system writes the ones we send), so no RECEIVE_SMS receiver is needed.
// Messages that arrive while the link is down go out when it comes back; while the feature is off they're
// skipped, so turning it on later doesn't replay months of texts.
// text.read: marking a thread read is a provider write, which Android only allows the default SMS app. We
// try it; for any other app the write is ignored (0 rows) and the phone's own messaging app stays the
// source of truth for read state.
// text.send: one recipient per text, no short codes, rate-limited, and each send shows a notification on
// the phone, so a compromised laptop can't quietly text premium numbers.
package dev.nullsect0r.edex.link.sms

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.features.SmsGuard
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
        /** A copy of the current row (the cursor moves on). */
        fun snapshot(cols: Array<String>): TextRow = MapRow(cols.associateWith { col -> str(col) })
    }
    private class MapRow(val m: Map<String, String?>) : TextRow {
        override fun long(col: String) = m[col]?.toLongOrNull() ?: 0L
        override fun str(col: String) = m[col]
    }

    private var observing = false

    /** The observer needs READ_SMS; it's registered on start, or later once the permission was granted. */
    @Synchronized private fun observe() {
        if (observing || !available || !thread.isAlive) return
        runCatching {
            cr.registerContentObserver(SMS, true, observer)
            cr.registerContentObserver(MMS, true, observer)
            observing = true
        }.onFailure { Log.w(TAG, "texts observer", it) }
        worker.post { marker("last_id", SMS); marker("last_mms_id", MMS) }
    }

    override fun start() = observe()

    override fun stop() {
        runCatching { cr.unregisterContentObserver(observer) }
        thread.quitSafely()
    }

    override fun onConnected() { observe(); worker.removeCallbacks(push); worker.post(push) }

    /** The newest id in [uri], or -1 when it can't be read (never "0", which would replay the whole history). */
    private fun maxId(uri: Uri): Long = runCatching {
        cr.query(uri, arrayOf("max(_id)"), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
    }.getOrDefault(-1L)

    /** The last id already handled for [key]; set to the newest on first use. -1 when not known yet. */
    private fun marker(key: String, uri: Uri): Long {
        val v = prefs.getLong(key, -1)
        if (v >= 0) return v
        val max = maxId(uri)
        if (max >= 0) prefs.edit().putLong(key, max).apply()
        return max
    }

    // ---- new messages ----------------------------------------------------------------------------------

    private fun pushNew() {
        if (!available) return
        val last = marker("last_id", SMS); val lastMms = marker("last_mms_id", MMS)
        if (last < 0 || lastMms < 0) return // the provider can't be read right now; retried on the next change
        if (!host.enabled()) {
            // Off: skip what arrives, so turning the feature on later doesn't flood the laptop with old texts.
            maxId(SMS).takeIf { it > last }?.let { prefs.edit().putLong("last_id", it).apply() }
            maxId(MMS).takeIf { it > lastMms }?.let { prefs.edit().putLong("last_mms_id", it).apply() }
            return
        }
        if (!session.peerSupports("texts")) return // no link: sent from onConnected
        val now = System.currentTimeMillis()
        var max = last
        // Sent, received and failed texts; one still sending (outbox/queued) holds the marker until it settles
        // (its row changes then), unless it's been stuck for a long time.
        cr.query(SMS, SMS_COLS, "_id > ? AND type IN (1, 2, 4, 5, 6)", arrayOf(last.toString()), "_id ASC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext()) {
                val type = r.int("type")
                if ((type == TextsJson.OUTBOX || type == TextsJson.QUEUED) && now - r.long("date") < PENDING_MS) break
                max = r.long("_id")
                if (type != TextsJson.OUTBOX && type != TextsJson.QUEUED) session.send("text.received", buildJsonObject { put("message", TextsJson.sms(r)) })
            }
        }
        if (max != last) prefs.edit().putLong("last_id", max).apply()
        var maxMms = lastMms
        // Only real messages (send / retrieve); download notifications (m_type 130) are replaced by the
        // downloaded message and would leave an empty one on the laptop.
        cr.query(MMS, MMS_COLS, "_id > ? AND msg_box IN (1, 2, 4, 5) AND m_type IN (128, 132)", arrayOf(lastMms.toString()), "_id ASC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext()) {
                val box = r.int("msg_box")
                if (box == TextsJson.OUTBOX && now - r.long("date") * 1000 < PENDING_MS) break
                maxMms = r.long("_id")
                if (box != TextsJson.OUTBOX) session.send("text.received", buildJsonObject { put("message", mms(r)) })
            }
        }
        if (maxMms != lastMms) prefs.edit().putLong("last_mms_id", maxMms).apply()
    }

    // ---- requests --------------------------------------------------------------------------------------

    override fun handle(t: String, b: JsonObject) {
        if (!host.enabled() || !available) return
        observe()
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
        // A fixed number of provider queries per page: all canonical addresses and all unread rows at once.
        val canonical = canonicalAddresses()
        val unread = unreadCounts()
        // The conversations table covers SMS and MMS; recipient ids resolve through canonical addresses.
        cr.query(THREADS, arrayOf("_id", "date", "snippet", "recipient_ids", "message_count"),
            if (before != null) "date < ? AND message_count > 0" else "message_count > 0",
            before?.let { arrayOf(it.toString()) }, "date DESC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext() && out.size <= limit) {
                val id = r.long("_id")
                val addresses = (r.str("recipient_ids") ?: "").split(' ').mapNotNull { it.toLongOrNull() }.map { canonical[it] ?: "" }.filter { it.isNotBlank() }
                out += TextsJson.thread(id, addresses, addresses.map { contactName(it) ?: "" }, r.str("snippet") ?: "", r.long("date"), unread[id] ?: 0)
            }
        }
        session.send("text.threads", buildJsonObject {
            put("threads", JsonArray(out.take(limit))); put("more", JsonPrimitive(out.size > limit))
        })
    }

    private fun canonicalAddresses(): Map<Long, String> = runCatching {
        val m = HashMap<Long, String>()
        cr.query(Uri.parse("content://mms-sms/canonical-addresses"), arrayOf("_id", "address"), null, null, null)
            ?.use { c -> while (c.moveToNext()) m[c.getLong(0)] = c.getString(1) ?: "" }
        m as Map<Long, String>
    }.getOrDefault(emptyMap())

    /** Unread incoming SMS + MMS per thread id, from one query each. */
    private fun unreadCounts(): Map<Long, Int> {
        val m = HashMap<Long, Int>()
        fun add(uri: Uri, sel: String) = runCatching {
            cr.query(uri, arrayOf("thread_id"), sel, null, null)?.use { c -> while (c.moveToNext()) c.getLong(0).let { m[it] = (m[it] ?: 0) + 1 } }
        }
        add(SMS, "read = 0 AND type = 1")
        add(MMS, "read = 0 AND msg_box = 1 AND m_type IN (128, 132)")
        return m
    }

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
        val mmsRows = mutableListOf<TextRow>()
        // MMS dates are in seconds: query up to the same second (`<=`), then cut in milliseconds, so an MMS in
        // the same second as the page's oldest SMS isn't lost between pages.
        cr.query(MMS, MMS_COLS, "thread_id = ? AND m_type IN (128, 132)" + if (before != null) " AND date <= ?" else "",
            listOfNotNull(thread, before?.let { (it / 1000).toString() }).toTypedArray(), "date DESC")?.use { c ->
            val r = CursorRow(c)
            while (c.moveToNext() && mmsRows.size <= limit) {
                if (before != null && r.long("date") * 1000 >= before) continue
                mmsRows += r.snapshot(MMS_COLS)
            }
        }
        // Merge first, then read parts and addresses only for the MMS that made the page.
        val candidates: List<Pair<Long, () -> JsonObject>> =
            sms.map { m -> (m["time"]?.jsonPrimitive?.longOrNull ?: 0L) to { m } } +
                mmsRows.map { r -> r.long("date") * 1000 to { mms(r) } }
        val (picked, more) = TextsJson.pick(candidates, limit) { it.first }
        session.send("text.messages", buildJsonObject {
            put("thread", JsonPrimitive(thread)); put("messages", JsonArray(picked.map { it.second() })); put("more", JsonPrimitive(more))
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

    /** The part's size from its file descriptor (never by reading it: parts can be videos). 0 when unknown. */
    private fun partSize(partId: Long): Long = runCatching {
        cr.openAssetFileDescriptor(Uri.parse("content://mms/part/$partId"), "r")?.use { fd ->
            fd.length.takeIf { it >= 0 } ?: fd.parcelFileDescriptor.statSize.coerceAtLeast(0)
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
        // What the radio would actually dial (see SmsGuard.normalize); null = refused.
        val number = to.singleOrNull()?.let(SmsGuard::normalize)
        val result = runCatching {
            require(can(Manifest.permission.SEND_SMS)) { "SMS permission missing" }
            require(attachments == 0) { "Sending MMS attachments isn't supported by the SMS fallback" }
            require(to.isNotEmpty() && body.isNotEmpty()) { "empty" }
            // Several addresses would go out as separate 1:1 texts, not a group message.
            require(to.size == 1) { "Group texts aren't supported by the SMS fallback" }
            require(number != null) { "Texts to short codes aren't sent from the laptop" }
            val now = System.currentTimeMillis()
            require(perMinute.tryAcquire(now) && perHour.tryAcquire(now)) { "Too many texts from the laptop; try again later" }
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(body), null, null)
            notifySent(clientId, number, body)
        }
        // The system writes what we sent to the provider (we aren't the default SMS app); report that row.
        val message = if (result.isSuccess) sentRow(number!!, body, started) else null
        session.send("text.send.result", buildJsonObject {
            put("client_id", JsonPrimitive(clientId)); put("ok", JsonPrimitive(result.isSuccess))
            put("message", message ?: JsonNull)
            put("error", result.exceptionOrNull()?.message?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }

    /** "Sent from laptop to X" on the phone, for every text the laptop sends. */
    private fun notifySent(clientId: String, address: String, body: String) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "eDEX Link texts sent from the laptop", NotificationManager.IMPORTANCE_LOW))
        val who = contactName(address)?.let { "$it ($address)" } ?: address
        // Private: the lock screen shows only that a text went out, not to whom or what it said.
        val public = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Text sent from the laptop").setContentText("Unlock to see it")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).build()
        nm.notify("edexlink-sms:$clientId", NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Sent from laptop to $who")
            .setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setAutoCancel(true).build())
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
        /** A text still sending after this long is passed over (it won't hold back newer ones forever). */
        private const val PENDING_MS = 10 * 60_000L
        private const val CHANNEL = "edex_link_texts"
        private const val NOTIFICATION_ID = 4787
        // Process-wide, so restarting the link doesn't reset them.
        private val perMinute = SmsGuard.RateLimit(5, 60_000L)
        private val perHour = SmsGuard.RateLimit(30, 3_600_000L)
    }
}

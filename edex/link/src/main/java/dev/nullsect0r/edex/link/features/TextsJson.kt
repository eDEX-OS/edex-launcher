// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure mapping from SMS/MMS provider rows to PROTOCOL §9.3 JSON (`<message>`, threads, pages). No Android
// telephony APIs here: rows come through [TextRow] so the mapping is unit-tested with fake rows, and the
// default flavor's SMS source wraps a Cursor in it.
package dev.nullsect0r.edex.link.features

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One provider row, read by column name. */
interface TextRow {
    fun long(col: String): Long
    fun str(col: String): String?
    fun int(col: String): Int = long(col).toInt()
}

data class TextAttachment(val id: String, val mime: String, val size: Long, val name: String)

object TextsJson {
    // Telephony.Sms.MESSAGE_TYPE_* / Telephony.BaseMmsColumns.MESSAGE_BOX_* (same numbers for 1..5).
    const val INBOX = 1
    const val SENT = 2
    const val DRAFT = 3
    const val OUTBOX = 4
    const val FAILED = 5
    const val QUEUED = 6

    fun status(type: Int, read: Boolean): String = when (type) {
        INBOX -> if (read) "read" else "received"
        OUTBOX, QUEUED -> "sending"
        FAILED -> "failed"
        else -> "sent"
    }

    /** An SMS row (columns `_id, thread_id, type, address, body, date, read`; date in ms). */
    fun sms(r: TextRow): JsonObject {
        val type = r.int("type")
        return message(
            id = "sms:" + r.long("_id"), thread = r.long("thread_id"), fromMe = type != INBOX,
            address = r.str("address") ?: "", body = r.str("body") ?: "", time = r.long("date"),
            status = status(type, r.int("read") == 1), attachments = emptyList(),
        )
    }

    /** An MMS row (columns `_id, thread_id, msg_box, date, read`; date in **seconds**) plus its parts. */
    fun mms(r: TextRow, address: String, body: String, attachments: List<TextAttachment>): JsonObject {
        val box = r.int("msg_box")
        return message(
            id = "mms:" + r.long("_id"), thread = r.long("thread_id"), fromMe = box != INBOX,
            address = address, body = body, time = r.long("date") * 1000,
            status = status(box, r.int("read") == 1), attachments = attachments,
        )
    }

    fun message(
        id: String, thread: Long, fromMe: Boolean, address: String, body: String, time: Long, status: String,
        attachments: List<TextAttachment>,
    ): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("thread", JsonPrimitive(thread.toString()))
        put("from_me", JsonPrimitive(fromMe))
        put("address", JsonPrimitive(address))
        put("body", JsonPrimitive(body))
        put("time", JsonPrimitive(time))
        put("status", JsonPrimitive(status))
        put("attachments", JsonArray(attachments.map { a ->
            buildJsonObject {
                put("id", JsonPrimitive(a.id)); put("mime", JsonPrimitive(a.mime))
                put("size", JsonPrimitive(a.size)); put("name", JsonPrimitive(a.name))
            }
        }))
    }

    fun thread(id: Long, addresses: List<String>, names: List<String>, snippet: String, time: Long, unread: Int): JsonObject =
        buildJsonObject {
            put("id", JsonPrimitive(id.toString()))
            put("addresses", JsonArray(addresses.map { JsonPrimitive(it) }))
            put("names", JsonArray(names.map { JsonPrimitive(it) }))
            put("snippet", JsonPrimitive(snippet))
            put("time", JsonPrimitive(time))
            put("unread", JsonPrimitive(unread))
        }

    // ---- MMS parts --------------------------------------------------------------------------------------

    /** MMS address types (PduHeaders.FROM / TO). */
    const val ADDR_FROM = 137
    const val ADDR_TO = 151

    /** A part's text goes into the body; SMIL layout is dropped; everything else is an attachment. */
    fun isTextPart(mime: String) = mime.equals("text/plain", ignoreCase = true)
    fun isAttachmentPart(mime: String) = !isTextPart(mime) && !mime.equals("application/smil", ignoreCase = true)

    fun attachmentId(partId: Long) = "mms-part:$partId"
    fun partId(ref: String): Long? = ref.removePrefix("mms-part:").takeIf { ref.startsWith("mms-part:") }?.toLongOrNull()

    /** A file name for a part: its name / file name / content location, else one made from the id and type. */
    fun partName(partId: Long, mime: String, name: String?, fn: String?, cl: String?): String =
        listOf(name, fn, cl).firstOrNull { !it.isNullOrBlank() && it != "null" }
            ?: ("mms-$partId" + when (mime.lowercase()) {
                "image/jpeg", "image/jpg" -> ".jpg"; "image/png" -> ".png"; "image/gif" -> ".gif"
                "video/mp4" -> ".mp4"; "audio/amr" -> ".amr"; "text/x-vcard", "text/vcard" -> ".vcf"
                else -> ""
            })

    /** For an incoming MMS the sender is the FROM address; for one we sent, the first TO address. */
    fun mmsAddress(fromMe: Boolean, addrs: List<Pair<Int, String>>): String {
        val usable = addrs.filter { it.second.isNotBlank() && it.second != "insert-address-token" }
        return (if (fromMe) usable.firstOrNull { it.first == ADDR_TO } else usable.firstOrNull { it.first == ADDR_FROM })?.second
            ?: usable.firstOrNull()?.second ?: ""
    }

    // ---- pages ------------------------------------------------------------------------------------------

    /**
     * Merges newest-first SMS and MMS lists (each may hold up to `limit + 1` items) into one page of [limit]
     * messages in chronological order (oldest first, as the laptop shows them), and whether more exist.
     */
    fun page(sms: List<JsonObject>, mms: List<JsonObject>, limit: Int): Pair<List<JsonObject>, Boolean> =
        pick(sms + mms, limit) { it["time"]!!.jsonPrimitive.longOrNull ?: 0 }

    /** [page] over anything with a time in ms, so MMS rows are only expanded (parts, addresses) once picked. */
    fun <T> pick(items: List<T>, limit: Int, time: (T) -> Long): Pair<List<T>, Boolean> {
        val all = items.sortedByDescending(time)
        return all.take(limit).reversed() to (all.size > limit)
    }
}

/**
 * Guards on texts the laptop asks the phone to send (a compromised laptop must not be able to text premium
 * numbers or spam): short codes are refused and sending is rate-limited. Pure, unit-tested.
 */
object SmsGuard {
    /**
     * The number the radio will actually dial for [address], or null if the laptop mustn't text it.
     * Only digits, one leading '+', and the separators space - ( ) . are accepted; everything else is refused,
     * notably ',' (pause) and ';' (wait), where the GSM encoder cuts the number off ("12345,1234567" would text
     * the short code 12345), letters (alphanumeric ids, N/P/W dial modifiers), '*' and '#'. At least 7 digits
     * must remain, so 5–6 digit premium/service short codes are refused. Send the returned value, not [address].
     */
    fun normalize(address: String): String? {
        val a = address.trim()
        val sb = StringBuilder()
        for ((i, c) in a.withIndex()) when {
            c in '0'..'9' -> sb.append(c)
            c == '+' && i == 0 -> sb.append(c)
            c == ' ' || c == '-' || c == '(' || c == ')' || c == '.' -> Unit
            else -> return null
        }
        return if (sb.count { it in '0'..'9' } >= 7) sb.toString() else null
    }

    /** True when [normalize] refuses [address] (a short code, or anything that isn't a plain phone number). */
    fun isShortCode(address: String): Boolean = normalize(address) == null

    /** At most [max] sends in any [windowMs]; [tryAcquire] records a send when allowed. */
    class RateLimit(private val max: Int, private val windowMs: Long) {
        private val times = ArrayDeque<Long>()
        @Synchronized fun tryAcquire(now: Long): Boolean {
            while (times.isNotEmpty() && now - times.first() >= windowMs) times.removeFirst()
            if (times.size >= max) return false
            times.addLast(now); return true
        }
    }
}

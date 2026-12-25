// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.features

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextsJsonTest {
    /** A fake provider row (what a Cursor gives the SMS source). */
    private class Row(vararg pairs: Pair<String, Any?>) : TextRow {
        val m = mapOf(*pairs)
        override fun long(col: String) = (m[col] as? Number)?.toLong() ?: 0L
        override fun str(col: String) = m[col]?.toString()
    }

    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun incomingSms() {
        val r = Row("_id" to 123, "thread_id" to 7, "type" to 1, "address" to "+15551234", "body" to "hello", "date" to 1_700_000_000_123L, "read" to 0)
        assertEquals(json("""{"id":"sms:123","thread":"7","from_me":false,"address":"+15551234","body":"hello",
            "time":1700000000123,"status":"received","attachments":[]}"""), TextsJson.sms(r))
    }

    @Test fun smsStatuses() {
        fun st(type: Int, read: Int = 1) = TextsJson.sms(Row("_id" to 1, "thread_id" to 1, "type" to type, "date" to 1, "read" to read))
        assertEquals("read", st(1)["status"]!!.jsonPrimitive.content)
        assertEquals("sent", st(2)["status"]!!.jsonPrimitive.content)
        assertEquals("sending", st(4)["status"]!!.jsonPrimitive.content)
        assertEquals("failed", st(5)["status"]!!.jsonPrimitive.content)
        assertEquals("sending", st(6)["status"]!!.jsonPrimitive.content)
        assertEquals("true", st(2)["from_me"]!!.jsonPrimitive.content)
        // Null address / body become empty strings, never JSON null.
        assertEquals("", st(1)["address"]!!.jsonPrimitive.content)
        assertEquals("", st(1)["body"]!!.jsonPrimitive.content)
    }

    @Test fun mmsWithImageAttachment() {
        val r = Row("_id" to 45, "thread_id" to 7, "msg_box" to 1, "date" to 1_700_000_000L, "read" to 1)
        val att = TextAttachment(TextsJson.attachmentId(301), "image/jpeg", 48213, TextsJson.partName(301, "image/jpeg", null, null, "IMG_1.jpg"))
        val addr = TextsJson.mmsAddress(false, listOf(TextsJson.ADDR_TO to "+15550000", TextsJson.ADDR_FROM to "+15551234"))
        assertEquals(json("""{"id":"mms:45","thread":"7","from_me":false,"address":"+15551234","body":"look",
            "time":1700000000000,"status":"read","attachments":[{"id":"mms-part:301","mime":"image/jpeg","size":48213,"name":"IMG_1.jpg"}]}"""),
            TextsJson.mms(r, addr, "look", listOf(att)))
    }

    @Test fun mmsAddressForSentUsesRecipient() {
        val addrs = listOf(TextsJson.ADDR_FROM to "insert-address-token", TextsJson.ADDR_TO to "+15559999")
        assertEquals("+15559999", TextsJson.mmsAddress(true, addrs))
        assertEquals("+15559999", TextsJson.mmsAddress(false, addrs)) // no usable FROM: first usable
    }

    @Test fun parts() {
        assertTrue(TextsJson.isTextPart("text/plain"))
        assertFalse(TextsJson.isAttachmentPart("application/smil"))
        assertTrue(TextsJson.isAttachmentPart("image/png"))
        assertEquals(301L, TextsJson.partId("mms-part:301"))
        assertNull(TextsJson.partId("sms:301"))
        assertNull(TextsJson.partId("mms-part:x"))
        assertEquals("mms-9.png", TextsJson.partName(9, "image/png", null, "null", ""))
        assertEquals("a.gif", TextsJson.partName(9, "image/gif", "a.gif", "b.gif", null))
    }

    @Test fun pageMergesNewestFirstAndReturnsChronological() {
        fun m(id: String, t: Long) = TextsJson.message(id, 1, false, "", "", t, "read", emptyList())
        val sms = listOf(m("sms:3", 300), m("sms:1", 100))
        val mms = listOf(m("mms:2", 200), m("mms:0", 50))
        val (page, more) = TextsJson.page(sms, mms, 3)
        assertEquals(listOf("sms:1", "mms:2", "sms:3"), page.map { it["id"]!!.jsonPrimitive.content })
        assertTrue(more)
        assertFalse(TextsJson.page(sms, emptyList(), 5).second)
    }

    @Test fun thread() {
        assertEquals(json("""{"id":"7","addresses":["+1555"],"names":["Ana"],"snippet":"hi","time":5,"unread":2}"""),
            TextsJson.thread(7, listOf("+1555"), listOf("Ana"), "hi", 5, 2))
    }
}

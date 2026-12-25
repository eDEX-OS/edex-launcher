// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseParserTest {
    private fun parse(text: String): List<SseEvent> {
        val p = SseParser()
        return text.split("\n").mapNotNull { p.line(it) }
    }

    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun fieldsAndDispatchOnBlankLine() {
        val evs = parse("id: 12\nevent: message\ndata: {\"a\":1}\n\nid:13\ndata:{\"a\":2}\n\n")
        assertEquals(listOf(SseEvent(12, "message", obj("""{"a":1}""")), SseEvent(13, null, obj("""{"a":2}"""))), evs)
    }

    @Test fun nothingDispatchedUntilBlankLine() {
        val p = SseParser()
        assertNull(p.line("id: 1"))
        assertNull(p.line("data: {\"x\":true}"))
        assertEquals(SseEvent(1, null, obj("""{"x":true}""")), p.line(""))
        // Unterminated trailing event is never dispatched.
        assertEquals(emptyList<SseEvent>(), parse("data: {\"x\":1}"))
    }

    @Test fun multiLineDataJoinsWithNewlines() {
        val evs = parse("data: {\"text\":\ndata:   \"two\"\ndata: }\n\n")
        assertEquals(listOf(SseEvent(null, null, obj("""{"text":"two"}"""))), evs)
    }

    @Test fun commentsAndPingsAreIgnored() {
        val evs = parse(": ping\n:\nid: 5\n: keepalive in the middle\ndata: {\"k\":\"v\"}\n\n: ping\n\n")
        assertEquals(listOf(SseEvent(5, null, obj("""{"k":"v"}"""))), evs)
    }

    @Test fun fieldsResetBetweenEvents() {
        // id and event do not carry over to the next event.
        val evs = parse("id: 7\nevent: delta\ndata: {}\n\ndata: {\"n\":2}\n\n")
        assertEquals(SseEvent(null, null, obj("""{"n":2}""")), evs[1])
    }

    @Test fun eventWithoutDataOrWithNonObjectDataIsDropped() {
        val evs = parse("id: 1\nevent: x\n\ndata: [1,2]\n\ndata: not json\n\ndata: \"str\"\n\nid: 9\ndata: {}\n\n")
        assertEquals(listOf(SseEvent(9, null, obj("{}"))), evs)
    }

    @Test fun badIdIsNullAndUnknownFieldsIgnored() {
        val evs = parse("id: abc\nretry: 1000\nfoo: bar\ndata: {}\n\n")
        assertEquals(listOf(SseEvent(null, null, obj("{}"))), evs)
    }

    @Test fun repeatedBlankLinesDispatchNothingExtra() {
        assertEquals(1, parse("\n\n\ndata: {}\n\n\n\n").size)
    }
}

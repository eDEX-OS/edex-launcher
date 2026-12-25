// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.proto

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvelopeTest {
    private val body = buildJsonObject { put("z", JsonPrimitive(1)); put("a", JsonPrimitive("x")) }

    @Test fun fieldOrderAndOmissions() {
        assertEquals("""{"t":"clip","seq":5,"ack":2,"b":{"z":1,"a":"x"}}""", Envelope("clip", 5, 2, body).toJson())
        // Unsequenced: no seq. ack 0 is still written (it is "set").
        assertEquals("""{"t":"ping","ack":0,"b":{}}""", Envelope("ping", 0, 0).toJson())
        assertEquals("""{"t":"ping","b":{}}""", Envelope("ping").toJson())
        // A negative seq is treated as unsequenced.
        assertEquals("""{"t":"x","b":{}}""", Envelope("x", -4).toJson())
    }

    @Test fun reliableMeansPositiveSeq() {
        assertTrue(Envelope("a", 1).reliable)
        assertFalse(Envelope("a", 0).reliable)
        assertFalse(Envelope("a", -1).reliable)
    }

    @Test fun parseAnyFieldOrderAndDefaults() {
        val e = Envelope.parse("""{"b":{"z":1,"a":"x"},"ack":2,"seq":5,"t":"clip"}""")
        assertEquals(Envelope("clip", 5, 2, body), e)
        val bare = Envelope.parse("""{"t":"ping"}""")
        assertEquals(0L, bare.seq); assertNull(bare.ack); assertEquals(JsonObject(emptyMap()), bare.b)
    }

    @Test fun parseIgnoresUnknownAndTolerantOfOddTypes() {
        val e = Envelope.parse("""{"t":"x","seq":"oops","ack":null,"b":[1],"extra":{"deep":true}}""")
        assertEquals(Envelope("x"), e)
        // Wide sequence numbers survive.
        assertEquals(4294967296L, Envelope.parse("""{"t":"x","seq":4294967296}""").seq)
    }

    @Test fun roundTripThroughText() {
        for (e in listOf(Envelope("a"), Envelope("b", 1, null, body), Envelope("c", 99, 98, body), Envelope("d", 0, 7)))
            assertEquals(e, Envelope.parse(e.toJson()))
    }

    @Test(expected = FrameException::class) fun missingTypeIsFrameException() { Envelope.parse("""{"seq":1}""") }

    @Test(expected = FrameException::class) fun nonStringTypeIsFrameException() { Envelope.parse("""{"t":1}""") }

    @Test fun jsonHelpers() {
        val o = Link.json.parseToJsonElement("""{"s":"v","n":"5","i":5,"nul":null,"b":true,"bs":"false","bx":"yes","o":{}}""") as JsonObject
        assertEquals("v", o.str("s"))
        assertNull("number is not a string", o.str("i"))
        assertNull(o.str("nul")); assertNull(o.str("missing"))
        assertEquals(5L, o.long("i")); assertEquals(5L, o.long("n")); assertNull(o.long("s"))
        assertEquals(true, o.bool("b")); assertEquals(false, o.bool("bs")); assertNull(o.bool("bx"))
        assertEquals(JsonObject(emptyMap()), o["o"].obj()); assertNull(o["s"].obj())
    }
}

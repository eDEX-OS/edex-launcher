// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.proto

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer

class FrameCodecTest {
    private fun env(t: String = "clip.set", seq: Long = 3, ack: Long? = 7) =
        Envelope(t, seq, ack, buildJsonObject { put("text", JsonPrimitive("héllo ✓ \"q\"\n")) })

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("expected ${T::class.simpleName}, got $e", e)
        }
        fail("expected ${T::class.simpleName}"); throw IllegalStateException()
    }

    /** A frame header: u32 length then kind. */
    private fun header(len: Long, kind: Byte) = ByteBuffer.allocate(5).putInt(len.toInt()).put(kind).array()

    @Test fun jsonRoundTripAndLayout() {
        val e = env()
        val bytes = FrameCodec.encodeJson(e)
        val payload = e.toJson().toByteArray(Charsets.UTF_8)
        assertEquals(1 + payload.size, ByteBuffer.wrap(bytes, 0, 4).int)
        assertEquals(Link.KIND_JSON, bytes[4])
        assertArrayEquals(payload, bytes.copyOfRange(5, bytes.size))
        assertEquals(e, (FrameCodec.decode(bytes) as Frame.Json).envelope)
    }

    @Test fun binaryRoundTripIncludingEmptyData() {
        val h = buildJsonObject { put("xfer", JsonPrimitive("ab")); put("off", JsonPrimitive(4096)) }
        for (data in listOf(ByteArray(0), ByteArray(1000) { it.toByte() })) {
            val bytes = FrameCodec.encodeBinary(h, data)
            assertEquals(Link.KIND_BINARY, bytes[4])
            val f = FrameCodec.decode(bytes) as Frame.Binary
            assertEquals(h, f.header)
            assertArrayEquals(data, f.data)
        }
    }

    @Test fun readsConsecutiveFramesFromOneStreamThenEof() {
        val out = ByteArrayOutputStream()
        val a = env(seq = 1); val b = env(t = "ping", seq = 0, ack = null)
        val bin = FrameCodec.encodeBinary(JsonObject(emptyMap()), byteArrayOf(9, 8, 7))
        FrameCodec.write(out, FrameCodec.encodeJson(a)); FrameCodec.write(out, bin); FrameCodec.write(out, FrameCodec.encodeJson(b))
        val input = ByteArrayInputStream(out.toByteArray())
        assertEquals(a, (FrameCodec.read(input) as Frame.Json).envelope)
        assertArrayEquals(byteArrayOf(9, 8, 7), (FrameCodec.read(input) as Frame.Binary).data)
        assertEquals(b, (FrameCodec.read(input) as Frame.Json).envelope)
        assertThrows<EOFException> { FrameCodec.read(input) }
    }

    @Test fun jsonSizeLimitIsInclusiveOnBothSides() {
        // Kind byte + payload == MAX_JSON is the largest allowed frame.
        val envelopeOverhead = Envelope("x", b = buildJsonObject { put("s", JsonPrimitive("")) }).toJson().length
        val fits = Envelope("x", b = buildJsonObject { put("s", JsonPrimitive("a".repeat(Link.MAX_JSON - 1 - envelopeOverhead))) })
        val bytes = FrameCodec.encodeJson(fits)
        assertEquals(Link.MAX_JSON, ByteBuffer.wrap(bytes, 0, 4).int)
        assertEquals(fits, (FrameCodec.decode(bytes) as Frame.Json).envelope)
        val tooBig = Envelope("x", b = buildJsonObject { put("s", JsonPrimitive("a".repeat(Link.MAX_JSON - envelopeOverhead))) })
        assertThrows<FrameException> { FrameCodec.encodeJson(tooBig) }
        // A reader refuses a declared length one past the limit before reading the payload.
        assertThrows<FrameException> { FrameCodec.decode(header(Link.MAX_JSON + 1L, Link.KIND_JSON)) }
    }

    @Test fun binarySizeLimit() {
        val h = JsonObject(emptyMap()) // "{}": 2 bytes
        val max = Link.MAX_BINARY - 1 - 4 - 2
        assertEquals(Link.MAX_BINARY, ByteBuffer.wrap(FrameCodec.encodeBinary(h, ByteArray(max)), 0, 4).int)
        assertThrows<FrameException> { FrameCodec.encodeBinary(h, ByteArray(max + 1)) }
        assertThrows<FrameException> { FrameCodec.decode(header(Link.MAX_BINARY + 1L, Link.KIND_BINARY)) }
        // A JSON frame may not use the (larger) binary limit.
        assertThrows<FrameException> { FrameCodec.decode(header(Link.MAX_BINARY.toLong(), Link.KIND_JSON)) }
    }

    /** A stream that would hand out endless bytes: reading a payload from it would hang or OOM. */
    private class Endless(private val prefix: ByteArray) : InputStream() {
        var served = 0L
        override fun read(): Int = (if (served < prefix.size) prefix[served.toInt()].toInt() and 0xFF else 0x20).also { served++ }
    }

    @Test fun absurdLengthIsRejectedWithoutAllocatingOrReading() {
        for (len in listOf(0xFFFFFFFFL, 0x80000000L, 0x7FFFFFFFL, 64L * 1024 * 1024)) {
            for (kind in listOf(Link.KIND_JSON, Link.KIND_BINARY)) {
                val s = Endless(header(len, kind))
                val e = assertThrows<FrameException> { FrameCodec.read(s) }
                assertTrue(e.message!!, e.message!!.contains("too large"))
                assertEquals("read past the header", 5L, s.served)
            }
        }
    }

    @Test fun zeroLengthAndUnknownKind() {
        assertThrows<FrameException> { FrameCodec.decode(ByteBuffer.allocate(4).putInt(0).array()) }
        val e = assertThrows<FrameException> { FrameCodec.read(Endless(header(0xFFFFFFFFL, 0x58))) }
        assertTrue(e.message!!.contains("unknown kind"))
    }

    @Test fun truncatedInputIsEof() {
        val full = FrameCodec.encodeJson(env())
        for (cut in listOf(0, 2, 4, 5, full.size - 1)) {
            assertThrows<EOFException> { FrameCodec.decode(full.copyOf(cut)) }
        }
        val bin = FrameCodec.encodeBinary(JsonObject(emptyMap()), ByteArray(10))
        assertThrows<EOFException> { FrameCodec.decode(bin.copyOf(bin.size - 3)) }
    }

    private fun binaryFrame(payload: ByteArray) =
        ByteBuffer.allocate(5 + payload.size).putInt(1 + payload.size).put(Link.KIND_BINARY).put(payload).array()

    @Test fun malformedBinaryPayloads() {
        // Fewer than 4 bytes for the header length.
        assertThrows<FrameException> { FrameCodec.decode(binaryFrame(byteArrayOf(0, 0))) }
        // Header length past the payload, negative, or not a JSON object.
        assertThrows<FrameException> { FrameCodec.decode(binaryFrame(ByteBuffer.allocate(6).putInt(3).put("{}".toByteArray()).array())) }
        assertThrows<FrameException> { FrameCodec.decode(binaryFrame(ByteBuffer.allocate(4).putInt(-1).array())) }
        assertThrows<FrameException> { FrameCodec.decode(binaryFrame(ByteBuffer.allocate(7).putInt(3).put("[1]".toByteArray()).array())) }
        assertThrows<FrameException> { FrameCodec.decode(binaryFrame(ByteBuffer.allocate(6).putInt(2).put("{x".toByteArray()).array())) }
    }

    /** `4 + hl` overflows for hl near Int.MAX_VALUE; the length check must still reject it as a length error. */
    @Test fun hugeBinaryHeaderLengthIsAFrameException() {
        for (hl in listOf(Int.MAX_VALUE, Int.MAX_VALUE - 3, Int.MAX_VALUE - 4)) {
            val e = assertThrows<FrameException> { FrameCodec.decode(binaryFrame(ByteBuffer.allocate(8).putInt(hl).array())) }
            assertEquals("bad binary header length", e.message)
        }
    }

    @Test fun malformedJsonPayloads() {
        fun jsonFrame(s: String) = FrameCodec.encodeJsonText(s)
        for (bad in listOf("", "{", "[1,2]", "\"hello\"", "{\"b\":{}}", "{\"t\":5}", "{\"t\":null}")) {
            assertThrows<FrameException> { FrameCodec.decode(jsonFrame(bad)) }
        }
    }
}

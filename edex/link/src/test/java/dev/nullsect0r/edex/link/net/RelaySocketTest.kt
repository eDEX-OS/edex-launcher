// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The relay socket's inbound queues are bounded (security review: a malicious relay mustn't exhaust memory). */
class RelaySocketTest {
    private class FakeWs : WebSocket {
        var cancelled = false
        override fun request() = Request.Builder().url("https://relay.invalid/").build()
        override fun queueSize() = 0L
        override fun send(text: String) = true
        override fun send(bytes: ByteString) = true
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled = true }
    }

    private val ws = FakeWs()
    private val s = RelayDialer.Socketish(ws)
    private fun peer(present: Boolean) = buildJsonObject { put("t", JsonPrimitive("peer")); put("present", JsonPrimitive(present)); put("epoch", JsonPrimitive(1)) }

    @Test fun binaryBeforePeerPresentIsDropped() {
        repeat(5000) { assertTrue(s.pushBytes(ByteArray(1000))) }
        assertTrue(s.bytes.isEmpty())
        assertFalse(ws.cancelled)
        s.pushControl(peer(true))
        assertTrue(s.pushBytes(byteArrayOf(1, 2, 3)))
        assertEquals(1, s.bytes.size)
    }

    @Test fun unreadBinaryOverTheLimitClosesTheSocket() {
        s.pushControl(peer(true))
        var ok = true
        var n = 0
        while (ok && n < 100_000) { ok = s.pushBytes(ByteArray(16 * 1024)); n++ }
        assertFalse(ok)
        assertTrue(ws.cancelled)
        assertNotNull(s.failed)
        assertTrue(n * 16L * 1024 <= RelayDialer.Socketish.BYTES_MAX_TOTAL + 16 * 1024)
        assertEquals(-1, s.input.read()) // readers wake up with end of stream
    }

    @Test fun oversizedMessageClosesTheSocket() {
        s.pushControl(peer(true))
        assertFalse(s.pushBytes(ByteArray(RelayDialer.Socketish.BYTES_MAX_MESSAGE + 1)))
        assertTrue(ws.cancelled)
    }

    @Test fun controlFloodClosesTheSocket() {
        var ok = true
        var n = 0
        while (ok && n < 10_000) { ok = s.pushControl(buildJsonObject { put("t", JsonPrimitive("noise")) }); n++ }
        assertFalse(ok)
        assertTrue(ws.cancelled)
        assertEquals(RelayDialer.Socketish.CONTROL_MAX + 1, n)
        // The end marker made room for itself: a waiting reader sees "closed".
        assertTrue(generateSequence { s.control.poll() }.any { it["t"]?.jsonPrimitive?.content == "closed" })
    }

    @Test fun readerConsumesAndFreesBudget() {
        s.pushControl(peer(true))
        val chunk = ByteArray(1024 * 1024 - 1)
        repeat(8) { assertTrue(s.pushBytes(chunk)) }
        val buf = ByteArray(chunk.size)
        var read = 0
        while (read < chunk.size) read += s.input.read(buf, read, chunk.size - read)
        assertTrue(s.pushBytes(chunk)) // room again after one message was read
    }
}

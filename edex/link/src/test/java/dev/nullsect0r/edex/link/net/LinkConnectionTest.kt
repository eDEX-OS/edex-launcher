// SPDX-License-Identifier: AGPL-3.0-or-later
// LinkConnection over in-memory pipes: framed send/read, the reader thread, and close semantics.
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.FrameCodec
import dev.nullsect0r.edex.link.proto.FrameException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LinkConnectionTest {
    /** Two connections joined back to back, like phone and laptop. */
    private class Pair {
        val aIn = PipedInputStream(1 shl 16); val bOut = PipedOutputStream(aIn)
        val bIn = PipedInputStream(1 shl 16); val aOut = PipedOutputStream(bIn)
        val closes = AtomicInteger()
        val a = LinkConnection("lan", aIn, aOut, Closeable { closes.incrementAndGet(); aIn.close(); aOut.close() })
        val b = LinkConnection("lan", bIn, bOut, Closeable { bIn.close(); bOut.close() })
    }

    @Test fun sendAndReadFrames() {
        val p = Pair()
        val env = Envelope("hello", b = buildJsonObject { put("name", JsonPrimitive("phone")) })
        p.a.send(env)
        p.a.sendBytes(FrameCodec.encodeBinary(buildJsonObject { put("x", JsonPrimitive(1)) }, byteArrayOf(1, 2, 3)))
        assertEquals(env, (p.b.readFrame() as Frame.Json).envelope)
        assertArrayEquals(byteArrayOf(1, 2, 3), (p.b.readFrame() as Frame.Binary).data)
    }

    @Test fun readerDeliversInOrderThenReportsCloseOnce() {
        val p = Pair()
        val got = CopyOnWriteArrayList<Long>()
        val closed = CountDownLatch(1)
        val closedCount = AtomicInteger()
        var error: Throwable? = null
        p.b.start({ _, f -> got += (f as Frame.Json).envelope.seq }, { _, e -> error = e; closedCount.incrementAndGet(); closed.countDown() })
        for (s in 1L..50) p.a.send(Envelope("m", s, null, JsonObject(emptyMap())))
        p.aOut.close() // laptop goes away
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals((1L..50).toList(), got.toList())
        assertTrue(p.b.isClosed)
        assertTrue("EOF ends the reader", error is java.io.IOException)
        Thread.sleep(50)
        assertEquals(1, closedCount.get())
    }

    @Test fun protocolViolationClosesTheLink() {
        val out = ByteArrayOutputStream()
        out.write(FrameCodec.encodeJson(Envelope("ok")))
        out.write(byteArrayOf(0, 0, 0, 2, 0x58, 0)) // unknown kind
        val c = LinkConnection("relay", ByteArrayInputStream(out.toByteArray()), ByteArrayOutputStream(), Closeable {})
        val closed = CountDownLatch(1)
        var error: Throwable? = null
        val seen = CopyOnWriteArrayList<String>()
        c.start({ _, f -> seen += (f as Frame.Json).envelope.t }, { _, e -> error = e; closed.countDown() })
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("ok"), seen.toList())
        assertTrue(error.toString(), error is FrameException)
        assertTrue(c.isClosed)
    }

    @Test fun closeIsIdempotentAndUpdatesLastReceived() {
        val p = Pair()
        val before = p.b.lastReceived
        Thread.sleep(5)
        p.b.send(Envelope("ping"))
        p.a.readFrame()
        assertTrue(p.a.lastReceived >= before)
        assertFalse(p.a.isClosed)
        p.a.close(); p.a.close()
        assertTrue(p.a.isClosed)
        assertEquals(1, p.closes.get())
    }

    @Test(expected = EOFException::class) fun readAfterPeerClosedIsEof() {
        val p = Pair()
        p.bOut.close()
        p.a.readFrame()
    }
}

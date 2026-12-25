// SPDX-License-Identifier: AGPL-3.0-or-later
// Runs an SSLEngine over any byte stream (relay WebSocket now, Bluetooth later) and exposes plaintext streams.
package dev.nullsect0r.edex.link.net

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

class EngineStream(private val engine: SSLEngine, private val rawIn: InputStream, private val rawOut: OutputStream) {
    private val session = engine.session
    private var netIn: ByteBuffer = ByteBuffer.allocate(session.packetBufferSize).apply { flip() }
    private var appIn: ByteBuffer = ByteBuffer.allocate(session.applicationBufferSize).apply { flip() }
    private val wrapLock = Any()
    private val readLock = Any()
    private val empty = ByteBuffer.allocate(0)

    fun handshake() {
        engine.beginHandshake()
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_WRAP -> wrap(empty)
                HandshakeStatus.NEED_UNWRAP -> synchronized(readLock) { unwrapOnce() }
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING -> break
                else -> break
            }
        }
        LinkTls.requireAlpn(engine.applicationProtocol)
    }

    private fun runTasks() { while (true) engine.delegatedTask?.run() ?: break }

    private fun wrap(src: ByteBuffer) = synchronized(wrapLock) {
        var out = ByteBuffer.allocate(session.packetBufferSize)
        do {
            val r = engine.wrap(src, out)
            when (r.status) {
                Status.BUFFER_OVERFLOW -> { out = ByteBuffer.allocate(out.capacity() * 2); continue }
                Status.CLOSED -> throw EOFException("TLS closed")
                else -> {}
            }
            if (out.position() > 0) { rawOut.write(out.array(), 0, out.position()); rawOut.flush(); out.clear() }
            if (r.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
        } while (src.hasRemaining())
    }

    /** Reads network bytes and unwraps one record into appIn. Caller holds readLock. */
    private fun unwrapOnce() {
        while (true) {
            if (!netIn.hasRemaining()) fill()
            appIn.compact()
            val r = try { engine.unwrap(netIn, appIn) } finally { appIn.flip() }
            when (r.status) {
                Status.BUFFER_UNDERFLOW -> {
                    if (netIn.limit() == netIn.capacity() && netIn.position() == 0) {
                        netIn = ByteBuffer.allocate(netIn.capacity() * 2).put(netIn).apply { flip() }
                    }
                    fill(); continue
                }
                Status.BUFFER_OVERFLOW -> {
                    appIn = ByteBuffer.allocate(appIn.capacity() * 2).put(appIn).apply { flip() }; continue
                }
                Status.CLOSED -> throw EOFException("TLS closed")
                Status.OK -> {}
            }
            when (r.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.NEED_WRAP -> wrap(empty) // key update / post-handshake replies
                else -> {}
            }
            return
        }
    }

    /** Appends raw bytes to netIn (keeping unread bytes). */
    private fun fill() {
        netIn.compact()
        if (!netIn.hasRemaining()) { netIn.flip(); netIn = ByteBuffer.allocate(netIn.capacity() * 2).put(netIn) }
        val n = rawIn.read(netIn.array(), netIn.arrayOffset() + netIn.position(), netIn.remaining())
        if (n < 0) { netIn.flip(); throw EOFException("link closed") }
        netIn.position(netIn.position() + n)
        netIn.flip()
    }

    val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1); val n = read(b, 0, 1)
            return if (n < 0) -1 else b[0].toInt() and 0xFF
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(readLock) {
            try {
                while (!appIn.hasRemaining()) unwrapOnce()
            } catch (e: EOFException) { return -1 }
            val n = minOf(len, appIn.remaining())
            appIn.get(b, off, n)
            n
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (engine.isOutboundDone) throw IOException("TLS closed")
            wrap(ByteBuffer.wrap(b, off, len))
        }
        override fun flush() = rawOut.flush()
    }

    fun close() {
        runCatching { engine.closeOutbound(); wrap(empty) }
        runCatching { rawIn.close() }
        runCatching { rawOut.close() }
    }
}

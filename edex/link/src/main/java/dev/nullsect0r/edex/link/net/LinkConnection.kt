// SPDX-License-Identifier: AGPL-3.0-or-later
// One authenticated byte stream to the laptop (any link): framed reads on a thread, serialised writes.
package dev.nullsect0r.edex.link.net

import android.util.Log
import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.FrameCodec
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

class LinkConnection(
    val link: String,
    input: InputStream,
    private val output: OutputStream,
    private val closer: Closeable,
    /** A TCP link's socket while its handshake timeout is still set (cleared once the hello arrived). */
    private val handshakeSocket: java.net.Socket? = null,
) {
    private val din = DataInputStream(BufferedInputStream(input))
    private val closed = AtomicBoolean(false)
    @Volatile var lastReceived = System.currentTimeMillis(); private set
    @Volatile var peerHello: kotlinx.serialization.json.JsonObject? = null

    fun readFrame(): Frame = FrameCodec.read(din).also { lastReceived = System.currentTimeMillis() }

    fun send(envelope: Envelope) = sendBytes(FrameCodec.encodeJson(envelope))

    fun sendBytes(bytes: ByteArray) = synchronized(output) {
        output.write(bytes); output.flush()
    }

    /** The hello arrived: from now on a quiet link is fine (keepalive decides), so reads block again. */
    fun handshakeDone() { handshakeSocket?.let { runCatching { it.soTimeout = 0 } } }

    /** Starts the reader thread; [onClosed] runs once when the link ends. */
    fun start(onFrame: (LinkConnection, Frame) -> Unit, onClosed: (LinkConnection, Throwable?) -> Unit) {
        Thread({
            var err: Throwable? = null
            try {
                while (!closed.get()) onFrame(this, readFrame())
            } catch (e: Throwable) { err = e }
            close()
            onClosed(this, err)
        }, "edex-link-$link").apply { isDaemon = true }.start()
    }

    val isClosed get() = closed.get()

    fun close() {
        if (closed.compareAndSet(false, true)) runCatching { closer.close() }.onFailure { Log.d("EdexLink", "close $link", it) }
    }
}

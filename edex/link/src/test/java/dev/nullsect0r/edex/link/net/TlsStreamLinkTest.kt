// SPDX-License-Identifier: AGPL-3.0-or-later
// The Bluetooth (and relay) link's byte path without a radio: LinkConnection over EngineStream (client SSLEngine)
// against a TLS 1.3 server speaking ALPN edexlink/1, on a localhost socket pair standing in for the RFCOMM
// socket. Framing, backpressure with a slow reader, concurrent writers, close in either direction, and handshakes
// that fail or stall.
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.FrameCodec
import dev.nullsect0r.edex.link.proto.Link
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.random.Random

class TlsStreamLinkTest {
    companion object {
        private lateinit var dir: File
        private lateinit var serverCtx: SSLContext
        private lateinit var clientCtx: SSLContext

        /** A throwaway EC P-256 laptop certificate (as the daemon uses), made with the JDK's keytool. */
        @BeforeClass @JvmStatic fun keys() {
            dir = kotlin.io.path.createTempDirectory("edex-tls").toFile()
            val ks = File(dir, "laptop.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val p = ProcessBuilder(keytool, "-genkeypair", "-alias", "laptop", "-keyalg", "EC", "-groupname", "secp256r1",
                "-sigalg", "SHA256withECDSA", "-dname", "CN=eDEX Link laptop", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", ks.path, "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start()
            p.inputStream.readBytes()
            check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "keytool failed" }
            val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "changeit".toCharArray()) } }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "changeit".toCharArray()) }
            serverCtx = SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, null, null) }
            // The phone pins the laptop's fingerprint (LinkTls); here any server cert will do.
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            clientCtx = SSLContext.getInstance("TLSv1.3").apply { init(null, arrayOf(trustAll), null) }
        }

        @AfterClass @JvmStatic fun cleanup() { dir.deleteRecursively() }
    }

    /** A raw socket pair: [phone] is what BtLink gets from BluetoothSocket, [laptopRaw] the other end. */
    private class SocketPair : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val phone = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        val laptopRaw: Socket = server.accept()
        init { server.close() }
        override fun close() { runCatching { phone.close() }; runCatching { laptopRaw.close() } }
    }

    private fun laptopTls(raw: Socket, alpn: String? = Link.ALPN): SSLSocket =
        (serverCtx.socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket).apply {
            useClientMode = false
            sslParameters = sslParameters.apply {
                protocols = arrayOf("TLSv1.3")
                applicationProtocols = if (alpn != null) arrayOf(alpn) else arrayOf()
            }
        }

    private fun phoneEngine() = clientCtx.createSSLEngine().apply {
        useClientMode = true
        sslParameters = sslParameters.apply { protocols = arrayOf("TLSv1.3"); applicationProtocols = arrayOf(Link.ALPN) }
    }

    /** What BtLink.dial does after the socket connected: EngineStream, handshake, LinkConnection("bt"). */
    private class Connected(val pair: SocketPair, val es: EngineStream, val conn: LinkConnection, val laptop: SSLSocket, val engineAlpn: String?) {
        val laptopIn = DataInputStream(BufferedInputStream(laptop.inputStream))
    }

    private fun connect(): Connected {
        val pair = SocketPair()
        val laptop = laptopTls(pair.laptopRaw)
        val serverDone = Thread { laptop.startHandshake() }.apply { start() }
        val engine = phoneEngine()
        val es = EngineStream(engine, pair.phone.getInputStream(), pair.phone.getOutputStream())
        es.handshake()
        serverDone.join(10_000)
        val conn = LinkConnection("bt", es.input, es.output, Closeable { es.close(); runCatching { pair.phone.close() } })
        return Connected(pair, es, conn, laptop, engine.applicationProtocol)
    }

    @Test(timeout = 30_000) fun handshakeAgreesOnEdexlinkAlpn() {
        val c = connect()
        assertEquals(Link.ALPN, c.engineAlpn)
        LinkTls.requireAlpn(c.engineAlpn, sdk = 34)
        assertEquals(Link.ALPN, c.laptop.applicationProtocol)
        assertEquals("TLSv1.3", c.laptop.session.protocol)
        c.conn.close(); c.pair.close()
    }

    @Test(timeout = 30_000) fun serverWithoutTheAlpnIsRejected() {
        val pair = SocketPair()
        val laptop = laptopTls(pair.laptopRaw, alpn = null)
        Thread { runCatching { laptop.startHandshake() } }.start()
        val engine = phoneEngine()
        val es = EngineStream(engine, pair.phone.getInputStream(), pair.phone.getOutputStream())
        // The JVM stubs report SDK 0 (no ALPN check in handshake()), so check what the phone would on Android 10+.
        runCatching { es.handshake() }
        val r = runCatching { LinkTls.requireAlpn(engine.applicationProtocol, sdk = 34) }
        assertTrue(r.exceptionOrNull() is javax.net.ssl.SSLHandshakeException)
        pair.close()
    }

    @Test(timeout = 30_000) fun framesBothWays() {
        val c = connect()
        c.conn.send(Envelope("hello", b = buildJsonObject { put("name", JsonPrimitive("phone")) }))
        assertEquals("hello", (FrameCodec.read(c.laptopIn) as Frame.Json).envelope.t)
        c.laptop.outputStream.apply { write(FrameCodec.encodeJson(Envelope("clip.set", 1, 0, buildJsonObject { put("text", JsonPrimitive("hi")) }))); flush() }
        val f = c.conn.readFrame() as Frame.Json
        assertEquals("clip.set", f.envelope.t)
        assertEquals(1L, f.envelope.seq)
        c.conn.close(); c.pair.close()
    }

    @Test(timeout = 60_000) fun everyBtChunkArrivesIntactInOrder() {
        // More than any socket buffer holds: the phone's writes block until the laptop reads (backpressure),
        // whatever the buffer sizes are. A reader failure closes the socket so the writer can't hang on it.
        val c = connect()
        val file = Random(1).nextBytes(2 * 1024 * 1024 + 77)
        val chunk = BulkPlanner.chunkBytes("bt")
        val got = java.io.ByteArrayOutputStream()
        val readerError = AtomicReference<Throwable?>()
        val reader = Thread {
            try {
                while (got.size() < file.size) {
                    val f = FrameCodec.read(c.laptopIn) as Frame.Binary
                    assertEquals(got.size().toLong(), f.header["offset"]!!.jsonPrimitive.long)
                    got.write(f.data)
                }
            } catch (e: Throwable) { readerError.set(e); c.pair.close() }
        }.apply { isDaemon = true; start() }
        val writeError = runCatching {
            var off = 0
            while (off < file.size) {
                val n = minOf(chunk, file.size - off)
                c.conn.sendBytes(FrameCodec.encodeBinary(buildJsonObject { put("offset", JsonPrimitive(off)) }, file.copyOfRange(off, off + n)))
                off += n
            }
        }.exceptionOrNull()
        reader.join()
        readerError.get()?.let { throw AssertionError("laptop side failed", it) }
        writeError?.let { throw AssertionError("phone side failed", it) }
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file), MessageDigest.getInstance("SHA-256").digest(got.toByteArray()))
        c.conn.close(); c.pair.close()
    }

    @Test(timeout = 30_000) fun largestFramesPassTheTlsRecordSplit() {
        val c = connect()
        val data = Random(2).nextBytes(Link.MAX_BINARY - 200)
        val t = Thread { c.conn.sendBytes(FrameCodec.encodeBinary(buildJsonObject { put("x", JsonPrimitive(1)) }, data)) }.apply { start() }
        assertArrayEquals(data, (FrameCodec.read(c.laptopIn) as Frame.Binary).data)
        t.join()
        c.conn.close(); c.pair.close()
    }

    @Test(timeout = 30_000) fun concurrentWritersNeverInterleaveFrames() {
        val c = connect()
        val threads = (0 until 4).map { w ->
            Thread { for (i in 0 until 50) c.conn.send(Envelope("m", w * 1000L + i + 1)) }
        }
        threads.forEach { it.start() }
        val seqs = (0 until 200).map { (FrameCodec.read(c.laptopIn) as Frame.Json).envelope.seq }
        threads.forEach { it.join() }
        for (w in 0 until 4) assertEquals((0 until 50).map { w * 1000L + it + 1 }, seqs.filter { it / 1000 == w.toLong() })
        c.conn.close(); c.pair.close()
    }

    @Test(timeout = 30_000) fun laptopClosingEndsTheReaderOnce() {
        val c = connect()
        val closed = CountDownLatch(1); val count = AtomicInteger()
        val got = CopyOnWriteArrayList<String>()
        c.conn.start({ _, f -> got += (f as Frame.Json).envelope.t }, { _, _ -> count.incrementAndGet(); closed.countDown() })
        c.laptop.outputStream.apply { write(FrameCodec.encodeJson(Envelope("ping"))); flush() }
        c.laptop.close() // close_notify, then the socket goes
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("ping"), got.toList())
        assertTrue(c.conn.isClosed)
        assertEquals(1, count.get())
        c.pair.close()
    }

    @Test(timeout = 30_000) fun rawLinkDroppingEndsTheReader() {
        // RFCOMM out of range: no close_notify, the socket just dies.
        val c = connect()
        val closed = CountDownLatch(1)
        val err = AtomicReference<Throwable?>()
        c.conn.start({ _, _ -> }, { _, e -> err.set(e); closed.countDown() })
        c.pair.laptopRaw.close()
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        assertTrue(c.conn.isClosed)
        c.pair.close()
    }

    @Test(timeout = 30_000) fun phoneClosingUnblocksItsReaderAndTellsTheLaptop() {
        val c = connect()
        val closed = CountDownLatch(1)
        c.conn.start({ _, _ -> }, { _, _ -> closed.countDown() })
        c.conn.close()
        assertTrue("reader thread should end on close", closed.await(10, TimeUnit.SECONDS))
        assertEquals(-1, c.laptop.inputStream.read()) // close_notify / EOF on the laptop's side
        c.conn.close() // idempotent
        c.pair.close()
    }

    @Test(timeout = 30_000) fun sendAfterCloseFails() {
        val c = connect()
        c.conn.close()
        assertTrue(runCatching { c.conn.send(Envelope("x")) }.isFailure)
        c.pair.close()
    }

    @Test(timeout = 30_000) fun nonTlsPeerFailsTheHandshake() {
        val pair = SocketPair()
        Thread {
            runCatching { pair.laptopRaw.getInputStream().read(ByteArray(512)); pair.laptopRaw.getOutputStream().apply { write("SSH-2.0-not-tls\r\n".toByteArray()); flush() } }
        }.start()
        val es = EngineStream(phoneEngine(), pair.phone.getInputStream(), pair.phone.getOutputStream())
        try { es.handshake(); fail("handshake should fail") } catch (e: Exception) { /* SSLException or EOF */ }
        pair.close()
    }

    @Test(timeout = 30_000) fun peerClosingDuringTheHandshakeFails() {
        val pair = SocketPair()
        Thread { runCatching { pair.laptopRaw.getInputStream().read(ByteArray(512)); pair.laptopRaw.close() } }.start()
        val es = EngineStream(phoneEngine(), pair.phone.getInputStream(), pair.phone.getOutputStream())
        try { es.handshake(); fail("handshake should fail") } catch (e: Exception) {}
        pair.close()
    }

    @Test(timeout = 30_000) fun silentPeerHandshakeIsBoundedByTheBluetoothWatchdog() {
        // EngineStream itself has no timeout: a peer that accepts the connection but never answers the
        // ClientHello would block handshake() forever. The Bluetooth dial guards it (BtLink.guardedHandshake),
        // closing the socket after the deadline.
        val pair = SocketPair()
        val es = EngineStream(phoneEngine(), pair.phone.getInputStream(), pair.phone.getOutputStream())
        val start = System.nanoTime()
        try { guardedHandshake(es, 500) { pair.phone.close() }; fail("handshake should time out") }
        catch (e: java.io.IOException) { assertTrue(e.message!!, e.message!!.contains("timed out")) }
        assertTrue((System.nanoTime() - start) / 1_000_000 in 400..5_000)
        assertTrue(pair.phone.isClosed)
        pair.close()
    }
}

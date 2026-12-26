// SPDX-License-Identifier: AGPL-3.0-or-later
// Opening links (PROTOCOL §6): TCP for LAN / tailnet / Wi-Fi Direct, WebSocket for the relay.
package dev.nullsect0r.edex.link.net

import android.util.Log
import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Link
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object TcpDialer {
    const val HANDSHAKE_MS = 10_000

    /** Connects and runs TLS (pinned). [link] is "lan", "tailnet" or "p2p". */
    /** [network]: bind to this network (LAN dials go straight over Wi-Fi even when a VPN would route them). */
    /**
     * [handshakeMs]: the TLS handshake and the laptop's hello must arrive within this (a peer that accepts TCP
     * but never answers would otherwise block the caller forever); LinkSession.attach clears it after the hello.
     */
    fun dial(tls: LinkTls, link: String, host: String, port: Int, timeoutMs: Int = 4000, network: android.net.Network? = null,
             handshakeMs: Int = HANDSHAKE_MS): LinkConnection =
        open(link, host, port, timeoutMs, handshakeMs, { s -> network?.let { n -> runCatching { n.bindSocket(s) } } }) {
            tls.overSocket(it, host, port)
        }

    /** The socket part of [dial], with the TLS layer as [wrap] (tests wrap without TLS). */
    internal fun open(link: String, host: String, port: Int, timeoutMs: Int, handshakeMs: Int,
                      bind: (Socket) -> Unit = {}, wrap: (Socket) -> Socket): LinkConnection {
        val plain = Socket()
        try {
            bind(plain)
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.tcpNoDelay = true
            plain.soTimeout = handshakeMs
            val s = wrap(plain)
            return LinkConnection(link, s.inputStream, s.outputStream, s, handshakeSocket = plain)
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw e
        }
    }
}

/**
 * The relay (§10): a WebSocket whose text messages are control JSON and binary messages the inner TLS
 * stream. [connect] authenticates, joins the pair (or a pairing rendezvous), waits for the peer and returns
 * a TLS link over the forwarded bytes.
 */
class RelayDialer(private val identity: DeviceIdentity) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        // WebSocket pings at RelayPolicy.WS_PING_S (60 s, under the proxy's 90 s idle cut); RelayPolicy.WS_PING_ENABLED
        // switches them off later. Only a held relay link lives long enough to ping: register / a look last seconds.
        .pingInterval(RelayPolicy.wsPingS(), TimeUnit.SECONDS)
        .build()

    /**
     * The WebSocket as streams. Both inbound queues are bounded (a malicious relay mustn't be able to fill the
     * launcher's memory): on overflow the socket is dropped. Binary messages before the
     * relay reported the peer present are discarded, nobody reads them yet.
     */
    internal class Socketish(
        val ws: WebSocket,
        /** Outbound bytes OkHttp may hold before a write waits (see [output]). */
        private val sendHighWater: Long = SEND_HIGH_WATER,
        private val sendStallMs: Long = SEND_STALL_MS,
    ) : Closeable {
        val control = LinkedBlockingQueue<JsonObject>(CONTROL_MAX)
        val bytes = LinkedBlockingQueue<ByteArray>(BYTES_MAX_MESSAGES)
        private val queuedBytes = java.util.concurrent.atomic.AtomicLong(0)
        /** Set from the listener, in order with the binary messages (the relay's `peer` message). */
        @Volatile var peerPresent = false
        @Volatile var failed: Throwable? = null
        /** The socket ended (closed, failed or flooded). */
        @Volatile var isEnded = false; private set

        /** A text message from the relay; false if it overflowed (the socket is then closed). */
        fun pushControl(m: JsonObject): Boolean {
            if (m["t"]?.jsonPrimitive?.content == "peer") peerPresent = m["present"]?.jsonPrimitive?.content == "true"
            if (control.offer(m)) return true
            flood("control"); return false
        }

        /** A binary message from the relay; dropped before the peer is present, closes on overflow. */
        fun pushBytes(b: ByteArray): Boolean {
            if (!peerPresent || b.isEmpty()) return true
            if (b.size > BYTES_MAX_MESSAGE || queuedBytes.get() + b.size > BYTES_MAX_TOTAL || !bytes.offer(b)) { flood("data"); return false }
            queuedBytes.addAndGet(b.size.toLong())
            return true
        }

        /** The socket ended: wake both readers (room is made for the end markers). */
        fun ended() {
            isEnded = true
            if (!bytes.offer(END)) { bytes.clear(); queuedBytes.set(0); bytes.offer(END) }
            val closed = buildJsonObject { put("t", JsonPrimitive("closed")) }
            if (!control.offer(closed)) { control.clear(); control.offer(closed) }
        }

        /** The relay sent more than any honest relay would: drop the socket. */
        fun flood(what: String) {
            runCatching { Log.w("EdexLink", "relay: inbound $what over the limit, closing") }
            failed = IOException("relay flooded ($what)")
            ws.cancel()
            bytes.clear(); queuedBytes.set(0) // the connection is dead: free the memory now
            ended()
        }

        val input = object : InputStream() {
            private var cur: ByteArray = ByteArray(0); private var pos = 0
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (pos >= cur.size) {
                    val next = bytes.take()
                    if (next.isEmpty()) { bytes.offer(END); return -1 } // end marker (left for later reads)
                    queuedBytes.addAndGet(-next.size.toLong())
                    cur = next; pos = 0
                }
                val n = minOf(len, cur.size - pos)
                System.arraycopy(cur, pos, b, off, n); pos += n
                return n
            }
        }
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            /**
             * Blocks while OkHttp already holds [sendHighWater] bytes, like a TCP socket with a full send buffer.
             * WebSocket.send never blocks: without this a file pump queues up to OkHttp's 16 MiB limit in a second,
             * every control frame (pong, ack, link.p2p.result) then waits behind it for a minute on a slow relay,
             * and the next send over the limit makes OkHttp close the socket (the relay link drops mid-transfer).
             */
            override fun write(b: ByteArray, off: Int, len: Int) {
                val deadline = System.nanoTime() + sendStallMs * 1_000_000
                while (ws.queueSize() > 0 && ws.queueSize() + len > sendHighWater) {
                    if (isEnded) throw IOException("relay closed")
                    if (System.nanoTime() > deadline) throw IOException("relay stalled")
                    Thread.sleep(SEND_POLL_MS)
                }
                if (!ws.send(b.toByteString(off, len))) throw IOException("relay closed")
            }
        }
        override fun close() { ws.close(1000, null); ended() }

        companion object {
            val END = ByteArray(0)
            const val CONTROL_MAX = 64
            const val CONTROL_MAX_CHARS = 64 * 1024
            const val BYTES_MAX_MESSAGES = 1024
            /** One relay message carries TLS records (≤ ~16 KiB each); anything near a frame's 1 MiB is abuse. */
            const val BYTES_MAX_MESSAGE = 1_100_000
            const val BYTES_MAX_TOTAL = 8L * 1024 * 1024
            /** Outbound backlog a write may leave in OkHttp's queue (≈ 2–4 s at relay speeds). */
            const val SEND_HIGH_WATER = 1L * 1024 * 1024
            /** A backlog that doesn't drain for this long: the relay is gone (the link is closed, then redialled). */
            const val SEND_STALL_MS = 30_000L
            const val SEND_POLL_MS = 10L
        }
    }

    private fun open(url: String): Socketish {
        lateinit var s: Socketish
        val ready = LinkedBlockingQueue<Boolean>()
        val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ready.offer(true) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > Socketish.CONTROL_MAX_CHARS) { s.flood("control size"); return }
                runCatching { Link.json.parseToJsonElement(text).jsonObject }.getOrNull()?.let { s.pushControl(it) }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size > Socketish.BYTES_MAX_MESSAGE) { s.flood("data size"); return }
                s.pushBytes(bytes.toByteArray())
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                runCatching { Log.d("EdexLink", "relay socket failed: $t") }
                if (s.failed == null) s.failed = t
                ready.offer(false); s.ended()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { Log.d("EdexLink", "relay socket closed: $code $reason") }
                s.ended()
            }
        })
        s = Socketish(ws)
        if (ready.poll(15, TimeUnit.SECONDS) != true) { s.close(); throw IOException("relay unreachable: ${s.failed?.message}") }
        return s
    }

    private fun Socketish.sendJson(o: JsonObject) { if (!ws.send(o.toString())) throw IOException("relay closed") }

    private fun Socketish.await(type: String, timeoutS: Long = 15): JsonObject {
        val deadline = System.currentTimeMillis() + timeoutS * 1000
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw TimeoutException("relay: no $type")
            val m = control.poll(left, TimeUnit.MILLISECONDS) ?: continue
            when (m["t"]?.jsonPrimitive?.content) {
                type -> return m
                "error" -> throw IOException("relay error: " + m["code"]?.jsonPrimitive?.content)
                "closed" -> throw IOException("relay closed")
            }
        }
    }

    private fun Socketish.authenticate() {
        val nonce = Crypto.unb64(await("challenge")["nonce"]!!.jsonPrimitive.content)
        val sig = identity.sign("edexlink-relay-v1".toByteArray() + nonce)
        sendJson(buildJsonObject {
            put("t", JsonPrimitive("auth"))
            put("cert", JsonPrimitive(Crypto.b64(identity.certificate.encoded)))
            put("sig", JsonPrimitive(Crypto.b64(sig)))
        })
        await("ok")
    }

    /**
     * Waits until the relay reports the peer present, then runs TLS over the forwarded bytes (§10.3, and
     * §10.4 as clarified in v1.1). Each epoch carries exactly one TLS connection: when the relay announces
     * the peer left or a new epoch, this link closes and the manager dials a fresh one (new TLS).
     */
    private fun Socketish.tlsWhenPresent(tls: LinkTls, waitS: Long, giveUpIfAbsent: Boolean = false): LinkConnection {
        val deadline = System.currentTimeMillis() + waitS * 1000
        var epoch: Long?
        while (true) {
            val p = await("peer", ((deadline - System.currentTimeMillis()) / 1000).coerceAtLeast(1))
            if (p["present"]?.jsonPrimitive?.content == "true") { epoch = p["epoch"]?.jsonPrimitive?.content?.toLongOrNull(); break }
            if (giveUpIfAbsent) throw IOException("relay: laptop absent")
        }
        val es = EngineStream(tls.engine(), input, output)
        es.handshake()
        val conn = LinkConnection("relay", es.input, es.output, Closeable { es.close(); close() })
        Thread({
            // Wakes on a control message; the timeout only notices a link closed from the other side.
            while (!conn.isClosed) {
                val m = control.poll(30, TimeUnit.SECONDS) ?: continue
                val t = m["t"]?.jsonPrimitive?.content
                if (t == "error") Log.d("EdexLink", "relay: $m")
                val left = t == "peer" && (m["present"]?.jsonPrimitive?.content != "true" ||
                    m["epoch"]?.jsonPrimitive?.content?.toLongOrNull() != epoch)
                if (left || t == "closed" || (t == "error" && m["code"]?.jsonPrimitive?.content != "limit")) {
                    Log.d("EdexLink", "relay epoch ended: $m"); conn.close(); break
                }
            }
        }, "edex-link-relay-ctl").apply { isDaemon = true }.start()
        return conn
    }

    /**
     * Registers the pair (§10.2). Returns true once the relay reports it active (both sides registered);
     * re-sends the registration for up to [waitS] seconds while the laptop's side is still missing.
     */
    fun register(url: String, pairId: String, peerFp: String, waitS: Long = 30): Boolean {
        val s = open(url)
        try {
            s.authenticate()
            val deadline = System.currentTimeMillis() + waitS * 1000
            while (true) {
                s.sendJson(buildJsonObject { put("t", JsonPrimitive("register")); put("pair_id", JsonPrimitive(pairId)); put("peer_fp", JsonPrimitive(peerFp)) })
                val r = s.await("registered")
                if (r["active"]?.jsonPrimitive?.content == "true") return true
                if (System.currentTimeMillis() > deadline) return false
                Thread.sleep(3000)
            }
        } finally { s.close() }
    }

    fun unregister(url: String, pairId: String) {
        val s = open(url)
        try {
            s.authenticate()
            s.sendJson(buildJsonObject { put("t", JsonPrimitive("unregister")); put("pair_id", JsonPrimitive(pairId)) })
            runCatching { s.await("registered", 5) }
        } finally { s.close() }
    }

    /** A session link through the relay (§10.3). Waits up to [waitS] for the laptop. */
    /** [giveUpIfAbsent]: throw as soon as the relay reports the laptop absent instead of waiting [waitS]. */
    fun connect(url: String, tls: LinkTls, pairId: String, waitS: Long, giveUpIfAbsent: Boolean = false): LinkConnection {
        val s = open(url)
        try {
            s.authenticate()
            s.sendJson(buildJsonObject { put("t", JsonPrimitive("join")); put("pair_id", JsonPrimitive(pairId)) })
            return s.tlsWhenPresent(tls, waitS, giveUpIfAbsent)
        } catch (e: Exception) { s.close(); throw e }
    }

    /** The pairing rendezvous (§10.4): no auth, joins the code's rendezvous id. */
    fun rendezvous(url: String, tls: LinkTls, code: String, waitS: Long): LinkConnection {
        val s = open(url)
        try {
            s.sendJson(buildJsonObject { put("t", JsonPrimitive("rendezvous")); put("id", JsonPrimitive(Crypto.rendezvousId(code))) })
            return s.tlsWhenPresent(tls, waitS)
        } catch (e: Exception) { s.close(); Log.d("EdexLink", "rendezvous", e); throw e }
    }
}

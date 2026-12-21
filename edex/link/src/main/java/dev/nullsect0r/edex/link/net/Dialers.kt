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
    /** Connects and runs TLS (pinned). [link] is "lan", "tailnet" or "p2p". */
    /** [network]: bind to this network (LAN dials go straight over Wi-Fi even when a VPN would route them). */
    fun dial(tls: LinkTls, link: String, host: String, port: Int, timeoutMs: Int = 4000, network: android.net.Network? = null): LinkConnection {
        val plain = Socket()
        try {
            network?.let { n -> runCatching { n.bindSocket(plain) } }
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.tcpNoDelay = true
            plain.soTimeout = 0
            val s = tls.overSocket(plain, host, port)
            return LinkConnection(link, s.inputStream, s.outputStream, s)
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
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private class Socketish(val ws: WebSocket) : Closeable {
        val control = LinkedBlockingQueue<JsonObject>()
        val bytes = LinkedBlockingQueue<ByteArray>()
        @Volatile var failed: Throwable? = null
        val input = object : InputStream() {
            private var cur: ByteArray = ByteArray(0); private var pos = 0
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (pos >= cur.size) {
                    val next = bytes.take()
                    if (next.isEmpty()) return -1 // end marker
                    cur = next; pos = 0
                }
                val n = minOf(len, cur.size - pos)
                System.arraycopy(cur, pos, b, off, n); pos += n
                return n
            }
        }
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (!ws.send(b.toByteString(off, len))) throw IOException("relay closed")
            }
        }
        override fun close() { ws.close(1000, null); bytes.offer(ByteArray(0)) }
    }

    private fun open(url: String): Socketish {
        lateinit var s: Socketish
        val ready = LinkedBlockingQueue<Boolean>()
        val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ready.offer(true) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { Link.json.parseToJsonElement(text).jsonObject }.getOrNull()?.let { s.control.offer(it) }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { s.bytes.offer(bytes.toByteArray()) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                s.failed = t; ready.offer(false); s.bytes.offer(ByteArray(0)); s.control.offer(buildJsonObject { put("t", JsonPrimitive("closed")) })
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                s.bytes.offer(ByteArray(0)); s.control.offer(buildJsonObject { put("t", JsonPrimitive("closed")) })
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
    private fun Socketish.tlsWhenPresent(tls: LinkTls, waitS: Long): LinkConnection {
        val deadline = System.currentTimeMillis() + waitS * 1000
        var epoch: Long?
        while (true) {
            val p = await("peer", ((deadline - System.currentTimeMillis()) / 1000).coerceAtLeast(1))
            if (p["present"]?.jsonPrimitive?.content == "true") { epoch = p["epoch"]?.jsonPrimitive?.content?.toLongOrNull(); break }
        }
        val es = EngineStream(tls.engine(), input, output)
        es.handshake()
        val conn = LinkConnection("relay", es.input, es.output, Closeable { es.close(); close() })
        Thread({
            while (!conn.isClosed) {
                val m = control.poll(1, TimeUnit.SECONDS) ?: continue
                val t = m["t"]?.jsonPrimitive?.content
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
    fun connect(url: String, tls: LinkTls, pairId: String, waitS: Long): LinkConnection {
        val s = open(url)
        try {
            s.authenticate()
            s.sendJson(buildJsonObject { put("t", JsonPrimitive("join")); put("pair_id", JsonPrimitive(pairId)) })
            return s.tlsWhenPresent(tls, waitS)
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

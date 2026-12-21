// SPDX-License-Identifier: AGPL-3.0-or-later
// The transport-independent session (PROTOCOL §5): hello, resume/reset, seq + ack, outbox replay, the active
// link chosen by the laptop (link.use), keepalive.
package dev.nullsect0r.edex.link.net

import android.util.Log
import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.Link
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class LinkSession(
    private val store: LinkStore,
    private val identity: DeviceIdentity,
    private val phoneName: String,
    private val appVersion: String,
    /** Feature messages (reliable, in order, once) go to the features layer. */
    private val onMessage: (Envelope) -> Unit,
    private val onUnpaired: () -> Unit,
    private val onLinksChanged: () -> Unit,
    /** Control messages the manager handles (link.p2p.offer). */
    private val onControl: (LinkConnection, Envelope) -> Unit = { _, _ -> },
    /** File chunks (binary frames, unsequenced, any link). */
    private val onBinary: (JsonObject, ByteArray, String) -> Unit = { _, _, _ -> },
    /** Features this phone offers in hello. */
    private val features: () -> List<String> = { Link.PHONE_FEATURES },
    /** Called after a session.reset (features re-send their state). */
    private val onReset: () -> Unit = {},
) {
    private val links = ConcurrentHashMap<String, LinkConnection>()
    @Volatile var active: LinkConnection? = null; private set
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "edex-link-timer").apply { isDaemon = true } }
    /** All socket writes happen here, in order, never on the caller's (possibly main) thread. */
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "edex-link-writer").apply { isDaemon = true } }

    private fun write(conn: LinkConnection, env: Envelope) {
        writer.execute { runCatching { conn.send(env) }.onFailure { conn.close() } }
    }
    private var ackTask: ScheduledFuture<*>? = null
    private val lock = Any()
    @Volatile var keepaliveS = 25L

    val linkTypes: List<String> get() = links.keys.toList()

    private fun hello(link: String): Envelope {
        val st = store.state()!!
        return Envelope("hello", b = buildJsonObject {
            put("proto", JsonPrimitive(Link.PROTO)); put("min_proto", JsonPrimitive(Link.MIN_PROTO))
            put("device_id", JsonPrimitive(identity.deviceId)); put("name", JsonPrimitive(phoneName))
            put("kind", JsonPrimitive("phone")); put("app", JsonPrimitive(appVersion)); put("link", JsonPrimitive(link))
            put("session", JsonPrimitive(st.session)); put("last_rx", JsonPrimitive(st.lastRx))
            put("features", JsonArray(features().map { JsonPrimitive(it) }))
        })
    }

    /**
     * Adds a freshly authenticated link: exchanges hello (both directions, first frame) and starts reading.
     * Throws if the laptop's hello is missing or incompatible.
     */
    fun attach(conn: LinkConnection) {
        conn.send(hello(conn.link))
        val first = conn.readFrame()
        val h = (first as? Frame.Json)?.envelope?.takeIf { it.t == "hello" } ?: run { conn.close(); error("no hello") }
        val proto = minOf(Link.PROTO.toLong(), h.b["proto"]?.jsonPrimitive?.longOrNull ?: 1)
        val peerMin = h.b["min_proto"]?.jsonPrimitive?.longOrNull ?: 1
        if (proto < Link.MIN_PROTO || proto < peerMin) {
            conn.send(Envelope("error", b = buildJsonObject { put("code", JsonPrimitive("proto")); put("message", JsonPrimitive("unsupported version")) }))
            conn.close(); error("protocol version")
        }
        conn.peerHello = h.b
        links.put(conn.link, conn)?.takeIf { it !== conn }?.close()
        if (active == null || active?.isClosed == true) active = conn
        conn.start(::onFrame, ::onClosed)
        // Resume: same session id → replay what the laptop hasn't seen. Different → wait for session.reset.
        val st = store.state()!!
        if (h.b["session"]?.jsonPrimitive?.content == st.session) {
            val peerLastRx = h.b["last_rx"]?.jsonPrimitive?.longOrNull ?: 0
            store.acked(peerLastRx)
            replay(peerLastRx)
        }
        sendControl("link.policy", buildJsonObject { put("keepalive_s", JsonPrimitive(keepaliveS)); put("bulk_max_bt_bytes", JsonPrimitive(26214400)) }, conn)
        onLinksChanged()
    }

    private fun replay(after: Long) {
        val conn = active ?: return
        for (o in store.outbox(after)) write(conn, Envelope(o.type, o.seq, store.state()?.lastRx, Link.json.parseToJsonElement(o.body).jsonObject))
    }

    private fun onClosed(conn: LinkConnection, err: Throwable?) {
        Log.d("EdexLink", "link ${conn.link} closed: ${err?.message}")
        links.remove(conn.link, conn)
        if (active === conn) active = links.values.firstOrNull { !it.isClosed }
        onLinksChanged()
    }

    private fun onFrame(conn: LinkConnection, frame: Frame) {
        if (frame is Frame.Binary) { runCatching { onBinary(frame.header, frame.data, conn.link) }; return }
        val env = (frame as? Frame.Json)?.envelope ?: return
        env.ack?.let { store.acked(it) }
        if (env.reliable) {
            val st = store.state() ?: return
            when {
                env.seq == st.lastRx + 1 -> {
                    store.setLastRx(env.seq)
                    scheduleAck()
                    handleReliable(env)
                }
                env.seq <= st.lastRx -> scheduleAck() // duplicate: just re-acknowledge
                else -> {} // gap: the laptop replays
            }
            return
        }
        when (env.t) {
            "ping" -> sendControl("pong", env.b, conn)
            "session.reset" -> env.b["session"]?.jsonPrimitive?.content?.let { store.resetSession(it); onReset() }
            "link.use" -> env.b["link"]?.jsonPrimitive?.content?.let { l ->
                links[l]?.takeIf { !it.isClosed }?.let { new ->
                    val old = active
                    active = new
                    if (old !== new) replay(0) // resend what's still unacked on the new link (the laptop dedupes by seq)
                    onLinksChanged()
                    // Make-before-break: the previous active link stays as standby unless it's the relay.
                    if (old != null && old !== new && old.link == "relay") old.close()
                }
            }
            "link.candidates" -> { mergeCandidates(env.b); onLinksChanged() }
            "link.p2p.offer" -> onControl(conn, env)
            "error" -> Log.w("EdexLink", "peer error: ${env.b}")
            else -> {} // pong, ack, link.p2p.*: nothing to do yet
        }
    }

    /** Keeps a BT address learned from the QR code when the laptop's candidates don't carry one. */
    private fun mergeCandidates(b: JsonObject) {
        val old = store.peer.value?.candidates?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val merged = if (b["bt"] == null && old?.get("bt") != null) JsonObject(b + ("bt" to old["bt"]!!)) else b
        store.setCandidates(merged.toString())
    }

    private fun handleReliable(env: Envelope) {
        if (env.t == "pair.revoke") { onUnpaired(); return }
        runCatching { onMessage(env) }.onFailure { Log.w("EdexLink", "handler ${env.t}", it) }
    }

    private fun scheduleAck() {
        synchronized(lock) {
            if (ackTask?.isDone == false) return
            ackTask = timer.schedule({ sendControl("ack", JsonObject(emptyMap())) }, 200, TimeUnit.MILLISECONDS)
        }
    }

    /** Unsequenced control frame, carrying our current ack. */
    fun sendControl(t: String, b: JsonObject, on: LinkConnection? = null) {
        val conn = on ?: active ?: return
        write(conn, Envelope(t, 0, store.state()?.lastRx ?: 0, b))
    }

    /** Reliable feature message: stored, sent on the active link now or replayed later. Never blocks the caller. */
    fun send(t: String, b: JsonObject) {
        writer.execute {
            val seq = runCatching { store.enqueue(t, b.toString()) }.getOrElse { return@execute }
            synchronized(lock) { ackTask?.cancel(false) }
            active?.let { conn -> runCatching { conn.send(Envelope(t, seq, store.state()?.lastRx ?: 0, b)) }.onFailure { conn.close() } }
        }
    }

    /** Keepalive tick: pings each link and closes the dead ones (no frames for 2 intervals + 5 s). */
    private var pingN = 0L
    fun keepalive() {
        val now = System.currentTimeMillis()
        for (c in links.values) {
            if (now - c.lastReceived > (keepaliveS * 2 + 5) * 1000) { c.close(); continue }
            sendControl("ping", buildJsonObject { put("n", JsonPrimitive(++pingN and 0xFFFFFFFFL)) }, c)
        }
    }

    fun has(link: String) = links[link]?.isClosed == false

    /** Features both sides support (from the laptop's hello on the active link). */
    fun peerSupports(feature: String): Boolean =
        (active?.peerHello?.get("features") as? JsonArray)?.any { it.jsonPrimitive.content == feature } == true

    private val bulkOrder = listOf("p2p", "lan", "tailnet", "relay", "bt")

    /** The link a bulk chunk should take: the fastest authenticated one. */
    fun bulkLink(): LinkConnection? = bulkOrder.firstNotNullOfOrNull { l -> links[l]?.takeIf { !it.isClosed } }

    /** Sends a binary chunk frame on [on] (default: the fastest link). */
    fun sendBinary(header: JsonObject, data: ByteArray, on: LinkConnection? = bulkLink()): Boolean {
        val c = on ?: return false
        return runCatching { c.sendBytes(dev.nullsect0r.edex.link.proto.FrameCodec.encodeBinary(header, data)) }
            .onFailure { c.close() }.isSuccess
    }

    fun closeLink(link: String) { links[link]?.close() }

    fun closeAll() { links.values.forEach { it.close() }; links.clear(); active = null }
}

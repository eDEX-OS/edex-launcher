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
    /** A feature message or file chunk moved (the keepalive policy re-evaluates). */
    private val onActivity: () -> Unit = {},
    /** True while a transfer wants the relay kept even after link.use moved away from it. */
    private val keepRelay: () -> Boolean = { false },
    /** The laptop pinged (the CPU is awake anyway: a good moment to re-check timers). */
    private val onPing: () -> Unit = {},
) {
    private val links = ConcurrentHashMap<String, LinkConnection>()
    @Volatile var active: LinkConnection? = null; private set
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "edex-link-timer").apply { isDaemon = true } }
    /** All socket writes happen here, in order, never on the caller's (possibly main) thread. */
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "edex-link-writer").apply { isDaemon = true } }

    private fun write(conn: LinkConnection, env: Envelope) {
        runCatching { writer.execute { runCatching { conn.send(env) }.onFailure { conn.close() } } }
    }
    private var ackTask: ScheduledFuture<*>? = null
    private val lock = Any()
    @Volatile var keepaliveS = KeepalivePolicy.ACTIVE_S; private set
    @Volatile private var prevKeepaliveS = KeepalivePolicy.ACTIVE_S
    @Volatile private var keepaliveChangedAt = 0L
    /** When a reliable feature message last went out or came in. */
    @Volatile var lastFeatureMs = 0L; private set
    /** When file chunks last moved (either direction, any link). */
    @Volatile var lastBulkMs = 0L; private set
    /** When file chunks last moved on the `p2p` link (the group / hotspot idle timer counts only these). */
    @Volatile var lastP2pBulkMs = 0L; private set
    @Volatile var bulkMaxBtBytes = BulkPlanner.DEFAULT_BULK_MAX_BT_BYTES

    private fun policy() = buildJsonObject { put("keepalive_s", JsonPrimitive(keepaliveS)); put("bulk_max_bt_bytes", JsonPrimitive(bulkMaxBtBytes)) }

    /** Changes the keepalive interval and tells the laptop on every link (§5.4 v1.2). Returns true if it changed. */
    fun setKeepalive(seconds: Long): Boolean {
        if (seconds == keepaliveS) return false
        prevKeepaliveS = keepaliveS
        keepaliveChangedAt = System.currentTimeMillis()
        keepaliveS = seconds
        Log.d("EdexLink", "keepalive ${prevKeepaliveS}s -> ${seconds}s")
        for (c in links.values) if (!c.isClosed) sendControl("link.policy", policy(), c)
        return true
    }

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
        val first = try {
            conn.send(hello(conn.link))
            conn.readFrame()
        } catch (e: Exception) { conn.close(); throw e } // e.g. the hello read timed out: don't leak the socket
        val h = (first as? Frame.Json)?.envelope?.takeIf { it.t == "hello" } ?: run { conn.close(); error("no hello") }
        val proto = minOf(Link.PROTO.toLong(), h.b["proto"]?.jsonPrimitive?.longOrNull ?: 1)
        val peerMin = h.b["min_proto"]?.jsonPrimitive?.longOrNull ?: 1
        if (proto < Link.MIN_PROTO || proto < peerMin) {
            conn.send(Envelope("error", b = buildJsonObject { put("code", JsonPrimitive("proto")); put("message", JsonPrimitive("unsupported version")) }))
            conn.close(); error("protocol version")
        }
        conn.peerHello = h.b
        conn.handshakeDone()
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
        sendControl("link.policy", policy(), conn)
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
        if (frame is Frame.Binary) { markBulk(conn.link); runCatching { onBinary(frame.header, frame.data, conn.link) }; return }
        val env = (frame as? Frame.Json)?.envelope ?: return
        env.ack?.let { store.acked(it) }
        if (env.reliable) {
            val st = store.state() ?: return
            when (classifyRx(env.seq, st.lastRx)) {
                Rx.Deliver -> {
                    store.setLastRx(env.seq)
                    scheduleAck()
                    handleReliable(env)
                }
                Rx.Duplicate -> scheduleAck() // duplicate: just re-acknowledge
                Rx.Gap -> {} // gap: the laptop replays
            }
            return
        }
        when (env.t) {
            "ping" -> { sendControl("pong", env.b, conn); runCatching { onPing() } }
            "session.reset" -> env.b["session"]?.jsonPrimitive?.content?.let { store.resetSession(it); onReset() }
            "link.use" -> env.b["link"]?.jsonPrimitive?.content?.let { l ->
                links[l]?.takeIf { !it.isClosed }?.let { new ->
                    val old = active
                    active = new
                    if (old !== new) replay(0) // resend what's still unacked on the new link (the laptop dedupes by seq)
                    onLinksChanged()
                    // Make-before-break: the previous active link stays as standby unless it's the relay
                    // (the relay is held only while it's useful; a big transfer may still want it).
                    if (old != null && old !== new && old.link == "relay" && !keepRelay()) old.close()
                }
            }
            "link.candidates" -> { mergeCandidates(env.b); onLinksChanged(); onControl(conn, env) }
            "link.p2p.offer", "link.p2p.request", "link.p2p.close", "link.p2p.result" -> onControl(conn, env)
            "error" -> Log.w("EdexLink", "peer error: ${env.b}")
            else -> {} // pong, ack: nothing to do
        }
    }

    private fun mergeCandidates(b: JsonObject) {
        store.setCandidates(mergeLinkCandidates(store.peer.value?.candidates, b).toString())
    }

    private fun markFeature() { lastFeatureMs = System.currentTimeMillis(); runCatching { onActivity() } }
    private fun markBulk(link: String) {
        val now = System.currentTimeMillis()
        val idle = now - lastBulkMs > 5_000
        lastBulkMs = now
        if (link == "p2p") lastP2pBulkMs = now
        if (idle) runCatching { onActivity() } // only on the first chunk after a pause, not per chunk
    }

    private fun handleReliable(env: Envelope) {
        if (env.t == "pair.revoke") { onUnpaired(); return }
        markFeature()
        runCatching { onMessage(env) }.onFailure { Log.w("EdexLink", "handler ${env.t}", it) }
    }

    private fun scheduleAck() {
        synchronized(lock) {
            if (ackTask?.isDone == false) return
            ackTask = runCatching { timer.schedule({ sendControl("ack", JsonObject(emptyMap())) }, 200, TimeUnit.MILLISECONDS) }.getOrNull()
        }
    }

    /** Unsequenced control frame, carrying our current ack. */
    fun sendControl(t: String, b: JsonObject, on: LinkConnection? = null) {
        val conn = on ?: active ?: return
        write(conn, Envelope(t, 0, store.state()?.lastRx ?: 0, b))
    }

    /**
     * Reliable feature message: stored, sent on the active link now or replayed later. Never blocks the caller.
     * State snapshots that are re-sent on reconnect anyway ([DROP_WHEN_OFFLINE]) aren't stored while no link is
     * up, so notification text and clipboard content don't pile up at rest; the outbox is capped (LinkStore).
     */
    fun send(t: String, b: JsonObject) {
        if (t in DROP_WHEN_OFFLINE && active.let { it == null || it.isClosed }) return
        // What the phone sends by itself (notifications, texts, battery, media state) doesn't make it "in use"
        // for the keepalive policy: with the screen off that would hold the 25 s interval most of the day.
        // Messages from the laptop (someone at the laptop using the link) still do (handleReliable).
        runCatching { writer.execute {
            val seq = runCatching { store.enqueue(t, b.toString()) }.getOrElse { Log.w("EdexLink", "outbox: dropped $t (${it.message})"); return@execute }
            synchronized(lock) { ackTask?.cancel(false) }
            active?.let { conn -> runCatching { conn.send(Envelope(t, seq, store.state()?.lastRx ?: 0, b)) }.onFailure { conn.close() } }
        } }.onFailure { Log.d("EdexLink", "send $t after stop: dropped") }
    }

    /** Keepalive tick: pings each link and closes the dead ones (no frames for 2 intervals + 5 s). */
    private var pingN = 0L
    fun keepalive() {
        val now = System.currentTimeMillis()
        for (c in links.values) {
            if (now - c.lastReceived > KeepalivePolicy.deadAfterMs(keepaliveS, prevKeepaliveS, keepaliveChangedAt, now)) { c.close(); continue }
            sendControl("ping", buildJsonObject { put("n", JsonPrimitive(++pingN and 0xFFFFFFFFL)) }, c)
        }
    }

    fun has(link: String) = links[link]?.isClosed == false

    /** Features both sides support (from the laptop's hello on the active link). */
    fun peerSupports(feature: String): Boolean =
        (active?.peerHello?.get("features") as? JsonArray)?.any { it.jsonPrimitive.content == feature } == true

    /** Authenticated links that are still open. */
    fun openLinks(): List<String> = links.filterValues { !it.isClosed }.keys.toList()

    /** The link a bulk chunk should take: the fastest authenticated one (p2p > lan > tailnet > relay > bt). */
    fun bulkLink(): LinkConnection? = BulkPlanner.fastest(openLinks())?.let { links[it] }

    /** Set by the manager: brings up a link faster than Bluetooth for a big file (hotspot, then the relay). */
    @Volatile var fastLinkRaiser: (suspend (tryP2p: Boolean, tryRelay: Boolean) -> Unit)? = null

    /** Sends a binary chunk frame on [on] (default: the fastest link). */
    fun sendBinary(header: JsonObject, data: ByteArray, on: LinkConnection? = bulkLink()): Boolean {
        val c = on ?: return false
        val t0 = System.nanoTime()
        return runCatching { c.sendBytes(dev.nullsect0r.edex.link.proto.FrameCodec.encodeBinary(header, data)) }
            .onFailure { c.close() }
            .onSuccess { markBulk(c.link); if (c.link == "bt") btThroughput.add(data.size.toLong(), (System.nanoTime() - t0) / 1_000_000) }
            .isSuccess
    }

    /** Bluetooth send rate measured on file chunks, for the trickle ETA. */
    val btThroughput = ThroughputMeter(BulkPlanner.BT_BYTES_PER_S)

    fun closeLink(link: String) { links[link]?.close() }

    fun link(name: String): LinkConnection? = links[name]?.takeIf { !it.isClosed }

    fun closeAll() { links.values.forEach { it.close() }; links.clear(); active = null }

    /** The session is done (the runtime stopped): end its threads. Sends after this are dropped. */
    fun shutdown() {
        synchronized(lock) { ackTask?.cancel(false) }
        timer.shutdownNow()
        writer.shutdown()
    }

    companion object {
        /**
         * Not queued while offline: notifications are re-sent from the active set when the link comes back
         * (NotifMirror.resync), media state is refreshed then, and clipboard content shouldn't sit on disk.
         */
        val DROP_WHEN_OFFLINE = setOf("notif.posted", "clip.set", "media.state")
    }
}

/** What to do with an incoming reliable message (§5.2): the next one in order, one already seen, or one past a gap. */
internal enum class Rx { Deliver, Duplicate, Gap }

internal fun classifyRx(seq: Long, lastRx: Long): Rx = when {
    seq == lastRx + 1 -> Rx.Deliver
    seq <= lastRx -> Rx.Duplicate
    else -> Rx.Gap
}

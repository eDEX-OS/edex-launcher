// SPDX-License-Identifier: AGPL-3.0-or-later
// Wi-Fi Direct / hotspot for bulk on demand (PROTOCOL §6.4, v1.2), as a state machine without Android types:
// the radio (WifiP2pManager, LocalOnlyHotspot) and the session are behind small interfaces so it's unit-tested.
//  - link.p2p.offer {mode:p2p}: join the laptop's group with the offered credentials, dial the offer's
//    host:port as link "p2p", then answer link.p2p.result (ok:false "unreachable" if the dial failed).
//  - link.p2p.request {mode:hotspot}: raise a LocalOnlyHotspot, answer link.p2p.offer {mode:hotspot} (or
//    link.p2p.result ok:false); dial the `p2p` candidates the laptop sends once it joined.
//  - the phone raises the hotspot itself for a big outgoing file while only Bluetooth is up.
//  - 60 s without bulk traffic on the p2p link, 45 s with no p2p link at all, or the system stopped the
//    hotspot: leave the group / stop the hotspot and send link.p2p.close; a received link.p2p.close tears
//    down at once.
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Link
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The Wi-Fi side. Android: [AndroidP2pRadio]. */
interface P2pRadio {
    /**
     * Joins a Wi-Fi Direct group as a client, without a prompt. Null on success, else the error.
     * [groupOwner]: the owner's address from the offer; a group with another owner isn't a successful join.
     */
    suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?, groupOwner: String?): String?
    fun leaveGroup()
    /** Starts a LocalOnlyHotspot. */
    suspend fun startHotspot(): HotspotResult
    fun stopHotspot()
    /** Set by the controller: called when the system stopped the hotspot by itself. */
    var onHotspotStopped: (() -> Unit)?
    /** Frees the radio's resources (the manager is going away). */
    fun release() {}
}

data class HotspotResult(val ssid: String? = null, val passphrase: String? = null, val error: String? = null)

/** The session side, as the controller needs it. */
interface P2pHost {
    fun send(t: String, b: JsonObject)
    /** Dials the laptop at [host]:[port] as link "p2p" (TLS + hello), giving up after [timeoutMs] in all. */
    suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean
    fun hasLink(): Boolean
    fun closeLink()
    /** The user's Wi-Fi Direct / hotspot transport switch (and whether this device can do it at all). */
    fun enabled(): Boolean
    fun nowMs(): Long
    /** When bulk bytes (file chunks) last moved on the `p2p` link. Bluetooth or relay traffic doesn't count. */
    fun lastP2pBulkMs(): Long
    /**
     * Raising a hotspot would cut a link the session is using: the phone can't run Wi-Fi and a hotspot at once
     * and a link (LAN, tailnet or the relay) goes over its Wi-Fi.
     */
    fun hotspotWouldDropLink(): Boolean = false
}

class P2pController(
    private val radio: P2pRadio,
    private val host: P2pHost,
    private val idleMs: Long = 60_000,
    private val dialAttempts: Int = 8,
    private val dialSpacingMs: Long = 1_500,
    /** A group or hotspot with no p2p link for this long is torn down (the laptop's join failed silently). */
    private val noLinkMs: Long = 45_000,
    /**
     * Joining + dialing must answer the laptop within this, measured from the offer: its setup timeout
     * (45 s, p2p.rs SETUP_TIMEOUT) would otherwise move it to Failed and ignore our ok:false.
     */
    private val offerBudgetMs: Long = 40_000,
    /** Time kept back from the join for the dial (TCP connect + TLS + hello on a fresh interface). */
    private val minDialMs: Long = 8_000,
    /** One dial's own cap (connect + TLS + hello), cut to what's left of the budget. */
    private val dialTimeoutMs: Long = 10_000,
) {
    enum class Mode { Idle, Joining, Group, HotspotStarting, Hotspot }

    @Volatile var mode = Mode.Idle; private set
    @Volatile private var upSinceMs = 0L
    @Volatile private var linkSeenMs = 0L
    /** The hotspot's credentials while it's up (a repeated request gets the same offer again). */
    private var hotspot: HotspotResult? = null
    /** The system stopped our hotspot; the next tick tears down (and a request starts a fresh one). */
    @Volatile private var hotspotLost = false
    private val lock = Mutex()

    val busy get() = mode != Mode.Idle

    init {
        radio.onHotspotStopped = { if (mode == Mode.Hotspot) hotspotLost = true }
    }

    /** A p2p-related control message from the laptop (link.p2p.*). */
    suspend fun onControl(t: String, b: JsonObject) {
        when (t) {
            "link.p2p.offer" -> onOffer(b)
            "link.p2p.request" -> onRequest(b)
            "link.p2p.close" -> lock.withLock { teardown(sendClose = false) }
            "link.p2p.result" -> if (b["ok"]?.jsonPrimitive?.content == "false") lock.withLock {
                // The laptop couldn't join our hotspot.
                if (mode == Mode.Hotspot && !host.hasLink()) teardown(sendClose = false)
            }
        }
    }

    /**
     * link.p2p.offer {mode:p2p}: join, dial, and only then answer. The laptop moves on to asking for our hotspot
     * only on `ok:false` while it waits (Offered); a link.p2p.close there just returns it to Idle and it would
     * raise the same group again on the next bulk plan (p2p.rs PeerClose / replan), so a failed dial must be
     * reported as a result, not a close.
     */
    private suspend fun onOffer(b: JsonObject) = lock.withLock {
        val deadline = host.nowMs() + offerBudgetMs
        val mode = b["mode"]?.jsonPrimitive?.content
        if (mode != "p2p") return@withLock result(false, "unsupported")
        if (!host.enabled()) return@withLock result(false, "disabled")
        val ssid = b["ssid"]?.jsonPrimitive?.content ?: return@withLock result(false, "no ssid")
        val pass = b["passphrase"]?.jsonPrimitive?.content ?: return@withLock result(false, "no passphrase")
        val addr = b["host"]?.jsonPrimitive?.content ?: return@withLock result(false, "no host")
        val port = b["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT
        if (this.mode != Mode.Idle) teardown(sendClose = false)
        this.mode = Mode.Joining
        // The join must leave time for at least one dial inside the budget, or the answer comes too late.
        val err = withTimeoutOrNull((deadline - minDialMs - host.nowMs()).coerceAtLeast(1)) {
            radio.joinGroup(ssid, pass, b["freq"]?.jsonPrimitive?.intOrNull, addr) ?: ""
        } ?: "Wi-Fi Direct join timed out"
        if (err.isNotEmpty()) { teardown(sendClose = false); return@withLock result(false, err) }
        this.mode = Mode.Group
        upSinceMs = host.nowMs()
        if (dialAny(listOf(addr to port), deadline)) {
            linkSeenMs = host.nowMs()
            result(true, null)
        } else {
            // Joined but the laptop isn't reachable there: ok:false lets it fall back to our hotspot.
            result(false, "unreachable")
            teardown(sendClose = false)
        }
    }

    private suspend fun onRequest(b: JsonObject) = lock.withLock {
        if (b["mode"]?.jsonPrimitive?.content != "hotspot") return@withLock result(false, "unsupported")
        if (!host.enabled()) return@withLock result(false, "disabled")
        raiseHotspotLocked()
    }

    /** Starts the hotspot and offers it; answers ok:false when it can't (if the laptop asked). Caller holds [lock]. */
    private suspend fun raiseHotspotLocked(answer: Boolean = true): Boolean {
        val up = hotspot
        if (mode == Mode.Hotspot && !hotspotLost && up != null) {
            // Already up (raised for our own file, or asked twice): offer it again so the laptop gets an answer.
            upSinceMs = host.nowMs()
            offer(up)
            return true
        }
        // The offer would die with the Wi-Fi link (and the laptop's retries would cut it again every few minutes).
        if (host.hotspotWouldDropLink()) {
            if (answer) result(false, "hotspot would drop the phone's Wi-Fi")
            return false
        }
        if (mode != Mode.Idle) teardown(sendClose = false)
        mode = Mode.HotspotStarting
        hotspotLost = false
        val r = radio.startHotspot()
        if (r.error != null || r.ssid == null || r.passphrase == null) {
            mode = Mode.Idle
            radio.stopHotspot()
            if (answer) result(false, r.error ?: "hotspot unavailable")
            return false
        }
        mode = Mode.Hotspot
        hotspot = r
        upSinceMs = host.nowMs()
        offer(r)
        return true
    }

    private fun offer(r: HotspotResult) = host.send("link.p2p.offer", buildJsonObject {
        put("mode", JsonPrimitive("hotspot")); put("ssid", JsonPrimitive(r.ssid)); put("passphrase", JsonPrimitive(r.passphrase))
    })

    /** link.candidates arrived: dial its `p2p` list while a group or hotspot is up and no p2p link exists. */
    suspend fun onCandidates(b: JsonObject) {
        val list = (b["p2p"] as? JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val h = o["host"]?.jsonPrimitive?.content ?: return@mapNotNull null
            h to (o["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT)
        }.orEmpty()
        if (list.isEmpty()) return
        lock.withLock {
            if ((mode == Mode.Hotspot || mode == Mode.Group) && !host.hasLink() && dialAny(list, host.nowMs() + offerBudgetMs))
                linkSeenMs = host.nowMs()
        }
    }

    /**
     * The phone needs a fast link for a big file while only Bluetooth is up: raise the hotspot and wait up to
     * [timeoutMs] for the laptop to join and the p2p link to authenticate.
     */
    suspend fun raiseForBulk(timeoutMs: Long = 30_000, pollMs: Long = 250): Boolean {
        if (host.hasLink()) return true
        if (!host.enabled()) return false
        val started = lock.withLock { if (mode == Mode.Idle) raiseHotspotLocked(answer = false) else true }
        if (!started) return false
        val deadline = host.nowMs() + timeoutMs
        while (host.nowMs() < deadline) {
            if (host.hasLink()) return true
            if (mode == Mode.Idle) return false
            delay(pollMs)
        }
        return host.hasLink()
    }

    /**
     * Called periodically, never waits: while a join or dial holds the lock it skips (the keepalive loop that
     * calls it mustn't stall). Tears down after [idleMs] without bulk on the p2p link, after [noLinkMs] with no
     * p2p link at all, or when the system stopped the hotspot.
     */
    suspend fun tick() {
        if (mode != Mode.Group && mode != Mode.Hotspot) return
        if (!lock.tryLock()) return
        try {
            if (mode != Mode.Group && mode != Mode.Hotspot) return
            val now = host.nowMs()
            if (mode == Mode.Hotspot && hotspotLost) { teardown(sendClose = true); return }
            val linked = host.hasLink()
            if (linked) linkSeenMs = now
            when {
                !linked && now - maxOf(upSinceMs, linkSeenMs) >= noLinkMs -> teardown(sendClose = true)
                now - maxOf(upSinceMs, host.lastP2pBulkMs()) >= idleMs -> teardown(sendClose = true)
            }
        } finally { lock.unlock() }
    }

    /** Transport switched off or unpair: drop everything now (tells the laptop). */
    suspend fun shutdown() = lock.withLock { if (mode != Mode.Idle || host.hasLink()) teardown(sendClose = true) }

    /**
     * The service is stopping: tear down without waiting for the lock (a join or dial may hold it; its
     * coroutine is being cancelled), and free the radio.
     */
    fun shutdownNow() {
        if (mode != Mode.Idle) teardown(sendClose = true)
        radio.onHotspotStopped = null
        radio.release()
    }

    private suspend fun dialAny(list: List<Pair<String, Int>>, deadlineMs: Long): Boolean {
        repeat(dialAttempts) { attempt ->
            for ((h, p) in list) {
                // Each dial is capped by what's left, so the answer still beats the laptop's setup timeout.
                val left = deadlineMs - host.nowMs()
                if (left < MIN_DIAL_LEFT_MS) return false
                if (host.dial(h, p, minOf(dialTimeoutMs, left))) return true
            }
            if (attempt < dialAttempts - 1) {
                if (host.nowMs() + dialSpacingMs >= deadlineMs) return false
                delay(dialSpacingMs) // the address on the new network may take a moment
            }
        }
        return false
    }

    private companion object {
        /** Less than this left: a dial can't finish TCP + TLS + hello; answer instead. */
        const val MIN_DIAL_LEFT_MS = 1_000L
    }

    private fun teardown(sendClose: Boolean) {
        val was = mode
        host.closeLink()
        when (was) {
            Mode.Group, Mode.Joining -> radio.leaveGroup()
            Mode.Hotspot, Mode.HotspotStarting -> radio.stopHotspot()
            Mode.Idle -> {}
        }
        mode = Mode.Idle
        hotspot = null
        hotspotLost = false
        if (sendClose) host.send("link.p2p.close", JsonObject(emptyMap()))
    }

    private fun result(ok: Boolean, error: String?) = host.send("link.p2p.result", buildJsonObject {
        put("ok", JsonPrimitive(ok)); error?.let { put("error", JsonPrimitive(it)) }
    })
}

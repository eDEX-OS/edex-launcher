// SPDX-License-Identifier: AGPL-3.0-or-later
// Wi-Fi Direct / hotspot for bulk on demand (PROTOCOL §6.4, v1.2), as a state machine without Android types:
// the radio (WifiP2pManager, LocalOnlyHotspot) and the session are behind small interfaces so it's unit-tested.
//  - link.p2p.offer {mode:p2p}: join the laptop's group with the offered credentials, answer link.p2p.result,
//    dial the offer's host:port as link "p2p".
//  - link.p2p.request {mode:hotspot}: raise a LocalOnlyHotspot, answer link.p2p.offer {mode:hotspot} (or
//    link.p2p.result ok:false); dial the `p2p` candidates the laptop sends once it joined.
//  - the phone raises the hotspot itself for a big outgoing file while only Bluetooth is up.
//  - 60 s without bulk traffic: leave the group / stop the hotspot and send link.p2p.close; a received
//    link.p2p.close tears down at once.
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Link
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The Wi-Fi side. Android: [AndroidP2pRadio]. */
interface P2pRadio {
    /** Joins a Wi-Fi Direct group as a client, without a prompt. Null on success, else the error. */
    suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?): String?
    fun leaveGroup()
    /** Starts a LocalOnlyHotspot. */
    suspend fun startHotspot(): HotspotResult
    fun stopHotspot()
}

data class HotspotResult(val ssid: String? = null, val passphrase: String? = null, val error: String? = null)

/** The session side, as the controller needs it. */
interface P2pHost {
    fun send(t: String, b: JsonObject)
    /** Dials the laptop at [host]:[port] as link "p2p" (TLS + hello). */
    suspend fun dial(host: String, port: Int): Boolean
    fun hasLink(): Boolean
    fun closeLink()
    /** The user's Wi-Fi Direct / hotspot transport switch. */
    fun enabled(): Boolean
    fun nowMs(): Long
    /** When bulk bytes (file chunks) last moved on any link. */
    fun lastBulkMs(): Long
}

class P2pController(
    private val radio: P2pRadio,
    private val host: P2pHost,
    private val idleMs: Long = 60_000,
    private val dialAttempts: Int = 8,
    private val dialSpacingMs: Long = 1_500,
) {
    enum class Mode { Idle, Joining, Group, HotspotStarting, Hotspot }

    @Volatile var mode = Mode.Idle; private set
    @Volatile private var upSinceMs = 0L
    private val lock = Mutex()

    val busy get() = mode != Mode.Idle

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

    private suspend fun onOffer(b: JsonObject) = lock.withLock {
        val mode = b["mode"]?.jsonPrimitive?.content
        if (mode != "p2p") return@withLock result(false, "unsupported")
        if (!host.enabled()) return@withLock result(false, "disabled")
        val ssid = b["ssid"]?.jsonPrimitive?.content ?: return@withLock result(false, "no ssid")
        val pass = b["passphrase"]?.jsonPrimitive?.content ?: return@withLock result(false, "no passphrase")
        val addr = b["host"]?.jsonPrimitive?.content ?: return@withLock result(false, "no host")
        val port = b["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT
        if (this.mode != Mode.Idle) teardown(sendClose = false)
        this.mode = Mode.Joining
        val err = radio.joinGroup(ssid, pass, b["freq"]?.jsonPrimitive?.intOrNull)
        if (err != null) { this.mode = Mode.Idle; return@withLock result(false, err) }
        this.mode = Mode.Group
        upSinceMs = host.nowMs()
        result(true, null)
        if (!dialAny(listOf(addr to port))) {
            // Joined but the laptop isn't reachable there: give the group back so the laptop can fall back.
            teardown(sendClose = true)
        }
    }

    private suspend fun onRequest(b: JsonObject) = lock.withLock {
        if (b["mode"]?.jsonPrimitive?.content != "hotspot") return@withLock result(false, "unsupported")
        if (!host.enabled()) return@withLock result(false, "disabled")
        raiseHotspotLocked()
    }

    /** Starts the hotspot and offers it; answers ok:false when it can't (if the laptop asked). Caller holds [lock]. */
    private suspend fun raiseHotspotLocked(answer: Boolean = true): Boolean {
        if (mode == Mode.Hotspot) return true
        if (mode != Mode.Idle) teardown(sendClose = false)
        mode = Mode.HotspotStarting
        val r = radio.startHotspot()
        if (r.error != null || r.ssid == null || r.passphrase == null) {
            mode = Mode.Idle
            radio.stopHotspot()
            if (answer) result(false, r.error ?: "hotspot unavailable")
            return false
        }
        mode = Mode.Hotspot
        upSinceMs = host.nowMs()
        host.send("link.p2p.offer", buildJsonObject {
            put("mode", JsonPrimitive("hotspot")); put("ssid", JsonPrimitive(r.ssid)); put("passphrase", JsonPrimitive(r.passphrase))
        })
        return true
    }

    /** link.candidates arrived: dial its `p2p` list while a group or hotspot is up and no p2p link exists. */
    suspend fun onCandidates(b: JsonObject) {
        val list = (b["p2p"] as? JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val h = o["host"]?.jsonPrimitive?.content ?: return@mapNotNull null
            h to (o["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT)
        }.orEmpty()
        if (list.isEmpty()) return
        lock.withLock {
            if ((mode == Mode.Hotspot || mode == Mode.Group) && !host.hasLink()) dialAny(list)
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

    /** Called periodically: tear down after [idleMs] without bulk traffic. */
    suspend fun tick() {
        if (mode != Mode.Group && mode != Mode.Hotspot) return
        lock.withLock {
            if (mode != Mode.Group && mode != Mode.Hotspot) return@withLock
            val last = maxOf(upSinceMs, host.lastBulkMs())
            if (host.nowMs() - last >= idleMs) teardown(sendClose = true)
        }
    }

    /** Transport switched off or unpair: drop everything now (tells the laptop). */
    suspend fun shutdown() = lock.withLock { if (mode != Mode.Idle || host.hasLink()) teardown(sendClose = true) }

    private suspend fun dialAny(list: List<Pair<String, Int>>): Boolean {
        repeat(dialAttempts) { attempt ->
            for ((h, p) in list) if (host.dial(h, p)) return true
            if (attempt < dialAttempts - 1) delay(dialSpacingMs) // the address on the new network may take a moment
        }
        return false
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
        if (sendClose) host.send("link.p2p.close", JsonObject(emptyMap()))
    }

    private fun result(ok: Boolean, error: String?) = host.send("link.p2p.result", buildJsonObject {
        put("ok", JsonPrimitive(ok)); error?.let { put("error", JsonPrimitive(it)) }
    })
}

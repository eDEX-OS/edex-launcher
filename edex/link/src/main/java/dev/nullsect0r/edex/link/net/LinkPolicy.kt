// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure connection-policy decisions (no Android types, unit-tested): the adaptive keepalive (PROTOCOL §5.4 v1.2),
// which link carries bulk and what to do when only Bluetooth is up (§6.4 bulk rule), and when the relay
// socket is worth holding (PLAN §3.7), and which LAN announcements to trust (§6.1).
package dev.nullsect0r.edex.link.net

/** Adaptive keepalive: 25 s while the phone is in use or data moved recently, 240 s otherwise. */
object KeepalivePolicy {
    const val ACTIVE_S = 25L
    const val IDLE_S = 240L
    /** A feature message keeps the short interval for this long. */
    const val RECENT_MS = 120_000L

    data class Inputs(val screenOn: Boolean, val transferRunning: Boolean, val lastFeatureMs: Long)

    fun intervalS(i: Inputs, nowMs: Long): Long =
        if (i.screenOn || i.transferRunning || recent(i.lastFeatureMs, nowMs)) ACTIVE_S else IDLE_S

    private fun recent(lastFeatureMs: Long, nowMs: Long) = lastFeatureMs > 0 && nowMs - lastFeatureMs < RECENT_MS

    /**
     * Milliseconds until [intervalS] changes by itself (the 2-minute window of the last feature message runs
     * out), or null when only an event (screen, transfer, message) can change it.
     */
    fun msUntilChange(i: Inputs, nowMs: Long): Long? =
        if (!i.screenOn && !i.transferRunning && recent(i.lastFeatureMs, nowMs)) i.lastFeatureMs + RECENT_MS - nowMs else null

    /**
     * A link with no frames for this long is dead (2 intervals + 5 s). Right after the interval got shorter the
     * peer still pings at the old pace, so the old interval applies until one old dead-window has passed.
     */
    fun deadAfterMs(currentS: Long, previousS: Long, changedAtMs: Long, nowMs: Long): Long {
        val cur = (currentS * 2 + 5) * 1000
        val prev = (previousS * 2 + 5) * 1000
        return if (prev > cur && nowMs - changedAtMs < prev) prev else cur
    }
}

/** Which link carries file chunks, and the bulk rule for big files while only Bluetooth is up. */
object BulkPlanner {
    const val DEFAULT_BULK_MAX_BT_BYTES = 26_214_400L
    /** Fastest first (§6.4 v1.2). */
    val ORDER = listOf("p2p", "lan", "tailnet", "relay", "bt")
    /** Realistic RFCOMM throughput, used for the ETA until a measurement exists ([ThroughputMeter]). */
    const val BT_BYTES_PER_S = 150_000L

    fun fastest(links: Collection<String>): String? = ORDER.firstOrNull { it in links }

    /** True when no link faster than Bluetooth is authenticated. */
    fun onlyBt(links: Collection<String>) = "bt" in links && ORDER.none { it != "bt" && it in links }

    sealed interface Plan {
        /** Send chunks on this link now. */
        data class Send(val link: String) : Plan
        /** Nothing is connected: wait for a link. */
        data object Wait : Plan
        /** Big file, only Bluetooth: raise Wi-Fi Direct / the phone's hotspot first. */
        data object RaiseP2p : Plan
        /** Big file, only Bluetooth, p2p didn't come up: bring the relay up for it. */
        data object TryRelay : Plan
        /** Last resort: trickle over Bluetooth and show an ETA. */
        data class Trickle(val etaS: Long) : Plan
    }

    fun plan(
        remainingBytes: Long,
        sizeBytes: Long,
        bulkMaxBtBytes: Long,
        links: Collection<String>,
        p2pAllowed: Boolean,
        relayAllowed: Boolean,
        triedP2p: Boolean,
        triedRelay: Boolean,
        btBytesPerS: Long = BT_BYTES_PER_S,
    ): Plan {
        val best = fastest(links) ?: return Plan.Wait
        if (best != "bt" || sizeBytes <= bulkMaxBtBytes) return Plan.Send(best)
        if (p2pAllowed && !triedP2p) return Plan.RaiseP2p
        if (relayAllowed && !triedRelay) return Plan.TryRelay
        return Plan.Trickle(etaS(remainingBytes, btBytesPerS))
    }

    fun etaS(remainingBytes: Long, bytesPerS: Long): Long =
        if (bytesPerS <= 0) Long.MAX_VALUE else (remainingBytes + bytesPerS - 1) / bytesPerS

    fun chunkBytes(link: String) = if (link == "bt") 16 * 1024 else 256 * 1024

    /**
     * One file's Wi-Fi Direct / hotspot attempts. After a raise it counts as tried until a p2p link actually
     * carried chunks: when that link drops mid-transfer the file may raise again (instead of going to the
     * relay and Bluetooth for the rest), up to [max] raises so a flaky radio can't loop.
     */
    class P2pAttempts(private val max: Int = 3) {
        var raises = 0; private set
        private var usedSinceRaise = false
        val tried get() = raises >= max || (raises > 0 && !usedSinceRaise)
        fun raised() { raises++; usedSinceRaise = false }
        fun sentOn(link: String) { if (link == "p2p") usedSinceRaise = true }
    }
}

/**
 * Measured send throughput of a link (Bluetooth chunks for the trickle ETA): time spent in blocking writes,
 * summed into windows of at least [windowMs] (a single write may land in the socket buffer at once), smoothed
 * over windows. Idle time between writes doesn't count. [bytesPerS] is [default] until the first window.
 */
class ThroughputMeter(private val default: Long, private val windowMs: Long = 1000) {
    private var bytes = 0L
    private var ms = 0L
    private var rate = 0L

    @Synchronized fun add(n: Long, durationMs: Long) {
        bytes += n; ms += durationMs.coerceAtLeast(0)
        if (ms < windowMs) return
        val r = bytes * 1000 / ms
        rate = if (rate == 0L) r else (rate * 3 + r) / 4
        bytes = 0; ms = 0
    }

    @Synchronized fun bytesPerS(): Long = if (rate > 0) rate else default
}

/**
 * The relay is the last resort. Its socket is held only while it's useful: the laptop is present on it and
 * nothing better is up, or a big transfer asked for it. Otherwise the phone looks at the relay on unlock,
 * on a network change and from a periodic job ([periodicMinutes]), never with a socket held open in between.
 */
object RelayPolicy {
    enum class Trigger { Start, Unlock, Network, Periodic, NoLink, Bulk }

    /** [otherLinks]: authenticated links except the relay. */
    fun shouldCheck(trigger: Trigger, otherLinks: Collection<String>, relayHeld: Boolean, relayAllowed: Boolean): Boolean {
        if (!relayAllowed || relayHeld) return false
        if (trigger == Trigger.Bulk) return true
        return otherLinks.isEmpty()
    }

    /** After the relay answered with the peer's presence: keep (run TLS over it) or let go. */
    fun keepAfterCheck(peerPresent: Boolean, otherLinks: Collection<String>, bulkWanted: Boolean): Boolean =
        peerPresent && (otherLinks.isEmpty() || bulkWanted)

    /** While held: let go when another link is up and no transfer needs the relay. */
    fun shouldRelease(otherLinks: Collection<String>, bulkWanted: Boolean, isActive: Boolean): Boolean =
        otherLinks.isNotEmpty() && !bulkWanted && !isActive

    /** How long to wait for the peer when checking: briefly, it's a look, not a hold. */
    const val CHECK_WAIT_S = 8L
    /**
     * After every link dropped, the relay is looked at again this many seconds later (one after the other)
     * while nothing came back: the laptop may take a while to rejoin the relay (e.g. it changed Wi-Fi).
     */
    val NO_LINK_RETRY_S = listOf(10L, 30L, 60L, 120L)

    /** Delay before the [step]th re-check after all links dropped (0-based), or null when done. */
    fun noLinkRetryMs(step: Int): Long? = NO_LINK_RETRY_S.getOrNull(step)?.times(1000)
    /**
     * The periodic relay look ([RelayCheckWorker]). 15 minutes (WorkManager's minimum) only while charging; on
     * battery 30 minutes when no link is up (the look is the only way to find a laptop that is on the relay
     * alone, and unlock / network changes look sooner); 60 minutes while a link is up, when the job only revives a
     * service Android stopped and looks at nothing ([shouldCheck] is false with another link or the relay held).
     */
    const val PERIODIC_CHARGING_MINUTES = 15L
    const val PERIODIC_NO_LINK_MINUTES = 30L
    const val PERIODIC_LINKED_MINUTES = 60L

    fun periodicMinutes(charging: Boolean, anyLinkUp: Boolean): Long = when {
        charging -> PERIODIC_CHARGING_MINUTES
        anyLinkUp -> PERIODIC_LINKED_MINUTES
        else -> PERIODIC_NO_LINK_MINUTES
    }

    /**
     * Idle timeout of the reverse proxy in front of the production relay (NPM proxy host 75, server-level
     * proxy_read_timeout / proxy_send_timeout, raised from 90 to 600 s on 2026-12-28): a relay WebSocket with no
     * frame in either direction for this long is cut. The relay (v4.15.2+) pings after 330 s idle itself.
     */
    const val PROXY_IDLE_S = 600L

    /**
     * OkHttp WebSocket ping on the phone's relay sockets, used while the proxy cut idle sockets after 90 s
     * (30 s, then 60 s). Kept for [WS_PING_ENABLED].
     */
    const val WS_PING_S = 60L

    /**
     * SWITCH: OkHttp WebSocket pings off since 2026-12-28. The relay's epoch bug is fixed, the proxy idle timeout
     * is [PROXY_IDLE_S], and the session keepalive (25 / 240 s, [KeepalivePolicy]) keeps the socket alive on its
     * own; the session's dead-link timer (2 intervals + 5 s) notices a dead one. Saves a radio wake a minute while
     * the relay link is held. Turn back on only if the proxy timeout drops below the idle keepalive.
     */
    const val WS_PING_ENABLED = false

    /** The OkHttp ping interval in seconds (0 = off). */
    fun wsPingS(): Long = if (WS_PING_ENABLED) WS_PING_S else 0L

    /** Unlocks and network changes (Tailscale reconnects count) look at the relay at most this often. */
    const val DEBOUNCE_MS = 3 * 60_000L

    /** True when [trigger] comes too soon after the last check ([lastCheckMs], 0: never) to be worth one. */
    fun debounced(trigger: Trigger, lastCheckMs: Long, nowMs: Long): Boolean =
        (trigger == Trigger.Unlock || trigger == Trigger.Network) && lastCheckMs > 0 && nowMs - lastCheckMs in 0 until DEBOUNCE_MS
}

/**
 * Which direct links are worth a dial attempt right now (battery: every failed dial wakes a radio). The relay has
 * its own [RelayPolicy].
 */
object DialPolicy {
    /** Without a sighting, Bluetooth is dialled at most this often (the laptop may not advertise over BLE). */
    const val BLIND_BT_INTERVAL_MS = 10 * 60_000L

    /**
     * LAN only with a local network (Wi-Fi or Ethernet) up; otherwise the SYNs leave over cellular. When the
     * local network can't be watched ([watched] false), dial anyway.
     */
    fun dialLan(watched: Boolean, localNetUp: Boolean): Boolean = !watched || localNetUp

    /**
     * LAN is wanted whenever it isn't the active link. Bluetooth shares LAN's tier for the tailnet/relay
     * decisions, but it is LAN's standby, not a substitute: a session on `bt` still dials LAN when Wi-Fi comes
     * back (PROTOCOL §6: lan active, bt hot standby).
     */
    fun wantLan(activeLink: String?): Boolean = activeLink != "lan"

    /**
     * The loop may idle ([BEST_TIER_WAIT_MS]) only on LAN, or on Bluetooth while there is no local network to
     * try LAN on; on Bluetooth with Wi-Fi up (LAN refused for now) it keeps probing like on a worse tier.
     */
    fun bestTier(activeLink: String?, lanPossible: Boolean): Boolean =
        activeLink == "lan" || (activeLink == "bt" && !lanPossible)

    /** Dial loop: wait when already on the best tier (only events matter then). */
    const val BEST_TIER_WAIT_MS = 300_000L
    /** Probing for a better link while on a worse one, and the backoff cap with nothing up: screen on / off. */
    const val PROBE_SCREEN_ON_MS = 60_000L
    const val PROBE_SCREEN_OFF_MS = 300_000L

    /**
     * How long the dial loop sleeps before its next pass (network, presence and mDNS events wake it sooner).
     * With the screen off nobody waits on the link, and each pass with nothing up dials LAN / tailnet / BT
     * candidates that wake the radio, so the probe interval and the backoff cap stretch to 5 minutes.
     */
    fun loopWaitMs(bestTier: Boolean, connected: Boolean, added: Boolean, backoffMs: Long, screenOn: Boolean): Long = when {
        bestTier -> BEST_TIER_WAIT_MS
        connected -> if (screenOn) PROBE_SCREEN_ON_MS else PROBE_SCREEN_OFF_MS
        added -> 5_000L
        else -> backoffMs.coerceAtMost(if (screenOn) PROBE_SCREEN_ON_MS else PROBE_SCREEN_OFF_MS)
    }

    /** The next backoff after a pass with nothing up: doubles up to the cap for the screen state. */
    fun nextBackoffMs(backoffMs: Long, screenOn: Boolean): Long =
        (backoffMs * 2).coerceAtMost(if (screenOn) PROBE_SCREEN_ON_MS else PROBE_SCREEN_OFF_MS)

    /**
     * Bluetooth: while the laptop is in range ([present], BLE / companion presence); when there is no BLE
     * scan to tell ([scanning] false), whenever LAN is down (as before); otherwise, with LAN down, once every
     * [BLIND_BT_INTERVAL_MS] in case the laptop is in range but not advertising.
     */
    fun dialBt(present: Boolean, scanning: Boolean, lanUp: Boolean, lastBlindMs: Long, nowMs: Long): Boolean = when {
        present -> true
        lanUp -> false
        !scanning -> true
        else -> lastBlindMs == 0L || nowMs - lastBlindMs >= BLIND_BT_INTERVAL_MS
    }

    /**
     * Drop the BT standby when the laptop left range and another link carries the session. Only on real
     * presence information ([everSeen]): a laptop that never advertised keeps its BT link.
     */
    fun dropBtStandby(btUp: Boolean, otherLinkUp: Boolean, present: Boolean, everSeen: Boolean): Boolean =
        btUp && otherLinkUp && everSeen && !present
}

/** mDNS (§6.1): which announcements to dial, and which hosts to keep. */
object MdnsPolicy {
    const val MAX_HOSTS = 4

    /** Only the paired laptop's announcement: TXT `id` must match its device id (and `v`, if present, be 1). */
    fun accept(txtId: String?, txtV: String?, peerDeviceId: String?): Boolean =
        peerDeviceId != null && txtId == peerDeviceId && (txtV == null || txtV == "1")

    /**
     * Adds a resolved host (newest first). Hosts that already authenticated as the laptop ([verified]) are
     * never evicted, so a flood of copied announcements on the LAN can't push the real laptop out.
     */
    fun add(current: List<Pair<String, Int>>, host: Pair<String, Int>, verified: Set<Pair<String, Int>>, max: Int = MAX_HOSTS): List<Pair<String, Int>> {
        val all = (listOf(host) + current).distinct()
        val keep = all.filter { it in verified }
        val rest = all.filterNot { it in verified }.take((max - keep.size).coerceAtLeast(1))
        return keep + rest
    }
}

/**
 * Whether the laptop is in Bluetooth range, as a state rather than the time of the last event: the BLE scan
 * reports FIRST_MATCH once per advertiser address and MATCH_LOST when it goes away, the companion service
 * appeared/disappeared once each. Each source (an advertiser address, "cdm") is present from its found event
 * until its lost event. BLE sources also go stale after [STALE_MS] without a refresh (a MATCH_LOST that never
 * came: scan stopped, process restarted); the manager re-arms the scan after [REARM_MS] so a laptop still in
 * range is found again before that. The companion source has no staleness: the system tracks it and always
 * reports the disappearance.
 */
class PresenceTracker {
    companion object {
        const val CDM = "cdm"
        const val STALE_MS = 30 * 60_000L
        const val REARM_MS = 20 * 60_000L
    }

    private val sources = HashMap<String, Long>()
    /** Something ever said present (else "not present" means "no information", not "away"). */
    @Volatile var everSeen = false; private set

    @Synchronized fun found(source: String, nowMs: Long) { sources[source] = nowMs; everSeen = true }

    @Synchronized fun lost(source: String) { sources.remove(source) }

    /** Every source gone (Bluetooth off, unpair). */
    @Synchronized fun clear() { sources.clear() }

    @Synchronized fun present(nowMs: Long): Boolean = sources.any { (s, t) -> s == CDM || nowMs - t < STALE_MS }

    /**
     * True when the BLE presence is still believed but old enough that the scan should be restarted to get a
     * fresh FIRST_MATCH (only BLE sources, at most once per [REARM_MS] given [lastRearmMs]).
     */
    @Synchronized fun shouldRearm(nowMs: Long, lastRearmMs: Long): Boolean =
        nowMs - lastRearmMs >= REARM_MS && sources.any { (s, t) -> s != CDM && nowMs - t in REARM_MS until STALE_MS }
}

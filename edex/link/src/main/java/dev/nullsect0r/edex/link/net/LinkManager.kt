// SPDX-License-Identifier: AGPL-3.0-or-later
// Keeps the session connected over the best available link (PROTOCOL §6): LAN, then tailnet, then the relay.
// Re-evaluates on network changes; the laptop decides the active link with link.use. Also runs the adaptive
// keepalive (§5.4 v1.2), Wi-Fi Direct / hotspot on demand (§6.4, P2pController) and holds the relay only while
// it's useful (RelayPolicy, PLAN §3.7).
package dev.nullsect0r.edex.link.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Link
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull

/** What the settings page and the notification show. */
sealed interface LinkState {
    data object Unpaired : LinkState
    data object Offline : LinkState
    data class Connecting(val link: String) : LinkState
    data class Connected(val active: String, val links: List<String>) : LinkState
}

class LinkManager(
    private val context: Context,
    private val onMessage: (Envelope) -> Unit,
    private val onBinary: (JsonObject, ByteArray) -> Unit = { _, _ -> },
    private val features: () -> List<String> = { Link.PHONE_FEATURES },
    private val onReset: () -> Unit = {},
    private val onLinks: () -> Unit = {},
    /** A file transfer is running (keepalive stays short, the relay stays up for it). */
    private val transferActive: () -> Boolean = { false },
    /** The laptop revoked the pairing (pair.revoke): the runtime does the full unpair. */
    private val onRevoked: () -> Unit = {},
) {
    private val store = LinkStore.get(context)
    private val identity = DeviceIdentity.get(context)
    private val relay = RelayDialer(identity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EdexLink", "uncaught", e) })
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Re-evaluates the keepalive policy / p2p idle timer now. */
    private val policyWake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var screenOn = true
    @Volatile private var charging = false
    /** A pending reason to look at the relay (null: none). */
    private val relayTrigger = java.util.concurrent.atomic.AtomicReference<RelayPolicy.Trigger?>(null)
    /** A big transfer asked for the relay; kept while that transfer runs or moved bytes in the last minute. */
    @Volatile private var relayForBulk = false
    private fun bulkWantsRelay() = relayForBulk && (transferActive() || System.currentTimeMillis() - session.lastBulkMs < 60_000)
    @Volatile private var hadLinks = false
    private val mdnsHosts = MutableStateFlow<List<Pair<String, Int>>>(emptyList())
    /** LAN addresses that authenticated as the laptop: never pushed out of [mdnsHosts] by other announcements. */
    private val verifiedLan: MutableSet<Pair<String, Int>> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** After every link dropped: the next relay re-check (0: none) and how many were done (RelayPolicy). */
    @Volatile private var noLinkRetryAt = 0L
    @Volatile private var noLinkStep = 0
    /** Relay checks the loop has finished (or skipped), for the worker that waits on its own. */
    private val relayChecks = MutableStateFlow(0L)
    /** When the relay was last looked at (unlock / network triggers within [RelayPolicy.DEBOUNCE_MS] are dropped). */
    @Volatile private var lastRelayCheckMs = 0L
    /** Whether the local-network callback is registered (if not, LAN is dialled without knowing). */
    @Volatile private var localWatched = false
    /** Last Bluetooth dial while the laptop wasn't seen over BLE (DialPolicy). */
    @Volatile private var lastBlindBtMs = 0L
    /** link.* control frames, handled one at a time in arrival order (an offer and a close mustn't swap). */
    private val controls = Channel<Envelope>(64)

    private val _state = MutableStateFlow<LinkState>(if (store.peer.value == null) LinkState.Unpaired else LinkState.Offline)
    val state: StateFlow<LinkState> = _state

    val session: LinkSession = LinkSession(
        store, identity,
        phoneName = Build.MODEL ?: "Android phone",
        appVersion = "edex-launcher " + runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull(),
        onMessage = onMessage,
        onUnpaired = { runCatching { onRevoked() } },
        onLinksChanged = { linksChanged() },
        onControl = { _, env -> if (controls.trySend(env).isFailure) Log.w("EdexLink", "control queue full: dropped ${env.t}") },
        onBinary = { h, d, _ -> onBinary(h, d) },
        features = features,
        onReset = onReset,
        onActivity = { policyWake.trySend(Unit) },
        // The laptop's ping wakes the CPU; re-check the keepalive with the wall clock then (our own timers pause
        // in deep sleep, so a 2-minute "recent activity" window could otherwise hold 25 s for much longer).
        onPing = { policyWake.trySend(Unit) },
        keepRelay = { bulkWantsRelay() },
    )

    private fun linksChanged() {
        val has = session.openLinks().isNotEmpty()
        // Every link just went away: look at the relay (the laptop may still be online there), and a few more
        // times with backoff if it isn't there yet (RelayPolicy.noLinkRetryMs).
        if (hadLinks && !has) { noLinkStep = 0; noLinkRetryAt = 0; relayTrigger.compareAndSet(null, RelayPolicy.Trigger.NoLink) }
        if (has) noLinkRetryAt = 0
        hadLinks = has
        reschedulePeriodic()
        // mDNS only while there's no LAN link: an active discovery can hold the Wi-Fi multicast lock.
        val lanUp = session.has("lan")
        if (lanUp != mdnsPaused) { mdnsPaused = lanUp; scope.launch { if (lanUp) stopMdns() else startMdns() } }
        publish(); wake.trySend(Unit); policyWake.trySend(Unit)
        runCatching { onLinks() }
    }

    /** A link.p2p.* body for the log, without the Wi-Fi passphrase. */
    private fun p2pLogBody(b: JsonObject) = JsonObject(b.mapValues { (k, v) -> if (k == "passphrase") JsonPrimitive("***") else v })

    /** Wi-Fi Direct / hotspot for bulk (§6.4). */
    private val p2pRadio = AndroidP2pRadio(context)
    private val p2p: P2pController = P2pController(p2pRadio, object : P2pHost {
        override fun send(t: String, b: JsonObject) { Log.d("EdexLink", "p2p: -> $t ${p2pLogBody(b)}"); session.sendControl(t, b) }
        override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean {
            val peer = store.peer.value ?: return false
            _state.value = LinkState.Connecting("p2p")
            val t = timeoutMs.coerceIn(500, Int.MAX_VALUE.toLong()).toInt()
            return runCatching { session.attach(TcpDialer.dial(LinkTls(identity, peer.fp), "p2p", host, port, timeoutMs = minOf(4000, t), handshakeMs = minOf(5_000, t))); true }
                .onFailure { Log.d("EdexLink", "p2p $host: ${it.message}") }.getOrDefault(false).also { publish() }
        }
        override fun hasLink() = session.has("p2p")
        override fun closeLink() = session.closeLink("p2p")
        override fun enabled() = "p2p" !in disabled() && P2pLink.supported()
        override fun nowMs() = System.currentTimeMillis()
        override fun lastP2pBulkMs() = session.lastP2pBulkMs
        override fun hotspotWouldDropLink() = (session.openLinks() - "bt" - "p2p").isNotEmpty() && P2pLink.hotspotStopsWifi(context)
    })

    /**
     * For a big file while only Bluetooth is up (FileTransfers): raise the hotspot and/or bring the relay up,
     * waiting up to 30 s for each.
     */
    private suspend fun raiseFastLink(tryP2p: Boolean, tryRelay: Boolean) {
        if (tryP2p) p2p.raiseForBulk()
        if (tryRelay && "relay" !in disabled()) {
            relayForBulk = true
            relayTrigger.set(RelayPolicy.Trigger.Bulk)
            wake.trySend(Unit)
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline && !session.has("relay")) delay(500)
            if (!session.has("relay")) relayForBulk = false
        }
    }

    /** Unlock, network change, the periodic worker: look at the relay if nothing else is up. */
    fun requestRelayCheck(trigger: RelayPolicy.Trigger) {
        relayTrigger.compareAndSet(null, trigger)
        wake.trySend(Unit)
    }

    /** CompanionDeviceManager says the laptop left Bluetooth range: the loop drops the BT standby unless BLE still sees it. */
    fun onCompanionGone() {
        BlePresence.markLost()
        wake.trySend(Unit)
    }

    fun onCompanionSeen() { BlePresence.markSeen(); wake.trySend(Unit) }

    /** Same handling, separate registration (exported: see start()). */
    private val systemAppReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) = receiver.onReceive(c, intent)
    }

    private val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            when (intent.action) {
                android.content.Intent.ACTION_SCREEN_ON -> { screenOn = true; policyWake.trySend(Unit); wake.trySend(Unit) }
                android.content.Intent.ACTION_SCREEN_OFF -> { screenOn = false; policyWake.trySend(Unit) }
                android.content.Intent.ACTION_POWER_CONNECTED -> { charging = true; reschedulePeriodic() }
                android.content.Intent.ACTION_POWER_DISCONNECTED -> { charging = false; reschedulePeriodic() }
                android.content.Intent.ACTION_USER_PRESENT -> requestRelayCheck(RelayPolicy.Trigger.Unlock)
                android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    // The adapter's scans die when Bluetooth goes off: register again once it's back on.
                    when (intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                        android.bluetooth.BluetoothAdapter.STATE_ON -> {
                            BlePresence.start(context)
                            // Bluetooth just came on: one dial now instead of waiting out the blind-dial interval
                            // (a laptop that doesn't advertise over BLE would otherwise wait up to 10 min).
                            lastBlindBtMs = 0L
                        }
                        android.bluetooth.BluetoothAdapter.STATE_OFF -> BlePresence.adapterOff()
                    }
                    wake.trySend(Unit)
                }
            }
        }
    }

    private fun publish() {
        val a = session.active
        _state.value = when {
            store.peer.value == null -> LinkState.Unpaired
            a != null && !a.isClosed -> LinkState.Connected(a.link, session.linkTypes)
            else -> LinkState.Offline
        }
    }

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { requestRelayCheck(RelayPolicy.Trigger.Network) }
        override fun onLost(network: Network) { wake.trySend(Unit) }
    }

    /**
     * Local networks (Wi-Fi or Ethernet, never the VPN), watched directly: with Tailscale on, the default
     * network is the VPN and doesn't change when the phone joins another Wi-Fi. Any change of local network
     * or of its addresses restarts mDNS, forgets old mDNS hits and dials again. LAN sockets are bound to it.
     */
    @Volatile private var localNet: Network? = null
    private val localAddrs = java.util.concurrent.ConcurrentHashMap<Network, List<java.net.InetAddress>>()
    private val localCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { localNet = network; localChanged() }
        override fun onLost(network: Network) {
            localAddrs.remove(network)
            if (localNet == network) localNet = null
            localChanged()
        }
        override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
            val addrs = lp.linkAddresses.map { it.address }
            if (localAddrs.put(network, addrs) != addrs) { localNet = network; localChanged() }
        }
    }

    @Volatile private var mdnsPaused = false

    private fun localChanged() {
        mdnsHosts.value = emptyList()
        scope.launch { stopMdns(); if (!mdnsPaused) startMdns() }
        wake.trySend(Unit)
    }

    private var nsd: NsdManager.DiscoveryListener? = null

    fun start() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        runCatching { cm.registerDefaultNetworkCallback(netCallback) }
        localWatched = runCatching {
            cm.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), localCallback)
        }.isSuccess
        startMdns()
        BlePresence.onChange = { wake.trySend(Unit) }
        BlePresence.start(context)
        scope.launch { loop() }
        scope.launch {
            for (env in controls) {
                if (env.t.startsWith("link.p2p.")) Log.d("EdexLink", "p2p: <- ${env.t} ${p2pLogBody(env.b)}")
                runCatching { if (env.t == "link.candidates") p2p.onCandidates(env.b) else p2p.onControl(env.t, env.b) }
                    .onFailure { Log.w("EdexLink", "control ${env.t}", it) }
                policyWake.trySend(Unit)
            }
        }
        // Switching a transport off under Advanced closes its link now (and on again wakes dialing).
        scope.launch {
            dev.nullsect0r.edex.link.LinkSettings.get(context).disabledTransports.collect {
                disabled().forEach { l -> session.closeLink(l) }
                wake.trySend(Unit)
            }
        }
        session.fastLinkRaiser = { p, r -> raiseFastLink(p, r) }
        screenOn = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        ContextCompat.registerReceiver(context, receiver, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.content.Intent.ACTION_POWER_CONNECTED); addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        // USER_PRESENT comes from SystemUI and the adapter state from the Bluetooth process, not the system uid: a
        // not-exported receiver never gets them. Both are protected broadcasts, so exporting doesn't let apps spoof them.
        ContextCompat.registerReceiver(context, systemAppReceiver, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_USER_PRESENT); addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }, ContextCompat.RECEIVER_EXPORTED)
        relayTrigger.set(RelayPolicy.Trigger.Start)
        charging = context.getSystemService(android.os.BatteryManager::class.java)?.isCharging ?: false
        reschedulePeriodic()
        scope.launch { keepaliveLoop() }
        // Wi-Fi Direct / hotspot switched off under Advanced: drop it now.
        scope.launch {
            dev.nullsect0r.edex.link.LinkSettings.get(context).disabledTransports.collect { if ("p2p" in disabled()) p2p.shutdown() }
        }
    }

    /** The relay-check job's period follows charging and whether any link is up (RelayPolicy.periodicMinutes). */
    private fun reschedulePeriodic() {
        if (store.peer.value == null) return
        RelayCheckWorker.schedule(context, RelayPolicy.periodicMinutes(charging, session.openLinks().isNotEmpty()))
    }

    private fun policyInputs() = KeepalivePolicy.Inputs(screenOn, runCatching { transferActive() }.getOrDefault(false), session.lastFeatureMs)

    /**
     * Pings on the current interval and re-evaluates it on every event (screen, transfer, feature message):
     * 25 s while active, 240 s idle; each change is sent to the laptop as link.policy. Also runs the p2p
     * idle timer while a group or hotspot is up.
     */
    private suspend fun keepaliveLoop() {
        var lastPing = System.currentTimeMillis()
        while (scope.isActive) {
            val now = System.currentTimeMillis()
            val inputs = policyInputs()
            session.setKeepalive(KeepalivePolicy.intervalS(inputs, now))
            if (now - lastPing >= session.keepaliveS * 1000) { session.keepalive(); lastPing = now }
            p2p.tick()
            var wait = session.keepaliveS * 1000 - (now - lastPing)
            KeepalivePolicy.msUntilChange(inputs, now)?.let { wait = minOf(wait, it + 50) }
            if (p2p.busy || relayForBulk) wait = minOf(wait, 5_000)
            if (relayForBulk && !bulkWantsRelay()) { relayForBulk = false; wake.trySend(Unit) }
            withTimeoutOrNull(wait.coerceAtLeast(100)) { policyWake.receive() }
        }
    }

    /** Debug/test view of the policy, for logs. */
    val keepaliveS: Long get() = session.keepaliveS

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { context.unregisterReceiver(systemAppReceiver) }
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) }
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(localCallback) }
        stopMdns()
        BlePresence.onChange = null
        BlePresence.stop(context)
        // The idle timer dies with the scope: drop a group / hotspot now rather than leave it up.
        runCatching { p2p.shutdownNow() }
        session.closeAll()
        session.shutdown()
        scope.cancel()
    }

    @Synchronized private fun startMdns() {
        val nm = context.getSystemService(NsdManager::class.java) ?: return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String?, e: Int) {}
            override fun onStopDiscoveryFailed(t: String?, e: Int) {}
            override fun onDiscoveryStarted(t: String?) {}
            override fun onDiscoveryStopped(t: String?) {}
            override fun onServiceLost(info: NsdServiceInfo?) {}
            @Suppress("DEPRECATION")
            override fun onServiceFound(info: NsdServiceInfo) {
                nm.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo?, e: Int) {}
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        val id = i.attributes["id"]?.toString(Charsets.UTF_8)
                        val v = i.attributes["v"]?.toString(Charsets.UTF_8)
                        val host = i.host?.hostAddress ?: return
                        if (!MdnsPolicy.accept(id, v, store.peer.value?.deviceId)) return
                        mdnsHosts.value = MdnsPolicy.add(mdnsHosts.value, host to i.port, verifiedLan)
                        wake.trySend(Unit)
                    }
                })
            }
        }
        runCatching { nm.discoverServices(Link.MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, l); nsd = l }
    }

    @Synchronized private fun stopMdns() {
        nsd?.let { l -> runCatching { context.getSystemService(NsdManager::class.java)?.stopServiceDiscovery(l) } }
        nsd = null
    }

    private fun btAddress(peer: Peer): Pair<String, Int>? {
        val c = peer.candidates?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return null
        val bt = c["bt"] as? JsonObject ?: return null
        val addr = bt["addr"]?.jsonPrimitive?.content ?: return null
        return addr to (bt["psm"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    private fun candidates(peer: Peer): Triple<List<LinkCandidate>, List<LinkCandidate>, String?> =
        linkCandidates(peer.candidates, peer.hosts, peer.port, peer.relay, mdnsHosts.value)

    private fun vpnUp(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }

    private fun disabled(): Set<String> = dev.nullsect0r.edex.link.LinkSettings.get(context).disabledTransports.value.map {
        when (it) {
            dev.nullsect0r.edex.link.LinkSettings.Transport.Lan -> "lan"
            dev.nullsect0r.edex.link.LinkSettings.Transport.Tailnet -> "tailnet"
            dev.nullsect0r.edex.link.LinkSettings.Transport.Relay -> "relay"
            dev.nullsect0r.edex.link.LinkSettings.Transport.Bluetooth -> "bt"
            dev.nullsect0r.edex.link.LinkSettings.Transport.WifiDirect -> "p2p"
        }
    }.toSet()

    private val rank = mapOf("lan" to 0, "bt" to 0, "tailnet" to 1, "relay" to 2)

    /** Tries to add the best missing link; backs off 1 s → 60 s, reset by network/presence events. */
    private suspend fun loop() {
        var backoff = 1000L
        while (scope.isActive) {
            val peer = store.peer.value
            if (peer == null || forgetting) { publish(); wake.receive(); continue }
            noLinkRetryAt.let { at -> if (at > 0 && System.currentTimeMillis() >= at) { noLinkRetryAt = 0; relayTrigger.compareAndSet(null, RelayPolicy.Trigger.NoLink) } }
            val tls = LinkTls(identity, peer.fp)
            val (lan, tail, relayUrl) = candidates(peer)
            val off = disabled()
            val activeRank = session.active?.let { rank[it.link] } ?: 99
            var added = false
            // LAN first, then tailnet, then the relay; only links better than the active one.
            val lanPossible = "lan" !in off && DialPolicy.dialLan(localWatched, localNet != null)
            if (DialPolicy.wantLan(session.active?.link) && lanPossible && !session.has("lan")) added = tryTcp(tls, lan)
            // Bluetooth rides along with LAN as hot standby (or carries the session alone): dialled while the
            // laptop is in range (BLE / companion presence), or when there is no LAN link.
            val bt = btAddress(peer)
            val nowMs = System.currentTimeMillis()
            BlePresence.rearmIfStale(context, nowMs)
            val present = BlePresence.present(nowMs)
            if ("bt" !in off && bt != null && !session.has("bt") && btJob?.isActive != true && BtLink.available(context) &&
                DialPolicy.dialBt(present, BlePresence.scanning, session.has("lan"), lastBlindBtMs, nowMs)) {
                if (!present) lastBlindBtMs = nowMs
                dialBt(tls, bt)
            } else if (DialPolicy.dropBtStandby(session.has("bt"), session.openLinks().any { it != "bt" }, present, BlePresence.presence.everSeen)) {
                session.closeLink("bt") // the laptop left range (MATCH_LOST / companion gone): drop the standby
            }
            // Tailscale addresses are reachable only through the VPN: without it the SYNs just wake the radio.
            if (!added && activeRank > 1 && "tailnet" !in off && !session.has("tailnet") && tail.isNotEmpty() && vpnUp())
                added = tryTcp(tls, tail)
            // The relay: held only while useful (RelayPolicy). Let go once something else is up and no transfer
            // needs it; otherwise look at it only on a trigger (start, unlock, network change, periodic worker,
            // all links lost, a big transfer), never by polling with a socket open.
            val others = session.openLinks() - "relay"
            if (session.has("relay") && RelayPolicy.shouldRelease(others, bulkWantsRelay(), session.active?.link == "relay")) {
                Log.d("EdexLink", "relay: released (other links: $others)")
                session.closeLink("relay")
            }
            val trigger = relayTrigger.get()
            // Unpaired (or revoked) while dialling above: don't touch the relay with the old pair.
            if (store.peer.value == null || forgetting) continue
            if (trigger != null && (!added || trigger == RelayPolicy.Trigger.Bulk)) {
                relayTrigger.compareAndSet(trigger, null)
                val now = session.openLinks() - "relay"
                if (relayUrl != null && RelayPolicy.shouldCheck(trigger, now, session.has("relay"), "relay" !in off) &&
                    !RelayPolicy.debounced(trigger, lastRelayCheckMs, System.currentTimeMillis())) {
                    lastRelayCheckMs = System.currentTimeMillis()
                    added = checkRelay(trigger, tls, peer, relayUrl) || added
                    if (trigger == RelayPolicy.Trigger.NoLink && session.openLinks().isEmpty())
                        RelayPolicy.noLinkRetryMs(noLinkStep)?.let { noLinkStep++; noLinkRetryAt = System.currentTimeMillis() + it }
                }
                relayChecks.value++
            }
            publish()
            if (added) backoff = 1000L
            // Connected on the best tier: idle. Connected on a worse tier: probe better links every 60 s (5 min with
            // the screen off). Nothing up: back off to 60 s (5 min with the screen off); events reset it.
            val wait = DialPolicy.loopWaitMs(
                bestTier = DialPolicy.bestTier(session.active?.link, lanPossible && lan.isNotEmpty()), connected = session.active != null,
                added = added, backoffMs = backoff, screenOn = screenOn,
            ).also { if (session.active == null && !added) backoff = DialPolicy.nextBackoffMs(backoff, screenOn) }
            val retryIn = noLinkRetryAt.takeIf { it > 0 }?.let { (it - System.currentTimeMillis()).coerceAtLeast(100) }
            withTimeoutOrNull(if (retryIn != null) minOf(wait, retryIn) else wait) { wake.receive() }?.let { backoff = 1000L }
        }
    }

    /** The Bluetooth dial in flight (at most one), off the loop so LAN/tailnet/relay keep dialling meanwhile. */
    @Volatile private var btJob: Job? = null

    /**
     * Dials Bluetooth in its own job: RFCOMM/L2CAP connect, the GATT read and TLS are bounded in BtLink, the
     * laptop's hello here. A link that comes up wakes the loop through onLinksChanged; a failure doesn't (the
     * loop's backoff paces the next try).
     */
    private fun dialBt(tls: LinkTls, bt: Pair<String, Int>) {
        btJob = scope.launch {
            val ok = runCatching {
                val conn = BtLink.dial(context, tls, bt.first, bt.second, onPsm = { if (it != bt.second) store.setBtPsm(it) })
                try { Watchdog.guard(BtLink.HELLO_TIMEOUT_MS, "hello over Bluetooth", { conn.close() }) { session.attach(conn) } }
                catch (e: Exception) { conn.close(); throw e }
                true
            }.onFailure { Log.d("EdexLink", "bt: ${it.message}") }.getOrDefault(false)
            if (!ok) publish()
        }
    }

    /** Joins the pair on the relay for a moment; keeps the link only if the laptop is there and it's useful. */
    private fun checkRelay(trigger: RelayPolicy.Trigger, tls: LinkTls, peer: Peer, relayUrl: String): Boolean {
        Log.d("EdexLink", "relay: check ($trigger)")
        _state.value = LinkState.Connecting("relay")
        return runCatching {
            // The relay activates a pair only when both sides registered; join before that fails.
            if (!peer.relayRegistered) { if (relay.register(relayUrl, peer.pairId, peer.fp)) store.setRelayRegistered(true) else error("relay pair not active yet") }
            // Returns only when the laptop is present (TLS ran); otherwise times out: laptop not on the relay.
            // A look, not a hold: when the relay says the laptop isn't there, close at once instead of waiting
            // (the no-link re-checks and the next trigger cover a laptop that joins later). A big transfer waits.
            val conn = relay.connect(relayUrl, tls, peer.pairId, waitS = RelayPolicy.CHECK_WAIT_S,
                giveUpIfAbsent = trigger != RelayPolicy.Trigger.Bulk)
            if (!RelayPolicy.keepAfterCheck(true, session.openLinks() - "relay", bulkWantsRelay())) {
                Log.d("EdexLink", "relay: laptop present but not needed"); conn.close(); return@runCatching false
            }
            session.attach(conn); Log.d("EdexLink", "relay: holding (laptop present)"); true
        }.onFailure {
            Log.d("EdexLink", "relay: not held (${it.message})")
            // The relay lost or never activated our registration: register again next time.
            if (it.message?.contains("not_registered") == true) store.setRelayRegistered(false)
        }.getOrDefault(false)
    }

    private fun tryTcp(tls: LinkTls, list: List<LinkCandidate>): Boolean {
        for (c in list) {
            if (forgetting) return false
            _state.value = LinkState.Connecting(c.link)
            val net = if (c.link == "lan") localNet else null
            val ok = runCatching { session.attach(TcpDialer.dial(tls, c.link, c.host, c.port, network = net)); true }
                .onFailure { Log.d("EdexLink", "${c.link} ${c.host}: ${it.message}") }.getOrDefault(false)
            if (ok) { if (c.link == "lan") verifiedLan += c.host to c.port; return true }
        }
        return false
    }

    /** Suspends until the loop has finished a relay check requested after this call (or skipped it). */
    suspend fun awaitRelayCheck() {
        val before = relayChecks.value
        relayChecks.first { it > before }
    }

    /**
     * Unpair: tell the laptop (reliable), drop the relay registration and every local trace. With no link up,
     * waits up to [reachMs] for one (the loop dials, and looks at the relay) so pair.revoke has a way out.
     */
    /** Set once pair.revoke went out: the dial loop stops dialling (see [forget]). */
    @Volatile private var forgetting = false

    suspend fun forget(notifyLaptop: Boolean = true, reachMs: Long = 0) {
        val peer = store.peer.value
        if (notifyLaptop && peer != null) {
            if (session.active.let { it == null || it.isClosed } && reachMs > 0) {
                requestRelayCheck(RelayPolicy.Trigger.Start)
                withTimeoutOrNull(reachMs) { while (session.active.let { it == null || it.isClosed }) delay(250) }
            }
            if (session.active.let { it != null && !it.isClosed }) {
                // The laptop closes the link when pair.revoke arrives: the dial loop mustn't redial it meanwhile
                // (with the pairing it just revoked, and the identity that's about to be deleted).
                forgetting = true
                runCatching { session.send("pair.revoke", JsonObject(emptyMap())); delay(800) }
            }
            else Log.i("EdexLink", "unpair: laptop not reachable, it keeps the pairing until removed there")
        }
        val relayUrl = Link.safeRelay(peer?.relay)
        if (peer != null && relayUrl != null && peer.relayRegistered) runCatching { relay.unregister(relayUrl, peer.pairId) }
        // Forget the peer before closing: a closed link wakes the dial loop, which must find nothing to dial
        // (it otherwise redials the laptop with the identity that's about to be deleted).
        store.clear()
        forgetting = false // nothing left to dial now; a new pairing on this manager dials again
        runCatching { p2p.shutdown() }
        session.closeAll()
        peer?.let { p -> btAddress(p)?.let { runCatching { BtLink.unbond(context, it.first) } } }
        runCatching { p2pRadio.leaveGroup() } // any group this app still holds
        RelayCheckWorker.cancel(context)
        publish()
    }
}

internal data class LinkCandidate(val link: String, val host: String, val port: Int)

/**
 * LAN candidates (mDNS hits, then the laptop's link.candidates, then non-tailnet QR hosts), tailnet candidates
 * (link.candidates, then tailnet QR hosts) and the relay URL (link.candidates, else the QR code's; only wss://,
 * and if a relay was named but none is wss://, the built-in relay).
 */
internal fun linkCandidates(
    candidatesJson: String?, qrHostList: String, qrPort: Int, qrRelay: String?, mdns: List<Pair<String, Int>>,
): Triple<List<LinkCandidate>, List<LinkCandidate>, String?> {
    val c = candidatesJson?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() }
    fun list(key: String) = (c?.get(key) as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
        val o = it as? JsonObject ?: return@mapNotNull null
        val h = o["host"]?.jsonPrimitive?.content ?: return@mapNotNull null
        LinkCandidate(key, h, o["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT)
    } ?: emptyList()
    val qrHosts = qrHostList.split(',').filter { it.isNotBlank() }
    val isTailnet = ::isTailnetHost
    val lan = mdns.map { LinkCandidate("lan", it.first, it.second) } + list("lan") +
        qrHosts.filterNot(isTailnet).map { LinkCandidate("lan", it, qrPort) }
    val tail = list("tailnet") + qrHosts.filter(isTailnet).map { LinkCandidate("tailnet", it, qrPort) }
    val named = (c?.get("relay") as? JsonObject)?.get("url")?.jsonPrimitive?.content
    val relayUrl = Link.safeRelay(named) ?: Link.safeRelay(qrRelay) ?: Link.RELAY_URL.takeIf { named != null || qrRelay != null }
    return Triple(lan.distinct(), tail.distinct(), relayUrl)
}

/** Tailscale addresses: 100.64.0.0/10, fd7a:115c:a1e0::/48, MagicDNS *.ts.net. */
internal fun isTailnetHost(h: String): Boolean {
    val l = h.lowercase().trim('[', ']')
    if (l.endsWith(".ts.net") || l.startsWith("fd7a:115c:a1e0:")) return true
    val p = l.split('.'); if (p.size != 4) return false
    val a = p[0].toIntOrNull(); val b = p[1].toIntOrNull()
    return a == 100 && b != null && b in 64..127
}

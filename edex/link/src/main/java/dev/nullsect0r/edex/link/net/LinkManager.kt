// SPDX-License-Identifier: AGPL-3.0-or-later
// Keeps the session connected over the best available link (PROTOCOL §6): LAN, then tailnet, then the relay.
// Re-evaluates on network changes; the laptop decides the active link with link.use.
package dev.nullsect0r.edex.link.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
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
) {
    private val store = LinkStore.get(context)
    private val identity = DeviceIdentity.get(context)
    private val relay = RelayDialer(identity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EdexLink", "uncaught", e) })
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mdnsHosts = MutableStateFlow<List<Pair<String, Int>>>(emptyList())

    private val _state = MutableStateFlow<LinkState>(if (store.peer.value == null) LinkState.Unpaired else LinkState.Offline)
    val state: StateFlow<LinkState> = _state

    val session = LinkSession(
        store, identity,
        phoneName = Build.MODEL ?: "Android phone",
        appVersion = "edex-launcher " + runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull(),
        onMessage = onMessage,
        onUnpaired = { scope.launch { forget(notifyLaptop = false) } },
        onLinksChanged = { publish(); wake.trySend(Unit); runCatching { onLinks() } },
        onControl = { _, env -> if (env.t == "link.p2p.offer") scope.launch { onP2pOffer(env.b) } },
        onBinary = { h, d, _ -> onBinary(h, d) },
        features = features,
        onReset = onReset,
    )

    private suspend fun onP2pOffer(b: JsonObject) {
        if ("p2p" in disabled() || b["mode"]?.jsonPrimitive?.content != "p2p") {
            session.sendControl("link.p2p.result", kotlinx.serialization.json.buildJsonObject {
                put("ok", kotlinx.serialization.json.JsonPrimitive(false)); put("error", kotlinx.serialization.json.JsonPrimitive("unsupported"))
            }); return
        }
        val err = P2pLink.join(context, b)
        session.sendControl("link.p2p.result", kotlinx.serialization.json.buildJsonObject {
            put("ok", kotlinx.serialization.json.JsonPrimitive(err == null)); err?.let { put("error", kotlinx.serialization.json.JsonPrimitive(it)) }
        })
        wake.trySend(Unit)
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
        override fun onAvailable(network: Network) { wake.trySend(Unit) }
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

    private fun localChanged() {
        mdnsHosts.value = emptyList()
        scope.launch { stopMdns(); startMdns() }
        wake.trySend(Unit)
    }

    private var nsd: NsdManager.DiscoveryListener? = null

    fun start() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        runCatching { cm.registerDefaultNetworkCallback(netCallback) }
        runCatching {
            cm.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), localCallback)
        }
        startMdns()
        BlePresence.onSeen = { wake.trySend(Unit) }
        BlePresence.start(context)
        scope.launch { loop() }
        // Switching a transport off under Advanced closes its link now (and on again wakes dialing).
        scope.launch {
            dev.nullsect0r.edex.link.LinkSettings.get(context).disabledTransports.collect {
                disabled().forEach { l -> session.closeLink(l) }
                wake.trySend(Unit)
            }
        }
        scope.launch { while (isActive) { delay(session.keepaliveS * 1000); session.keepalive() } }
    }

    fun stop() {
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) }
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(localCallback) }
        stopMdns()
        BlePresence.onSeen = null
        BlePresence.stop(context)
        session.closeAll()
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
                        val host = i.host?.hostAddress ?: return
                        if (id != null && id != store.peer.value?.deviceId) return
                        mdnsHosts.value = (listOf(host to i.port) + mdnsHosts.value).distinct().take(4)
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

    private data class Candidate(val link: String, val host: String, val port: Int)

    private fun btAddress(peer: Peer): Pair<String, Int>? {
        val c = peer.candidates?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return null
        val bt = c["bt"] as? JsonObject ?: return null
        val addr = bt["addr"]?.jsonPrimitive?.content ?: return null
        return addr to (bt["psm"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    private fun p2pCandidates(peer: Peer): List<Candidate> {
        val c = peer.candidates?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return emptyList()
        return (c["p2p"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            Candidate("p2p", o["host"]?.jsonPrimitive?.content ?: return@mapNotNull null, o["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT)
        } ?: emptyList()
    }

    private fun candidates(peer: Peer): Triple<List<Candidate>, List<Candidate>, String?> {
        val c = peer.candidates?.let { runCatching { Link.json.parseToJsonElement(it).jsonObject }.getOrNull() }
        fun list(key: String) = (c?.get(key) as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val h = o["host"]?.jsonPrimitive?.content ?: return@mapNotNull null
            Candidate(key, h, o["port"]?.jsonPrimitive?.intOrNull ?: Link.PORT)
        } ?: emptyList()
        val qrHosts = peer.hosts.split(',').filter { it.isNotBlank() }
        val isTailnet = ::isTailnetHost
        val lan = mdnsHosts.value.map { Candidate("lan", it.first, it.second) } + list("lan") +
            qrHosts.filterNot(isTailnet).map { Candidate("lan", it, peer.port) }
        val tail = list("tailnet") + qrHosts.filter(isTailnet).map { Candidate("tailnet", it, peer.port) }
        val relayUrl = (c?.get("relay") as? JsonObject)?.get("url")?.jsonPrimitive?.content ?: peer.relay
        return Triple(lan.distinct(), tail.distinct(), relayUrl)
    }

    /** Tailscale addresses: 100.64.0.0/10, fd7a:115c:a1e0::/48, MagicDNS *.ts.net. */
    private fun isTailnetHost(h: String): Boolean {
        val l = h.lowercase().trim('[', ']')
        if (l.endsWith(".ts.net") || l.startsWith("fd7a:115c:a1e0:")) return true
        val p = l.split('.'); if (p.size != 4) return false
        val a = p[0].toIntOrNull(); val b = p[1].toIntOrNull()
        return a == 100 && b != null && b in 64..127
    }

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
            if (peer == null) { publish(); wake.receive(); continue }
            val tls = LinkTls(identity, peer.fp)
            val (lan, tail, relayUrl) = candidates(peer)
            val off = disabled()
            val activeRank = session.active?.let { rank[it.link] } ?: 99
            var added = false
            // LAN first, then tailnet, then the relay; only links better than the active one.
            if (activeRank > 0 && "lan" !in off && !session.has("lan")) added = tryTcp(tls, lan)
            // Bluetooth rides along with LAN as hot standby (or carries the session alone): dialled when the
            // laptop was seen over BLE in the last 10 min, or when there is no LAN link.
            val bt = btAddress(peer)
            val seenRecently = System.currentTimeMillis() - BlePresence.lastSeen < 600_000
            if ("bt" !in off && bt != null && !session.has("bt") && BtLink.available(context) && (seenRecently || !session.has("lan"))) {
                _state.value = LinkState.Connecting("bt")
                val ok = runCatching { session.attach(BtLink.dial(context, tls, bt.first, bt.second)); true }
                    .onFailure { Log.d("EdexLink", "bt: ${it.message}") }.getOrDefault(false)
                added = added || ok
            } else if (session.has("bt") && session.has("lan") && !seenRecently && BlePresence.lastSeen > 0) {
                session.closeLink("bt") // no BLE sighting for 10 min: drop the standby to save power
            }
            // Wi-Fi Direct for bulk, once the laptop announced its address on the P2P group.
            if ("p2p" !in off && !session.has("p2p")) p2pCandidates(peer).takeIf { it.isNotEmpty() }?.let { added = tryTcp(tls, it) || added }
            if (!added && activeRank > 1 && "tailnet" !in off && !session.has("tailnet") && (tail.isNotEmpty() && (vpnUp() || !session.has("lan"))))
                added = tryTcp(tls, tail)
            if (!added && session.active == null && "relay" !in off && relayUrl != null && !session.has("relay")) {
                _state.value = LinkState.Connecting("relay")
                added = runCatching {
                    // The relay activates a pair only when both sides registered; join before that fails.
                    if (!peer.relayRegistered) { if (relay.register(relayUrl, peer.pairId, peer.fp)) store.setRelayRegistered(true) else error("relay pair not active yet") }
                    session.attach(relay.connect(relayUrl, tls, peer.pairId, waitS = 20)); true
                }.onFailure {
                    Log.d("EdexLink", "relay: ${it.message}")
                    // The relay lost or never activated our registration: register again next time.
                    if (it.message?.contains("not_registered") == true) store.setRelayRegistered(false)
                }.getOrDefault(false)
            }
            publish()
            if (added) backoff = 1000L
            // Connected on the best tier: idle. Connected on a worse tier: probe better links every 60 s.
            val wait = when {
                session.active?.let { rank[it.link] == 0 } == true -> 300_000L
                session.active != null -> 60_000L
                added -> 5_000L
                else -> backoff.also { backoff = (backoff * 2).coerceAtMost(60_000L) }
            }
            withTimeoutOrNull(wait) { wake.receive() }?.let { backoff = 1000L }
        }
    }

    private fun tryTcp(tls: LinkTls, list: List<Candidate>): Boolean {
        for (c in list) {
            _state.value = LinkState.Connecting(c.link)
            val net = if (c.link == "lan") localNet else null
            val ok = runCatching { session.attach(TcpDialer.dial(tls, c.link, c.host, c.port, network = net)); true }
                .onFailure { Log.d("EdexLink", "${c.link} ${c.host}: ${it.message}") }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** Unpair: tell the laptop (reliable), drop the relay registration and every local trace. */
    suspend fun forget(notifyLaptop: Boolean = true) {
        val peer = store.peer.value
        if (notifyLaptop) runCatching { session.send("pair.revoke", JsonObject(emptyMap())); delay(800) }
        if (peer?.relay != null && peer.relayRegistered) runCatching { relay.unregister(peer.relay, peer.pairId) }
        session.closeAll()
        peer?.let { p -> btAddress(p)?.let { BtLink.unbond(context, it.first) } }
        P2pLink.leave(context)
        store.clear()
        publish()
    }
}

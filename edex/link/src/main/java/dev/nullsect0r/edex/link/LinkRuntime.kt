// SPDX-License-Identifier: AGPL-3.0-or-later
// The live link while the foreground service runs: connection manager + session + status.
package dev.nullsect0r.edex.link

import android.content.Context
import android.util.Log
import dev.nullsect0r.edex.link.net.LinkManager
import dev.nullsect0r.edex.link.net.LinkState
import dev.nullsect0r.edex.link.net.LinkStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

object LinkRuntime {
    @Volatile private var manager: LinkManager? = null
    @Volatile private var status: LinkStatus? = null
    @Volatile var features: dev.nullsect0r.edex.link.features.LinkFeatures? = null; private set
    @Volatile private var app: Context? = null
    private var mirror: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w("EdexLink", "runtime", e) })

    /**
     * Start and stop run here, one after the other, never on the main thread: setting up the link touches the
     * KeyStore, SQLite, the package manager and a dozen system services, and stopping closes sockets (a TLS close
     * over Bluetooth can block). One thread keeps a stop queued behind the start it undoes.
     */
    private val lifecycleExecutor = Executors.newSingleThreadExecutor { Thread(it, "edex-link-lifecycle").apply { isDaemon = true } }
    val lifecycle = lifecycleExecutor.asCoroutineDispatcher()

    /**
     * The connection state. One flow for the whole process (mirrors the running manager's), so a screen that
     * started collecting before the service came up still sees it connect.
     */
    private val _state = MutableStateFlow<LinkState>(LinkState.Offline)
    val state: StateFlow<LinkState> = _state

    fun paired(context: Context) = LinkStore.get(context).peer.value != null

    @Synchronized fun start(context: Context) {
        if (manager != null) return
        val app = context.applicationContext
        this.app = app
        lateinit var f: dev.nullsect0r.edex.link.features.LinkFeatures
        val m = LinkManager(app,
            onMessage = { f.onMessage(it) },
            onBinary = { h, d -> f.onBinary(h, d) },
            features = { f.announced() },
            onReset = { f.onReset(); status?.resend() },
            onLinks = { val up = manager?.session?.active != null; f.onLinksChanged(up); status?.onLinksChanged(up) },
            transferActive = { f.files.busy() },
            onRevoked = { scope.launch { unpair(app, notifyLaptop = false) } },
        )
        f = dev.nullsect0r.edex.link.features.LinkFeatures(app, m.session)
        features = f
        manager = m
        mirror = scope.launch { m.state.collect { _state.value = it } }
        m.start()
        f.start()
        status = LinkStatus(app, m.session).also { it.start() }
        runCatching { LinkCompanion.observeAll(app) }
    }

    /**
     * For share/clipboard/widget entry points: the service starts asynchronously, so bring the runtime up now.
     * Only when the service could be started: a runtime without its service would never be stopped (it holds
     * network callbacks, a BLE scan, sockets and threads until the process dies).
     */
    fun ensure(context: Context): dev.nullsect0r.edex.link.features.LinkFeatures? {
        features?.let { return it }
        if (!paired(context)) return null
        if (runCatching { LinkService.start(context) }.isFailure) return null
        start(context)
        return features
    }

    /** Stops on [lifecycle], after any start still queued there. */
    fun stopAsync() { lifecycleExecutor.execute { runCatching { stop() }.onFailure { Log.w("EdexLink", "stop", it) } } }

    @Synchronized fun stop() {
        val m = manager ?: return
        mirror?.cancel(); mirror = null
        runCatching { status?.stop() }; status = null
        runCatching { features?.stop() }; features = null
        manager = null
        m.stop()
        _state.value = if (app?.let { LinkStore.get(it).peer.value } == null) LinkState.Unpaired else LinkState.Offline
        app?.let { a -> runCatching { LinkWidget.refresh(a, _state.value) } }
    }

    /**
     * Full unpair, from the settings page or when the laptop revokes (pair.revoke, [notifyLaptop] false):
     * tells the laptop, drops the relay registration, the BT bond, the CDM association and the device key,
     * and stops the service. The next pairing starts from a new identity. Runs on IO (relay and keystore work
     * may block for seconds) and isn't cancelled when the caller's scope (the settings screen) goes away.
     *
     * With the service stopped, a short-lived manager does the same work, so the laptop gets pair.revoke and the
     * relay drops the pair if the laptop can be reached within [UNPAIR_REACH_MS]; otherwise the laptop keeps a
     * stale pairing until it's removed there (it can no longer authenticate this phone: the key is gone).
     */
    suspend fun unpair(context: Context, notifyLaptop: Boolean = true) = withContext(Dispatchers.IO + NonCancellable) {
        val app = context.applicationContext
        val m = manager
        if (m != null) m.forget(notifyLaptop, reachMs = UNPAIR_REACH_MS)
        else if (paired(app)) {
            val temp = withContext(lifecycle) { if (manager == null) LinkManager(app, onMessage = {}).also { it.start() } else null }
            if (temp == null) manager?.forget(notifyLaptop, reachMs = UNPAIR_REACH_MS)
            else try { temp.forget(notifyLaptop, reachMs = UNPAIR_REACH_MS) } finally { withContext(lifecycle) { temp.stop() } }
        }
        // Whatever happened above, nothing of the pairing stays on the phone.
        runCatching { LinkStore.get(app).clear() }
        runCatching { dev.nullsect0r.edex.link.net.RelayCheckWorker.cancel(app) }
        runCatching { LinkSettings.get(app).setOffer(null) }
        runCatching { LinkCompanion.disassociateAll(app) }
        runCatching { dev.nullsect0r.edex.link.net.DeviceIdentity.get(app).reset() }
        runCatching { LinkService.stop(app) }
        if (manager == null) _state.value = LinkState.Unpaired
        runCatching { LinkWidget.refresh(app, LinkState.Unpaired) }
        Log.i("EdexLink", "unpaired (${if (notifyLaptop) "here" else "revoked by the laptop"})")
    }

    /** How long an unpair waits for a link to the laptop to deliver pair.revoke. */
    const val UNPAIR_REACH_MS = 10_000L

    /** From the periodic relay worker. False when the link isn't running. */
    fun requestRelayCheck(trigger: dev.nullsect0r.edex.link.net.RelayPolicy.Trigger): Boolean =
        manager?.let { it.requestRelayCheck(trigger); true } ?: false

    /** From the periodic relay worker: asks for a relay check and waits (bounded) until the loop has run it. */
    suspend fun relayCheckAndWait(trigger: dev.nullsect0r.edex.link.net.RelayPolicy.Trigger, timeoutMs: Long): Boolean {
        val m = manager ?: return false
        m.requestRelayCheck(trigger)
        withTimeoutOrNull(timeoutMs) { m.awaitRelayCheck() }
        return true
    }

    /** CompanionDeviceManager presence of the associated laptop. */
    fun onCompanionPresence(context: Context, present: Boolean) {
        val m = manager
        if (present) {
            if (m != null) m.onCompanionSeen()
            // Called on the main thread (CompanionDeviceService): the store opens on IO. The manager about to
            // start reads the same presence state.
            else { dev.nullsect0r.edex.link.net.BlePresence.markSeen(); val app = context.applicationContext; scope.launch { LinkService.startIfPaired(app) } }
        } else m?.onCompanionGone() ?: dev.nullsect0r.edex.link.net.BlePresence.markLost()
    }
}

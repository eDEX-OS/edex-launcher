// SPDX-License-Identifier: AGPL-3.0-or-later
// The live link while the foreground service runs: connection manager + session + status.
package dev.nullsect0r.edex.link

import android.content.Context
import android.util.Log
import dev.nullsect0r.edex.link.net.LinkManager
import dev.nullsect0r.edex.link.net.LinkState
import dev.nullsect0r.edex.link.net.LinkStore
import dev.nullsect0r.edex.link.proto.Envelope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object LinkRuntime {
    @Volatile private var manager: LinkManager? = null
    @Volatile private var status: LinkStatus? = null
    @Volatile var features: dev.nullsect0r.edex.link.features.LinkFeatures? = null; private set
    private val idle = MutableStateFlow<LinkState>(LinkState.Offline)

    val state: StateFlow<LinkState> get() = manager?.state ?: idle

    fun paired(context: Context) = LinkStore.get(context).peer.value != null

    @Synchronized fun start(context: Context) {
        if (manager != null) return
        val app = context.applicationContext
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
        m.start()
        f.start()
        status = LinkStatus(app, m.session).also { it.start() }
    }

    /** For share/clipboard/widget entry points: the service starts asynchronously, so bring the runtime up now. */
    fun ensure(context: Context): dev.nullsect0r.edex.link.features.LinkFeatures? {
        if (!paired(context)) return null
        runCatching { LinkService.start(context) }
        start(context)
        return features
    }

    @Synchronized fun stop() {
        status?.stop(); status = null
        features?.stop(); features = null
        manager?.stop(); manager = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w("EdexLink", "unpair", e) })

    /**
     * Full unpair, from the settings page or when the laptop revokes (pair.revoke, [notifyLaptop] false):
     * tells the laptop, drops the relay registration, the BT bond, the CDM association and the device key,
     * and stops the service. The next pairing starts from a new identity. Runs on IO (relay and keystore work
     * may block for seconds) and isn't cancelled when the caller's scope (the settings screen) goes away.
     */
    suspend fun unpair(context: Context, notifyLaptop: Boolean = true) = withContext(Dispatchers.IO + NonCancellable) {
        val app = context.applicationContext
        val m = manager
        if (m != null) m.forget(notifyLaptop)
        else {
            val store = LinkStore.get(app)
            store.peer.value?.candidates?.let { c -> Regex("\"addr\":\"([^\"]+)\"").find(c)?.groupValues?.get(1) }
                ?.let { runCatching { dev.nullsect0r.edex.link.net.BtLink.unbond(app, it) } }
            store.clear()
            dev.nullsect0r.edex.link.net.RelayCheckWorker.cancel(app)
        }
        runCatching { LinkCompanion.disassociateAll(app) }
        runCatching { dev.nullsect0r.edex.link.net.DeviceIdentity.get(app).reset() }
        runCatching { LinkService.stop(app) }
        Log.i("EdexLink", "unpaired (${if (notifyLaptop) "here" else "revoked by the laptop"})")
    }

    /** From the 15-minute worker. False when the link isn't running. */
    fun requestRelayCheck(trigger: dev.nullsect0r.edex.link.net.RelayPolicy.Trigger): Boolean =
        manager?.let { it.requestRelayCheck(trigger); true } ?: false

    /** CompanionDeviceManager presence of the associated laptop. */
    fun onCompanionPresence(context: Context, present: Boolean) {
        val m = manager
        if (present) { if (m != null) m.onCompanionSeen() else LinkService.startIfPaired(context) }
        else m?.onCompanionGone()
    }


}

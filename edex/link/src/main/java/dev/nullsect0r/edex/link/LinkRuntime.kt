// SPDX-License-Identifier: AGPL-3.0-or-later
// The live link while the foreground service runs: connection manager + session + status.
package dev.nullsect0r.edex.link

import android.content.Context
import android.util.Log
import dev.nullsect0r.edex.link.net.LinkManager
import dev.nullsect0r.edex.link.net.LinkState
import dev.nullsect0r.edex.link.net.LinkStore
import dev.nullsect0r.edex.link.proto.Envelope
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

    suspend fun unpair(context: Context) {
        manager?.forget() ?: run { LinkStore.get(context).clear() }
    }


}

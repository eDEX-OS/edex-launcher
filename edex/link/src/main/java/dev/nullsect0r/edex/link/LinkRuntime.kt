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
    private val idle = MutableStateFlow<LinkState>(LinkState.Offline)

    val state: StateFlow<LinkState> get() = manager?.state ?: idle

    fun paired(context: Context) = LinkStore.get(context).peer.value != null

    @Synchronized fun start(context: Context) {
        if (manager != null) return
        val app = context.applicationContext
        val m = LinkManager(app, ::onMessage)
        manager = m
        m.start()
        status = LinkStatus(app, m.session).also { it.start() }
    }

    @Synchronized fun stop() {
        status?.stop(); status = null
        manager?.stop(); manager = null
    }

    suspend fun unpair(context: Context) {
        manager?.forget() ?: run { LinkStore.get(context).clear() }
    }

    /** Feature messages from the laptop. Features land milestone by milestone (M5–M7). */
    private fun onMessage(env: Envelope) {
        Log.d("EdexLink", "message ${env.t}")
    }
}

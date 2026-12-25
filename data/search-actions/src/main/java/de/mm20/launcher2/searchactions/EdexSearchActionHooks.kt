// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX: extra search actions computed per query (like the built-in private-space action) by eDEX modules
// that this module can't depend on, e.g. eDEX Link's "Ring laptop". Registered once by the launcher.
package de.mm20.launcher2.searchactions

import android.content.Context
import de.mm20.launcher2.searchactions.actions.SearchAction

object EdexSearchActionHooks {
    fun interface Provider {
        fun actions(context: Context, query: String): List<SearchAction>
    }

    @Volatile var providers: List<Provider> = emptyList()

    fun register(provider: Provider) { if (provider !in providers) providers = providers + provider }

    internal fun build(context: Context, query: String): List<SearchAction> =
        providers.flatMap { runCatching { it.actions(context, query) }.getOrDefault(emptyList()) }
}

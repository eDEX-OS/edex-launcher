// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.aetheris

import android.content.Context
import android.content.Intent
import de.mm20.launcher2.searchactions.SearchActionService
import de.mm20.launcher2.searchactions.actions.SearchActionIcon
import de.mm20.launcher2.searchactions.builders.CustomIntentActionBuilder
import dev.nullsect0r.edex.aetheris.AetherisRuntime
import kotlinx.coroutines.flow.first

/** Adds (or removes) the "Ask Aetheris" search action that opens the in-launcher chat with the query. */
object AetherisSearchAction {
    private fun builder(context: Context) = CustomIntentActionBuilder(
        label = "Ask Aetheris",
        queryKey = AetherisRuntime.EXTRA_QUERY,
        baseIntent = Intent(AetherisRuntime.ACTION_CHAT).setPackage(context.packageName),
        icon = SearchActionIcon.Message,
        iconColor = 0,
    )

    suspend fun set(context: Context, service: SearchActionService, enabled: Boolean) {
        val ours = builder(context)
        val current = service.getSearchActionBuilders().first().filter { it.key != ours.key }
        service.saveSearchActionBuilders(if (enabled) listOf(ours) + current else current)
    }
}

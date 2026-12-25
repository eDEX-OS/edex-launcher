// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Link actions in the launcher's search results while paired ("Send clipboard to laptop",
// "Ring laptop", "Send file to laptop"), matched per query like the built-in private-space action.
package de.mm20.launcher2.ui.edex.link

import android.content.Context
import de.mm20.launcher2.searchactions.EdexSearchActionHooks
import de.mm20.launcher2.searchactions.actions.SearchAction
import de.mm20.launcher2.searchactions.actions.SearchActionIcon
import dev.nullsect0r.edex.link.LinkQuickAction

data class LinkSearchAction(val action: LinkQuickAction) : SearchAction {
    override val label = action.label
    override val icon = when (action) {
        LinkQuickAction.RingLaptop -> SearchActionIcon.Alarm
        LinkQuickAction.SendClipboard -> SearchActionIcon.Note
        LinkQuickAction.SendFile -> SearchActionIcon.Share
    }
    override val iconColor = 0
    override val customIcon: String? = null
    override fun start(context: Context) = action.run(context)
}

object LinkSearchActions {
    private val provider = EdexSearchActionHooks.Provider { context, query ->
        LinkQuickAction.forSearch(context, query).map { LinkSearchAction(it) }
    }

    fun register() = EdexSearchActionHooks.register(provider)
}

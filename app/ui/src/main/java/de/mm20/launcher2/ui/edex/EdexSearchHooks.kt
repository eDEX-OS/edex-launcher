// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex

import android.content.Context
import de.mm20.launcher2.searchactions.actions.CustomIntentAction
import de.mm20.launcher2.searchactions.actions.SearchAction
import dev.nullsect0r.edex.aetheris.AetherisAssist

/** Search actions the launcher handles in place instead of starting an activity. */
object EdexSearchHooks {
    /** Returns true when handled ("Ask Aetheris" answers inline in the search results). */
    fun handle(action: SearchAction, context: Context): Boolean {
        if (action is CustomIntentAction && action.label == "Ask Aetheris") {
            AetherisAssist.ask(context, action.query)
            return true
        }
        return false
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Self-update contract. Only the GitHub (default) build provides a controller (app/app/src/default);
// Play and F-Droid builds have none, so nothing here shows or runs there.
package de.mm20.launcher2.ui.edex.update

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val version: String, val notes: String) : UpdateState
    data class Downloading(val version: String, val fraction: Float) : UpdateState
    data class Installing(val version: String) : UpdateState
    data class Failed(val message: String, val canRetry: Boolean) : UpdateState
}

interface UpdateController {
    val state: StateFlow<UpdateState>
    var autoCheck: Boolean
    suspend fun check(context: Context, quiet: Boolean = false)
    /** Background check on launcher start (at most once a day, silent, one low-key notification per version). */
    fun autoCheck(context: Context)
    suspend fun install(context: Context)
    fun canInstall(context: Context): Boolean
    fun openInstallPermission(context: Context)
    fun dismiss()
}

object EdexUpdates {
    @Volatile var controller: UpdateController? = null
}

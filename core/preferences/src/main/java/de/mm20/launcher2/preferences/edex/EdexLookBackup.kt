// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX settings in the launcher's backup (look, icon background, status widget and its position).
package de.mm20.launcher2.preferences.edex

import de.mm20.launcher2.backup.Backupable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class EdexLookBackup(private val settings: EdexLookSettings) : Backupable {
    override suspend fun backup(toDir: File) = withContext(Dispatchers.IO) {
        File(toDir, FILE).writeText(settings.exportJson())
    }

    override suspend fun restore(fromDir: File) = withContext(Dispatchers.IO) {
        File(fromDir, FILE).takeIf { it.exists() }?.let { settings.importJson(it.readText()) } ?: Unit
    }

    private companion object { const val FILE = "edex_look.json" }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/** Quick-settings tile "Clipboard → laptop". */
class ClipTileService : TileService() {
    override fun onClick() = launch(this, SendClipboardActivity::class.java)

    companion object {
        /** Opens [activity] from a tile and collapses the shade. */
        fun launch(tile: TileService, activity: Class<*>) {
            val i = Intent(tile, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) tile.startActivityAndCollapse(PendingIntent.getActivity(tile, 0, i, PendingIntent.FLAG_IMMUTABLE))
            else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") tile.startActivityAndCollapse(i)
        }
    }
}

/** Quick-settings tile "Send to laptop": pick files, then send them. */
class FileTileService : TileService() {
    override fun onClick() = ClipTileService.launch(this, SendFileActivity::class.java)
}

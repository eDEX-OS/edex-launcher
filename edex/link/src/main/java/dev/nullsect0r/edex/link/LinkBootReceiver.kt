// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.nullsect0r.edex.link.net.BlePresence

/**
 * After a reboot or an app update the BLE presence scan (a PendingIntent scan) is gone: register it again and
 * bring the link service back while paired.
 */
class LinkBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // Opening the store (SQLite, and the KeyStore check of a restored pairing) stays off the main thread.
        val pending = goAsync()
        Thread({
            try {
                if (!LinkRuntime.paired(context)) return@Thread
                runCatching { BlePresence.start(context) }
                LinkService.startIfPaired(context)
            } finally { pending.finish() }
        }, "edex-link-boot").start()
    }
}

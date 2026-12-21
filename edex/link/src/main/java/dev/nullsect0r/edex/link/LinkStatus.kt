// SPDX-License-Identifier: AGPL-3.0-or-later
// status.battery (PROTOCOL §9.1), sent on change only.
package dev.nullsect0r.edex.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class LinkStatus(private val context: Context, private val session: LinkSession) {
    private var last: Triple<Int, Boolean, String>? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = report(intent)
    }

    fun start() {
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { report(it) }
    }

    fun stop() { runCatching { context.unregisterReceiver(receiver) } }

    /** Re-sends the current state (after a session reset). */
    fun resend() { last = null; context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { report(it) } }

    private fun report(i: Intent) {
        if (LinkFeature.Battery !in LinkSettings.get(context).features.value) return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level < 0) return else level * 100 / scale
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val plugged = when (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"; BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"; else -> "none"
        }
        val now = Triple(pct, charging, plugged)
        if (now == last) return
        last = now
        session.send("status.battery", buildJsonObject {
            put("level", JsonPrimitive(pct)); put("charging", JsonPrimitive(charging)); put("plugged", JsonPrimitive(plugged))
        })
    }
}

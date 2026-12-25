// SPDX-License-Identifier: AGPL-3.0-or-later
// BLE presence (PROTOCOL §6.2, §10.5): a hardware-filtered background scan for the laptop's service UUID,
// delivered by PendingIntent so it works while the app sleeps. A match on the rotating id (current or
// previous 15-minute epoch) wakes the link.
package dev.nullsect0r.edex.link.net

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Link

object BlePresence {
    private val SERVICE = ParcelUuid.fromString(Link.BLE_SERVICE_UUID)
    @Volatile var lastSeen = 0L; private set
    /** CompanionDeviceManager presence feeds the same signal as a BLE sighting. */
    fun markSeen() { lastSeen = System.currentTimeMillis() }
    /** The laptop left range (CDM): count it as not seen for 10 min, so the BT standby is dropped. */
    fun markLost() { if (lastSeen > 0) lastSeen = 1 }

    /** The background scan is registered: no recent sighting then means the laptop isn't around. */
    @Volatile var scanning = false; private set

    /** Called on a verified sighting (the manager wakes and dials BT/LAN). */
    @Volatile var onSeen: (() -> Unit)? = null

    fun permitted(context: Context) = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun intent(context: Context) = PendingIntent.getBroadcast(
        context, 4783, Intent(context, Receiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (!permitted(context)) return
        val scanner = BtLink.adapter(context)?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(SERVICE).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH or ScanSettings.CALLBACK_TYPE_MATCH_LOST).build()
        scanning = runCatching { scanner.startScan(listOf(filter), settings, intent(context)) == 0 }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun stop(context: Context) {
        scanning = false
        if (!permitted(context)) return
        runCatching { BtLink.adapter(context)?.bluetoothLeScanner?.stopScan(intent(context)) }
    }

    /** True when [data] (8-byte service data) is the pair's rotating id for now or the previous epoch. */
    fun matches(pairId: String, data: ByteArray?, nowS: Long = System.currentTimeMillis() / 1000): Boolean {
        if (data == null || data.size < 8) return false
        val id = data.copyOf(8)
        return id.contentEquals(Crypto.bleRotatingId(pairId, nowS)) || id.contentEquals(Crypto.bleRotatingId(pairId, nowS - 900))
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val results: List<ScanResult> = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableArrayListExtra("android.bluetooth.le.extra.LIST_SCAN_RESULT", ScanResult::class.java) ?: emptyList()
            else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra("android.bluetooth.le.extra.LIST_SCAN_RESULT") ?: emptyList()
            // MATCH_LOST reports an advert going away: not a sighting (and no wake). Not "gone" either: when the
            // laptop rotates its address the old one is lost right after the new one is found.
            if (intent.getIntExtra("android.bluetooth.le.extra.CALLBACK_TYPE", ScanSettings.CALLBACK_TYPE_FIRST_MATCH) ==
                ScanSettings.CALLBACK_TYPE_MATCH_LOST) return
            // May start the process: the store (SQLite) opens off the main thread.
            val pending = goAsync()
            Thread({
                try {
                    val pairId = LinkStore.get(context).peer.value?.pairId ?: return@Thread
                    if (!results.any { matches(pairId, it.scanRecord?.getServiceData(SERVICE)) }) return@Thread
                    lastSeen = System.currentTimeMillis()
                    onSeen?.invoke() ?: dev.nullsect0r.edex.link.LinkService.startIfPaired(context)
                } catch (e: Exception) {
                    android.util.Log.w("EdexLink", "ble presence", e)
                } finally { pending.finish() }
            }, "edex-link-ble").start()
        }
    }
}

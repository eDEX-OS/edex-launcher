// SPDX-License-Identifier: AGPL-3.0-or-later
// BLE presence (PROTOCOL §6.2, §10.5): a hardware-filtered background scan for the laptop's advert,
// delivered by PendingIntent so it works while the app sleeps. The advert carries the rotating id as service
// data keyed by the service UUID and no UUID list (link-daemon ble.rs: both don't fit 31 bytes), so the filter
// matches on service data; a service-UUID filter only looks at UUID lists and never matches. A match on the rotating id (current or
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
    private val SERVICE by lazy { ParcelUuid.fromString(Link.BLE_SERVICE_UUID) }
    /** Laptop in range (BLE advertiser addresses + the companion service), see [PresenceTracker]. */
    val presence = PresenceTracker()
    fun present(nowMs: Long = System.currentTimeMillis()) = presence.present(nowMs)
    /** CompanionDeviceManager presence feeds the same state as a BLE sighting. */
    fun markSeen() = presence.found(PresenceTracker.CDM, System.currentTimeMillis())
    /** The laptop left range (CDM). */
    fun markLost() = presence.lost(PresenceTracker.CDM)
    @Volatile private var lastRearmMs = 0L

    /** The background scan is registered: not present then means the laptop isn't around (or not advertising). */
    @Volatile var scanning = false; private set

    /** Called when the presence changed (verified sighting or lost): the manager wakes and dials or drops BT. */
    @Volatile var onChange: (() -> Unit)? = null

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
        // Empty data + empty mask: "has service data for this UUID", whatever the id.
        val filter = ScanFilter.Builder().setServiceData(SERVICE, ByteArray(0), ByteArray(0)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH or ScanSettings.CALLBACK_TYPE_MATCH_LOST).build()
        scanning = runCatching { scanner.startScan(listOf(filter), settings, intent(context)) == 0 }.getOrDefault(false)
    }

    /**
     * Restarts the scan when the BLE presence is old (FIRST_MATCH fires once per address, so a laptop that
     * stays in range is never reported again): a laptop still there is found again at once.
     */
    fun rearmIfStale(context: Context, nowMs: Long = System.currentTimeMillis()) {
        if (!scanning || !presence.shouldRearm(nowMs, lastRearmMs)) return
        lastRearmMs = nowMs
        stop(context); start(context)
    }

    /** Bluetooth went off: its scans and every BLE sighting are gone. */
    fun adapterOff() {
        scanning = false
        presence.clear()
    }

    @SuppressLint("MissingPermission")
    fun stop(context: Context) {
        scanning = false
        if (!permitted(context)) return
        runCatching { BtLink.adapter(context)?.bluetoothLeScanner?.stopScan(intent(context)) }
    }

    /**
     * True when [data] (8-byte service data) is the pair's rotating id for the previous, current or next epoch.
     * §10.5 names current and previous; the next one too covers a phone clock a little behind the laptop's
     * right after a boundary (the laptop re-advertises exactly on it, and FIRST_MATCH isn't repeated, so a
     * miss there lasted the whole stay). Phone-side only: the laptop checks nothing.
     */
    fun matches(pairId: String, data: ByteArray?, nowS: Long = System.currentTimeMillis() / 1000): Boolean {
        if (data == null || data.size < 8) return false
        val id = data.copyOf(8)
        return longArrayOf(nowS, nowS - 900, nowS + 900).any { id.contentEquals(Crypto.bleRotatingId(pairId, it)) }
    }

    private fun serviceData(r: ScanResult): ByteArray? = r.scanRecord?.let { rec ->
        rec.getServiceData(SERVICE) ?: rec.bytes?.let { BleAdvert.serviceData(it, SERVICE.uuid) }
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val results: List<ScanResult> = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableArrayListExtra("android.bluetooth.le.extra.LIST_SCAN_RESULT", ScanResult::class.java) ?: emptyList()
            else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra("android.bluetooth.le.extra.LIST_SCAN_RESULT") ?: emptyList()
            // A failed scan is delivered here too (no results): it isn't running, so don't trust "not present".
            val error = intent.getIntExtra("android.bluetooth.le.extra.ERROR_CODE", 0)
            if (error != 0) {
                android.util.Log.w("EdexLink", "ble presence: scan failed ($error)")
                scanning = false
                onChange?.invoke()
                return
            }
            val lost = intent.getIntExtra("android.bluetooth.le.extra.CALLBACK_TYPE", ScanSettings.CALLBACK_TYPE_FIRST_MATCH) ==
                ScanSettings.CALLBACK_TYPE_MATCH_LOST
            // MATCH_LOST: that advertiser address went away (the laptop left, or rotated its address: the new
            // address has its own FIRST_MATCH). Present while any address is.
            if (lost) {
                results.forEach { r -> r.device?.address?.let { presence.lost(it) } }
                onChange?.invoke()
                return
            }
            // May start the process: the store (SQLite) opens off the main thread.
            val pending = goAsync()
            Thread({
                try {
                    val pairId = LinkStore.get(context).peer.value?.pairId ?: return@Thread
                    val now = System.currentTimeMillis()
                    val verified = results.filter { matches(pairId, serviceData(it), now / 1000) }
                    if (verified.isEmpty()) return@Thread
                    verified.forEach { presence.found(it.device?.address ?: "ble", now) }
                    onChange?.invoke() ?: dev.nullsect0r.edex.link.LinkService.startIfPaired(context)
                } catch (e: Exception) {
                    android.util.Log.w("EdexLink", "ble presence", e)
                } finally { pending.finish() }
            }, "edex-link-ble").start()
        }
    }
}

/** Raw advertising-data parsing (AD structures), for the record bytes and the tests. */
internal object BleAdvert {
    private fun structures(adv: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        while (i < adv.size) {
            val len = adv[i].toInt() and 0xFF
            if (len == 0 || i + 1 + len > adv.size) break
            out += (adv[i + 1].toInt() and 0xFF) to adv.copyOfRange(i + 2, i + 1 + len)
            i += 1 + len
        }
        return out
    }

    private fun uuid128(le: ByteArray, off: Int): java.util.UUID {
        val be = ByteArray(16) { le[off + 15 - it] }
        val bb = java.nio.ByteBuffer.wrap(be)
        return java.util.UUID(bb.long, bb.long)
    }

    /** 128-bit UUIDs in the complete/incomplete UUID lists (AD 0x06/0x07): what a service-UUID filter matches. */
    fun serviceUuids128(adv: ByteArray): List<java.util.UUID> = structures(adv)
        .filter { it.first == 0x06 || it.first == 0x07 }
        .flatMap { (_, d) -> (0 until d.size / 16).map { uuid128(d, it * 16) } }

    /** Service data for a 128-bit [uuid] (AD 0x21), or null. */
    fun serviceData(adv: ByteArray, uuid: java.util.UUID): ByteArray? = structures(adv)
        .firstOrNull { (t, d) -> t == 0x21 && d.size >= 16 && uuid128(d, 0) == uuid }
        ?.second?.let { it.copyOfRange(16, it.size) }
}

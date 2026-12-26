// SPDX-License-Identifier: AGPL-3.0-or-later
// Bluetooth link (PROTOCOL §6.2): RFCOMM to the laptop's service UUID, L2CAP CoC (PSM from the GATT
// characteristic) as the fallback, TLS on top via EngineStream. Also the optional OS bond ("Pair over Bluetooth").
//
// The sockets are insecure (no link-layer authentication): link-daemon bt.rs registers the RFCOMM profile with
// require_authentication/authorization false and listens for L2CAP CoC at the default (low) security level, and
// TLS pins the laptop's certificate on top. A secure socket to an unbonded laptop started SSP/SMP pairing on
// every dial: a numeric-comparison dialog on both sides each time, and outright failure on a laptop without a
// pairing agent. With a bond, the link is still encrypted by the controller.
package dev.nullsect0r.edex.link.net

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import dev.nullsect0r.edex.link.proto.Link
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object BtLink {
    /** Page/LE connect plus SDP: long enough for a slow controller, short enough not to hang a dial. */
    const val CONNECT_TIMEOUT_MS = 20_000L
    /** TLS handshake over the Bluetooth socket. */
    const val TLS_TIMEOUT_MS = 15_000L
    /** The laptop's hello once TLS is up (LinkManager guards session.attach with it). */
    const val HELLO_TIMEOUT_MS = 15_000L

    fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun permitted(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun available(context: Context): Boolean = permitted(context) && adapter(context)?.isEnabled == true

    /**
     * The laptop's device, or null for a malformed address (it comes from the QR code / the laptop; the
     * platform's getRemoteDevice throws on anything else, which crashed the settings page and unpair).
     */
    private fun device(context: Context, address: String): BluetoothDevice? =
        address.uppercase().takeIf { BluetoothAdapter.checkBluetoothAddress(it) }?.let { adapter(context)?.getRemoteDevice(it) }

    /**
     * Dials RFCOMM, then L2CAP CoC if the laptop published a PSM, and runs pinned TLS over it. [onPsm] gets a
     * PSM read fresh from GATT (to refresh the stored candidates).
     */
    @SuppressLint("MissingPermission")
    fun dial(context: Context, tls: LinkTls, address: String, psmHint: Int = 0, onPsm: (Int) -> Unit = {}): LinkConnection {
        val a = adapter(context) ?: error("no Bluetooth")
        if (!permitted(context)) error("Bluetooth permission missing")
        runCatching { a.cancelDiscovery() }
        val device = device(context, address) ?: error("bad Bluetooth address")
        val socket: BluetoothSocket = try {
            device.createInsecureRfcommSocketToServiceRecord(UUID.fromString(Link.RFCOMM_UUID)).also { s ->
                try { Watchdog.guard(CONNECT_TIMEOUT_MS, "RFCOMM connect", { s.close() }) { s.connect() } }
                catch (x: Exception) { runCatching { s.close() }; throw x }
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT < 29) throw e
            Log.d("EdexLink", "RFCOMM failed (${e.message}); trying L2CAP")
            connectL2cap(psmHint, readPsm = { readPsm(context, device).also { if (it > 0) onPsm(it) } }, connect = { psm ->
                device.createInsecureL2capChannel(psm).also { s -> try { Watchdog.guard(CONNECT_TIMEOUT_MS, "L2CAP connect", { s.close() }) { s.connect() } } catch (x: Exception) { runCatching { s.close() }; throw x } }
            }) ?: throw e
        }
        return try {
            val es = EngineStream(tls.engine(), socket.inputStream, socket.outputStream)
            guardedHandshake(es, TLS_TIMEOUT_MS) { socket.close() }
            LinkConnection("bt", es.input, es.output, Closeable { es.close(); runCatching { socket.close() } })
        } catch (e: Exception) { runCatching { socket.close() }; throw e }
    }

    /** Reads `{"v":1,"psm":n}` from the laptop's GATT characteristic (0 when unavailable). */
    @SuppressLint("MissingPermission")
    private fun readPsm(context: Context, device: BluetoothDevice): Int {
        val done = CountDownLatch(1)
        var psm = 0
        val gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices() else done.countDown()
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val c = g.getService(UUID.fromString(Link.BLE_SERVICE_UUID))?.getCharacteristic(UUID.fromString(Link.BLE_CHAR_UUID))
                if (c == null || !g.readCharacteristic(c)) done.countDown()
            }
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                @Suppress("DEPRECATION") onRead(c.value)
            }
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = onRead(value)
            private fun onRead(v: ByteArray?) {
                psm = runCatching { Link.json.parseToJsonElement(String(v ?: ByteArray(0))).jsonObject["psm"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0
                done.countDown()
            }
        }, BluetoothDevice.TRANSPORT_LE)
        done.await(8, TimeUnit.SECONDS)
        runCatching { gatt.close() }
        return psm
    }

    /** Starts the OS bond (numeric comparison, also shown in eDEX) if not bonded yet. Optional: dials don't need it. */
    @SuppressLint("MissingPermission")
    fun bond(context: Context, address: String): Boolean {
        val d = device(context, address) ?: return false
        if (!permitted(context)) return false
        return d.bondState == BluetoothDevice.BOND_BONDED || d.createBond()
    }

    /** True when Android already holds a bond with the laptop. */
    @SuppressLint("MissingPermission")
    fun bonded(context: Context, address: String): Boolean = permitted(context) &&
        device(context, address)?.bondState == BluetoothDevice.BOND_BONDED

    @SuppressLint("MissingPermission")
    fun unbond(context: Context, address: String) {
        val d = device(context, address) ?: return
        // No public API; removeBond is hidden but widely used. Best effort.
        runCatching { d.javaClass.getMethod("removeBond").invoke(d) }
    }
}

/**
 * L2CAP CoC with a possibly stale PSM: the laptop's PSM is dynamic (bt.rs binds any LE PSM) and changes when the
 * daemon restarts, while the stored hint only updates over a live link. Tries [hint] first; on failure reads
 * the PSM from GATT and retries once with it if it differs. No hint: GATT only. Null when there's no PSM.
 */
internal fun <T> connectL2cap(hint: Int, readPsm: () -> Int, connect: (Int) -> T): T? {
    if (hint > 0) {
        try { return connect(hint) } catch (e: Exception) {
            val fresh = readPsm()
            if (fresh <= 0 || fresh == hint) throw e
            return connect(fresh)
        }
    }
    val psm = readPsm()
    return if (psm > 0) connect(psm) else null
}

/** TLS over a Bluetooth socket: the handshake has no timeout of its own; after [timeoutMs] [close] ends it. */
internal fun guardedHandshake(es: EngineStream, timeoutMs: Long, close: () -> Unit) =
    Watchdog.guard(timeoutMs, "TLS over Bluetooth", { runCatching(close) }) { es.handshake() }

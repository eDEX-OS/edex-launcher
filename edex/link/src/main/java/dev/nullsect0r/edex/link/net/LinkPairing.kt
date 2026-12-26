// SPDX-License-Identifier: AGPL-3.0-or-later
// Pairing (PROTOCOL §7): connect over the first link that works (LAN, tailnet, Bluetooth, then the relay
// rendezvous; §7.2),
// pin the laptop's fingerprint from the QR code, send pair.request, show the SAS and wait for the laptop.
// The pairing is only saved once the user has also confirmed on the phone (the laptop named in a QR code
// could be anyone's, and it is the one confirming on its side).
package dev.nullsect0r.edex.link.net

import android.content.Context
import android.os.Build
import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.PairUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

class PairingException(message: String) : Exception(message)

private fun Throwable.isPinMismatch() = generateSequence(this) { it.cause }.any { it is PinMismatchException }
private const val PIN_MSG = "This code doesn't match the laptop that answered. Scan the code shown on your own laptop."
private const val RETRY_MSG = "Pairing didn't work. Show a new code on the laptop and try again."

object LinkPairing {
    /**
     * Returns the laptop's name on success. [onConnected] gets the link type and the 6-digit SAS to show;
     * nothing is saved until [phoneConfirmed] completes (the user checked the number on the phone too).
     * Cancelling the calling coroutine closes the connection; if the laptop had already accepted, it is
     * told to forget this phone.
     */
    suspend fun pair(
        context: Context,
        uri: PairUri,
        phoneConfirmed: Deferred<Unit>,
        onConnected: (link: String, sas: String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        val identity = DeviceIdentity.get(context)
        val tls = LinkTls(identity, uri.fp)
        val isTailnet = { h: String -> val l = h.lowercase(); l.endsWith(".ts.net") || l.startsWith("fd7a:115c:a1e0:") || Regex("""^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.""").containsMatchIn(l) }
        var conn: LinkConnection? = null
        var lastError: Exception? = null
        for (h in uri.hosts.sortedBy { if (isTailnet(it)) 1 else 0 }) {
            job.ensureActive()
            conn = try { TcpDialer.dial(tls, if (isTailnet(h)) "tailnet" else "lan", h, uri.port, 3000) }
            catch (e: Exception) { if (e.isPinMismatch()) throw PairingException(PIN_MSG); lastError = e; null }
            if (conn != null) break
        }
        job.ensureActive()
        // §7.2: then Bluetooth, when the code carries the laptop's address and Bluetooth is usable (the laptop
        // accepts pair.request on its Bluetooth listeners like on TCP). Connect and TLS are bounded in BtLink.
        val btAddr = uri.bt
        if (conn == null && btAddr != null && BtLink.available(context)) {
            conn = try { BtLink.dial(context, tls, btAddr) }
            catch (e: Exception) { if (e.isPinMismatch()) throw PairingException(PIN_MSG); lastError = e; null }
        }
        job.ensureActive()
        if (conn == null) {
            // §7.1: without `r` in the code, the fixed relay.
            conn = try { RelayDialer(identity).rendezvous(uri.relay ?: dev.nullsect0r.edex.link.proto.Link.RELAY_URL, tls, uri.code, waitS = 30) }
            catch (e: Exception) { if (e.isPinMismatch()) throw PairingException(PIN_MSG); lastError = e; null }
        }
        if (lastError != null) android.util.Log.i("EdexLink", "pairing: dial failed", lastError)
        val c = conn ?: throw PairingException("Couldn't reach the laptop. Make sure eDEX is open on it and both are online, then scan a new code.")
        if (!job.isActive) { c.close(); job.ensureActive() }
        c.handshakeDone() // TLS is up; the user may take minutes to confirm, so no read timeout from here
        // A blocking read doesn't notice cancellation: closing the socket ends it. Once the laptop has
        // accepted we're suspended instead, and the socket stays open for pair.revoke below.
        val accepted = java.util.concurrent.atomic.AtomicBoolean(false)
        val closeOnCancel = launch { try { awaitCancellation() } finally { if (!accepted.get()) c.close() } }
        try {
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
            c.send(Envelope("pair.request", b = buildJsonObject {
                put("code", JsonPrimitive(uri.code)); put("device_id", JsonPrimitive(identity.deviceId))
                put("name", JsonPrimitive(Build.MODEL ?: "Android phone")); put("model", JsonPrimitive("${Build.MANUFACTURER} ${Build.MODEL}"))
                put("os", JsonPrimitive("Android ${Build.VERSION.RELEASE}")); put("app", JsonPrimitive("edex-launcher $version"))
            }))
            onConnected(c.link, Crypto.sas(uri.fp, identity.fingerprint, uri.code))
            // The user confirms on the laptop; it answers with pair.result (we allow a few minutes).
            val deadline = System.currentTimeMillis() + 5 * 60_000
            while (System.currentTimeMillis() < deadline) {
                val env = (c.readFrame() as? Frame.Json)?.envelope ?: continue
                if (env.t != "pair.result") continue
                val b = env.b
                if (b["ok"]?.jsonPrimitive?.content != "true") {
                    throw PairingException(when (b["error"]?.jsonPrimitive?.content) {
                        "code" -> "The pairing code was wrong or expired. Show a new code on the laptop."
                        "rejected" -> "Pairing was declined on the laptop."
                        else -> RETRY_MSG
                    })
                }
                val session = b["session"]?.jsonPrimitive?.content ?: throw PairingException(RETRY_MSG)
                // The laptop accepted; save nothing until the user has confirmed on the phone as well.
                accepted.set(true)
                withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1)) { phoneConfirmed.await() }
                    ?: throw PairingException("The laptop didn't confirm in time. Show a new code on the laptop and try again.")
                LinkStore.get(context).savePairing(
                    Peer(
                        fp = uri.fp,
                        deviceId = b["device_id"]?.jsonPrimitive?.content ?: uri.deviceId,
                        name = b["name"]?.jsonPrimitive?.content ?: uri.name,
                        pairId = b["pair_id"]?.jsonPrimitive?.content ?: Crypto.pairId(uri.fp, identity.fingerprint),
                        relay = dev.nullsect0r.edex.link.proto.Link.safeRelay(b["relay"]?.jsonPrimitive?.content) ?: uri.relay,
                        candidates = uri.bt?.let { """{"bt":{"addr":"$it"}}""" },
                        hosts = uri.hosts.joinToString(","),
                        port = uri.port,
                        relayRegistered = false,
                    ),
                    session,
                )
                return@withContext b["name"]?.jsonPrimitive?.content ?: uri.name
            }
            throw PairingException("The laptop didn't confirm in time. Show a new code on the laptop and try again.")
        } catch (e: IOException) {
            job.ensureActive()
            throw PairingException("The connection dropped. Try pairing again.")
        } catch (e: Throwable) {
            // Cancelled (or failed) after the laptop accepted: the pairing stream is now its session link,
            // so pair.revoke (seq 1 of the fresh session) makes it forget this phone again.
            if (accepted.get()) withContext(NonCancellable) {
                runCatching { c.send(Envelope("pair.revoke", 1, 0, JsonObject(emptyMap()))); delay(500) }
            }
            throw e
        } finally {
            closeOnCancel.cancel()
            c.close()
        }
    }
}

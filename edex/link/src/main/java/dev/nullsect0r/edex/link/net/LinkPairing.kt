// SPDX-License-Identifier: AGPL-3.0-or-later
// Pairing (PROTOCOL §7): connect over the first link that works (LAN, tailnet, then the relay rendezvous),
// pin the laptop's fingerprint from the QR code, send pair.request, show the SAS and wait for the laptop.
package dev.nullsect0r.edex.link.net

import android.content.Context
import android.os.Build
import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Envelope
import dev.nullsect0r.edex.link.proto.Frame
import dev.nullsect0r.edex.link.proto.PairUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

class PairingException(message: String) : Exception(message)

private fun Throwable.isPinMismatch() = generateSequence(this) { it.cause }.any { it is PinMismatchException }
private const val PIN_MSG = "That laptop's key doesn't match the QR code. Make sure you scanned the code on your own laptop."

object LinkPairing {
    /** Returns the laptop's name on success. [onConnected] gets the link type and the 6-digit SAS to show. */
    suspend fun pair(context: Context, uri: PairUri, onConnected: (link: String, sas: String) -> Unit): String = withContext(Dispatchers.IO) {
        val identity = DeviceIdentity.get(context)
        val tls = LinkTls(identity, uri.fp)
        val isTailnet = { h: String -> val l = h.lowercase(); l.endsWith(".ts.net") || l.startsWith("fd7a:115c:a1e0:") || Regex("""^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.""").containsMatchIn(l) }
        var conn: LinkConnection? = null
        var lastError: Exception? = null
        for (h in uri.hosts.sortedBy { if (isTailnet(it)) 1 else 0 }) {
            conn = try { TcpDialer.dial(tls, if (isTailnet(h)) "tailnet" else "lan", h, uri.port, 3000) }
            catch (e: Exception) { if (e.isPinMismatch()) throw PairingException(PIN_MSG); lastError = e; null }
            if (conn != null) break
        }
        if (conn == null) {
            // §7.1: without `r` in the code, the fixed relay.
            conn = try { RelayDialer(identity).rendezvous(uri.relay ?: dev.nullsect0r.edex.link.proto.Link.RELAY_URL, tls, uri.code, waitS = 30) }
            catch (e: Exception) { if (e.isPinMismatch()) throw PairingException(PIN_MSG); lastError = e; null }
        }
        val c = conn ?: throw PairingException("Couldn't reach the laptop (${lastError?.message ?: "no address"}).")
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
                        else -> "Pairing failed."
                    })
                }
                val session = b["session"]?.jsonPrimitive?.content ?: throw PairingException("Pairing failed (no session).")
                LinkStore.get(context).savePairing(
                    Peer(
                        fp = uri.fp,
                        deviceId = b["device_id"]?.jsonPrimitive?.content ?: uri.deviceId,
                        name = b["name"]?.jsonPrimitive?.content ?: uri.name,
                        pairId = b["pair_id"]?.jsonPrimitive?.content ?: Crypto.pairId(uri.fp, identity.fingerprint),
                        relay = b["relay"]?.jsonPrimitive?.content ?: uri.relay,
                        candidates = uri.bt?.let { """{"bt":{"addr":"$it"}}""" },
                        hosts = uri.hosts.joinToString(","),
                        port = uri.port,
                        relayRegistered = false,
                    ),
                    session,
                )
                return@withContext b["name"]?.jsonPrimitive?.content ?: uri.name
            }
            throw PairingException("The laptop didn't confirm in time.")
        } catch (e: IOException) {
            throw PairingException("The connection dropped during pairing.")
        } finally {
            c.close()
        }
    }
}

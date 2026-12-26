// SPDX-License-Identifier: AGPL-3.0-or-later
// Fingerprints, pair_id, SAS, rendezvous and BLE ids, pairing codes and the pairing QR URI (§1, §7, §10).
package dev.nullsect0r.edex.link.proto

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Crypto {
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val unb64 = Base64.getUrlDecoder()

    fun b64(bytes: ByteArray): String = b64.encodeToString(bytes)
    fun unb64(s: String): ByteArray = unb64.decode(s)
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { parts.forEach { update(it) } }.digest()

    /** fp = base64url(SHA-256(SubjectPublicKeyInfo DER)), i.e. of `PublicKey.getEncoded()`. */
    fun fingerprint(spkiDer: ByteArray): String = b64(sha256(spkiDer))

    private fun fpRaw(fp: String): ByteArray = unb64(fp).also { require(it.size == 32) { "bad fingerprint" } }

    fun pairId(fpA: String, fpB: String): String {
        val a = fpRaw(fpA); val b = fpRaw(fpB)
        val (lo, hi) = if (compare(a, b) <= 0) a to b else b to a
        return hex(sha256(lo, hi))
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }

    fun sas(fpLaptop: String, fpPhone: String, code: String): String {
        val d = sha256("edexlink-sas-v1".toByteArray(), fpRaw(fpLaptop), fpRaw(fpPhone), code.toByteArray(Charsets.UTF_8))
        val n = ByteBuffer.wrap(d, 0, 4).int.toLong() and 0xFFFFFFFFL
        return "%06d".format(n % 1_000_000)
    }

    fun rendezvousId(code: String): String = hex(sha256("edexlink-pair-v1".toByteArray(), code.toByteArray(Charsets.UTF_8)))

    fun bleRotatingId(pairId: String, unixSeconds: Long): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(unhex(pairId), "HmacSHA256")) }
        mac.update("edexlink-ble-v1".toByteArray())
        mac.update(ByteBuffer.allocate(8).putLong(Math.floorDiv(unixSeconds, 900L)).array())
        return mac.doFinal().copyOf(8)
    }

    fun validCode(code: String) = code.length == Link.CODE_LEN && code.all { it in Link.CODE_ALPHABET }

    fun codeFromRandom(random: ByteArray): String =
        (0 until Link.CODE_LEN).map { Link.CODE_ALPHABET[(random[it].toInt() and 0xFF) % Link.CODE_ALPHABET.length] }.joinToString("")

    /** Random 128-bit id, hex (device_id, session, xfer_id). */
    fun randomId(): String = hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
}

/** The pairing QR code (§7.1). */
data class PairUri(
    val deviceId: String,
    val name: String,
    val fp: String,
    val code: String,
    val port: Int = Link.PORT,
    val hosts: List<String> = emptyList(),
    val bt: String? = null,
    val relay: String? = null,
) {
    fun toUri(): String = buildString {
        append("edexlink://pair?v=1&id=${pct(deviceId)}&n=${pct(name)}&fp=${pct(fp)}&c=${pct(code)}&p=$port")
        if (hosts.isNotEmpty()) append("&h=" + hosts.joinToString(",") { pct(it) })
        bt?.let { append("&bt=${pct(it)}") }
        relay?.let { append("&r=${pct(it)}") }
    }

    companion object {
        private fun pct(s: String): String = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                if (c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code) append(c.toChar())
                else append("%%%02X".format(c))
            }
        }

        private fun unpct(s: String): String {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                when (val c = s[i]) {
                    '%' -> { out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3 }
                    '+' -> { out.write(' '.code); i++ }
                    else -> { out.write(c.toString().toByteArray(Charsets.UTF_8)); i++ }
                }
            }
            return out.toString("UTF-8")
        }

        private val BT_ADDRESS = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")

        /** Null when it isn't a valid v1 pairing URI. */
        fun parse(uri: String): PairUri? = runCatching {
            // Chat apps can strip the custom scheme, so "pair?v=1&…" and a bare "v=1&…" are accepted too.
            val t = uri.trim()
            val q = listOf("edexlink://pair?", "//pair?", "pair?").firstOrNull { t.startsWith(it) }?.let { t.removePrefix(it) }
                ?: t.takeIf { it.startsWith("v=") } ?: return null
            var v: String? = null; var id = ""; var n = ""; var fp = ""; var c = ""; var p = Link.PORT
            var hosts = emptyList<String>(); var bt: String? = null; var r: String? = null
            for (kv in q.split('&').filter { it.isNotEmpty() }) {
                val k = kv.substringBefore('='); val value = kv.substringAfter('=', "")
                when (k) {
                    "v" -> v = value
                    "id" -> id = unpct(value)
                    "n" -> n = unpct(value)
                    "fp" -> fp = unpct(value)
                    "c" -> c = unpct(value)
                    "p" -> p = value.toInt()
                    "h" -> hosts = value.split(',').filter { it.isNotEmpty() }.map { unpct(it) }
                    // Same rule as BluetoothAdapter.checkBluetoothAddress (that's an Android stub in JVM tests);
                    // a bad address is dropped rather than failing the whole pairing link.
                    "bt" -> bt = unpct(value).uppercase().takeIf { BT_ADDRESS.matches(it) }
                    // Only wss:// (else null, so pairing falls back to the built-in relay).
                    "r" -> r = Link.safeRelay(unpct(value))
                }
            }
            if (v != "1" || fp.isEmpty() || c.isEmpty() || id.isEmpty()) null
            else PairUri(id, n, fp, c, p, hosts, bt, r)
        }.getOrNull()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Link protocol v1 (eDEX-DE docs/link/PROTOCOL.md, frozen): constants, envelope, framing.
// Pure Kotlin/JVM so the shared test vectors run as plain unit tests.
package dev.nullsect0r.edex.link.proto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

object Link {
    const val PROTO = 1
    const val MIN_PROTO = 1
    const val PORT = 47820
    const val ALPN = "edexlink/1"
    const val MDNS_TYPE = "_edexlink._tcp."
    const val RFCOMM_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c10"
    const val BLE_SERVICE_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c11"
    const val BLE_CHAR_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c12"
    const val RELAY_URL = "wss://link-relay.aricummings.com/v1"
    const val CODE_ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz"
    const val CODE_LEN = 10
    const val MAX_JSON = 1_048_576
    const val MAX_BINARY = 1_048_576 + 4096
    const val KIND_JSON: Byte = 0x4A
    const val KIND_BINARY: Byte = 0x42

    /** Features this phone build implements so far (announced in hello). */
    val PHONE_FEATURES = listOf("status", "notif", "clip", "files", "find", "media", "calls")

    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /**
     * [url] if it's a TLS relay URL (wss:// with a host), else null. A laptop- or QR-supplied ws:// or http://
     * relay would expose the relay's control traffic (and the phone's signed challenge) to the network.
     */
    fun safeRelay(url: String?): String? {
        val u = url?.trim() ?: return null
        if (!u.startsWith("wss://", ignoreCase = true)) return null
        val host = u.substring(6).substringBefore('/').substringBefore('?').substringAfterLast('@')
        return u.takeIf { host.isNotEmpty() && !host.startsWith(":") && u.none { it.isWhitespace() || it.isISOControl() } }
    }
}

/** The session envelope (§5.1). */
data class Envelope(val t: String, val seq: Long = 0, val ack: Long? = null, val b: JsonObject = JsonObject(emptyMap())) {
    val reliable get() = seq > 0

    /** Compact JSON in the reference field order: t, seq (if sequenced), ack (if set), b. */
    fun toJson(): String = buildJsonObject {
        put("t", JsonPrimitive(t))
        if (seq > 0) put("seq", JsonPrimitive(seq))
        if (ack != null) put("ack", JsonPrimitive(ack))
        put("b", b)
    }.toString()

    companion object {
        fun parse(text: String): Envelope {
            val o = Link.json.parseToJsonElement(text).jsonObject
            val t = (o["t"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw FrameException("no type")
            return Envelope(
                t = t,
                seq = (o["seq"] as? JsonPrimitive)?.longOrNull ?: 0,
                ack = (o["ack"] as? JsonPrimitive)?.longOrNull,
                b = (o["b"] as? JsonObject) ?: JsonObject(emptyMap()),
            )
        }
    }
}

class FrameException(message: String) : Exception(message)

/** A decoded frame: a JSON envelope or a binary chunk (header + bytes). */
sealed interface Frame {
    data class Json(val envelope: Envelope) : Frame
    data class Binary(val header: JsonObject, val data: ByteArray) : Frame
}

/** u32 big-endian length, then the kind byte, then the payload (§4). */
object FrameCodec {
    fun encodeJson(envelope: Envelope): ByteArray = encodeJsonText(envelope.toJson())

    fun encodeJsonText(json: String): ByteArray {
        val payload = json.toByteArray(Charsets.UTF_8)
        if (payload.size + 1 > Link.MAX_JSON) throw FrameException("JSON frame too large")
        return ByteBuffer.allocate(4 + 1 + payload.size).putInt(1 + payload.size).put(Link.KIND_JSON).put(payload).array()
    }

    fun encodeBinary(header: JsonObject, data: ByteArray): ByteArray {
        val h = header.toString().toByteArray(Charsets.UTF_8)
        val len = 1 + 4 + h.size + data.size
        if (len > Link.MAX_BINARY) throw FrameException("binary frame too large")
        return ByteBuffer.allocate(4 + len).putInt(len).put(Link.KIND_BINARY).putInt(h.size).put(h).put(data).array()
    }

    /** Reads one frame; throws [EOFException] at end of stream, [FrameException] on a protocol violation. */
    fun read(input: InputStream): Frame {
        val din = if (input is DataInputStream) input else DataInputStream(input)
        val len = din.readInt().toLong() and 0xFFFFFFFFL
        if (len < 1) throw FrameException("empty frame")
        val kind = din.readByte()
        val limit = when (kind) { Link.KIND_JSON -> Link.MAX_JSON; Link.KIND_BINARY -> Link.MAX_BINARY; else -> throw FrameException("unknown kind $kind") }
        if (len > limit) throw FrameException("frame too large: $len")
        val payload = ByteArray((len - 1).toInt()).also { din.readFully(it) }
        return decodePayload(kind, payload)
    }

    fun decode(bytes: ByteArray): Frame = read(DataInputStream(bytes.inputStream()))

    private fun decodePayload(kind: Byte, payload: ByteArray): Frame = when (kind) {
        Link.KIND_JSON -> Frame.Json(
            try { Envelope.parse(payload.toString(Charsets.UTF_8)) } catch (e: FrameException) { throw e } catch (e: Exception) { throw FrameException("bad JSON") }
        )
        else -> {
            if (payload.size < 4) throw FrameException("short binary frame")
            val hl = ByteBuffer.wrap(payload, 0, 4).int
            if (hl < 0 || hl > payload.size - 4) throw FrameException("bad binary header length")
            val header = try { Link.json.parseToJsonElement(payload.copyOfRange(4, 4 + hl).toString(Charsets.UTF_8)).jsonObject } catch (e: Exception) { throw FrameException("bad binary header") }
            Frame.Binary(header, payload.copyOfRange(4 + hl, payload.size))
        }
    }

    fun write(out: OutputStream, frame: ByteArray) { out.write(frame); out.flush() }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

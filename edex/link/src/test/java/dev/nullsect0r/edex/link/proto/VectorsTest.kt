// SPDX-License-Identifier: AGPL-3.0-or-later
// Runs eDEX-DE's link-proto test vectors (PROTOCOL.md §11) against the phone implementation.
package dev.nullsect0r.edex.link.proto

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorsTest {
    private fun load(name: String) = Link.json.parseToJsonElement(
        javaClass.classLoader!!.getResource("vectors/$name.json")!!.readText()
    )

    @Test fun frames() {
        for (v in load("frames").jsonArray.map { it.jsonObject }) {
            val name = v["name"]!!.jsonPrimitive.content
            val bytes = Crypto.unhex(v["frame_hex"]!!.jsonPrimitive.content)
            when (v["kind"]!!.jsonPrimitive.content) {
                "json" -> {
                    val json = v["json"]!!.jsonPrimitive.content
                    // Encode: the envelope re-serialised in reference order gives the exact bytes.
                    val env = Envelope.parse(json)
                    assertEquals(name, Crypto.hex(bytes), Crypto.hex(FrameCodec.encodeJson(env)))
                    // Decode.
                    val f = FrameCodec.decode(bytes) as Frame.Json
                    assertEquals(name, env, f.envelope)
                }
                "binary" -> {
                    val header = v["header"]!!.jsonObject
                    val data = Crypto.unhex(v["data_hex"]!!.jsonPrimitive.content)
                    val f = FrameCodec.decode(bytes) as Frame.Binary
                    assertEquals(name, header, f.header)
                    assertTrue(name, data.contentEquals(f.data))
                    // Re-encode with the header keys in the vector's byte order.
                    val headerText = String(bytes, 9, (bytes[5].toInt() shl 24 or (bytes[6].toInt() and 0xFF shl 16) or (bytes[7].toInt() and 0xFF shl 8) or (bytes[8].toInt() and 0xFF)))
                    val reHeader = Link.json.parseToJsonElement(headerText).jsonObject
                    assertEquals(name, Crypto.hex(bytes), Crypto.hex(FrameCodec.encodeBinary(reHeader, data)))
                }
            }
        }
    }

    @Test fun messages() {
        for (m in load("messages").jsonArray.map { it.jsonObject }) {
            val env = Envelope(t = m["t"]!!.jsonPrimitive.content, b = m["b"] as? JsonObject ?: JsonObject(emptyMap()))
            val back = (FrameCodec.decode(FrameCodec.encodeJson(env)) as Frame.Json).envelope
            assertEquals(env.t, back.t)
            assertEquals(env.b, back.b)
        }
    }

    @Test fun pairing() {
        val p = load("pairing").jsonObject
        for (f in p["fingerprints"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(f["fp"]!!.jsonPrimitive.content, Crypto.fingerprint(Crypto.unhex(f["spki_der_hex"]!!.jsonPrimitive.content)))
        }
        p["pair_id"]!!.jsonObject.let {
            val a = it["fp_a"]!!.jsonPrimitive.content; val b = it["fp_b"]!!.jsonPrimitive.content
            assertEquals(it["pair_id"]!!.jsonPrimitive.content, Crypto.pairId(a, b))
            assertEquals(it["pair_id"]!!.jsonPrimitive.content, Crypto.pairId(b, a))
        }
        p["sas"]!!.jsonObject.let {
            assertEquals(it["sas"]!!.jsonPrimitive.content,
                Crypto.sas(it["fp_laptop"]!!.jsonPrimitive.content, it["fp_phone"]!!.jsonPrimitive.content, it["code"]!!.jsonPrimitive.content))
        }
        p["rendezvous"]!!.jsonObject.let {
            assertEquals(it["id"]!!.jsonPrimitive.content, Crypto.rendezvousId(it["code"]!!.jsonPrimitive.content))
        }
        p["code_from_random"]!!.jsonObject.let {
            val code = Crypto.codeFromRandom(Crypto.unhex(it["random_hex"]!!.jsonPrimitive.content))
            assertEquals(it["code"]!!.jsonPrimitive.content, code)
            assertTrue(Crypto.validCode(code))
        }
        for (b in p["ble"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(b["id_hex"]!!.jsonPrimitive.content,
                Crypto.hex(Crypto.bleRotatingId(b["pair_id"]!!.jsonPrimitive.content, b["unix_seconds"]!!.jsonPrimitive.long)))
        }
        p["uri"]!!.jsonObject.let {
            val parsed = PairUri.parse(it["uri"]!!.jsonPrimitive.content)
            assertNotNull(parsed)
            val expected = PairUri(
                deviceId = it["device_id"]!!.jsonPrimitive.content, name = it["name"]!!.jsonPrimitive.content,
                fp = it["fp"]!!.jsonPrimitive.content, code = it["code"]!!.jsonPrimitive.content,
                port = it["port"]!!.jsonPrimitive.content.toInt(),
                hosts = (it["hosts"] as JsonArray).map { h -> h.jsonPrimitive.content },
                bt = it["bt"]?.jsonPrimitive?.content, relay = it["relay"]?.jsonPrimitive?.content,
            )
            assertEquals(expected, parsed)
            assertEquals(it["uri"]!!.jsonPrimitive.content, expected.toUri())
        }
    }
}

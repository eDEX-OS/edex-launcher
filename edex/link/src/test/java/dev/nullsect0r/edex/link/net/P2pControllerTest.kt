// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pControllerTest {
    private class FakeRadio : P2pRadio {
        var joinError: String? = null
        var hotspot = HotspotResult("DIRECT-phone", "secretpass")
        val calls = mutableListOf<String>()
        override suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?): String? { calls += "join $ssid $passphrase $freqMhz"; return joinError }
        override fun leaveGroup() { calls += "leave" }
        override suspend fun startHotspot(): HotspotResult { calls += "hotspot"; return hotspot }
        override fun stopHotspot() { calls += "stopHotspot" }
    }

    private class FakeHost : P2pHost {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val dials = mutableListOf<String>()
        var reachable = setOf<String>()
        var link = false
        var enabled = true
        var now = 1_000_000L
        var lastBulk = 0L
        override fun send(t: String, b: JsonObject) { sent += t to b }
        override suspend fun dial(host: String, port: Int): Boolean {
            dials += "$host:$port"
            return ("$host:$port" in reachable).also { if (it) link = true }
        }
        override fun hasLink() = link
        override fun closeLink() { link = false }
        override fun enabled() = enabled
        override fun nowMs() = now
        override fun lastBulkMs() = lastBulk
        fun types() = sent.map { it.first }
    }

    private val radio = FakeRadio()
    private val host = FakeHost()
    private val c = P2pController(radio, host, idleMs = 60_000, dialAttempts = 2, dialSpacingMs = 1)

    private val offer = buildJsonObject {
        put("mode", JsonPrimitive("p2p")); put("ssid", JsonPrimitive("DIRECT-xy-eDEX")); put("passphrase", JsonPrimitive("pw12345678"))
        put("freq", JsonPrimitive(5180)); put("host", JsonPrimitive("192.168.49.1")); put("port", JsonPrimitive(47820))
    }
    private val request = buildJsonObject { put("mode", JsonPrimitive("hotspot")) }
    private fun candidates(host: String) = buildJsonObject {
        put("p2p", buildJsonArray { add(buildJsonObject { put("host", JsonPrimitive(host)); put("port", JsonPrimitive(47820)) }) })
    }

    @Test fun p2pOfferJoinsAndDialsTheOffersHost() = runBlocking {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("join DIRECT-xy-eDEX pw12345678 5180"), radio.calls)
        assertEquals(listOf("link.p2p.result"), host.types())
        assertEquals("true", host.sent[0].second["ok"]!!.jsonPrimitive.content)
        assertEquals("192.168.49.1:47820", host.dials.first())
        assertTrue(host.link)
        assertEquals(P2pController.Mode.Group, c.mode)
    }

    @Test fun joinFailureAnswersOkFalse() = runBlocking {
        radio.joinError = "Wi-Fi Direct failed (2)"
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("link.p2p.result"), host.types())
        assertEquals("false", host.sent[0].second["ok"]!!.jsonPrimitive.content)
        assertEquals("Wi-Fi Direct failed (2)", host.sent[0].second["error"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue(host.dials.isEmpty())
    }

    @Test fun joinedButUnreachableLeavesAndCloses() = runBlocking {
        c.onControl("link.p2p.offer", offer)
        assertEquals(2, host.dials.size)
        assertEquals(listOf("link.p2p.result", "link.p2p.close"), host.types())
        assertTrue("leave" in radio.calls)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun disabledTransportRefuses() = runBlocking {
        host.enabled = false
        c.onControl("link.p2p.offer", offer)
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("link.p2p.result", "link.p2p.result"), host.types())
        assertTrue(host.sent.all { it.second["error"]!!.jsonPrimitive.content == "disabled" })
        assertTrue(radio.calls.isEmpty())
    }

    @Test fun hotspotOfferFromLaptopIsUnsupported() = runBlocking {
        c.onControl("link.p2p.offer", request)
        assertEquals("unsupported", host.sent.single().second["error"]!!.jsonPrimitive.content)
    }

    @Test fun hotspotRequestOffersCredentialsThenDialsP2pCandidates() = runBlocking {
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("hotspot"), radio.calls)
        val (t, b) = host.sent.single()
        assertEquals("link.p2p.offer", t)
        assertEquals("hotspot", b["mode"]!!.jsonPrimitive.content)
        assertEquals("DIRECT-phone", b["ssid"]!!.jsonPrimitive.content)
        assertEquals("secretpass", b["passphrase"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        host.reachable = setOf("192.168.43.20:47820")
        c.onCandidates(candidates("192.168.43.20"))
        assertTrue(host.link)
    }

    @Test fun hotspotFailureAnswersOkFalse() = runBlocking {
        radio.hotspot = HotspotResult(error = "hotspot failed (2)")
        c.onControl("link.p2p.request", request)
        val (t, b) = host.sent.single()
        assertEquals("link.p2p.result", t)
        assertEquals("false", b["ok"]!!.jsonPrimitive.content)
        assertEquals("hotspot failed (2)", b["error"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun candidatesIgnoredWhenNothingIsUp() = runBlocking {
        host.reachable = setOf("192.168.43.20:47820")
        c.onCandidates(candidates("192.168.43.20"))
        assertTrue(host.dials.isEmpty())
    }

    @Test fun idleSixtySecondsTearsDownAndSendsClose() = runBlocking {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 30_000; host.lastBulk = host.now
        host.now += 59_000; c.tick()
        assertEquals(P2pController.Mode.Group, c.mode)
        host.now += 1_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals("link.p2p.close", host.types().last())
        assertFalse(host.link)
        assertTrue("leave" in radio.calls)
    }

    @Test fun incomingCloseTearsDownWithoutEcho() = runBlocking {
        c.onControl("link.p2p.request", request)
        c.onControl("link.p2p.close", JsonObject(emptyMap()))
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
        assertEquals(listOf("link.p2p.offer"), host.types())
    }

    @Test fun laptopRejectingOurHotspotStopsIt() = runBlocking {
        c.onControl("link.p2p.request", request)
        c.onControl("link.p2p.result", buildJsonObject { put("ok", JsonPrimitive(false)); put("error", JsonPrimitive("join failed")) })
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
    }

    @Test fun offerWhileHotspotUpReplacesIt() = runBlocking {
        c.onControl("link.p2p.request", request)
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("hotspot", "stopHotspot", "join DIRECT-xy-eDEX pw12345678 5180"), radio.calls)
        assertEquals(P2pController.Mode.Group, c.mode)
    }

    @Test fun raiseForBulkWaitsForTheLaptopToJoin() = runBlocking {
        host.reachable = setOf("192.168.43.20:47820")
        val r = async { c.raiseForBulk(timeoutMs = 5_000, pollMs = 5) }
        while (host.sent.none { it.first == "link.p2p.offer" }) delay(1)
        c.onCandidates(candidates("192.168.43.20"))
        assertTrue(r.await())
    }

    @Test fun raiseForBulkFailsFastWhenHotspotFails() = runBlocking {
        radio.hotspot = HotspotResult(error = "no")
        assertFalse(c.raiseForBulk(timeoutMs = 5_000, pollMs = 5))
        assertTrue(host.sent.isEmpty()) // the laptop didn't ask: nothing to answer
    }

    @Test fun shutdownTellsTheLaptop() = runBlocking {
        c.onControl("link.p2p.request", request)
        c.shutdown()
        assertEquals("link.p2p.close", host.types().last())
        assertEquals(P2pController.Mode.Idle, c.mode)
    }
}

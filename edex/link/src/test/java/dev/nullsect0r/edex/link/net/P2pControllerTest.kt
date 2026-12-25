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
        var joinDelayMs = 0L
        var hotspot = HotspotResult("DIRECT-phone", "secretpass")
        val calls = mutableListOf<String>()
        override var onHotspotStopped: (() -> Unit)? = null
        override suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?, groupOwner: String?): String? { calls += "join $ssid $passphrase $freqMhz"; if (joinDelayMs > 0) delay(joinDelayMs); return joinError }
        override fun leaveGroup() { calls += "leave" }
        override suspend fun startHotspot(): HotspotResult { calls += "hotspot"; return hotspot }
        override fun stopHotspot() { calls += "stopHotspot" }
        override fun release() { calls += "release" }
    }

    private class FakeHost : P2pHost {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val dials = mutableListOf<String>()
        var reachable = setOf<String>()
        var link = false
        var enabled = true
        var now = 1_000_000L
        var lastP2pBulk = 0L
        override fun send(t: String, b: JsonObject) { sent += t to b }
        val dialTimeouts = mutableListOf<Long>()
        override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean {
            dials += "$host:$port"; dialTimeouts += timeoutMs
            return ("$host:$port" in reachable).also { if (it) link = true }
        }
        override fun hasLink() = link
        override fun closeLink() { link = false }
        override fun enabled() = enabled
        override fun nowMs() = now
        override fun lastP2pBulkMs() = lastP2pBulk
        var hotspotDrops = false
        override fun hotspotWouldDropLink() = hotspotDrops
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

    @Test fun p2pOfferJoinsDialsThenAnswersOk() = runBlocking {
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

    /**
     * The laptop (p2p.rs) moves on to asking for our hotspot only on ok:false while Offered; a close would put it
     * back to Idle and it would raise the same group again. So: one result, ok:false, after the dials; no close.
     */
    @Test fun joinedButUnreachableAnswersOkFalseNotClose() = runBlocking {
        c.onControl("link.p2p.offer", offer)
        assertEquals(2, host.dials.size)
        assertEquals(listOf("link.p2p.result"), host.types())
        assertEquals("false", host.sent[0].second["ok"]!!.jsonPrimitive.content)
        assertEquals("unreachable", host.sent[0].second["error"]!!.jsonPrimitive.content)
        assertTrue("leave" in radio.calls)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun dialsStopAtTheOfferBudget() = runBlocking {
        val slow = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 10_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 1, offerBudgetMs = 40_000)
        slow.onControl("link.p2p.offer", offer)
        assertEquals(4, host.dials.size) // 4 × 10 s reaches the 40 s budget: answer before the laptop's 45 s
        assertEquals("false", host.sent.single().second["ok"]!!.jsonPrimitive.content)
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

    @Test fun hotspotThatWouldDropWifiIsRefused() = runBlocking {
        host.hotspotDrops = true
        c.onControl("link.p2p.request", request)
        assertTrue(radio.calls.isEmpty())
        val (t, b) = host.sent.single()
        assertEquals("link.p2p.result", t)
        assertEquals("false", b["ok"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertFalse(c.raiseForBulk(timeoutMs = 10, pollMs = 1))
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
        host.now += 30_000; host.lastP2pBulk = host.now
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

    @Test fun repeatedHotspotRequestOffersAgain() = runBlocking {
        c.raiseForBulk(timeoutMs = 0, pollMs = 1) // our own big file raised it
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("link.p2p.offer", "link.p2p.offer"), host.types())
        assertEquals(listOf("hotspot"), radio.calls) // not restarted
        assertEquals("DIRECT-phone", host.sent[1].second["ssid"]!!.jsonPrimitive.content)
    }

    @Test fun hotspotStoppedBySystemTearsDownAndNextRequestRestarts() = runBlocking {
        c.onControl("link.p2p.request", request)
        radio.onHotspotStopped!!.invoke()
        c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals("link.p2p.close", host.types().last())
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("hotspot", "stopHotspot", "hotspot"), radio.calls)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
    }

    @Test fun noP2pLinkFor45sTearsDown() = runBlocking {
        c.onControl("link.p2p.request", request)
        host.lastP2pBulk = 0
        host.now += 44_000; c.tick()
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        host.now += 1_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
    }

    @Test fun linkWithoutP2pBulkIdlesOutAfter60s() = runBlocking {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 59_000; c.tick()
        assertEquals(P2pController.Mode.Group, c.mode) // the link is up: the no-link timer doesn't apply
        host.now += 1_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun shutdownNowTearsDownAndReleases() = runBlocking {
        c.onControl("link.p2p.request", request)
        c.shutdownNow()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals(listOf("hotspot", "stopHotspot", "release"), radio.calls)
        assertEquals("link.p2p.close", host.types().last())
    }

    @Test fun shutdownTellsTheLaptop() = runBlocking {
        c.onControl("link.p2p.request", request)
        c.shutdown()
        assertEquals("link.p2p.close", host.types().last())
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    /** A join that hangs (connect() callback never comes, group never forms) must still be answered in the budget. */
    @Test fun hangingJoinAnswersOkFalseInsideTheBudget() = runBlocking {
        radio.joinDelayMs = 60_000
        val quick = P2pController(radio, host, dialAttempts = 2, dialSpacingMs = 1, offerBudgetMs = 1_500, minDialMs = 500)
        val t0 = System.currentTimeMillis()
        quick.onControl("link.p2p.offer", offer)
        val took = System.currentTimeMillis() - t0
        assertTrue("took $took ms", took in 900..1_400) // budget minus the time kept for the dial
        assertEquals("Wi-Fi Direct join timed out", host.sent.single().second["error"]!!.jsonPrimitive.content)
        assertEquals("false", host.sent.single().second["ok"]!!.jsonPrimitive.content)
        assertTrue("leave" in radio.calls) // a half-made group is removed
        assertEquals(P2pController.Mode.Idle, quick.mode)
    }

    /** Each dial is capped by what's left of the 40 s budget (TLS + hello can't overrun the laptop's 45 s). */
    @Test fun dialTimeoutShrinksWithTheBudget() = runBlocking {
        val slow = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 15_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 1, offerBudgetMs = 40_000)
        slow.onControl("link.p2p.offer", offer)
        // 40 s left → 10 s cap, 25 s → 10 s, 10 s → 10 s; then -5 s: no more dials.
        assertEquals(listOf(10_000L, 10_000L, 10_000L), host.dialTimeouts)
        host.dialTimeouts.clear(); host.dials.clear(); host.sent.clear(); host.now = 1_000_000L
        val slower = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 12_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 1, offerBudgetMs = 40_000)
        slower.onControl("link.p2p.offer", offer)
        assertEquals(listOf(10_000L, 10_000L, 10_000L, 4_000L), host.dialTimeouts) // the last one gets only what's left
        assertEquals("false", host.sent.single().second["ok"]!!.jsonPrimitive.content)
    }
}

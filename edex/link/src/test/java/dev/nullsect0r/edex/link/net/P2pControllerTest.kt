// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Virtual time throughout (kotlinx-coroutines-test): the fake host's clock follows the test scheduler. */
@OptIn(ExperimentalCoroutinesApi::class)
class P2pControllerTest {
    private class FakeRadio : P2pRadio {
        var joinError: String? = null
        /** The join never answers (WifiP2pManager.connect without a callback). */
        var joinBlocks = false
        /** WifiP2pConfig.Builder rejecting the offer. */
        var joinThrows: Exception? = null
        var hotspot = HotspotResult("DIRECT-phone", "secretpass")
        val calls = mutableListOf<String>()
        override var onHotspotStopped: (() -> Unit)? = null
        override suspend fun joinGroup(ssid: String, passphrase: String, freqMhz: Int?, groupOwner: String?): String? {
            calls += "join $ssid $passphrase $freqMhz"
            joinThrows?.let { throw it }
            if (joinBlocks) awaitCancellation()
            return joinError
        }
        override fun leaveGroup() { calls += "leave" }
        override suspend fun startHotspot(): HotspotResult { calls += "hotspot"; return hotspot }
        override fun stopHotspot() { calls += "stopHotspot" }
        override fun release() { calls += "release" }
    }

    private class FakeHost : P2pHost {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val dials = mutableListOf<String>()
        val dialTimeouts = mutableListOf<Long>()
        /** send / closeLink in order. */
        val events = mutableListOf<String>()
        var reachable = setOf<String>()
        var link = false
        var enabled = true
        /** A dial whose handshake never finishes. */
        var dialBlocks = false
        var now = 1_000_000L
        var scheduler: TestCoroutineScheduler? = null
        var lastP2pBulk = 0L
        override fun send(t: String, b: JsonObject) { sent += t to b; events += "send $t" }
        override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean {
            dials += "$host:$port"; dialTimeouts += timeoutMs
            if (dialBlocks) awaitCancellation()
            return ("$host:$port" in reachable).also { if (it) link = true }
        }
        override fun hasLink() = link
        override fun closeLink() { if (link) events += "closeLink"; link = false }
        override fun enabled() = enabled
        override fun nowMs() = now + (scheduler?.currentTime ?: 0)
        override fun lastP2pBulkMs() = lastP2pBulk
        var hotspotDrops = false
        override fun hotspotWouldDropLink() = hotspotDrops
        fun types() = sent.map { it.first }
    }

    private val radio = FakeRadio()
    private val host = FakeHost()
    private val c = P2pController(radio, host, idleMs = 60_000, dialAttempts = 2, dialSpacingMs = 1)

    /** runTest with the host clock on the test scheduler (delay() moves nowMs()). */
    private fun vt(block: suspend TestScope.() -> Unit) = runTest { host.scheduler = testScheduler; block() }
    private fun okOf(i: Int) = host.sent[i].second["ok"]!!.jsonPrimitive.content
    private fun results() = host.sent.filter { it.first == "link.p2p.result" }.map { it.second["ok"]!!.jsonPrimitive.content }

    private val offer = buildJsonObject {
        put("mode", JsonPrimitive("p2p")); put("ssid", JsonPrimitive("DIRECT-xy-eDEX")); put("passphrase", JsonPrimitive("pw12345678"))
        put("freq", JsonPrimitive(5180)); put("host", JsonPrimitive("192.168.49.1")); put("port", JsonPrimitive(47820))
    }
    private val request = buildJsonObject { put("mode", JsonPrimitive("hotspot")) }
    private fun candidates(host: String) = buildJsonObject {
        put("p2p", buildJsonArray { add(buildJsonObject { put("host", JsonPrimitive(host)); put("port", JsonPrimitive(47820)) }) })
    }

    @Test fun p2pOfferJoinsDialsThenAnswersOk() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("join DIRECT-xy-eDEX pw12345678 5180"), radio.calls)
        assertEquals(listOf("link.p2p.result"), host.types())
        assertEquals("true", host.sent[0].second["ok"]!!.jsonPrimitive.content)
        assertEquals("192.168.49.1:47820", host.dials.first())
        assertTrue(host.link)
        assertEquals(P2pController.Mode.Group, c.mode)
    }

    @Test fun joinFailureAnswersOkFalse() = vt {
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
    @Test fun joinedButUnreachableAnswersOkFalseNotClose() = vt {
        c.onControl("link.p2p.offer", offer)
        assertEquals(2, host.dials.size)
        assertEquals(listOf("link.p2p.result"), host.types())
        assertEquals("false", host.sent[0].second["ok"]!!.jsonPrimitive.content)
        assertEquals("unreachable", host.sent[0].second["error"]!!.jsonPrimitive.content)
        assertTrue("leave" in radio.calls)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun dialsStopAtTheOfferBudget() = vt {
        val slow = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 10_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 1, offerBudgetMs = 40_000)
        slow.onControl("link.p2p.offer", offer)
        assertEquals(4, host.dials.size) // 4 × 10 s reaches the 40 s budget: answer before the laptop's 45 s
        assertEquals("false", host.sent.single().second["ok"]!!.jsonPrimitive.content)
    }

    @Test fun disabledTransportRefuses() = vt {
        host.enabled = false
        c.onControl("link.p2p.offer", offer)
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("link.p2p.result", "link.p2p.result"), host.types())
        assertTrue(host.sent.all { it.second["error"]!!.jsonPrimitive.content == "disabled" })
        assertTrue(radio.calls.isEmpty())
    }

    @Test fun hotspotOfferFromLaptopIsUnsupported() = vt {
        c.onControl("link.p2p.offer", request)
        assertEquals("unsupported", host.sent.single().second["error"]!!.jsonPrimitive.content)
    }

    @Test fun hotspotRequestOffersCredentialsThenDialsP2pCandidates() = vt {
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

    @Test fun hotspotThatWouldDropWifiIsRefused() = vt {
        host.hotspotDrops = true
        c.onControl("link.p2p.request", request)
        assertTrue(radio.calls.isEmpty())
        val (t, b) = host.sent.single()
        assertEquals("link.p2p.result", t)
        assertEquals("false", b["ok"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertFalse(c.raiseForBulk(timeoutMs = 10, pollMs = 1))
    }

    @Test fun hotspotFailureAnswersOkFalse() = vt {
        radio.hotspot = HotspotResult(error = "hotspot failed (2)")
        c.onControl("link.p2p.request", request)
        val (t, b) = host.sent.single()
        assertEquals("link.p2p.result", t)
        assertEquals("false", b["ok"]!!.jsonPrimitive.content)
        assertEquals("hotspot failed (2)", b["error"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    @Test fun candidatesIgnoredWhenNothingIsUp() = vt {
        host.reachable = setOf("192.168.43.20:47820")
        c.onCandidates(candidates("192.168.43.20"))
        assertTrue(host.dials.isEmpty())
    }

    @Test fun idleSixtySecondsTearsDownAndSendsClose() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 30_000; host.lastP2pBulk = host.now
        host.now += 59_000; c.tick()
        assertEquals(P2pController.Mode.Group, c.mode)
        host.now += 1_000; c.tick()
        assertEquals("link.p2p.close", host.types().last())
        assertEquals(P2pController.Mode.Closing, c.mode) // link and group stay a moment (see below)
        host.now += 4_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertFalse(host.link)
        assertTrue("leave" in radio.calls)
    }

    @Test fun incomingCloseTearsDownWithoutEcho() = vt {
        c.onControl("link.p2p.request", request)
        host.now += 3_000 // past the stale-close window
        c.onControl("link.p2p.close", JsonObject(emptyMap()))
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
        assertEquals(listOf("link.p2p.offer"), host.types())
    }

    @Test fun laptopRejectingOurHotspotStopsIt() = vt {
        c.onControl("link.p2p.request", request)
        c.onControl("link.p2p.result", buildJsonObject { put("ok", JsonPrimitive(false)); put("error", JsonPrimitive("join failed")) })
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
    }

    @Test fun offerWhileHotspotUpReplacesIt() = vt {
        c.onControl("link.p2p.request", request)
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("hotspot", "stopHotspot", "join DIRECT-xy-eDEX pw12345678 5180"), radio.calls)
        assertEquals(P2pController.Mode.Group, c.mode)
    }

    @Test fun raiseForBulkWaitsForTheLaptopToJoin() = vt {
        host.reachable = setOf("192.168.43.20:47820")
        val r = async { c.raiseForBulk(timeoutMs = 5_000, pollMs = 5) }
        while (host.sent.none { it.first == "link.p2p.offer" }) delay(1)
        c.onCandidates(candidates("192.168.43.20"))
        assertTrue(r.await())
    }

    @Test fun raiseForBulkFailsFastWhenHotspotFails() = vt {
        radio.hotspot = HotspotResult(error = "no")
        assertFalse(c.raiseForBulk(timeoutMs = 5_000, pollMs = 5))
        assertTrue(host.sent.isEmpty()) // the laptop didn't ask: nothing to answer
    }

    @Test fun repeatedHotspotRequestOffersAgain() = vt {
        c.raiseForBulk(timeoutMs = 0, pollMs = 1) // our own big file raised it
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("link.p2p.offer", "link.p2p.offer"), host.types())
        assertEquals(listOf("hotspot"), radio.calls) // not restarted
        assertEquals("DIRECT-phone", host.sent[1].second["ssid"]!!.jsonPrimitive.content)
    }

    @Test fun hotspotStoppedBySystemTearsDownAndNextRequestRestarts() = vt {
        c.onControl("link.p2p.request", request)
        radio.onHotspotStopped!!.invoke()
        c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals("link.p2p.close", host.types().last())
        c.onControl("link.p2p.request", request) // within the 5-minute backoff: refused
        assertEquals("false", host.sent.last().second["ok"]!!.jsonPrimitive.content)
        host.now += 300_000
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("hotspot", "stopHotspot", "hotspot"), radio.calls)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
    }

    @Test fun noP2pLinkFor45sTearsDown() = vt {
        c.onControl("link.p2p.request", request)
        host.lastP2pBulk = 0
        host.now += 44_000; c.tick()
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        host.now += 1_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("stopHotspot" in radio.calls)
    }

    @Test fun linkWithoutP2pBulkIdlesOutAfter60s() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 59_000; c.tick()
        assertEquals(P2pController.Mode.Group, c.mode) // the link is up: the no-link timer doesn't apply
        host.now += 1_000; c.tick()
        assertEquals(P2pController.Mode.Closing, c.mode)
        assertEquals("link.p2p.close", host.types().last())
    }

    @Test fun shutdownNowTearsDownAndReleases() = vt {
        c.onControl("link.p2p.request", request)
        c.shutdownNow()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals(listOf("hotspot", "stopHotspot", "release"), radio.calls)
        assertEquals("link.p2p.close", host.types().last())
    }

    @Test fun shutdownTellsTheLaptop() = vt {
        c.onControl("link.p2p.request", request)
        c.shutdown()
        assertEquals("link.p2p.close", host.types().last())
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    // ---- p2p-review fixes ------------------------------------------------------------------------------

    /**
     * #1: a phone-initiated teardown sends link.p2p.close first and keeps the p2p link and the group until
     * the laptop dropped the link (it removes the group on our close): the laptop must not see the link die
     * first (p2p.rs LinkLost → Failed for 5 minutes).
     */
    @Test fun phoneTeardownSendsCloseBeforeTheLinkGoes() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 60_000; c.tick() // idle
        assertEquals("send link.p2p.close", host.events.last())
        assertTrue(host.link) // not closed yet
        assertFalse("leave" in radio.calls)
        host.now += 1_000; c.tick()
        assertTrue(host.link)
        host.link = false // the laptop read the close and removed its group
        c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("leave" in radio.calls)
        assertEquals(1, host.types().count { it == "link.p2p.close" })
    }

    @Test fun closeGraceEndsEvenIfTheLaptopKeepsTheLink() = vt {
        c.onControl("link.p2p.request", request)
        host.reachable = setOf("192.168.43.20:47820")
        c.onCandidates(candidates("192.168.43.20"))
        host.now += 60_000; c.tick()
        assertEquals(P2pController.Mode.Closing, c.mode)
        host.now += 4_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals(listOf("send link.p2p.offer", "send link.p2p.close", "closeLink"), host.events)
        assertEquals(listOf("hotspot", "stopHotspot"), radio.calls)
    }

    /** #8: shutdown (switch off, unpair) also tells the laptop before the link goes. */
    @Test fun shutdownSendsCloseBeforeClosingTheLink() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        c.shutdown()
        assertEquals(listOf("send link.p2p.result", "send link.p2p.close", "closeLink"), host.events)
    }

    /** A request (or offer) for a new session during the grace finishes the old one first. */
    @Test fun requestDuringCloseGraceStartsFresh() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        c.onControl("link.p2p.offer", offer)
        host.now += 60_000; c.tick()
        c.onControl("link.p2p.request", request)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        assertEquals(listOf("join DIRECT-xy-eDEX pw12345678 5180", "leave", "hotspot"), radio.calls)
    }

    /**
     * #2: request → candidates → the dial fails → the no-link teardown: the dial failure is reported, and the
     * laptop's next request within 5 minutes gets ok:false (its Failed backoff) instead of a fresh hotspot.
     */
    @Test fun failedHotspotSessionBacksOffFiveMinutes() = vt {
        c.onControl("link.p2p.request", request)
        c.onCandidates(candidates("192.168.43.20")) // unreachable
        assertEquals(listOf("false"), results())
        host.now += 45_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertEquals("link.p2p.close", host.types().last())
        c.onControl("link.p2p.request", request)
        assertEquals(listOf("false", "false"), results())
        assertEquals(listOf("hotspot", "stopHotspot"), radio.calls) // not raised again
        assertFalse(c.raiseForBulk(timeoutMs = 1_000, pollMs = 10)) // nor for our own files
        host.now += 300_000
        c.onControl("link.p2p.request", request)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
    }

    /** #2: a failed group join refuses the next offer for 5 minutes, but the hotspot fallback still works. */
    @Test fun failedJoinBacksOffOffersButNotTheHotspot() = vt {
        radio.joinError = "Wi-Fi Direct failed (2)"
        c.onControl("link.p2p.offer", offer)
        radio.joinError = null
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("false", "false"), results())
        assertEquals(1, radio.calls.count { it.startsWith("join") })
        c.onControl("link.p2p.request", request)
        assertEquals(P2pController.Mode.Hotspot, c.mode)
    }

    /** #2: candidates restart the 45 s no-link clock (the laptop's join may take most of its 45 s). */
    @Test fun candidatesRestartTheNoLinkClock() = vt {
        c.onControl("link.p2p.request", request)
        host.now += 40_000
        c.onCandidates(candidates("192.168.43.20")) // fails; the laptop may send more
        host.now += 10_000; c.tick()
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        host.now += 35_000; c.tick()
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    /**
     * #3: a join that never answers (connect() callback never comes, group never forms) still gets ok:false
     * inside the 40 s budget (minus the time kept for the dial), and the half-made group is left.
     */
    @Test fun hungJoinAnswersWithinTheBudget() = vt {
        radio.joinBlocks = true
        c.onControl("link.p2p.offer", offer)
        assertEquals(32_000L, testScheduler.currentTime)
        assertEquals(listOf("false"), results())
        assertEquals("Wi-Fi Direct join timed out", host.sent.single().second["error"]!!.jsonPrimitive.content)
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("leave" in radio.calls)
    }

    /** #3: a dial whose handshake hangs is cut at the deadline; each dial gets only what's left. */
    @Test fun hungDialAnswersWithinTheBudget() = vt {
        host.dialBlocks = true
        c.onControl("link.p2p.offer", offer)
        assertTrue(testScheduler.currentTime <= 40_000L)
        assertEquals(listOf("false"), results())
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue(host.dialTimeouts.all { it in 1..10_000 })
    }

    /** #3: each dial is capped by what's left of the 40 s budget (TLS + hello can't overrun the laptop's 45 s). */
    @Test fun dialTimeoutShrinksWithTheBudget() = vt {
        val slow = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 15_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 0, offerBudgetMs = 40_000)
        slow.onControl("link.p2p.offer", offer)
        // 40 s left → 10 s cap, 25 s → 10 s, 10 s → 10 s; then -5 s: no more dials.
        assertEquals(listOf(10_000L, 10_000L, 10_000L), host.dialTimeouts)
        host.dialTimeouts.clear(); host.sent.clear(); host.now += 400_000 // past the group backoff
        val slower = P2pController(radio, object : P2pHost by host {
            override suspend fun dial(host: String, port: Int, timeoutMs: Long): Boolean { this@P2pControllerTest.host.now += 12_000; return this@P2pControllerTest.host.dial(host, port, timeoutMs) }
        }, dialAttempts = 8, dialSpacingMs = 0, offerBudgetMs = 40_000)
        slower.onControl("link.p2p.offer", offer)
        // 40 → 10, 28 → 10, 16 → 10, 4 → 4: the last dial only gets what's left.
        assertEquals(listOf(10_000L, 10_000L, 10_000L, 4_000L), host.dialTimeouts)
    }

    /** #3: the controller isn't wedged by a hung dial: a close queued behind it is handled afterwards. */
    @Test fun hungDialDoesNotWedgeTheController() = vt {
        host.dialBlocks = true
        val offerJob = launch { c.onControl("link.p2p.offer", offer) }
        val closeJob = launch { c.onControl("link.p2p.close", JsonObject(emptyMap())) }
        runCurrent()
        assertFalse(closeJob.isCompleted)
        testScheduler.advanceUntilIdle()
        assertTrue(offerJob.isCompleted && closeJob.isCompleted)
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    /** #4: WifiP2pConfig.Builder throwing on the offer → teardown + ok:false, not a stuck Joining. */
    @Test fun joinExceptionAnswersOkFalse() = vt {
        radio.joinThrows = IllegalArgumentException("network name must start with DIRECT-xy")
        c.onControl("link.p2p.offer", offer)
        assertEquals(listOf("false"), results())
        assertEquals(P2pController.Mode.Idle, c.mode)
        assertTrue("leave" in radio.calls)
    }

    /** #5: a close right after we started a new session belongs to the old one and is ignored. */
    @Test fun staleCloseDoesNotKillANewSession() = vt {
        c.onControl("link.p2p.request", request)
        host.now += 500
        c.onControl("link.p2p.close", JsonObject(emptyMap()))
        assertEquals(P2pController.Mode.Hotspot, c.mode)
        host.now += 3_000
        c.onControl("link.p2p.close", JsonObject(emptyMap()))
        assertEquals(P2pController.Mode.Idle, c.mode)
    }

    /** #6: raiseForBulk gives the laptop's own offer a few seconds before raising the hotspot. */
    @Test fun raiseForBulkLetsTheLaptopOfferFirst() = vt {
        host.reachable = setOf("192.168.49.1:47820")
        val r = async { c.raiseForBulk(timeoutMs = 30_000, pollMs = 100) }
        delay(1_500)
        c.onControl("link.p2p.offer", offer)
        assertTrue(r.await())
        assertFalse("hotspot" in radio.calls)
        assertEquals(P2pController.Mode.Group, c.mode)
    }

    @Test fun raiseForBulkRaisesWhenTheLaptopStaysQuiet() = vt {
        val r = async { c.raiseForBulk(timeoutMs = 1_000, pollMs = 100) }
        delay(4_900)
        assertTrue(radio.calls.isEmpty())
        delay(200)
        assertEquals(listOf("hotspot"), radio.calls)
        r.await()
    }

    /** #7: the system reporting an older hotspot stopped mustn't drop the current reservation. */
    @Test fun staleHotspotStoppedKeepsTheCurrentReservation() {
        val slot = ReservationSlot<Any>()
        val old = Any(); val new = Any()
        slot.set(old)
        assertTrue(slot.stopped(old))
        slot.set(new)
        assertFalse(slot.stopped(old)) // late callback from the old hotspot
        assertFalse(slot.stopped(null))
        assertTrue(slot.current === new)
        assertTrue(slot.take() === new)
        assertEquals(null, slot.current)
    }
}

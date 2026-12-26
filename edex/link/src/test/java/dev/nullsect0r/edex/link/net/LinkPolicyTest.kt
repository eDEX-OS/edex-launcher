// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepalivePolicyTest {
    private val now = 1_000_000_000L
    private fun i(screen: Boolean = false, xfer: Boolean = false, last: Long = 0) = KeepalivePolicy.Inputs(screen, xfer, last)

    @Test fun idleIs240() = assertEquals(240L, KeepalivePolicy.intervalS(i(), now))
    @Test fun screenOnIs25() = assertEquals(25L, KeepalivePolicy.intervalS(i(screen = true), now))
    @Test fun transferIs25() = assertEquals(25L, KeepalivePolicy.intervalS(i(xfer = true), now))

    @Test fun featureMessageKeeps25ForTwoMinutes() {
        assertEquals(25L, KeepalivePolicy.intervalS(i(last = now - 119_999), now))
        assertEquals(240L, KeepalivePolicy.intervalS(i(last = now - 120_000), now))
    }

    @Test fun msUntilChangeOnlyForTheMessageWindow() {
        assertEquals(20_000L, KeepalivePolicy.msUntilChange(i(last = now - 100_000), now))
        assertNull(KeepalivePolicy.msUntilChange(i(screen = true, last = now - 100_000), now))
        assertNull(KeepalivePolicy.msUntilChange(i(), now))
        assertNull(KeepalivePolicy.msUntilChange(i(last = now - 200_000), now))
    }

    @Test fun deadTimerGraceAfterShortening() {
        // 240 -> 25 just now: the old window (485 s) still applies.
        assertEquals(485_000L, KeepalivePolicy.deadAfterMs(25, 240, now, now + 10_000))
        // After the old window: the new one (55 s).
        assertEquals(55_000L, KeepalivePolicy.deadAfterMs(25, 240, now, now + 485_000))
        // Lengthening applies at once.
        assertEquals(485_000L, KeepalivePolicy.deadAfterMs(240, 25, now, now))
    }
}

class BulkPlannerTest {
    private val max = BulkPlanner.DEFAULT_BULK_MAX_BT_BYTES
    private fun plan(size: Long, links: List<String>, p2p: Boolean = true, relay: Boolean = true, triedP2p: Boolean = false, triedRelay: Boolean = false) =
        BulkPlanner.plan(size, size, max, links, p2p, relay, triedP2p, triedRelay)

    @Test fun fastestOrder() {
        assertEquals("p2p", BulkPlanner.fastest(listOf("bt", "relay", "lan", "p2p")))
        assertEquals("lan", BulkPlanner.fastest(listOf("bt", "tailnet", "lan")))
        assertEquals("tailnet", BulkPlanner.fastest(listOf("bt", "relay", "tailnet")))
        assertEquals("relay", BulkPlanner.fastest(listOf("bt", "relay")))
        assertEquals("bt", BulkPlanner.fastest(listOf("bt")))
        assertNull(BulkPlanner.fastest(emptyList()))
    }

    @Test fun smallFileGoesOnBt() = assertEquals(BulkPlanner.Plan.Send("bt"), plan(max, listOf("bt")))
    @Test fun bigFileOnFastLink() = assertEquals(BulkPlanner.Plan.Send("lan"), plan(max + 1, listOf("bt", "lan")))
    @Test fun nothingUpWaits() = assertEquals(BulkPlanner.Plan.Wait, plan(10, emptyList()))

    @Test fun bigFileOnlyBtRaisesP2pThenRelayThenTrickles() {
        val big = max + 1
        assertEquals(BulkPlanner.Plan.RaiseP2p, plan(big, listOf("bt")))
        assertEquals(BulkPlanner.Plan.TryRelay, plan(big, listOf("bt"), triedP2p = true))
        val t = plan(big, listOf("bt"), triedP2p = true, triedRelay = true)
        assertTrue(t is BulkPlanner.Plan.Trickle)
        assertEquals(BulkPlanner.etaS(big, BulkPlanner.BT_BYTES_PER_S), (t as BulkPlanner.Plan.Trickle).etaS)
    }

    @Test fun disabledTransportsAreSkipped() {
        val big = max + 1
        assertEquals(BulkPlanner.Plan.TryRelay, plan(big, listOf("bt"), p2p = false))
        assertTrue(plan(big, listOf("bt"), p2p = false, relay = false) is BulkPlanner.Plan.Trickle)
    }

    @Test fun fastLinkAppearingMidTrickleWins() =
        assertEquals(BulkPlanner.Plan.Send("p2p"), plan(max + 1, listOf("bt", "p2p"), triedP2p = true, triedRelay = true))

    @Test fun etaRoundsUp() {
        assertEquals(2L, BulkPlanner.etaS(150_001, 150_000))
        assertEquals(0L, BulkPlanner.etaS(0, 150_000))
    }

    @Test fun onlyBt() {
        assertTrue(BulkPlanner.onlyBt(listOf("bt")))
        assertFalse(BulkPlanner.onlyBt(listOf("bt", "relay")))
        assertFalse(BulkPlanner.onlyBt(emptyList()))
    }

    @Test fun chunkSizes() {
        assertEquals(16 * 1024, BulkPlanner.chunkBytes("bt"))
        assertEquals(256 * 1024, BulkPlanner.chunkBytes("p2p"))
    }
}

class RelayPolicyTest {
    private val T = RelayPolicy.Trigger.entries

    @Test fun checksOnlyWhenNothingElseIsUp() {
        for (t in T.filter { it != RelayPolicy.Trigger.Bulk }) {
            assertTrue(t.name, RelayPolicy.shouldCheck(t, emptyList(), relayHeld = false, relayAllowed = true))
            assertFalse(t.name, RelayPolicy.shouldCheck(t, listOf("lan"), relayHeld = false, relayAllowed = true))
            assertFalse(t.name, RelayPolicy.shouldCheck(t, listOf("bt"), relayHeld = false, relayAllowed = true))
        }
    }

    @Test fun bulkChecksEvenWithBt() =
        assertTrue(RelayPolicy.shouldCheck(RelayPolicy.Trigger.Bulk, listOf("bt"), relayHeld = false, relayAllowed = true))

    @Test fun neverWhenDisabledOrAlreadyHeld() {
        assertFalse(RelayPolicy.shouldCheck(RelayPolicy.Trigger.Unlock, emptyList(), relayHeld = true, relayAllowed = true))
        assertFalse(RelayPolicy.shouldCheck(RelayPolicy.Trigger.Bulk, emptyList(), relayHeld = false, relayAllowed = false))
    }

    @Test fun holdOnlyWhilePresentAndUseful() {
        assertTrue(RelayPolicy.keepAfterCheck(peerPresent = true, otherLinks = emptyList(), bulkWanted = false))
        assertFalse(RelayPolicy.keepAfterCheck(peerPresent = false, otherLinks = emptyList(), bulkWanted = false))
        assertFalse(RelayPolicy.keepAfterCheck(peerPresent = true, otherLinks = listOf("lan"), bulkWanted = false))
        assertTrue(RelayPolicy.keepAfterCheck(peerPresent = true, otherLinks = listOf("bt"), bulkWanted = true))
        assertFalse(RelayPolicy.keepAfterCheck(peerPresent = false, otherLinks = listOf("bt"), bulkWanted = true))
    }

    @Test fun releaseWhenSomethingElseIsUp() {
        assertTrue(RelayPolicy.shouldRelease(listOf("lan"), bulkWanted = false, isActive = false))
        assertFalse(RelayPolicy.shouldRelease(emptyList(), bulkWanted = false, isActive = false))
        assertFalse(RelayPolicy.shouldRelease(listOf("bt"), bulkWanted = true, isActive = false))
        // The laptop still uses it as the active link: wait for link.use to move first.
        assertFalse(RelayPolicy.shouldRelease(listOf("lan"), bulkWanted = false, isActive = true))
    }
}

class NoLinkRetryTest {
    @Test fun backsOffThenStops() {
        assertEquals(listOf(10_000L, 30_000L, 60_000L, 120_000L), (0..3).map { RelayPolicy.noLinkRetryMs(it) })
        assertNull(RelayPolicy.noLinkRetryMs(4))
    }
}

class MdnsPolicyTest {
    @Test fun requiresTheLaptopsId() {
        assertTrue(MdnsPolicy.accept("abc", "1", "abc"))
        assertTrue(MdnsPolicy.accept("abc", null, "abc"))
        assertFalse(MdnsPolicy.accept(null, "1", "abc")) // no id TXT: someone else's service
        assertFalse(MdnsPolicy.accept("xyz", "1", "abc"))
        assertFalse(MdnsPolicy.accept("abc", "2", "abc"))
        assertFalse(MdnsPolicy.accept("abc", "1", null))
    }

    @Test fun keepsNewestFour() {
        var l = emptyList<Pair<String, Int>>()
        for (i in 1..6) l = MdnsPolicy.add(l, "10.0.0.$i" to 47820, emptySet())
        assertEquals((6 downTo 3).map { "10.0.0.$it" to 47820 }, l)
    }

    @Test fun neverEvictsAVerifiedHost() {
        val real = "192.168.1.20" to 47820
        var l = MdnsPolicy.add(emptyList(), real, setOf(real))
        for (i in 1..50) l = MdnsPolicy.add(l, "10.0.0.$i" to 47820, setOf(real))
        assertEquals(real, l.first())
        assertEquals(MdnsPolicy.MAX_HOSTS, l.size)
        assertTrue("10.0.0.50" to 47820 in l) // the newest still gets a slot
    }
}

class OutboxPolicyTest {
    private val now = 10_000_000_000L
    private fun e(seq: Long, ageMs: Long = 0) = OutboxPolicy.Entry(seq, now - ageMs)

    @Test fun nothingWhileSmallAndFresh() =
        assertEquals(emptyList<Long>(), OutboxPolicy.toTombstone((1L..10).map { e(it) }, now))

    @Test fun expiresOldContent() {
        val day = OutboxPolicy.MAX_AGE_MS
        assertEquals(listOf(1L, 2L), OutboxPolicy.toTombstone(listOf(e(1, day + 1), e(2, day + 5), e(3, day - 1)), now))
    }

    @Test fun capsLiveEntriesOldestFirst() {
        val live = (1L..(OutboxPolicy.LIVE_MAX + 3)).map { e(it) }
        assertEquals(listOf(1L, 2L, 3L), OutboxPolicy.toTombstone(live, now))
    }

    @Test fun expiredCountTowardTheCap() {
        // 2 expired + 4 fresh with a cap of 3: the 2 expired go, then the oldest fresh one.
        val live = listOf(e(1, OutboxPolicy.MAX_AGE_MS + 1), e(2, OutboxPolicy.MAX_AGE_MS + 1), e(3), e(4), e(5), e(6))
        assertEquals(listOf(1L, 2L, 3L), OutboxPolicy.toTombstone(live, now, liveMax = 3))
    }
}

class AlpnTest {
    @Test fun requiresEdexlink() {
        LinkTls.requireAlpn("edexlink/1", sdk = 34)
        for (bad in listOf(null, "", "h2")) {
            assertTrue(runCatching { LinkTls.requireAlpn(bad, sdk = 34) }.exceptionOrNull() is javax.net.ssl.SSLHandshakeException)
        }
        LinkTls.requireAlpn(null, sdk = 28) // no ALPN before Android 10 (the link isn't offered there anyway)
    }
}

class ThroughputMeterTest {
    @Test fun defaultUntilAFullWindow() {
        val m = ThroughputMeter(150_000)
        m.add(16_384, 0) // landed in the socket buffer
        m.add(16_384, 500)
        assertEquals(150_000L, m.bytesPerS())
        m.add(16_384, 500) // 49152 bytes in 1 s
        assertEquals(49_152L, m.bytesPerS())
    }

    @Test fun smoothsAcrossWindows() {
        val m = ThroughputMeter(150_000)
        m.add(40_000, 1000)
        m.add(80_000, 1000)
        assertEquals(50_000L, m.bytesPerS()) // (40000*3 + 80000) / 4
    }
}

/** p2p-review #9: a file may raise Wi-Fi Direct again after its p2p link dropped mid-transfer (capped). */
class P2pAttemptsTest {
    private fun plan(a: BulkPlanner.P2pAttempts, links: List<String>) = BulkPlanner.plan(
        remainingBytes = 100L shl 20, sizeBytes = 100L shl 20, bulkMaxBtBytes = BulkPlanner.DEFAULT_BULK_MAX_BT_BYTES,
        links = links, p2pAllowed = true, relayAllowed = false, triedP2p = a.tried, triedRelay = false,
    )

    @Test fun raisesAgainAfterTheP2pLinkCarriedChunksAndDropped() {
        val a = BulkPlanner.P2pAttempts(max = 3)
        assertEquals(BulkPlanner.Plan.RaiseP2p, plan(a, listOf("bt")))
        a.raised()
        assertEquals(BulkPlanner.Plan.Send("p2p"), plan(a, listOf("bt", "p2p")))
        a.sentOn("p2p")
        // p2p dropped mid-transfer: try it again rather than trickle the rest over Bluetooth.
        assertEquals(BulkPlanner.Plan.RaiseP2p, plan(a, listOf("bt")))
    }

    @Test fun aRaiseThatNeverLinkedIsNotRetried() {
        val a = BulkPlanner.P2pAttempts()
        a.raised()
        assertTrue(plan(a, listOf("bt")) is BulkPlanner.Plan.Trickle)
    }

    @Test fun cappedSoAFlakyRadioCantLoop() {
        val a = BulkPlanner.P2pAttempts(max = 2)
        repeat(2) { a.raised(); a.sentOn("p2p") }
        assertTrue(a.tried)
        assertTrue(plan(a, listOf("bt")) is BulkPlanner.Plan.Trickle)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Outbox cap and expiry (LinkStore.enqueue via OutboxPolicy) at their edges.
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Test

class OutboxPolicyEdgesTest {
    private val now = 1_800_000_000_000L
    private val day = OutboxPolicy.MAX_AGE_MS
    private fun e(seq: Long, ageMs: Long = 0) = OutboxPolicy.Entry(seq, now - ageMs)

    @Test fun limits() {
        assertEquals(500, OutboxPolicy.LIVE_MAX)
        assertEquals(24 * 3_600_000L, OutboxPolicy.MAX_AGE_MS)
        assertEquals(5_000L, OutboxPolicy.HARD_MAX)
        assertEquals("x.expired", OutboxPolicy.TOMBSTONE)
    }

    @Test fun emptyOutbox() = assertEquals(emptyList<Long>(), OutboxPolicy.toTombstone(emptyList(), now))

    @Test fun exactlyADayOldStays() {
        assertEquals(emptyList<Long>(), OutboxPolicy.toTombstone(listOf(e(1, day)), now))
        assertEquals(listOf(1L), OutboxPolicy.toTombstone(listOf(e(1, day + 1)), now))
    }

    @Test fun exactlyAtTheCapStays() {
        val full = (1L..OutboxPolicy.LIVE_MAX).map { e(it) }
        assertEquals(emptyList<Long>(), OutboxPolicy.toTombstone(full, now))
        assertEquals(listOf(1L), OutboxPolicy.toTombstone(full + e(OutboxPolicy.LIVE_MAX + 1L), now))
    }

    @Test fun unsortedInputIsHandledBySeqNotByListOrder() {
        val live = listOf(e(5), e(2), e(9), e(1))
        assertEquals(listOf(1L, 2L), OutboxPolicy.toTombstone(live, now, liveMax = 2))
    }

    @Test fun capDropsLowestSeqEvenIfNewerByTimestamp() {
        // seq is the order on the wire; a clock jump doesn't change which entries are oldest.
        val live = listOf(e(1, ageMs = -60_000), e(2, ageMs = 60_000), e(3))
        assertEquals(listOf(1L), OutboxPolicy.toTombstone(live, now, liveMax = 2))
    }

    @Test fun futureTimestampsAfterAClockJumpBackAreNotExpired() {
        assertEquals(emptyList<Long>(), OutboxPolicy.toTombstone(listOf(e(1, ageMs = -10 * day)), now))
    }

    @Test fun zeroCapTombstonesEverything() =
        assertEquals(listOf(1L, 2L, 3L), OutboxPolicy.toTombstone(listOf(e(3), e(1), e(2)), now, liveMax = 0))

    @Test fun allExpiredNeverDoubleCountsAgainstTheCap() {
        val live = (1L..10).map { e(it, day + it) }
        assertEquals((1L..10).toList(), OutboxPolicy.toTombstone(live, now, liveMax = 3))
    }

    @Test fun expiredInTheMiddle() {
        // Expiry isn't only a prefix: an old entry can sit after newer ones in seq order (clock moved forward).
        val live = listOf(e(1), e(2, day + 1), e(3), e(4))
        assertEquals(listOf(2L), OutboxPolicy.toTombstone(live, now))
        assertEquals(listOf(1L, 2L), OutboxPolicy.toTombstone(live, now, liveMax = 2))
    }

    @Test fun customMaxAge() =
        assertEquals(listOf(1L), OutboxPolicy.toTombstone(listOf(e(1, 1_001), e(2, 1_000)), now, maxAgeMs = 1_000))

    @Test fun resultIsSortedAndDistinct() {
        val live = listOf(e(7, day + 1), e(3), e(5, day + 1), e(1), e(2))
        val r = OutboxPolicy.toTombstone(live, now, liveMax = 1)
        assertEquals(r.sorted().distinct(), r)
        assertEquals(listOf(1L, 2L, 5L, 7L), r)
    }
}

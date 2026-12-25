// SPDX-License-Identifier: AGPL-3.0-or-later
// The receive-side sequencing rule of LinkSession (§5.2). The rest of LinkSession (outbox replay on resume,
// session.reset) runs against LinkStore (SQLite) and DeviceIdentity (Android KeyStore), so it isn't covered here.
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkSequencingTest {
    @Test fun nextInOrderIsDelivered() {
        assertEquals(Rx.Deliver, classifyRx(1, 0))
        assertEquals(Rx.Deliver, classifyRx(42, 41))
        assertEquals(Rx.Deliver, classifyRx(4294967297L, 4294967296L))
    }

    @Test fun seenBeforeIsDuplicate() {
        assertEquals(Rx.Duplicate, classifyRx(5, 5))
        assertEquals(Rx.Duplicate, classifyRx(1, 5))
    }

    @Test fun aheadIsAGap() {
        assertEquals(Rx.Gap, classifyRx(7, 5))
        assertEquals(Rx.Gap, classifyRx(2, 0))
    }

    /** Drives the rule the way LinkSession does: lastRx only advances on Deliver. */
    @Test fun replayAfterGapDeliversEachMessageOnce() {
        var lastRx = 0L
        val delivered = mutableListOf<Long>()
        // 1, 2 arrive; 4 and 5 arrive before 3 is seen (dropped, the laptop replays); then a replay 2..5.
        for (seq in listOf(1L, 2, 4, 5, 2, 3, 4, 5, 5)) {
            if (classifyRx(seq, lastRx) == Rx.Deliver) { lastRx = seq; delivered += seq }
        }
        assertEquals(listOf(1L, 2, 3, 4, 5), delivered)
        assertEquals(5L, lastRx)
    }

    /** After session.reset lastRx is 0 again, so seq 1 of the new session is delivered, not taken as a duplicate. */
    @Test fun resetStartsOver() {
        assertEquals(Rx.Duplicate, classifyRx(1, 9))
        assertEquals(Rx.Deliver, classifyRx(1, 0))
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// Every BulkPlanner branch (PROTOCOL §6.4 v1.2 bulk rule) at its thresholds, beyond LinkPolicyTest's basics.
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.net.BulkPlanner.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkPlannerBranchesTest {
    private val max = BulkPlanner.DEFAULT_BULK_MAX_BT_BYTES

    private fun plan(
        size: Long, links: List<String>, remaining: Long = size, maxBt: Long = max,
        p2p: Boolean = true, relay: Boolean = true, triedP2p: Boolean = false, triedRelay: Boolean = false,
        bps: Long = BulkPlanner.BT_BYTES_PER_S,
    ) = BulkPlanner.plan(remaining, size, maxBt, links, p2p, relay, triedP2p, triedRelay, bps)

    @Test fun defaultBulkMaxIs25MiB() = assertEquals(25L * 1024 * 1024, max)

    @Test fun orderIsFastestFirstAndCoversEveryLink() =
        assertEquals(listOf("p2p", "lan", "tailnet", "relay", "bt"), BulkPlanner.ORDER)

    @Test fun waitWhenNothingOrOnlyUnknownLinks() {
        assertEquals(Plan.Wait, plan(1, emptyList()))
        assertEquals(Plan.Wait, plan(max * 4, emptyList(), triedP2p = true, triedRelay = true))
        assertNull(BulkPlanner.fastest(listOf("usb")))
        assertEquals(Plan.Wait, plan(1, listOf("usb")))
    }

    @Test fun anyFasterLinkSendsEvenHugeFiles() {
        for (l in listOf("p2p", "lan", "tailnet", "relay"))
            assertEquals(l, Plan.Send(l), plan(16L shl 30, listOf("bt", l)))
    }

    @Test fun thresholdIsInclusiveOnTheFileSize() {
        assertEquals(Plan.Send("bt"), plan(max, listOf("bt")))
        assertEquals(Plan.RaiseP2p, plan(max + 1, listOf("bt")))
        assertEquals(Plan.Send("bt"), plan(0, listOf("bt")))
    }

    @Test fun theRuleIsOnTheWholeFileNotWhatIsLeft() {
        // A big file 99% through still raises p2p first after falling back to BT (the decision is per file).
        assertEquals(Plan.RaiseP2p, plan(max + 1, listOf("bt"), remaining = 10))
        // ...and the trickle ETA counts only what's left.
        assertEquals(Plan.Trickle(1), plan(max + 1, listOf("bt"), remaining = 10, triedP2p = true, triedRelay = true))
    }

    @Test fun laptopsBulkMaxIsHonoured() {
        // link.policy bulk_max_bt_bytes from the laptop: 0 makes every non-empty file bulk, a huge value none.
        assertEquals(Plan.RaiseP2p, plan(1, listOf("bt"), maxBt = 0))
        assertEquals(Plan.Send("bt"), plan(0, listOf("bt"), maxBt = 0))
        assertEquals(Plan.Send("bt"), plan(16L shl 30, listOf("bt"), maxBt = Long.MAX_VALUE))
    }

    @Test fun fullFallbackSequence() {
        val big = max + 1
        // As FileTransfers.pump walks it: raise p2p, then relay, then trickle.
        var triedP2p = false; var triedRelay = false
        val seen = mutableListOf<Plan>()
        repeat(4) {
            val p = plan(big, listOf("bt"), triedP2p = triedP2p, triedRelay = triedRelay)
            seen += p
            if (p == Plan.RaiseP2p) triedP2p = true
            if (p == Plan.TryRelay) triedRelay = true
        }
        val eta = BulkPlanner.etaS(big, BulkPlanner.BT_BYTES_PER_S)
        assertEquals(listOf(Plan.RaiseP2p, Plan.TryRelay, Plan.Trickle(eta), Plan.Trickle(eta)), seen)
    }

    @Test fun disabledTransportsSkipTheirStep() {
        val big = max + 1
        assertEquals(Plan.TryRelay, plan(big, listOf("bt"), p2p = false))
        assertEquals(Plan.RaiseP2p, plan(big, listOf("bt"), relay = false))
        assertTrue(plan(big, listOf("bt"), p2p = false, relay = false) is Plan.Trickle)
        assertTrue(plan(big, listOf("bt"), relay = false, triedP2p = true) is Plan.Trickle)
    }

    @Test fun relayAppearingAfterTryRelayCarriesTheFile() =
        assertEquals(Plan.Send("relay"), plan(max + 1, listOf("bt", "relay"), triedP2p = true, triedRelay = true))

    @Test fun btThroughputEstimate() {
        // 150 kB/s default: a 25 MiB file over BT takes ~3 minutes.
        assertEquals(175L, BulkPlanner.etaS(max, BulkPlanner.BT_BYTES_PER_S))
        val big = 100L * 1000 * 1000
        assertEquals(Plan.Trickle(667), plan(big, listOf("bt"), triedP2p = true, triedRelay = true))
        // A measured rate replaces the estimate.
        assertEquals(Plan.Trickle(100), plan(big, listOf("bt"), triedP2p = true, triedRelay = true, bps = 1_000_000))
        // No rate known: "forever", never a division by zero.
        assertEquals(Plan.Trickle(Long.MAX_VALUE), plan(big, listOf("bt"), triedP2p = true, triedRelay = true, bps = 0))
        assertEquals(Long.MAX_VALUE, BulkPlanner.etaS(1, -5))
        assertEquals(1L, BulkPlanner.etaS(1, 150_000))
        assertEquals(1L, BulkPlanner.etaS(150_000, 150_000))
    }

    @Test fun chunkSizePerLink() {
        assertEquals(16 * 1024, BulkPlanner.chunkBytes("bt")) // §6.2
        for (l in listOf("p2p", "lan", "tailnet", "relay")) assertEquals(l, 256 * 1024, BulkPlanner.chunkBytes(l))
    }

    @Test fun onlyBtIgnoresUnknownLinks() {
        assertTrue(BulkPlanner.onlyBt(listOf("bt", "usb")))
        for (l in listOf("p2p", "lan", "tailnet", "relay")) assertTrue(!BulkPlanner.onlyBt(listOf("bt", l)))
    }
}

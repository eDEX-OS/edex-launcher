// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Idle wakeups: the relay-check period, the relay keepalive cap and the dial loop's waits. */
class BatteryPolicyTest {
    private val now = 1_000_000_000L

    @Test fun relayCheckEvery15MinutesOnlyWhileCharging() {
        assertEquals(15L, RelayPolicy.periodicMinutes(charging = true, anyLinkUp = false))
        assertEquals(15L, RelayPolicy.periodicMinutes(charging = true, anyLinkUp = true))
    }

    @Test fun relayCheckEvery30MinutesOnBatteryWithNoLink() =
        assertEquals(30L, RelayPolicy.periodicMinutes(charging = false, anyLinkUp = false))

    @Test fun relayCheckEveryHourWhileALinkIsUp() =
        assertEquals(60L, RelayPolicy.periodicMinutes(charging = false, anyLinkUp = true))

    @Test fun periodsAreValidForWorkManager() {
        // PeriodicWorkRequest's minimum is 15 minutes.
        for (c in listOf(true, false)) for (l in listOf(true, false)) assertTrue(RelayPolicy.periodicMinutes(c, l) >= 15)
    }

    @Test fun aLinkThatIsUpNeverGetsALook() {
        // The hourly job with a link up only revives the service: the check itself is skipped.
        for (t in RelayPolicy.Trigger.entries.filter { it != RelayPolicy.Trigger.Bulk })
            assertEquals(false, RelayPolicy.shouldCheck(t, listOf("lan"), relayHeld = false, relayAllowed = true))
        assertEquals(false, RelayPolicy.shouldCheck(RelayPolicy.Trigger.Periodic, emptyList(), relayHeld = true, relayAllowed = true))
        assertEquals(true, RelayPolicy.shouldCheck(RelayPolicy.Trigger.Periodic, emptyList(), relayHeld = false, relayAllowed = true))
    }

    private fun i(screen: Boolean = false, relay: Boolean) = KeepalivePolicy.Inputs(screen, false, 0, relayOpen = relay)

    @Test fun relayKeepaliveStaysInsideTheProxyTimeout() {
        assertEquals(60L, KeepalivePolicy.intervalS(i(relay = true), now))
        // Both legs see a frame at least every interval; the proxy cuts after PROXY_IDLE_S of silence.
        assertTrue(RelayPolicy.KEEPALIVE_S <= RelayPolicy.PROXY_IDLE_S - 15)
        // Active stays at 25 s; without the relay idle stays 240 s.
        assertEquals(25L, KeepalivePolicy.intervalS(i(screen = true, relay = true), now))
        assertEquals(240L, KeepalivePolicy.intervalS(i(relay = false), now))
    }

    @Test fun dialLoopBestTierIdlesFiveMinutes() {
        assertEquals(300_000L, DialPolicy.loopWaitMs(bestTier = true, connected = true, added = false, backoffMs = 1000, screenOn = true))
        assertEquals(300_000L, DialPolicy.loopWaitMs(bestTier = true, connected = true, added = false, backoffMs = 1000, screenOn = false))
    }

    @Test fun dialLoopProbesBetterLinksLessOftenWithTheScreenOff() {
        assertEquals(60_000L, DialPolicy.loopWaitMs(false, connected = true, added = false, backoffMs = 1000, screenOn = true))
        assertEquals(300_000L, DialPolicy.loopWaitMs(false, connected = true, added = false, backoffMs = 1000, screenOn = false))
    }

    @Test fun dialLoopBackoffCapFollowsTheScreen() {
        var b = 1000L
        repeat(20) { b = DialPolicy.nextBackoffMs(b, screenOn = false) }
        assertEquals(300_000L, b)
        assertEquals(300_000L, DialPolicy.loopWaitMs(false, connected = false, added = false, backoffMs = b, screenOn = false))
        // Screen back on: the wait is capped at 60 s at once, and so is the next backoff.
        assertEquals(60_000L, DialPolicy.loopWaitMs(false, connected = false, added = false, backoffMs = b, screenOn = true))
        assertEquals(60_000L, DialPolicy.nextBackoffMs(b, screenOn = true))
        assertEquals(2_000L, DialPolicy.nextBackoffMs(1000, screenOn = true))
        assertEquals(5_000L, DialPolicy.loopWaitMs(false, connected = false, added = true, backoffMs = b, screenOn = false))
    }
}

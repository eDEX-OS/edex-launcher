// SPDX-License-Identifier: AGPL-3.0-or-later
// The adaptive keepalive (PROTOCOL §5.4 v1.2) over a day-in-the-life sequence, the way LinkManager's
// keepaliveLoop drives it: interval on every tick, the next wake from msUntilChange, the dead timer from the
// last change. Laptop pings are unsequenced control frames: they never count as a feature message.
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeepaliveTransitionsTest {
    private val t0 = 1_800_000_000_000L

    /** A small model of LinkSession.setKeepalive + LinkManager.keepaliveLoop's interval tracking. */
    private class Loop(var now: Long) {
        var screenOn = false; var transfer = false; var lastFeature = 0L
        var current = KeepalivePolicy.ACTIVE_S; var previous = KeepalivePolicy.ACTIVE_S; var changedAt = 0L
        val policySent = mutableListOf<Long>()
        fun inputs() = KeepalivePolicy.Inputs(screenOn, transfer, lastFeature)
        fun tick(): Long {
            val s = KeepalivePolicy.intervalS(inputs(), now)
            if (s != current) { previous = current; current = s; changedAt = now; policySent += s }
            return s
        }
        fun dead() = KeepalivePolicy.deadAfterMs(current, previous, changedAt, now)
    }

    @Test fun screenOnOffIdleSequence() {
        val l = Loop(t0)
        assertEquals(240L, l.tick()) // starts at 25, idle phone: lengthens at once
        l.screenOn = true; assertEquals(25L, l.tick())
        l.now += 60_000; assertEquals(25L, l.tick())
        l.screenOn = false; assertEquals(240L, l.tick()) // screen off, nothing recent: idle right away
        assertEquals(listOf(240L, 25L, 240L), l.policySent)
    }

    @Test fun laptopFeatureMessageHoldsShortIntervalForTwoMinutesThenIdles() {
        val l = Loop(t0)
        l.tick()
        l.lastFeature = l.now // a clipboard from the laptop (reliable, handleReliable marks it)
        assertEquals(25L, l.tick())
        assertEquals(120_000L, KeepalivePolicy.msUntilChange(l.inputs(), l.now))
        l.now += 119_999; assertEquals(25L, l.tick())
        assertEquals(1L, KeepalivePolicy.msUntilChange(l.inputs(), l.now))
        l.now += 1; assertEquals(240L, l.tick())
        assertNull(KeepalivePolicy.msUntilChange(l.inputs(), l.now))
    }

    @Test fun laptopPingsAloneNeverShortenTheInterval() {
        // Pings refresh lastReceived (link alive) but not lastFeatureMs: the phone stays at 240 s with the screen off.
        val l = Loop(t0)
        l.tick()
        repeat(20) { l.now += 240_000; assertEquals(240L, l.tick()) }
        assertEquals(listOf(240L), l.policySent)
    }

    @Test fun transferKeepsItShortThroughScreenOff() {
        val l = Loop(t0)
        l.transfer = true; l.screenOn = true; assertEquals(25L, l.tick())
        l.screenOn = false; assertEquals(25L, l.tick())
        assertNull(KeepalivePolicy.msUntilChange(l.inputs(), l.now)) // only the transfer ending can change it
        l.transfer = false; assertEquals(240L, l.tick())
    }

    @Test fun featureWindowDoesNotWakeWhileScreenIsOn() {
        val l = Loop(t0)
        l.screenOn = true; l.lastFeature = l.now
        assertNull(KeepalivePolicy.msUntilChange(l.inputs(), l.now))
        l.screenOn = false
        assertEquals(120_000L, KeepalivePolicy.msUntilChange(l.inputs(), l.now))
    }

    @Test fun deadTimerAcrossTransitions() {
        val l = Loop(t0)
        l.tick() // 25 -> 240 at t0: lengthening applies at once
        assertEquals(485_000L, l.dead())
        l.now += 600_000
        l.screenOn = true; l.tick() // 240 -> 25: the laptop may still be on 240 until it reads link.policy
        assertEquals(485_000L, l.dead())
        l.now += 484_999; assertEquals(485_000L, l.dead())
        l.now += 1; assertEquals(55_000L, l.dead())
        // Flapping back to 240 and to 25 again restarts the grace from the latest change.
        l.screenOn = false; l.tick(); assertEquals(485_000L, l.dead())
        l.now += 1_000; l.screenOn = true; l.tick(); assertEquals(485_000L, l.dead())
        l.now += 485_000; assertEquals(55_000L, l.dead())
    }

    @Test fun neverSetFeatureTimeIsNotRecent() {
        // lastFeatureMs 0 = never; even with a clock near the epoch (now < 2 min) it must not read as recent.
        assertEquals(240L, KeepalivePolicy.intervalS(KeepalivePolicy.Inputs(false, false, 0), 1_000))
        assertNull(KeepalivePolicy.msUntilChange(KeepalivePolicy.Inputs(false, false, 0), 1_000))
    }

    @Test fun constantsMatchTheProtocol() {
        assertEquals(25L, KeepalivePolicy.ACTIVE_S)
        assertEquals(240L, KeepalivePolicy.IDLE_S)
        assertEquals(55_000L, KeepalivePolicy.deadAfterMs(25, 25, 0, t0))
        assertEquals(485_000L, KeepalivePolicy.deadAfterMs(240, 240, 0, t0))
    }
}

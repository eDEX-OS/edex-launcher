// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AetherisLivePolicyTest {
    private val now = 1_000_000_000L
    private val g = AetherisLivePolicy.GRACE_MS

    @Test fun liveWhileTheScreenIsOn() {
        assertTrue(AetherisLivePolicy.live(true, 0, now))
        assertNull(AetherisLivePolicy.msUntilNotLive(true, 0, now))
    }

    @Test fun liveForTheGraceAfterScreenOff() {
        assertTrue(AetherisLivePolicy.live(false, now - g + 1, now))
        assertEquals(1L, AetherisLivePolicy.msUntilNotLive(false, now - g + 1, now))
        assertFalse(AetherisLivePolicy.live(false, now - g, now))
        assertEquals(0L, AetherisLivePolicy.msUntilNotLive(false, now - g - 5000, now))
    }

    @Test fun streamOnlyWithNotificationsAndWithoutTheApp() {
        assertTrue(AetherisLivePolicy.streamWanted(notifications = true, appInstalled = false))
        assertFalse(AetherisLivePolicy.streamWanted(notifications = true, appInstalled = true))
        assertFalse(AetherisLivePolicy.streamWanted(notifications = false, appInstalled = false))
    }

    @Test fun catchUpOnlyWhenNotLive() {
        assertTrue(AetherisLivePolicy.catchUpNow(paired = true, streamWanted = true, live = false))
        assertFalse(AetherisLivePolicy.catchUpNow(paired = true, streamWanted = true, live = true))
        assertFalse(AetherisLivePolicy.catchUpNow(paired = false, streamWanted = true, live = false))
        assertFalse(AetherisLivePolicy.catchUpNow(paired = true, streamWanted = false, live = false))
    }

    @Test fun catchUpPeriodIsValidForWorkManager() = assertTrue(AetherisLivePolicy.CATCH_UP_MINUTES >= 15)
}

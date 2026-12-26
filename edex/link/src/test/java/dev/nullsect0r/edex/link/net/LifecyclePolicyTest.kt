// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestorePolicyTest {
    @Test fun sameKeyIsNotStale() = assertFalse(RestorePolicy.stale("fpA", "fpA", keyCreatedNow = false))
    @Test fun otherKeyIsStale() = assertTrue(RestorePolicy.stale("fpA", "fpB", keyCreatedNow = false))
    // A saved fingerprint decides even if this process generated a key (it was then reset and re-paired).
    @Test fun savedFingerprintWinsOverCreatedNow() = assertFalse(RestorePolicy.stale("fpA", "fpA", keyCreatedNow = true))
    @Test fun legacyRowWithExistingKeyIsKept() = assertFalse(RestorePolicy.stale(null, "fpA", keyCreatedNow = false))
    @Test fun legacyRowWithFreshKeyIsStale() = assertTrue(RestorePolicy.stale(null, "fpA", keyCreatedNow = true))
}

class RelayDebounceTest {
    private val now = 10_000_000L

    @Test fun unlockAndNetworkAreDebounced() {
        assertTrue(RelayPolicy.debounced(RelayPolicy.Trigger.Unlock, now - 60_000, now))
        assertTrue(RelayPolicy.debounced(RelayPolicy.Trigger.Network, now - 60_000, now))
        assertFalse(RelayPolicy.debounced(RelayPolicy.Trigger.Unlock, now - RelayPolicy.DEBOUNCE_MS, now))
    }

    @Test fun firstCheckIsNeverDebounced() = assertFalse(RelayPolicy.debounced(RelayPolicy.Trigger.Unlock, 0, now))

    @Test fun otherTriggersAreNeverDebounced() {
        for (t in listOf(RelayPolicy.Trigger.Start, RelayPolicy.Trigger.Periodic, RelayPolicy.Trigger.NoLink, RelayPolicy.Trigger.Bulk))
            assertFalse(t.name, RelayPolicy.debounced(t, now - 1_000, now))
    }

    // A clock that went backwards doesn't block checks.
    @Test fun clockJumpBackIsNotDebounced() = assertFalse(RelayPolicy.debounced(RelayPolicy.Trigger.Unlock, now + 60_000, now))
}

class DialPolicyTest {
    private val now = 50_000_000L

    @Test fun lanNeedsALocalNetwork() {
        assertTrue(DialPolicy.dialLan(watched = true, localNetUp = true))
        assertFalse(DialPolicy.dialLan(watched = true, localNetUp = false))
        assertTrue(DialPolicy.dialLan(watched = false, localNetUp = false))
    }

    @Test fun btWhenSeen() = assertTrue(DialPolicy.dialBt(present = true, scanning = true, lanUp = true, lastBlindMs = now, nowMs = now))

    @Test fun btNotBlindWhileLanUp() = assertFalse(DialPolicy.dialBt(present = false, scanning = false, lanUp = true, lastBlindMs = 0, nowMs = now))

    @Test fun btWithoutScanDialsAsBefore() = assertTrue(DialPolicy.dialBt(present = false, scanning = false, lanUp = false, lastBlindMs = now - 1, nowMs = now))

    @Test fun btBlindDialIsRateLimited() {
        assertTrue(DialPolicy.dialBt(false, scanning = true, lanUp = false, lastBlindMs = 0, nowMs = now))
        assertFalse(DialPolicy.dialBt(false, scanning = true, lanUp = false, lastBlindMs = now - 60_000, nowMs = now))
        assertTrue(DialPolicy.dialBt(false, scanning = true, lanUp = false, lastBlindMs = now - DialPolicy.BLIND_BT_INTERVAL_MS, nowMs = now))
    }

    /** Wi-Fi came back while the session ran on Bluetooth: LAN is dialled again (it used to be skipped). */
    @Test fun lanDialledWhileOnBt() {
        assertTrue(DialPolicy.wantLan("bt"))
        assertTrue(DialPolicy.wantLan(null))
        assertTrue(DialPolicy.wantLan("relay"))
        assertFalse(DialPolicy.wantLan("lan"))
    }

    @Test fun onBtKeepProbingWhileLanPossible() {
        assertFalse(DialPolicy.bestTier("bt", lanPossible = true))
        assertTrue(DialPolicy.bestTier("bt", lanPossible = false))
        assertTrue(DialPolicy.bestTier("lan", lanPossible = true))
        assertFalse(DialPolicy.bestTier("tailnet", lanPossible = false))
        assertFalse(DialPolicy.bestTier(null, lanPossible = false))
    }
}

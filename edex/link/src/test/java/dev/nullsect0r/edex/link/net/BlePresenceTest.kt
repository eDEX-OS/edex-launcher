// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Link
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BlePresenceTest {
    private val service = UUID.fromString(Link.BLE_SERVICE_UUID)
    private val pairId = "11".repeat(32)

    private fun le(u: UUID): ByteArray {
        val be = java.nio.ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()
        return ByteArray(16) { be[15 - it] }
    }

    /** What BlueZ sends for link-daemon ble.rs: flags, then 128-bit service data (uuid + 8-byte id), no UUID list. */
    private fun laptopAdvert(id: ByteArray) =
        byteArrayOf(0x02, 0x01, 0x06, 0x19, 0x21) + le(service) + id

    @Test fun laptopAdvertHasServiceDataButNoUuidList() {
        val id = Crypto.bleRotatingId(pairId, 1_766_000_000)
        val adv = laptopAdvert(id)
        assertTrue("fits a legacy advert", adv.size <= 31)
        // A ScanFilter.setServiceUuid filter only looks at UUID lists: it can never match this advert.
        assertTrue(BleAdvert.serviceUuids128(adv).isEmpty())
        // setServiceData(SERVICE, ...) matches on this.
        assertArrayEquals(id, BleAdvert.serviceData(adv, service))
        assertTrue(BlePresence.matches(pairId, BleAdvert.serviceData(adv, service), 1_766_000_000))
    }

    @Test fun rotatingIdToleratesOneEpochEitherWay() {
        val boundary = 1_766_000_700L // a multiple of 900
        // The laptop just switched to the new epoch; the phone's clock is 3 s behind.
        assertTrue(BlePresence.matches(pairId, Crypto.bleRotatingId(pairId, boundary), boundary - 3))
        assertTrue(BlePresence.matches(pairId, Crypto.bleRotatingId(pairId, boundary - 900), boundary + 3))
        assertFalse(BlePresence.matches(pairId, Crypto.bleRotatingId(pairId, boundary + 900), boundary - 3))
        assertFalse(BlePresence.matches(pairId, Crypto.bleRotatingId(pairId, boundary - 1800), boundary + 3))
    }

    @Test fun otherServiceDataIsIgnored() {
        val adv = byteArrayOf(0x02, 0x01, 0x06, 0x19, 0x21) + le(UUID.randomUUID()) + ByteArray(8)
        assertNull(BleAdvert.serviceData(adv, service))
    }

    @Test fun truncatedAdvertDoesNotThrow() {
        val adv = laptopAdvert(ByteArray(8)).copyOf(20)
        assertNull(BleAdvert.serviceData(adv, service))
    }
}

class PresenceTrackerTest {
    private val t0 = 1_000_000_000L

    @Test fun presentFromFoundUntilLostNotForTenMinutes() {
        val p = PresenceTracker()
        assertFalse(p.present(t0)); assertFalse(p.everSeen)
        p.found("AA:BB:CC:DD:EE:FF", t0)
        // FIRST_MATCH fires once: still present long after (it used to expire after 10 min).
        assertTrue(p.present(t0 + 15 * 60_000))
        p.lost("AA:BB:CC:DD:EE:FF")
        assertFalse(p.present(t0 + 15 * 60_000)); assertTrue(p.everSeen)
    }

    @Test fun addressRotationKeepsPresence() {
        val p = PresenceTracker()
        p.found("old", t0); p.found("new", t0 + 1000); p.lost("old")
        assertTrue(p.present(t0 + 2000))
    }

    @Test fun bleGoesStaleWithoutRefreshAndRearmsBefore() {
        val p = PresenceTracker()
        p.found("addr", t0)
        assertFalse(p.shouldRearm(t0 + PresenceTracker.REARM_MS - 1, 0))
        assertTrue(p.shouldRearm(t0 + PresenceTracker.REARM_MS, 0))
        assertFalse("once per window", p.shouldRearm(t0 + PresenceTracker.REARM_MS + 1, t0 + PresenceTracker.REARM_MS))
        assertTrue(p.present(t0 + PresenceTracker.STALE_MS - 1))
        assertFalse(p.present(t0 + PresenceTracker.STALE_MS))
        // A fresh FIRST_MATCH after the re-arm refreshes it.
        p.found("addr", t0 + PresenceTracker.REARM_MS + 5000)
        assertTrue(p.present(t0 + PresenceTracker.STALE_MS))
    }

    @Test fun companionHasNoStaleness() {
        val p = PresenceTracker()
        p.found(PresenceTracker.CDM, t0)
        assertTrue(p.present(t0 + 10 * PresenceTracker.STALE_MS))
        assertFalse(p.shouldRearm(t0 + PresenceTracker.REARM_MS, 0))
        p.lost(PresenceTracker.CDM)
        assertFalse(p.present(t0 + 1))
    }

    @Test fun clearDropsEverything() {
        val p = PresenceTracker()
        p.found("a", t0); p.found(PresenceTracker.CDM, t0); p.clear()
        assertFalse(p.present(t0))
    }

    @Test fun standbyDroppedOnlyOnRealLoss() {
        assertTrue(DialPolicy.dropBtStandby(btUp = true, otherLinkUp = true, present = false, everSeen = true))
        assertFalse("still in range", DialPolicy.dropBtStandby(true, true, present = true, everSeen = true))
        assertFalse("never advertised", DialPolicy.dropBtStandby(true, true, present = false, everSeen = false))
        assertFalse("bt carries the session", DialPolicy.dropBtStandby(true, otherLinkUp = false, present = false, everSeen = true))
    }

    @Test fun presentLaptopIsDialledEvenWithLanUp() {
        assertTrue(DialPolicy.dialBt(present = true, scanning = true, lanUp = true, lastBlindMs = t0, nowMs = t0 + 1))
        assertFalse(DialPolicy.dialBt(present = false, scanning = true, lanUp = true, lastBlindMs = 0, nowMs = t0))
    }
}

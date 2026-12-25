// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Link
import org.junit.Assert.assertArrayEquals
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

    @Test fun otherServiceDataIsIgnored() {
        val adv = byteArrayOf(0x02, 0x01, 0x06, 0x19, 0x21) + le(UUID.randomUUID()) + ByteArray(8)
        assertNull(BleAdvert.serviceData(adv, service))
    }

    @Test fun truncatedAdvertDoesNotThrow() {
        val adv = laptopAdvert(ByteArray(8)).copyOf(20)
        assertNull(BleAdvert.serviceData(adv, service))
    }
}

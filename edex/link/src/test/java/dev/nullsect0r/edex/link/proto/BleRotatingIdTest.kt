// SPDX-License-Identifier: AGPL-3.0-or-later
// The BLE rotating id (PROTOCOL §10.5) against the laptop daemon's own implementation, and its epoch boundaries.
package dev.nullsect0r.edex.link.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleRotatingIdTest {
    private data class V(val pairId: String, val unixS: Long, val idHex: String)

    /**
     * Printed by link_proto::pairing::ble_rotating_id (what the daemon's ble.rs advertises), from ~/eDEX-DE-link
     * built with a throwaway crate. Beyond link-proto/vectors: epoch ends (899/1799), all-zero and all-0xff keys,
     * a far-future time.
     */
    private val daemon = listOf(
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 0L, "ecd737b63a8e1062"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 899L, "ecd737b63a8e1062"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 900L, "48251857e6fc434c"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1799L, "48251857e6fc434c"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1800L, "f7ce879ab30be5c7"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1766000123L, "89e0c0b142d0dc4e"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1797800000L, "a58d8edc2e6573c6"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1797800099L, "a58d8edc2e6573c6"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 1797800100L, "a58d8edc2e6573c6"),
        V("be73cd95b0b644903ab3519dd2a29a9bb2b8094a27d74482c4c6c901a41c8c39", 4102444800L, "e965c52c31daaaf5"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 0L, "012e8bd0d4a2625d"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 899L, "012e8bd0d4a2625d"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 900L, "41232a16c1af2fee"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1799L, "41232a16c1af2fee"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1800L, "f6414d4a8a0b79e4"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1766000123L, "7de90046d07721c8"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1797800000L, "e002a9fda0034d58"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1797800099L, "e002a9fda0034d58"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 1797800100L, "e002a9fda0034d58"),
        V("0000000000000000000000000000000000000000000000000000000000000000", 4102444800L, "f7d2997e3db5502f"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 0L, "4681b1150ae42a3b"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 899L, "4681b1150ae42a3b"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 900L, "d96183068f004b7e"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1799L, "d96183068f004b7e"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1800L, "177fb6a55bf02aee"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1766000123L, "3557fa3d336e58e9"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1797800000L, "400f775b7d0b891d"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1797800099L, "400f775b7d0b891d"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 1797800100L, "400f775b7d0b891d"),
        V("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 4102444800L, "688fd09f6e0c24e3")
    )

    private val pid = daemon.first().pairId
    private fun id(t: Long) = Crypto.hex(Crypto.bleRotatingId(pid, t))

    @Test fun matchesTheDaemon() {
        for (v in daemon) assertEquals("${v.pairId.take(4)}@${v.unixS}", v.idHex, Crypto.hex(Crypto.bleRotatingId(v.pairId, v.unixS)))
    }

    @Test fun constantWithinAnEpochAndNewAtEachBoundary() {
        val t0 = 1_797_799_500L
        assertEquals(0L, t0 % 900)
        for (t in listOf(t0 + 1, t0 + 450, t0 + 899)) assertEquals(id(t0), id(t))
        assertFalse(id(t0) == id(t0 - 1))
        assertFalse(id(t0) == id(t0 + 900))
        // Consecutive epochs never collide in a day's worth of ids (8 bytes: a collision would be a bug, not luck).
        val day = (0 until 96).map { id(t0 + it * 900L) }
        assertEquals(96, day.toSet().size)
    }

    @Test fun epochsAreFloorDividedSoTheWindowNeverShiftsAtZero() {
        // floor(-1 / 900) = -1, not 0: a phone clock before 1970 doesn't share epoch 0's id.
        assertFalse(id(-1) == id(0))
        assertEquals(id(-900), id(-1))
    }

    @Test fun keyIsThePairIdRawBytesSoCaseDoesNotMatter() {
        assertEquals(id(1000), Crypto.hex(Crypto.bleRotatingId(pid.uppercase(), 1000)))
        assertTrue(Crypto.bleRotatingId(pid, 1000).size == 8)
    }
}

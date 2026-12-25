// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.proto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    private val fpA = Crypto.b64(ByteArray(32) { 1 })
    private val fpB = Crypto.b64(ByteArray(32) { 0xFE.toByte() })

    @Test fun encodings() {
        assertEquals("00017f80ff", Crypto.hex(byteArrayOf(0, 1, 0x7F, 0x80.toByte(), 0xFF.toByte())))
        assertArrayEquals(byteArrayOf(0, 1, 0x7F, 0x80.toByte(), 0xFF.toByte()), Crypto.unhex("00017F80ff"))
        // base64url without padding, and '-'/'_' instead of '+'/'/'.
        assertEquals("-_8", Crypto.b64(byteArrayOf(0xFB.toByte(), 0xFF.toByte())))
        assertArrayEquals(byteArrayOf(0xFB.toByte(), 0xFF.toByte()), Crypto.unb64("-_8"))
        assertEquals(43, fpA.length)
    }

    @Test fun sha256KnownAnswer() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Crypto.hex(Crypto.sha256("abc".toByteArray())))
        // Parts are concatenated.
        assertArrayEquals(Crypto.sha256("abc".toByteArray()), Crypto.sha256("a".toByteArray(), "bc".toByteArray()))
    }

    @Test fun pairIdIsSymmetricAndOrdersUnsigned() {
        assertEquals(Crypto.pairId(fpA, fpB), Crypto.pairId(fpB, fpA))
        // 0xFE must sort after 0x01 (unsigned), so the digest is over A then B.
        assertEquals(Crypto.hex(Crypto.sha256(ByteArray(32) { 1 }, ByteArray(32) { 0xFE.toByte() })), Crypto.pairId(fpB, fpA))
        assertEquals(64, Crypto.pairId(fpA, fpA).length)
    }

    @Test(expected = IllegalArgumentException::class) fun pairIdRejectsShortFingerprint() {
        Crypto.pairId(Crypto.b64(ByteArray(31)), fpB)
    }

    @Test fun sasIsSixDigitsAndRoleOrdered() {
        val s = Crypto.sas(fpA, fpB, "abcdefghjk")
        assertTrue(s, Regex("\\d{6}").matches(s))
        assertNotEquals(s, Crypto.sas(fpB, fpA, "abcdefghjk"))
        assertNotEquals(s, Crypto.sas(fpA, fpB, "abcdefghjm"))
    }

    @Test fun bleIdRotatesEvery15Minutes() {
        val pid = Crypto.pairId(fpA, fpB)
        val t0 = 1_700_000_100L - 1_700_000_100L % 900
        assertArrayEquals(Crypto.bleRotatingId(pid, t0), Crypto.bleRotatingId(pid, t0 + 899))
        assertFalse(Crypto.bleRotatingId(pid, t0).contentEquals(Crypto.bleRotatingId(pid, t0 + 900)))
        assertFalse(Crypto.bleRotatingId(pid, t0).contentEquals(Crypto.bleRotatingId(pid, t0 - 1)))
        assertEquals(8, Crypto.bleRotatingId(pid, t0).size)
        // Negative times use floor division (window -1, not 0).
        assertFalse(Crypto.bleRotatingId(pid, -1).contentEquals(Crypto.bleRotatingId(pid, 0)))
    }

    @Test fun codes() {
        assertTrue(Crypto.validCode("23456789ab"))
        assertFalse("too short", Crypto.validCode("23456789a"))
        assertFalse("too long", Crypto.validCode("23456789abc"))
        for (bad in listOf('0', '1', 'i', 'l', 'o', 'A')) assertFalse("$bad", Crypto.validCode("23456789a$bad"))
        // Every byte value maps into the alphabet.
        val code = Crypto.codeFromRandom(ByteArray(10) { (it * 37 + 250).toByte() })
        assertTrue(code, Crypto.validCode(code))
        assertEquals("2222222222", Crypto.codeFromRandom(ByteArray(10)))
    }

    @Test fun randomIdIs128BitHex() {
        val a = Crypto.randomId()
        assertTrue(a, Regex("[0-9a-f]{32}").matches(a))
        assertNotEquals(a, Crypto.randomId())
    }

    @Test fun rendezvousIdDependsOnCode() {
        assertEquals(64, Crypto.rendezvousId("23456789ab").length)
        assertNotEquals(Crypto.rendezvousId("23456789ab"), Crypto.rendezvousId("23456789ac"))
    }
}

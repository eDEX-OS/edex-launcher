// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsGuardTest {
    @Test fun shortCodes() {
        for (a in listOf("12345", "123456", "7726", "  4-4-4 ", "GOOGLE", "+1 VERIFY", "")) assertTrue(a, SmsGuard.isShortCode(a))
        for (a in listOf("+15551234567", "(555) 123-4567", "5551234", "+44 20 7946 0958")) assertFalse(a, SmsGuard.isShortCode(a))
    }

    @Test fun pauseAndWaitCantSmuggleAShortCode() {
        // The GSM encoder stops at ',' / ';', so these would text 12345.
        for (a in listOf("12345,1234567", "12345;1234567", "12345,,0000000", "+1555;1234567", "12345 , 1234567")) {
            assertTrue(a, SmsGuard.isShortCode(a)); assertNull(a, SmsGuard.normalize(a))
        }
    }

    @Test fun lettersSymbolsAndShortCodesRefused() {
        for (a in listOf("12345", "123456", "555N1234567", "5551234567p1", "555w1234567", "*5551234567", "5551234567#",
                "1-800-FLOWERS", "+1555+1234567", "555/1234567", "\u200b5551234567", "５５５１２３４５６７")) assertNull(a, SmsGuard.normalize(a))
    }

    @Test fun normalisedNumberIsSent() {
        assertEquals("5551234567", SmsGuard.normalize("(555) 123-4567"))
        assertEquals("+15551234567", SmsGuard.normalize(" +1 555.123.4567 "))
        assertEquals("+442079460958", SmsGuard.normalize("+44 20 7946 0958"))
        assertEquals("5551234", SmsGuard.normalize("555-1234"))
    }

    @Test fun rateLimit() {
        val r = SmsGuard.RateLimit(max = 2, windowMs = 1000)
        assertTrue(r.tryAcquire(0)); assertTrue(r.tryAcquire(10)); assertFalse(r.tryAcquire(999))
        assertTrue(r.tryAcquire(1000)) // the first send left the window
        assertFalse(r.tryAcquire(1005))
    }

    @Test fun pickMergesByTime() {
        val (page, more) = TextsJson.pick(listOf(5L, 1L, 9L, 3L), 3) { it }
        assertEquals(listOf(3L, 5L, 9L), page); assertTrue(more)
    }
}

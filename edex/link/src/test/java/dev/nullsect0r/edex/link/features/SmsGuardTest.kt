// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsGuardTest {
    @Test fun shortCodes() {
        for (a in listOf("12345", "123456", "7726", "  4-4-4 ", "GOOGLE", "+1 VERIFY", "")) assertTrue(a, SmsGuard.isShortCode(a))
        for (a in listOf("+15551234567", "(555) 123-4567", "5551234", "+44 20 7946 0958")) assertFalse(a, SmsGuard.isShortCode(a))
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

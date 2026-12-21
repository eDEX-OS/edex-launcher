// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairUriPrefixTest {
    private val tail = "v=1&id=30b04352f0041a947bb35c0c35e207ff&n=nullsector&fp=z4fkHUGqErpEqVRTvGew_0pVCSTpA1OsV0VFllTqph0&c=fy5235sjzr&p=47820&h=192.168.25.77,100.90.62.61"

    @Test fun acceptsStrippedScheme() {
        val full = PairUri.parse("edexlink://pair?$tail")!!
        for (s in listOf("pair?$tail", "//pair?$tail", tail, "  $tail\n")) assertEquals(s, full, PairUri.parse(s))
    }

    @Test fun rejectsOther() {
        assertNull(PairUri.parse("https://example.com/?$tail"))
        assertNull(PairUri.parse("hello"))
    }
}

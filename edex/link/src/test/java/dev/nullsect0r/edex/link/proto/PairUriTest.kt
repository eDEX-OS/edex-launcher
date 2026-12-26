// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairUriTest {
    private val base = "edexlink://pair?v=1&id=dev1&n=Lap&fp=FP_x-1&c=23456789ab"

    @Test fun minimalUsesDefaults() {
        assertEquals(PairUri("dev1", "Lap", "FP_x-1", "23456789ab"), PairUri.parse(base))
        assertEquals(Link.PORT, PairUri.parse(base)!!.port)
    }

    @Test fun requiredFields() {
        assertNull("no v", PairUri.parse(base.replace("v=1&", "")))
        assertNull("v=2", PairUri.parse(base.replace("v=1", "v=2")))
        assertNull("no id", PairUri.parse(base.replace("id=dev1&", "")))
        assertNull("empty id", PairUri.parse(base.replace("id=dev1", "id=")))
        assertNull("no fp", PairUri.parse(base.replace("&fp=FP_x-1", "")))
        assertNull("no code", PairUri.parse(base.replace("&c=23456789ab", "")))
        // The name is optional.
        assertEquals("", PairUri.parse(base.replace("n=Lap&", ""))!!.name)
    }

    @Test fun badValuesRejectWholeUri() {
        assertNull(PairUri.parse("$base&p=notaport"))
        assertNull(PairUri.parse("$base&p="))
        assertNull("truncated escape", PairUri.parse("$base&n=ab%2"))
        assertNull("bad escape", PairUri.parse("$base&n=%zz"))
    }

    @Test fun percentEncodingDecodes() {
        val u = PairUri.parse("edexlink://pair?v=1&id=d&n=Ari%27s%20Laptop%20%E2%9C%93+x&fp=f&c=c")!!
        assertEquals("Ari's Laptop ✓ x", u.name)
        // Raw non-ASCII is accepted as-is.
        assertEquals("Café", PairUri.parse("edexlink://pair?v=1&id=d&n=Café&fp=f&c=c")!!.name)
    }

    @Test fun encodeRoundTripsAwkwardValues() {
        val u = PairUri("id/1", "Ari's Laptop & co = 100% ✓", "fp+/=", "23456789ab", 1234,
            listOf("192.168.1.2", "fd7a:115c:a1e0::1", "host,with,commas", "laptop.tail1.ts.net"), "AA:BB:CC:DD:EE:FF", "wss://r.example/v1?x=1&y=2")
        val s = u.toUri()
        assertEquals(u, PairUri.parse(s))
        // Unreserved characters stay literal, everything else is %XX upper-case.
        assertEquals(true, s.contains("&n=Ari%27s%20Laptop%20%26%20co%20%3D%20100%25%20%E2%9C%93&"))
    }

    @Test fun hostsListIncludingIpv6() {
        val u = PairUri.parse("$base&h=192.168.1.5,,fd7a%3A115c%3Aa1e0%3A%3A5,%5Bfe80%3A%3A1%5D,100.90.1.2")!!
        assertEquals(listOf("192.168.1.5", "fd7a:115c:a1e0::5", "[fe80::1]", "100.90.1.2"), u.hosts)
        // Unencoded colons are fine too.
        assertEquals(listOf("fd7a:115c:a1e0::5"), PairUri.parse("$base&h=fd7a:115c:a1e0::5")!!.hosts)
        assertEquals(emptyList<String>(), PairUri.parse("$base&h=")!!.hosts)
    }

    @Test fun extraParamsAndOrder() {
        val shuffled = "edexlink://pair?c=23456789ab&future=yes&fp=FP_x-1&&n=Lap&noequals&id=dev1&v=1"
        assertEquals(PairUri.parse(base), PairUri.parse(shuffled))
        // A later duplicate wins.
        assertEquals("Other", PairUri.parse("$base&n=Other")!!.name)
    }

    @Test fun optionalBtRelayPort() {
        val u = PairUri.parse("$base&p=5000&bt=AA%3ABB%3ACC%3ADD%3AEE%3AFF&r=wss%3A%2F%2Frelay.example%2Fv1")!!
        assertEquals(5000, u.port)
        assertEquals("AA:BB:CC:DD:EE:FF", u.bt)
        assertEquals("wss://relay.example/v1", u.relay)
    }

    @Test fun nonTlsRelayIsDropped() {
        for (r in listOf("ws%3A%2F%2Frelay.example%2Fv1", "http%3A%2F%2Frelay.example", "https%3A%2F%2Frelay.example", "wss%3A%2F%2F", "wss%3A%2F%2F%2Fv1", "file%3A%2F%2F%2Fx"))
            assertNull(r, PairUri.parse("$base&r=$r")!!.relay)
        assertEquals("WSS://relay.example:443/v1", PairUri.parse("$base&r=WSS%3A%2F%2Frelay.example%3A443%2Fv1")!!.relay)
    }

    @Test fun badBtAddressIsDroppedNotFatal() {
        assertEquals("AA:BB:CC:DD:EE:0F", PairUri.parse("$base&bt=aa%3Abb%3Acc%3Add%3Aee%3A0f")!!.bt)
        assertNull(PairUri.parse("$base&bt=AA%3ABB%3ACC")!!.bt)
        assertNull(PairUri.parse("$base&bt=nonsense")!!.bt)
    }

    @Test fun schemeIsCaseSensitive() {
        assertNull(PairUri.parse(base.replace("edexlink://", "EDEXLINK://")))
    }
}

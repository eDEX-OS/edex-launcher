// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import dev.nullsect0r.edex.link.proto.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCandidatesTest {
    private fun obj(s: String) = Link.json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject

    @Test fun qrBtAddressKeptWhenLaptopSendsNone() {
        val m = mergeLinkCandidates("""{"bt":{"addr":"AA:BB:CC:DD:EE:FF"}}""", obj("""{"lan":[]}"""))
        assertTrue(m.toString(), m["bt"] != null)
    }

    @Test fun laptopBtEntryDroppedWhenLaptopStopsSendingIt() {
        val old = """{"lan":[],"bt":{"addr":"AA:BB:CC:DD:EE:FF","rfcomm_uuid":"u","psm":129}}"""
        assertNull(mergeLinkCandidates(old, obj("""{"lan":[]}"""))["bt"])
    }

    @Test fun newBtEntryWins() {
        val m = mergeLinkCandidates("""{"bt":{"addr":"AA:BB:CC:DD:EE:FF"}}""", obj("""{"bt":{"addr":"11:22:33:44:55:66","rfcomm_uuid":"u","psm":0}}"""))
        assertTrue(m.toString().contains("11:22:33:44:55:66"))
        assertEquals(m, mergeLinkCandidates(null, m))
    }

    @Test fun relayMustBeWss() {
        // A ws:// candidate falls back to the QR code's wss:// relay, then to the built-in one.
        assertEquals("wss://qr/v1", linkCandidates("""{"relay":{"url":"ws://evil/v1"}}""", "", Link.PORT, "wss://qr/v1", emptyList()).third)
        assertEquals(Link.RELAY_URL, linkCandidates("""{"relay":{"url":"ws://evil/v1"}}""", "", Link.PORT, null, emptyList()).third)
        assertEquals(Link.RELAY_URL, linkCandidates(null, "", Link.PORT, "http://old/v1", emptyList()).third)
        assertNull(linkCandidates(null, "", Link.PORT, null, emptyList()).third)
        assertNull(Link.safeRelay("ws://x/v1")); assertNull(Link.safeRelay("wss://")); assertNull(Link.safeRelay("wss://a b/v1"))
        assertEquals("wss://relay.example/v1", Link.safeRelay(" wss://relay.example/v1 "))
    }

    @Test fun tailnetIpv4Boundaries() {
        for (h in listOf("100.64.0.0", "100.64.0.1", "100.100.100.100", "100.127.255.255"))
            assertTrue(h, isTailnetHost(h))
        for (h in listOf("100.63.255.255", "100.128.0.0", "100.200.1.1", "10.64.0.1", "101.64.0.1", "192.168.1.1", "100.64.1", "100.64.1.1.1", "100.x.1.1"))
            assertFalse(h, isTailnetHost(h))
    }

    @Test fun tailnetIpv6Prefix() {
        for (h in listOf("fd7a:115c:a1e0::1", "FD7A:115C:A1E0:ab12::53", "[fd7a:115c:a1e0::1]", "fd7a:115c:a1e0:ffff:ffff:ffff:ffff:ffff"))
            assertTrue(h, isTailnetHost(h))
        for (h in listOf("fd7a:115c:a1e1::1", "fd7a:115c::1", "fe80::1", "[fe80::1]", "::1", "fd7a:115c:a1e"))
            assertFalse(h, isTailnetHost(h))
    }

    @Test fun magicDns() {
        assertTrue(isTailnetHost("laptop.tail1234.ts.net"))
        assertTrue(isTailnetHost("LAPTOP.TAIL1234.TS.NET"))
        assertFalse(isTailnetHost("ts.net"))
        assertFalse(isTailnetHost("laptop.ts.network"))
        assertFalse(isTailnetHost("laptop.local"))
    }

    @Test fun hostnameShapedLike100_64IsMisclassified() {
        // Documents current behaviour: only the first two labels are checked, so this 4-label DNS name
        // counts as tailnet. Harmless in practice (QR hosts are IP literals) but worth knowing.
        assertTrue(isTailnetHost("100.64.example.com"))
    }

    @Test fun qrHostsSplitByTailnetAndOrderedAfterLiveSources() {
        val json = """{"lan":[{"host":"192.168.1.9","port":5000},{"host":"10.0.0.2"}],
            "tailnet":[{"host":"laptop.t.ts.net","port":47821}],"relay":{"url":"wss://cand.example/v1"},"bt":{"addr":"AA"}}"""
        val (lan, tail, relay) = linkCandidates(json, "192.168.1.9,100.90.62.61,,fd7a:115c:a1e0::2,10.0.0.2", 47820, "wss://qr.example/v1",
            listOf("192.168.1.50" to 47820))
        assertEquals(listOf(
            LinkCandidate("lan", "192.168.1.50", 47820),
            LinkCandidate("lan", "192.168.1.9", 5000),
            LinkCandidate("lan", "10.0.0.2", Link.PORT),
            LinkCandidate("lan", "192.168.1.9", 47820), // same host, different port: kept
        ), lan) // the QR's 10.0.0.2:47820 duplicates the candidates entry and is dropped
        assertEquals(listOf(
            LinkCandidate("tailnet", "laptop.t.ts.net", 47821),
            LinkCandidate("tailnet", "100.90.62.61", 47820),
            LinkCandidate("tailnet", "fd7a:115c:a1e0::2", 47820),
        ), tail)
        assertEquals("wss://cand.example/v1", relay)
    }

    @Test fun noCandidatesFallsBackToQr() {
        val (lan, tail, relay) = linkCandidates(null, "192.168.0.4", 1234, "wss://qr.example/v1", emptyList())
        assertEquals(listOf(LinkCandidate("lan", "192.168.0.4", 1234)), lan)
        assertEquals(emptyList<LinkCandidate>(), tail)
        assertEquals("wss://qr.example/v1", relay)
    }

    @Test fun malformedCandidatesAreSkipped() {
        // Not JSON at all: treated as absent.
        val (lan0, _, relay0) = linkCandidates("not json", "", Link.PORT, null, emptyList())
        assertEquals(emptyList<LinkCandidate>(), lan0); assertNull(relay0)
        // Wrong shapes: entries without a host, non-objects, a non-array list, a relay without url.
        val json = """{"lan":[{"port":1},"192.168.1.1",{"host":"192.168.1.2","port":"x"}],"tailnet":{"host":"100.64.0.1"},"relay":{"u":"x"}}"""
        val (lan, tail, relay) = linkCandidates(json, "", Link.PORT, "wss://qr/v1", emptyList())
        assertEquals(listOf(LinkCandidate("lan", "192.168.1.2", Link.PORT)), lan)
        assertEquals(emptyList<LinkCandidate>(), tail)
        assertEquals("wss://qr/v1", relay)
    }
}

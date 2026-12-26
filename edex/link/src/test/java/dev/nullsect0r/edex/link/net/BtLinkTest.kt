// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BtLinkTest {
    private class Rig(val live: Int) {
        val tried = mutableListOf<Int>()
        var gattReads = 0
        fun read(): Int { gattReads++; return live }
        fun connect(psm: Int): String { tried += psm; if (psm != live) throw IOException("refused $psm"); return "ok$psm" }
    }

    @Test fun stalePsmHintRereadsGattAndRetriesOnce() {
        val r = Rig(live = 0x85)
        assertEquals("ok133", connectL2cap(0x81, r::read, r::connect))
        assertEquals(listOf(0x81, 0x85), r.tried)
        assertEquals(1, r.gattReads)
    }

    @Test fun goodHintSkipsGatt() {
        val r = Rig(live = 0x81)
        assertEquals("ok129", connectL2cap(0x81, r::read, r::connect))
        assertEquals(0, r.gattReads)
    }

    @Test fun samePsmFromGattDoesNotRetry() {
        val r = Rig(live = 0x81)
        val failing = { p: Int -> r.tried += p; throw IOException("down") }
        val e = runCatching { connectL2cap(0x81, r::read, failing) }.exceptionOrNull()
        assertTrue(e is IOException)
        assertEquals(listOf(0x81), r.tried)
    }

    @Test fun noHintUsesGattAndNoPsmGivesNull() {
        assertEquals("ok133", connectL2cap(0, Rig(0x85)::read, Rig(0x85)::connect))
        assertNull(connectL2cap(0, { 0 }, { p: Int -> "x$p" }))
    }

    @Test fun psmRefreshedInStoredCandidates() {
        val json = """{"lan":[],"bt":{"addr":"AA:BB:CC:DD:EE:FF","rfcomm_uuid":"u","psm":129}}"""
        val out = withBtPsm(json, 133)!!
        assertTrue(out, out.contains("\"psm\":133") && out.contains("AA:BB:CC:DD:EE:FF") && out.contains("\"lan\""))
        assertNull(withBtPsm("""{"lan":[]}""", 133))
    }
}

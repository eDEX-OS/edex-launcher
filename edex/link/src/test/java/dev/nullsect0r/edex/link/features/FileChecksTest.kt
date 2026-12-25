// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.features

import dev.nullsect0r.edex.link.features.FileChecks.Slice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileChecksTest {
    @Test fun xferIdIsLowercase128BitHex() {
        assertTrue(FileChecks.xferId("0123456789abcdef0123456789abcdef"))
        assertFalse(FileChecks.xferId(null))
        assertFalse(FileChecks.xferId("0123456789ABCDEF0123456789ABCDEF"))
        assertFalse(FileChecks.xferId("0123456789abcdef0123456789abcde"))
        assertFalse(FileChecks.xferId("../../shared_prefs/edex_link.xml"))
        assertFalse(FileChecks.xferId("0123456789abcdef0123456789abcdef\n"))
    }

    @Test fun sha256IsLowercase256BitHex() {
        assertTrue(FileChecks.sha256("a".repeat(64)))
        assertFalse(FileChecks.sha256("a".repeat(63)))
        assertFalse(FileChecks.sha256("../../shared_prefs/x"))
        assertFalse(FileChecks.sha256("g".repeat(64)))
        assertFalse(FileChecks.sha256(null))
    }

    @Test fun sizeBounds() {
        assertTrue(FileChecks.size(0)); assertTrue(FileChecks.size(FileChecks.MAX_SIZE))
        assertFalse(FileChecks.size(-1)); assertFalse(FileChecks.size(FileChecks.MAX_SIZE + 1)); assertFalse(FileChecks.size(null))
    }

    @Test fun slices() {
        // next contiguous bytes
        assertEquals(Slice.Write(0, 10), FileChecks.slice(written = 0, size = 100, off = 0, len = 10))
        // partly held already: only the new tail
        assertEquals(Slice.Write(5, 5), FileChecks.slice(written = 5, size = 100, off = 0, len = 10))
        // exactly up to the end
        assertEquals(Slice.Write(0, 10), FileChecks.slice(written = 90, size = 100, off = 90, len = 10))
        // a gap or a repeat waits for the resume
        assertEquals(Slice.Skip, FileChecks.slice(written = 10, size = 100, off = 20, len = 10))
        assertEquals(Slice.Skip, FileChecks.slice(written = 30, size = 100, off = 10, len = 10))
        // past the announced size (or a negative offset): broken transfer, nothing written
        assertEquals(Slice.Overflow, FileChecks.slice(written = 95, size = 100, off = 95, len = 10))
        assertEquals(Slice.Overflow, FileChecks.slice(written = 100, size = 100, off = 100, len = 1))
        assertEquals(Slice.Overflow, FileChecks.slice(written = 0, size = 100, off = -1, len = 1))
    }

    @Test fun resumesFromAckWhenTheLinkChanges() {
        val lan = Any(); val relay = Any()
        assertEquals(500L, FileChecks.nextOffset(null, lan, offset = 500, acked = 100)) // first chunk
        assertEquals(500L, FileChecks.nextOffset(lan, lan, offset = 500, acked = 100)) // same link: carry on
        assertEquals(100L, FileChecks.nextOffset(lan, relay, offset = 500, acked = 100)) // switched: resume at ack
    }
}

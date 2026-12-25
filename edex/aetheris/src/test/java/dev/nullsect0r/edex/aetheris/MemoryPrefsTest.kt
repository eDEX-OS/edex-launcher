// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPrefsTest {
    @Test fun putAndRead() {
        val p = MemoryPrefs()
        p.edit().putString("token", "t").putLong("device_id", 7).putFloat("expires_at", 1.5f).putBoolean("b", true).commit()
        assertEquals("t", p.getString("token", null))
        assertEquals(7L, p.getLong("device_id", -1))
        assertEquals(1.5f, p.getFloat("expires_at", 0f))
        assertTrue(p.getBoolean("b", false))
    }

    @Test fun nothingAppliedBeforeCommit() {
        val p = MemoryPrefs()
        val e = p.edit().putString("token", "t")
        assertNull(p.getString("token", null))
        e.apply()
        assertEquals("t", p.getString("token", null))
    }

    // AetherisStore.signOut: clear() then put in the same edit keeps only the put.
    @Test fun clearThenPut() {
        val p = MemoryPrefs()
        p.edit().putString("token", "t").commit()
        p.edit().clear().putBoolean("signed_out", true).commit()
        assertNull(p.getString("token", null))
        assertTrue(p.getBoolean("signed_out", false))
    }

    @Test fun removeAndNullRemove() {
        val p = MemoryPrefs()
        p.edit().putString("a", "1").putString("b", "2").commit()
        p.edit().remove("a").putString("b", null).commit()
        assertFalse(p.contains("a"))
        assertFalse(p.contains("b"))
    }

    @Test fun wrongTypeGivesDefault() {
        val p = MemoryPrefs()
        p.edit().putString("x", "s").commit()
        assertEquals(3, p.getInt("x", 3))
    }
}

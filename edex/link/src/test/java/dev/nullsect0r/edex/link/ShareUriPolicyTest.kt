// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareUriPolicyTest {
    private val holdsAll: (ShareUriPolicy.Guard) -> Boolean = { true }
    private val holdsNone: (ShareUriPolicy.Guard) -> Boolean = { false }

    @Test fun needsGrantFlagAndReadAccess() {
        val a = "com.example.fileprovider"
        assertTrue(ShareUriPolicy.allowed(a, grantFlag = true, readable = true, holdsGuard = holdsAll))
        assertFalse(ShareUriPolicy.allowed(a, grantFlag = false, readable = true, holdsGuard = holdsAll))
        assertFalse(ShareUriPolicy.allowed(a, grantFlag = true, readable = false, holdsGuard = holdsAll))
    }

    @Test fun privateProvidersRefusedWhenOurOwnAccessCouldBeUsed() {
        for (a in listOf("sms", "mms", "mms-sms", "MMS-SMS", "com.android.contacts", "contacts", "call_log")) {
            assertFalse(a, ShareUriPolicy.allowed(a, grantFlag = true, readable = true, holdsGuard = holdsAll))
            // Without the permission, readable access can only be the sender's grant.
            assertTrue(a, ShareUriPolicy.allowed(a, grantFlag = true, readable = true, holdsGuard = holdsNone))
            assertFalse(a, ShareUriPolicy.allowed(a, grantFlag = false, readable = true, holdsGuard = holdsNone))
        }
    }

    @Test fun mediaNeedsTheFlag() {
        assertTrue(ShareUriPolicy.allowed("media", grantFlag = true, readable = true, holdsGuard = holdsAll))
        assertFalse(ShareUriPolicy.allowed("media", grantFlag = false, readable = true, holdsGuard = holdsAll))
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex

import org.junit.Assert.assertEquals
import org.junit.Test

class EdexScaffoldProgressTest {
    @Test
    fun hudAndBottomBracketsAreGoneOncePageIsHalfOpen() {
        assertEquals(1f, EdexScaffoldProgress.hudAlpha(0f))
        assertEquals(0.5f, EdexScaffoldProgress.hudAlpha(0.25f))
        assertEquals(0f, EdexScaffoldProgress.hudAlpha(0.5f))
        assertEquals(0f, EdexScaffoldProgress.hudAlpha(1f))
    }
}

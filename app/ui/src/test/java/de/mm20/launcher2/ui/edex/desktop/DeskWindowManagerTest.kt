// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskWindowManagerTest {
    private fun wm() = DeskWindowManager().apply { areaW = 1280f; areaH = 700f }

    @Test fun singleInstanceAppsReuseTheirWindow() {
        val wm = wm()
        val a = wm.open(DeskApp.Files)
        wm.open(DeskApp.Apps)
        val again = wm.open(DeskApp.Files)
        assertSame(a, again)
        assertEquals(2, wm.windows.size)
        assertSame(a, wm.focused)
    }

    @Test fun terminalsAreMultiInstance() {
        val wm = wm()
        wm.open(DeskApp.Terminal); wm.open(DeskApp.Terminal)
        assertEquals(2, wm.windows.size)
    }

    @Test fun taskbarTogglesMinimizeAndFocus() {
        val wm = wm()
        val a = wm.open(DeskApp.Files)
        val b = wm.open(DeskApp.Apps)
        assertSame(b, wm.focused)
        wm.toggleFromTaskbar(b)          // focused → minimize
        assertTrue(b.minimized)
        assertSame(a, wm.focused)
        wm.toggleFromTaskbar(b)          // minimized → restore + focus
        assertFalse(b.minimized)
        assertSame(b, wm.focused)
        wm.toggleFromTaskbar(a)          // background → focus
        assertSame(a, wm.focused)
    }

    @Test fun closeRemoves() {
        val wm = wm()
        val a = wm.open(DeskApp.About)
        wm.close(a)
        assertNull(wm.focused)
    }

    @Test fun moveKeepsTitleBarReachable() {
        val wm = wm()
        val w = wm.open(DeskApp.Files)
        wm.moveBy(w, -10_000f, -10_000f)
        assertEquals(-(w.w - DeskWindowManager.GRIP), w.x, 0.01f)
        assertEquals(0f, w.y, 0.01f)
        wm.moveBy(w, 50_000f, 50_000f)
        assertEquals(1280f - DeskWindowManager.GRIP, w.x, 0.01f)
        assertEquals(700f - DeskWindowManager.TITLE_H, w.y, 0.01f)
    }

    @Test fun resizeIsClampedToMinAndArea() {
        val wm = wm()
        val w = wm.open(DeskApp.Terminal)
        wm.resizeBy(w, -10_000f, -10_000f)
        assertEquals(DeskWindowManager.MIN_W, w.w, 0.01f)
        assertEquals(DeskWindowManager.MIN_H, w.h, 0.01f)
        wm.resizeBy(w, 10_000f, 10_000f)
        assertEquals(1280f, w.w, 0.01f)
        assertEquals(700f, w.h, 0.01f)
    }

    @Test fun maximizedWindowsDontMove() {
        val wm = wm()
        val w = wm.open(DeskApp.Files)
        val x = w.x
        w.maximized = true
        wm.moveBy(w, 100f, 100f)
        assertEquals(x, w.x, 0.01f)
    }

    @Test fun filesSortFoldersFirstAndHideDotfiles() {
        val files = listOf(
            DeskFile("b.txt", false, 1, 0), DeskFile("A", true, 0, 0),
            DeskFile(".hidden", false, 1, 0), DeskFile("a.txt", false, 1, 0), DeskFile("c", true, 0, 0),
        )
        assertEquals(listOf("A", "c", "a.txt", "b.txt"), sortDeskFiles(files, false).map { it.name })
        assertEquals(5, sortDeskFiles(files, true).size)
    }

    @Test fun cascadedBoundsStayOnDisplay() {
        repeat(10) {
            val (l, t, r, b) = DesktopLaunch.nextBoundsLtrb(1920, 1080).toList()
            assertTrue(l >= 0 && t >= 0 && r <= 1920 && b <= 1080 && r > l && b > t)
        }
    }
}

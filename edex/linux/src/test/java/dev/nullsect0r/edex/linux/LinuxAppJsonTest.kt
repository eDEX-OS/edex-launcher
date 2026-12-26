// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxAppJsonTest {
    private val page0 = """
        {"v":1,"page":0,"pages":2,"total":3,"apps":[
          {"id":"onlyoffice-desktopeditors","name":"ONLYOFFICE","tag":"edex-onlyoffice-desktopeditors",
           "comment":"Office suite","categories":["Office","Utility"],"icon":"iVBORw0KGgo="},
          {"id":"bad/../id","name":"Evil"},
          {"id":"brave-browser","name":"Brave Web Browser","tag":"NOT A TAG"}
        ]}
    """.trimIndent()
    private val page1 = """{"v":1,"page":1,"pages":2,"total":3,"apps":[{"id":"vesktop","name":""},{"id":"brave-browser","name":"dup"}],"extra":1}"""

    @Test fun parsesPage() {
        val p = LinuxAppJson.parsePage(page0)
        assertEquals(0, p.page); assertEquals(2, p.pages); assertEquals(3, p.total)
        assertEquals(listOf("onlyoffice-desktopeditors", "brave-browser"), p.apps.map { it.id })
        val oo = p.apps[0]
        assertEquals("edex-onlyoffice-desktopeditors", oo.tag)
        assertEquals(listOf("Office", "Utility"), oo.categories)
        assertEquals("iVBORw0KGgo=", oo.iconPng)
        // An invalid tag falls back to the computed one.
        assertEquals("edex-brave-browser", p.apps[1].tag)
        assertNull(p.apps[1].iconPng)
    }

    @Test fun mergesPagesSortedWithoutDuplicates() {
        val merged = LinuxAppJson.merge(listOf(LinuxAppJson.parsePage(page1), LinuxAppJson.parsePage(page0)))
        assertEquals(listOf("Brave Web Browser", "ONLYOFFICE", "vesktop"), merged.map { it.name })
    }

    @Test fun roundTripsTheCache() {
        val merged = LinuxAppJson.merge(listOf(LinuxAppJson.parsePage(page0), LinuxAppJson.parsePage(page1)))
        assertEquals(merged, LinuxAppJson.merge(listOf(LinuxAppJson.parsePage(LinuxAppJson.encodeList(merged)))))
    }

    @Test fun rejectsGarbage() {
        assertThrows(IllegalArgumentException::class.java) { LinuxAppJson.parsePage("bash: edex-apps: not found") }
        assertThrows(IllegalArgumentException::class.java) { LinuxAppJson.parsePage("""{"apps":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { LinuxAppJson.parsePage("""{"v":99,"apps":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { LinuxAppJson.parsePage("""{"v":1,"page":5,"pages":2,"apps":[]}""") }
        assertEquals(0, LinuxAppJson.parsePage("""{"v":1}""").apps.size)
    }

    @Test fun tags() {
        assertEquals("edex-org-gnome-gedit", X11WindowLauncher.tagFor("org.gnome.gedit"))
        assertEquals("edex-brave-browser", X11WindowLauncher.tagFor("Brave-Browser"))
        assertEquals("edex-app", X11WindowLauncher.tagFor("..."))
        assertTrue(X11WindowLauncher.tagFor("x".repeat(200)).length <= 63)
        assertTrue(X11WindowLauncher.isValidTag(X11WindowLauncher.tagFor("a_b+c")))
        assertFalse(X11WindowLauncher.isValidTag("Edex"))
        assertFalse(X11WindowLauncher.isValidTag("-edex"))
        assertEquals("termux-x11-window://edex-vesktop", X11WindowLauncher.windowUri("edex-vesktop"))
    }

    @Test fun setupStatus() {
        val s = LinuxSetupStatus.parse("""{"v":1,"setup":true,"helpers":1,"distro":"debian",
            "modules":{"onlyoffice":true,"brave":false,"x":"no"},"running":[{"tag":"edex-vesktop","display":11}]}""")
        assertTrue(s.setupDone); assertEquals(1, s.helpersVersion); assertEquals("debian", s.distro)
        assertEquals(mapOf("onlyoffice" to true, "brave" to false), s.modules)
        assertEquals(listOf("edex-vesktop"), s.running)
        assertFalse(LinuxSetupStatus.parse("""{"v":1,"setup":false}""").setupDone)
    }
}

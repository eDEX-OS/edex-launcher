// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixtures in src/test/resources are real output of edex/linux/scripts/edex-apps and edex-status, run against a
 * fake rootfs (19 visible apps, 8 per page; see the branch report). Keeps the script and the parser in step.
 */
class ScriptContractTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun pagesFromTheScriptParseAndMerge() {
        val pages = (0..2).map { LinuxAppJson.parsePage(res("edex-apps-page$it.json")) }
        assertEquals(listOf(3, 3, 3), pages.map { it.pages })
        assertEquals(19, pages[0].total)
        val all = LinuxAppJson.merge(pages)
        assertEquals(19, all.size)
        val vesktop = all.single { it.id == "vesktop" }
        assertEquals("Vesktop", vesktop.name)
        assertEquals(listOf("Network", "InstantMessaging"), vesktop.categories)
        assertEquals("Vesktop is a custom Discord \"client\"", vesktop.comment)
        assertTrue(vesktop.iconPng!!.startsWith("iVBORw0KGgo")) // PNG magic, base64
        // The script's tag and the launcher's tag function agree for every app.
        for (a in all) assertEquals(X11WindowLauncher.tagFor(a.id), a.tag)
    }

    @Test fun statusFromTheScript() {
        val s = LinuxSetupStatus.parse(res("edex-status.json"))
        assertTrue(s.setupDone)
        assertEquals("debian-trixie", s.distro)
        assertEquals(true, s.modules["vesktop"])
        assertEquals(false, s.modules["onlyoffice"])
    }
}

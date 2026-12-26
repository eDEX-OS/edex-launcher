// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.linux

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunCommandSpecTest {
    @Test fun extrasUseTermuxNames() {
        val e = RunCommandSpec(EdexHelpers.RUN, listOf("onlyoffice-desktopeditors"), label = "x").extras()
        assertEquals("/data/data/com.termux/files/home/.edex/bin/edex-run", e["com.termux.RUN_COMMAND_PATH"])
        assertArrayEquals(arrayOf("onlyoffice-desktopeditors"), e["com.termux.RUN_COMMAND_ARGUMENTS"] as Array<*>)
        assertEquals(true, e["com.termux.RUN_COMMAND_BACKGROUND"])
        assertEquals("x", e["com.termux.RUN_COMMAND_COMMAND_LABEL"])
        assertNull(e["com.termux.RUN_COMMAND_WORKDIR"])
    }

    @Test fun noArgumentsNoExtra() {
        val e = RunCommandSpec("/bin/true", background = false, workdir = "/tmp").extras()
        assertFalse(e.containsKey(Termux.EXTRA_ARGUMENTS))
        assertEquals(false, e[Termux.EXTRA_BACKGROUND])
        assertEquals("/tmp", e[Termux.EXTRA_WORKDIR])
    }

    @Test fun constantsMatchTermuxSources() {
        assertEquals("com.termux.RUN_COMMAND", Termux.ACTION_RUN_COMMAND)
        assertEquals("com.termux.app.RunCommandService", Termux.RUN_COMMAND_SERVICE)
        assertEquals("com.termux.RUN_COMMAND_PENDING_INTENT", Termux.EXTRA_PENDING_INTENT)
        assertEquals("result", Termux.EXTRA_PLUGIN_RESULT_BUNDLE)
        assertEquals("com.termux.x11.ACTION_STOP", TermuxX11.ACTION_STOP)
        assertEquals("document_tag", TermuxX11.EXTRA_DOCUMENT_TAG)
    }

    @Test fun parsesSuccess() {
        val b = mapOf<String, Any?>("stdout" to "hi\n", "stderr" to "", "exitCode" to 0, "err" to -1,
            "stdout_original_length" to "3")
        val r = RunCommandResult.parse { b[it] }
        assertTrue(r.ok); assertEquals("hi\n", r.stdout); assertFalse(r.truncated)
    }

    @Test fun parsesTermuxError() {
        // allow-external-apps off: Termux fails the command before running it, no exit code.
        val b = mapOf<String, Any?>("err" to 2, "errmsg" to "\nallow-external-apps is not true\nmore")
        val r = RunCommandResult.parse { b[it] }
        assertFalse(r.ok); assertNull(r.exitCode); assertEquals("allow-external-apps is not true", r.describe())
    }

    @Test fun parsesExitCodeAndTruncation() {
        val b = mapOf<String, Any?>("stdout" to "abc", "stdout_original_length" to "200000", "stderr" to "warn\nboom\n",
            "exitCode" to 3, "err" to -1)
        val r = RunCommandResult.parse { b[it] }
        assertFalse(r.ok); assertTrue(r.truncated); assertEquals("exit 3: boom", r.describe())
    }

    @Test fun requestCodesAreUnique() {
        val codes = (1..1000).map { RunCommandClient.nextRequestCode() }
        assertEquals(1000, codes.toSet().size)
    }
}

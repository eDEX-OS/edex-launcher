// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.crashreporter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpTaskRunnerBugTest {
    private val worker = Thread("OkHttp TaskRunner")

    private fun ex(message: String?, vararg frames: Pair<String, String>) =
        IllegalStateException(message).apply {
            stackTrace = frames.map { (c, m) -> StackTraceElement(c, m, "x.kt", 1) }.toTypedArray()
        }

    private val runner = "okhttp3.internal.concurrent.TaskRunner"

    @Test
    fun matchesTheReportedR8Trace() {
        val t = ex("Check failed.",
            "okio.Segment\$\$ExternalSyntheticBUOutline1" to "m",
            runner to "afterRun",
            runner to "access\$afterRun",
            "$runner\$runnable\$1" to "run",
        )
        assertTrue(OkHttpTaskRunnerBug.matches(worker, t))
    }

    @Test
    fun matchesUnminifiedTrace() {
        assertTrue(OkHttpTaskRunnerBug.matches(worker, ex("Check failed.", runner to "afterRun", "$runner\$runnable\$1" to "run")))
    }

    @Test
    fun ignoresOtherCrashes() {
        assertFalse(OkHttpTaskRunnerBug.matches(worker, ex("Check failed.", "de.mm20.Foo" to "bar", "de.mm20.Foo" to "baz")))
        assertFalse(OkHttpTaskRunnerBug.matches(worker, ex("boom", runner to "afterRun")))
        assertFalse(OkHttpTaskRunnerBug.matches(worker, IllegalArgumentException("Check failed.")))
        // afterRun deep in the trace is not this bug
        assertFalse(OkHttpTaskRunnerBug.matches(worker, ex("Check failed.", "a.B" to "c", "a.B" to "d", "a.B" to "e", runner to "afterRun")))
    }
}

class HeapWatchTest {
    @Test
    fun dumpsOnlyWhenHeapStaysHigh() {
        val max = 256L shl 20
        assertFalse(HeapWatch.shouldDump(100L shl 20, max, 5))
        assertFalse(HeapWatch.shouldDump(250L shl 20, max, 1))
        assertTrue(HeapWatch.shouldDump(250L shl 20, max, 2))
        assertFalse(HeapWatch.shouldDump(1, 0, 3))
    }

    @Test
    fun findsTheDumpAReportMentions() {
        val f = java.io.File.createTempFile("edex-heap-20261227-200000", ".hprof.gz").apply { deleteOnExit() }
        val report = "java.lang.Exception: ${HeapWatch.NOTE}${f.path} (Java heap 410 of 512 MB). Share this report to send it.\n\tat x"
        assertTrue(HeapWatch.dumpIn(report) == f)
        assertTrue(HeapWatch.dumpIn("java.lang.OutOfMemoryError: Failed to allocate") == null)
        f.delete()
        assertTrue(HeapWatch.dumpIn(report) == null)
    }
}

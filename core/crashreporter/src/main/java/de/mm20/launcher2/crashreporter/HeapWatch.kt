// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.crashreporter

import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * eDEX: finds the Java heap leak behind the launcher's out-of-memory crashes on real phones (it does not
 * reproduce on the emulator). Once per process, when the Java heap stays above [THRESHOLD] of its limit, it
 * writes a compressed heap dump ("edex-heap-<time>.hprof.gz") to the app's private storage and notes it in
 * Crash reports; sharing that report attaches the dump. It names the objects that fill the heap. It holds
 * whatever was in memory (notification text, messages, keys), so it never goes to shared storage and is only
 * sent when the user shares it. At most one dump a day; only the newest is kept.
 */
object HeapWatch {
    private const val TAG = "EdexHeapWatch"
    const val THRESHOLD = 0.8
    private const val CHECK_MS = 30_000L
    private const val MIN_GAP_MS = 24 * 3600_000L
    private const val DIR = "heap"
    const val NOTE = "Heap dump saved: "

    /** The dump a report mentions, if it still exists (for sharing). */
    fun dumpIn(report: String?): File? =
        report?.let { Regex(Regex.escape(NOTE) + """(\S+\.hprof\.gz)""").find(it)?.groupValues?.get(1) }?.let(::File)?.takeIf { it.isFile }

    @Volatile private var started = false

    /** Pure: whether a heap at [used] of [max] bytes, seen [highCount] checks in a row, warrants a dump. */
    fun shouldDump(used: Long, max: Long, highCount: Int): Boolean = max > 0 && used >= max * THRESHOLD && highCount >= 2

    fun start(context: Context) {
        if (started || Build.VERSION.SDK_INT < 29) return
        started = true
        val app = context.applicationContext
        Thread({
            var high = 0
            while (true) {
                try {
                    Thread.sleep(CHECK_MS)
                    val rt = Runtime.getRuntime()
                    val used = rt.totalMemory() - rt.freeMemory()
                    high = if (used >= rt.maxMemory() * THRESHOLD) high + 1 else 0
                    if (shouldDump(used, rt.maxMemory(), high)) {
                        dumpOnce(app, used, rt.maxMemory())
                        return@Thread
                    }
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (t: Throwable) {
                    Log.w(TAG, "check", t)
                }
            }
        }, "edex-heap-watch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun dumpOnce(context: Context, used: Long, max: Long) {
        val prefs = context.getSharedPreferences("edex_heap_watch", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last", 0) < MIN_GAP_MS) return
        prefs.edit().putLong("last", now).commit()
        val raw = File(context.cacheDir, "heap.hprof")
        try {
            Log.w(TAG, "Java heap ${used shr 20} of ${max shr 20} MB: writing a heap dump")
            Debug.dumpHprofData(raw.path)
            val name = "edex-heap-${java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(now)}.hprof.gz"
            val dir = File(context.filesDir, DIR).apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val out = File(dir, name)
            GZIPOutputStream(out.outputStream(), 1 shl 16).use { gz -> raw.inputStream().use { it.copyTo(gz, 1 shl 16) } }
            com.balsikandar.crashreporter.utils.CrashUtil.saveNonFatal(Exception("$NOTE${out.path} (Java heap ${used shr 20} of ${max shr 20} MB). Share this report to send it."))
        } catch (t: Throwable) {
            Log.w(TAG, "dump", t)
        } finally {
            raw.delete()
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.crashreporter

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * eDEX: finds the Java heap leak behind the launcher's out-of-memory crashes on real phones (it does not
 * reproduce on the emulator). Once per process, when the Java heap stays above [THRESHOLD] of its limit, it
 * writes a compressed heap dump to Downloads/eDEX ("edex-heap-<time>.hprof.gz") that can be sent to the laptop
 * or shared; it names the objects that fill the heap. At most one dump a day; nothing is sent anywhere.
 */
object HeapWatch {
    private const val TAG = "EdexHeapWatch"
    const val THRESHOLD = 0.8
    private const val CHECK_MS = 30_000L
    private const val MIN_GAP_MS = 24 * 3600_000L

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
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/gzip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/eDEX")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { out ->
                GZIPOutputStream(out, 1 shl 16).use { gz -> raw.inputStream().use { it.copyTo(gz, 1 shl 16) } }
            }
            com.balsikandar.crashreporter.utils.CrashUtil.saveNonFatal(Exception("Heap dump saved: Downloads/eDEX/$name (Java heap ${used shr 20} of ${max shr 20} MB)"))
        } catch (t: Throwable) {
            Log.w(TAG, "dump", t)
        } finally {
            raw.delete()
        }
    }
}

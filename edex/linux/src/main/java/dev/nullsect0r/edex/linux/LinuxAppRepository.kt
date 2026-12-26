// SPDX-License-Identifier: AGPL-3.0-or-later
// The list of Linux apps: fetched page by page with `edex-apps --json`, cached on disk (icons included).
package dev.nullsect0r.edex.linux

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LinuxAppRepository(context: Context, private val client: RunCommandClient = RunCommandClient(context)) {
    private val cacheFile = File(context.applicationContext.filesDir, "edex-linux/apps.json")
    private val _apps = MutableStateFlow<List<LinuxApp>?>(null)
    private val refreshLock = Mutex()

    /** null until the cache was read; then the cached list (possibly empty) until a refresh replaces it. */
    val apps: StateFlow<List<LinuxApp>?> = _apps.asStateFlow()

    suspend fun loadCache() = withContext(Dispatchers.IO) {
        if (_apps.value != null) return@withContext
        _apps.value = runCatching { LinuxAppJson.merge(listOf(LinuxAppJson.parsePage(cacheFile.readText()))) }
            .getOrDefault(emptyList())
    }

    /** Fetches every page from Termux. On failure the cache stays and the error message is returned. */
    suspend fun refresh(pageSize: Int = PAGE_SIZE): String? = refreshLock.withLock {
        val pages = mutableListOf<LinuxAppPage>()
        var page = 0
        var total = 1
        while (page < total && page < MAX_PAGES) {
            val r = client.run(
                RunCommandSpec(EdexHelpers.APPS, listOf("--json", "--page", "$page", "--page-size", "$pageSize"),
                    label = "eDEX: list Linux apps"),
                timeoutMs = PAGE_TIMEOUT_MS,
            )
            if (!r.ok) return r.describe()
            if (r.truncated) return "edex-apps page $page was cut at Termux's 100 KB limit"
            val p = runCatching { LinuxAppJson.parsePage(r.stdout) }.getOrElse { return it.message ?: "bad edex-apps output" }
            pages += p
            total = p.pages
            page++
        }
        val list = LinuxAppJson.merge(pages)
        _apps.value = list
        withContext(Dispatchers.IO) {
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.parentFile, "apps.json.tmp")
            tmp.writeText(LinuxAppJson.encodeList(list))
            tmp.renameTo(cacheFile)
        }
        null
    }

    suspend fun clear() = withContext(Dispatchers.IO) { cacheFile.delete(); _apps.value = emptyList() }

    companion object {
        /** 48 px PNG icons are ~2–8 KB as base64 (edex-apps drops icons over 24 KB): 8 apps stay far below 100 KB. */
        const val PAGE_SIZE = 8
        const val MAX_PAGES = 64
        /** The first call starts proot to read the .desktop files; that can take a while on a cold phone. */
        const val PAGE_TIMEOUT_MS = 60_000L
    }
}

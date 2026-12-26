// SPDX-License-Identifier: AGPL-3.0-or-later
// A Linux desktop app from the proot Debian, as listed by `edex-apps --json`, and the page parser.
package dev.nullsect0r.edex.linux

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * [id]: the .desktop file name without the extension (what `edex-run` takes). [tag]: the Termux:X11 window tag
 * `edex-run` starts the X server with (`termux-x11 :N -tag <tag>`); the script is the single source of it.
 * [iconPng]: base64 PNG (48 px), or null.
 */
data class LinuxApp(
    val id: String,
    val name: String,
    val tag: String = X11WindowLauncher.tagFor(id),
    val comment: String? = null,
    val categories: List<String> = emptyList(),
    val iconPng: String? = null,
)

/** One page of `edex-apps --json --page N`. */
data class LinuxAppPage(val page: Int, val pages: Int, val total: Int, val apps: List<LinuxApp>)

object LinuxAppJson {
    private val json = Json { ignoreUnknownKeys = true }
    const val FORMAT_VERSION = 1

    /** Throws [IllegalArgumentException] on anything that isn't a page in our format. */
    fun parsePage(text: String): LinuxAppPage {
        val root = runCatching { json.parseToJsonElement(text.trim()).jsonObject }
            .getOrElse { throw IllegalArgumentException("edex-apps printed no JSON object", it) }
        val v = root.int("v") ?: throw IllegalArgumentException("not an edex-apps page (no \"v\")")
        require(v <= FORMAT_VERSION) { "edex-apps format $v is newer than this launcher understands ($FORMAT_VERSION)" }
        val apps = (root["apps"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { (it as? JsonObject)?.let(::parseApp) }
        val page = root.int("page") ?: 0
        val pages = (root.int("pages") ?: 1).coerceAtLeast(1)
        require(page in 0 until pages) { "page $page out of range (pages=$pages)" }
        return LinuxAppPage(page, pages, root.int("total") ?: apps.size, apps)
    }

    /** Joins pages in order, dropping duplicate ids (a page may shift if apps were installed meanwhile). */
    fun merge(pages: List<LinuxAppPage>): List<LinuxApp> =
        pages.sortedBy { it.page }.flatMap { it.apps }.distinctBy { it.id }.sortedBy { it.name.lowercase() }

    private fun parseApp(o: JsonObject): LinuxApp? {
        val id = o.str("id")?.takeIf { ID.matches(it) } ?: return null
        return LinuxApp(
            id = id,
            name = o.str("name")?.takeIf { it.isNotBlank() } ?: id,
            tag = o.str("tag")?.takeIf { X11WindowLauncher.isValidTag(it) } ?: X11WindowLauncher.tagFor(id),
            comment = o.str("comment")?.takeIf { it.isNotBlank() },
            categories = (o["categories"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            iconPng = o.str("icon")?.takeIf { it.isNotBlank() },
        )
    }

    /** The cache file: the merged list in the same shape as a single page. */
    fun encodeList(apps: List<LinuxApp>): String = buildJsonObject {
        put("v", FORMAT_VERSION); put("page", 0); put("pages", 1); put("total", apps.size)
        put("apps", buildJsonArray {
            for (a in apps) add(buildJsonObject {
                put("id", a.id); put("name", a.name); put("tag", a.tag)
                a.comment?.let { put("comment", it) }
                put("categories", buildJsonArray { a.categories.forEach { add(JsonPrimitive(it)) } })
                a.iconPng?.let { put("icon", it) }
            })
        })
    }.toString()

    /** .desktop ids as edex-run accepts them (no paths, no shell metacharacters). */
    val ID = Regex("""^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$""")

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import java.io.File
import java.util.zip.ZipInputStream

/** Shared state between the launcher UI and [EdexWallpaperService] (same process). */
object EdexWallpaperPrefs {
    private const val FILE = "edex_wallpaper"
    const val KEY_SCENE = "scene"
    const val KEY_BG = "bg"
    const val KEY_ACCENT = "accent"
    const val KEY_PICTURE = "picture"
    const val KEY_VIDEO = "video"
    const val KEY_STILL = "still"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun scene(context: Context): Scene =
        prefs(context).getString(KEY_SCENE, null)?.let { n -> Scene.entries.firstOrNull { it.name == n } }
            ?: Scene.Grid

    fun setScene(context: Context, scene: Scene) = prefs(context).edit().putString(KEY_SCENE, scene.name).apply()

    fun picture(context: Context): Uri? = prefs(context).getString(KEY_PICTURE, null)?.let(Uri::parse)

    fun setPicture(context: Context, uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs(context).edit().putString(KEY_PICTURE, uri.toString()).putString(KEY_SCENE, Scene.Picture.name).apply()
    }

    fun video(context: Context): Uri? = prefs(context).getString(KEY_VIDEO, null)?.let(Uri::parse)

    fun setVideo(context: Context, uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs(context).edit().putString(KEY_VIDEO, uri.toString()).putString(KEY_SCENE, Scene.Video.name).apply()
    }

    fun packDir(context: Context) = File(context.applicationContext.filesDir, "edex-pack")

    /**
     * Imports a depth wallpaper pack (".evopack.zip": manifest.json, flat.jpg, depth.png, …). Only the files
     * the renderer needs are extracted; anything else in the zip is ignored.
     */
    fun importPack(context: Context, uri: Uri) {
        val need = setOf("manifest.json", "flat.jpg", "depth.png")
        val tmp = File(context.cacheDir, "pack-" + System.nanoTime()).apply { mkdirs() }
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                ZipInputStream(input.buffered()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        val name = e.name.substringAfterLast('/')
                        if (e.isDirectory || name !in need) continue
                        File(tmp, name).outputStream().use { z.copyTo(it) }
                    }
                }
            }
            require(need.all { File(tmp, it).exists() }) { "Not a wallpaper pack" }
            val dst = packDir(context)
            dst.deleteRecursively()
            check(tmp.renameTo(dst))
            prefs(context).edit().putString(KEY_SCENE, Scene.Pack.name)
                .putLong("pack_stamp", System.currentTimeMillis()).apply()
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Called by the launcher whenever its theme colours change (ARGB ints). */
    fun setColors(context: Context, background: Int, accent: Int) {
        val p = prefs(context)
        if (p.getInt(KEY_BG, 0) == background && p.getInt(KEY_ACCENT, 0) == accent) return
        p.edit().putInt(KEY_BG, background).putInt(KEY_ACCENT, accent).apply()
    }

    /** Set by the launcher for looks without animation (Minimal): the background draws a still frame. */
    fun setStill(context: Context, still: Boolean) {
        val p = prefs(context)
        if (p.getBoolean(KEY_STILL, false) != still) p.edit().putBoolean(KEY_STILL, still).apply()
    }

    fun component(context: Context) = ComponentName(context, EdexWallpaperService::class.java)

    fun isActive(context: Context): Boolean =
        WallpaperManager.getInstance(context).wallpaperInfo?.component == component(context)

    /** Opens the system preview to set the eDEX live background. */
    fun pickerIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component(context))
}

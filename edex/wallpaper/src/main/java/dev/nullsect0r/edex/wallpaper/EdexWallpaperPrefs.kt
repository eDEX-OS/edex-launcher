// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri

/** Shared state between the launcher UI and [EdexWallpaperService] (same process). */
object EdexWallpaperPrefs {
    private const val FILE = "edex_wallpaper"
    const val KEY_SCENE = "scene"
    const val KEY_BG = "bg"
    const val KEY_ACCENT = "accent"
    const val KEY_PICTURE = "picture"
    const val KEY_VIDEO = "video"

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

    /** Called by the launcher whenever its theme colours change (ARGB ints). */
    fun setColors(context: Context, background: Int, accent: Int) {
        val p = prefs(context)
        if (p.getInt(KEY_BG, 0) == background && p.getInt(KEY_ACCENT, 0) == accent) return
        p.edit().putInt(KEY_BG, background).putInt(KEY_ACCENT, accent).apply()
    }

    fun component(context: Context) = ComponentName(context, EdexWallpaperService::class.java)

    fun isActive(context: Context): Boolean =
        WallpaperManager.getInstance(context).wallpaperInfo?.component == component(context)

    /** Opens the system preview to set the eDEX live background. */
    fun pickerIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component(context))
}

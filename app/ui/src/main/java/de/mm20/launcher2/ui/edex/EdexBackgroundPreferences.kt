// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: Settings → Appearance → Live background.
package de.mm20.launcher2.ui.edex

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.ListPreference
import de.mm20.launcher2.ui.component.preferences.Preference
import dev.nullsect0r.edex.wallpaper.EdexWallpaperPrefs
import dev.nullsect0r.edex.wallpaper.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EdexBackgroundPreferences() {
    val context = LocalContext.current
    var scene by remember { mutableStateOf(EdexWallpaperPrefs.scene(context)) }
    var active by remember { mutableStateOf(EdexWallpaperPrefs.isActive(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { active = EdexWallpaperPrefs.isActive(context) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            EdexWallpaperPrefs.setPicture(context, uri)
            scene = Scene.Picture
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            EdexWallpaperPrefs.setVideo(context, uri)
            scene = Scene.Video
        }
    }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val packPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { EdexWallpaperPrefs.importPack(context, uri) }.isSuccess }
            if (ok) scene = Scene.Pack
            else android.widget.Toast.makeText(context, R.string.edex_bg_pack_invalid, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    val names = mapOf(
        Scene.Grid to stringResource(R.string.edex_bg_grid),
        Scene.Rain to stringResource(R.string.edex_bg_rain),
        Scene.Horizon to stringResource(R.string.edex_bg_horizon),
        Scene.Stars to stringResource(R.string.edex_bg_stars),
        Scene.Picture to stringResource(R.string.edex_bg_picture),
        Scene.Video to stringResource(R.string.edex_bg_video),
        Scene.Pack to stringResource(R.string.edex_bg_pack),
    )
    ListPreference(
        title = stringResource(R.string.edex_bg),
        items = Scene.entries.map { names.getValue(it) to it },
        value = scene,
        onValueChanged = {
            if (it == Scene.Picture) {
                picker.launch(arrayOf("image/*"))
            } else if (it == Scene.Pack) {
                packPicker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
            } else if (it == Scene.Video) {
                videoPicker.launch(arrayOf("video/*"))
            } else {
                EdexWallpaperPrefs.setScene(context, it)
                scene = it
            }
        },
    )
    Preference(
        title = stringResource(R.string.edex_bg_apply),
        summary = stringResource(if (active) R.string.edex_bg_active else R.string.edex_bg_inactive),
        onClick = {
            try {
                context.startActivity(EdexWallpaperPrefs.pickerIntent(context))
            } catch (_: ActivityNotFoundException) {
            }
        },
    )
}

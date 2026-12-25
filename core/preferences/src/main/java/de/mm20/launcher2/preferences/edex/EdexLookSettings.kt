// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: look presets (theme + layout + chrome), mirroring eDEX-DE's Settings → Look.
package de.mm20.launcher2.preferences.edex

import android.content.Context
import android.content.SharedPreferences
import de.mm20.launcher2.preferences.BatteryStatusVisibility
import de.mm20.launcher2.preferences.ClockWidgetAlignment
import de.mm20.launcher2.preferences.ColorScheme
import de.mm20.launcher2.preferences.LauncherDataStore
import de.mm20.launcher2.preferences.LauncherSettingsData
import de.mm20.launcher2.preferences.SearchBarColors
import de.mm20.launcher2.preferences.SearchBarStyle
import de.mm20.launcher2.preferences.SurfaceShape
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import java.util.UUID

enum class EdexLook { Hybrid, Classic, Modern, Minimal, Stock }

/** Extra eDEX chrome drawn over the home screen. */
data class EdexChrome(
    val brackets: Boolean = false,
    val scanlines: Boolean = false,
    val glow: Float = 0f,
    val hud: Boolean = false,
    /** No motion: the eDEX live background holds a still frame. */
    val still: Boolean = false,
) {
    val isEmpty get() = !brackets && !scanlines && !hud
}

/** Built-in theme ids (see data/themes DefaultThemes.kt and EdexColors.kt). */
private object Ids {
    val Default = UUID(0L, 0L)
    val EdexBlue = UUID(1L, 1L)
    val ShapesExtraRound = UUID(0L, 1L)
    val ShapesCut = UUID(0L, 2L)
    val ShapesRect = UUID(0L, 3L)
    val SemiTransparent = UUID(0L, 1L)
    val FontSystem = UUID(0L, 1L)
    val FontMono = UUID(0L, 2L)
}

private fun isEdexPalette(id: UUID) = id.mostSignificantBits == 1L

/** Applies the parts of [this] look that it owns onto [s]. Anything a look does not own is kept. */
fun EdexLook.applyTo(s: LauncherSettingsData): LauncherSettingsData {
    val stock = LauncherSettingsData()
    // eDEX looks keep the user's eDEX palette choice; otherwise fall back to eDEX blue.
    val edexColors = if (isEdexPalette(s.uiColorsId)) s.uiColorsId else Ids.EdexBlue
    return when (this) {
        EdexLook.Hybrid -> s.copy(
            iconsThemed = true,
            iconsForceThemed = false,
            uiColorScheme = ColorScheme.Dark,
            uiColorsId = edexColors,
            uiTypographyId = Ids.Default,
            uiShapesId = Ids.ShapesCut,
            uiTransparenciesId = Ids.SemiTransparent,
            surfacesShape = SurfaceShape.Cut,
            surfacesRadius = 10,
            surfacesBorderWidth = 1,
            surfacesOpacity = 0.85f,
            wallpaperBlur = true,
            wallpaperBlurRadius = 16,
            wallpaperDim = false,
            searchBarStyle = SearchBarStyle.Solid,
            searchBarColors = SearchBarColors.Auto,
            clockWidgetMonospaced = true,
            clockWidgetUseThemeColor = true,
            clockWidgetShowSeconds = false,
            clockWidgetAlignment = ClockWidgetAlignment.Bottom,
            homeScreenDock = true,
            animationsCharging = true,
        )

        EdexLook.Classic -> s.copy(
            iconsThemed = true,
            iconsForceThemed = true,
            uiColorScheme = ColorScheme.Dark,
            uiColorsId = edexColors,
            uiTypographyId = Ids.FontMono,
            uiShapesId = Ids.ShapesRect,
            uiTransparenciesId = Ids.SemiTransparent,
            surfacesShape = SurfaceShape.Cut,
            surfacesRadius = 0,
            surfacesBorderWidth = 1,
            surfacesOpacity = 0.75f,
            wallpaperBlur = true,
            wallpaperBlurRadius = 8,
            wallpaperDim = true,
            searchBarStyle = SearchBarStyle.Solid,
            searchBarColors = SearchBarColors.Auto,
            searchBarBottom = false,
            clockWidgetMonospaced = true,
            clockWidgetUseThemeColor = true,
            clockWidgetShowSeconds = false,
            clockWidgetAlignment = ClockWidgetAlignment.Center,
            clockWidgetBatteryPart = BatteryStatusVisibility.Hide,
            homeScreenDock = false,
            animationsCharging = true,
        )

        EdexLook.Modern -> s.copy(
            iconsThemed = false,
            iconsForceThemed = false,
            uiColorScheme = ColorScheme.System,
            uiColorsId = Ids.Default,
            uiTypographyId = Ids.Default,
            uiShapesId = Ids.ShapesExtraRound,
            uiTransparenciesId = Ids.SemiTransparent,
            surfacesShape = SurfaceShape.Rounded,
            surfacesRadius = 28,
            surfacesBorderWidth = 0,
            surfacesOpacity = 0.7f,
            wallpaperBlur = true,
            wallpaperBlurRadius = 32,
            wallpaperDim = false,
            searchBarStyle = SearchBarStyle.Transparent,
            searchBarColors = SearchBarColors.Auto,
            clockWidgetMonospaced = false,
            clockWidgetUseThemeColor = false,
            clockWidgetShowSeconds = false,
            clockWidgetAlignment = ClockWidgetAlignment.Bottom,
            homeScreenDock = true,
            animationsCharging = true,
        )

        EdexLook.Minimal -> s.copy(
            iconsThemed = true,
            iconsForceThemed = false,
            uiColorScheme = ColorScheme.Dark,
            uiColorsId = edexColors,
            uiTypographyId = Ids.FontSystem,
            uiShapesId = Ids.ShapesRect,
            uiTransparenciesId = Ids.Default,
            surfacesShape = SurfaceShape.Rounded,
            surfacesRadius = 0,
            surfacesBorderWidth = 0,
            surfacesOpacity = 1f,
            wallpaperBlur = false,
            wallpaperDim = false,
            searchBarStyle = SearchBarStyle.Solid,
            searchBarColors = SearchBarColors.Auto,
            clockWidgetMonospaced = false,
            clockWidgetUseThemeColor = true,
            clockWidgetShowSeconds = false,
            clockWidgetAlignment = ClockWidgetAlignment.Bottom,
            homeScreenDock = false,
            animationsCharging = false,
        )

        EdexLook.Stock -> s.copy(
            iconsThemed = stock.iconsThemed,
            iconsForceThemed = stock.iconsForceThemed,
            uiColorScheme = stock.uiColorScheme,
            uiColorsId = stock.uiColorsId,
            uiTypographyId = stock.uiTypographyId,
            uiShapesId = stock.uiShapesId,
            uiTransparenciesId = stock.uiTransparenciesId,
            surfacesShape = stock.surfacesShape,
            surfacesRadius = stock.surfacesRadius,
            surfacesBorderWidth = stock.surfacesBorderWidth,
            surfacesOpacity = stock.surfacesOpacity,
            wallpaperBlur = stock.wallpaperBlur,
            wallpaperBlurRadius = stock.wallpaperBlurRadius,
            wallpaperDim = stock.wallpaperDim,
            searchBarStyle = stock.searchBarStyle,
            searchBarColors = stock.searchBarColors,
            clockWidgetMonospaced = stock.clockWidgetMonospaced,
            clockWidgetUseThemeColor = stock.clockWidgetUseThemeColor,
            clockWidgetShowSeconds = stock.clockWidgetShowSeconds,
            clockWidgetAlignment = stock.clockWidgetAlignment,
            clockWidgetBatteryPart = stock.clockWidgetBatteryPart,
            homeScreenDock = stock.homeScreenDock,
            animationsCharging = stock.animationsCharging,
        )
    }
}

val EdexLook.chrome: EdexChrome
    get() = when (this) {
        EdexLook.Hybrid -> EdexChrome(brackets = true, glow = 0.35f)
        EdexLook.Classic -> EdexChrome(brackets = true, scanlines = true, glow = 0.8f, hud = true)
        EdexLook.Minimal -> EdexChrome(still = true) // "Minimal has no animations/blur"
        else -> EdexChrome()
    }

class EdexLookSettings internal constructor(
    private val dataStore: LauncherDataStore,
    context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("edex_look", Context.MODE_PRIVATE)

    private fun current(): EdexLook =
        prefs.getString(KEY_LOOK, null)?.let { n -> EdexLook.entries.firstOrNull { it.name == n } }
            ?: EdexLook.Hybrid

    val look: Flow<EdexLook> = callbackFlow {
        trySend(current())
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_LOOK) trySend(current())
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }.distinctUntilChanged()

    /** True when settings owned by the look were changed after it was applied ("<look> (custom)"). */
    val customized: Flow<Boolean> = combine(look, dataStore.data) { l, d -> l.applyTo(d) != d }
        .distinctUntilChanged()

    val chrome: Flow<EdexChrome> = look.map { it.chrome }.distinctUntilChanged()

    private val _iconBackgroundOpacity = kotlinx.coroutines.flow.MutableStateFlow(
        prefs.getFloat(KEY_ICON_BG, 1f)
    )

    /** Opacity of the shape behind app icons (dock, grid, search): 1 = shape, 0 = icon only. */
    val iconBackgroundOpacity: kotlinx.coroutines.flow.StateFlow<Float> = _iconBackgroundOpacity

    fun setIconBackgroundOpacity(value: Float) {
        val v = value.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_ICON_BG, v).apply()
        _iconBackgroundOpacity.value = v
    }

    fun setLook(look: EdexLook) {
        prefs.edit().putString(KEY_LOOK, look.name).apply()
        dataStore.update { look.applyTo(it) }
    }

    /** Re-applies the current look, discarding custom changes. Returns an undo that restores them. */
    suspend fun reset(): () -> Unit {
        val before = dataStore.data.first()
        setLook(current())
        return { dataStore.update { before } }
    }

    private val _statusWidget = kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean(KEY_STATUS_WIDGET, true))

    /** The Aetheris status card on the home screen (shown only while paired). */
    val aetherisStatusWidget: kotlinx.coroutines.flow.StateFlow<Boolean> = _statusWidget

    private val _statusWidgetPosition = kotlinx.coroutines.flow.MutableStateFlow(prefs.getInt(KEY_STATUS_WIDGET_POS, 2))

    /** Vertical position of the status card: 0 Top … 2 Middle (default) … 4 Bottom. */
    val aetherisStatusWidgetPosition: kotlinx.coroutines.flow.StateFlow<Int> = _statusWidgetPosition

    fun setAetherisStatusWidgetPosition(p: Int) {
        val v = p.coerceIn(0, 4)
        prefs.edit().putInt(KEY_STATUS_WIDGET_POS, v).apply()
        _statusWidgetPosition.value = v
    }

    /** Backup: every eDEX look setting as JSON (the launcher's backup includes it, §edex_look.json). */
    fun exportJson(): String = kotlinx.serialization.json.JsonObject(prefs.all.mapNotNull { (k, v) ->
        when (v) {
            is Boolean -> k to kotlinx.serialization.json.JsonPrimitive(v)
            is Int -> k to kotlinx.serialization.json.JsonPrimitive(v)
            is Long -> k to kotlinx.serialization.json.JsonPrimitive(v)
            is Float -> k to kotlinx.serialization.json.JsonPrimitive(v)
            is String -> k to kotlinx.serialization.json.JsonPrimitive(v)
            else -> null
        }
    }.toMap() + ("_types" to kotlinx.serialization.json.JsonObject(prefs.all.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value?.javaClass?.simpleName ?: "") }))).toString()

    fun importJson(text: String) {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject ?: return
        val types = o["_types"] as? kotlinx.serialization.json.JsonObject
        val e = prefs.edit().clear()
        for ((k, v) in o) {
            if (k == "_types" || v !is kotlinx.serialization.json.JsonPrimitive) continue
            when ((types?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                "Boolean" -> e.putBoolean(k, v.content.toBoolean())
                "Integer" -> e.putInt(k, v.content.toInt())
                "Long" -> e.putLong(k, v.content.toLong())
                "Float" -> e.putFloat(k, v.content.toFloat())
                else -> e.putString(k, v.content)
            }
        }
        e.commit()
        _statusWidget.value = prefs.getBoolean(KEY_STATUS_WIDGET, true)
        _statusWidgetPosition.value = prefs.getInt(KEY_STATUS_WIDGET_POS, 2)
        _iconBackgroundOpacity.value = prefs.getFloat(KEY_ICON_BG, 1f)
    }

    fun setAetherisStatusWidget(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STATUS_WIDGET, enabled).apply()
        _statusWidget.value = enabled
    }

    /** On a fresh install apply the default look (Hybrid) once. */
    fun ensureInitialized() {
        if (prefs.getBoolean(KEY_INIT, false)) return
        prefs.edit().putBoolean(KEY_INIT, true).apply()
        setLook(current())
    }

    private companion object {
        const val KEY_LOOK = "look"
        const val KEY_INIT = "initialized"
        const val KEY_ICON_BG = "icon_bg_opacity"
        const val KEY_STATUS_WIDGET = "aetheris_status_widget"
        const val KEY_STATUS_WIDGET_POS = "aetheris_status_widget_position"
    }
}

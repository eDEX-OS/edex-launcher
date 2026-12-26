// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.themes.colors

import java.util.UUID

/** An eDEX-DE colour theme mapped onto Material roles. Always dark; light mode uses the same scheme. */
internal data class EdexPalette(
    val index: Long,
    val key: String,
    /** Display name from the theme file's header ("Amber", "eDEX Blue"). */
    val title: String,
    val background: Long,
    val panel: Long,
    val text: Long,
    val textDim: Long,
    val accent: Long,
    val error: Long,
) {
    val id: UUID get() = UUID(1L, index)

    /** Shown in the colour scheme list next to Kvaesitso's own: "eDEX Blue", "eDEX · Amber". */
    val displayName: String get() = if (title.startsWith("eDEX")) title else "eDEX · $title"
}

private fun mix(a: Long, b: Long, t: Float): StaticColor {
    fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
    return StaticColor((0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
}

private fun sc(v: Long) = StaticColor(v.toInt())

private fun luminance(c: Long): Float {
    val r = ((c shr 16) and 0xFF) / 255f
    val g = ((c shr 8) and 0xFF) / 255f
    val b = (c and 0xFF) / 255f
    return 0.2126f * r + 0.7152f * g + 0.0722f * b
}

internal fun EdexPalette.toScheme(): ColorScheme {
    val onAccent = sc(if (luminance(accent) > 0.45f) 0xFF000000 else 0xFFFFFFFF)
    val onError = sc(if (luminance(error) > 0.45f) 0xFF000000 else 0xFFFFFFFF)
    val accentContainer = mix(background, accent, 0.22f)
    val errorContainer = mix(background, error, 0.22f)
    return ColorScheme(
        primary = sc(accent), onPrimary = onAccent,
        primaryContainer = accentContainer, onPrimaryContainer = sc(text),
        inversePrimary = sc(accent),
        secondary = mix(accent, text, 0.35f), onSecondary = onAccent,
        secondaryContainer = mix(panel, accent, 0.14f), onSecondaryContainer = sc(text),
        tertiary = mix(accent, textDim, 0.5f), onTertiary = onAccent,
        tertiaryContainer = mix(panel, textDim, 0.2f), onTertiaryContainer = sc(text),
        error = sc(error), onError = onError, errorContainer = errorContainer, onErrorContainer = sc(text),
        background = sc(background), onBackground = sc(text),
        surface = sc(background), onSurface = sc(text),
        // Must differ from surfaceContainer (= panel): Material's contentColorFor() matches surfaceVariant
        // first, so equal values gave every Scaffold on surfaceContainer (all settings screens) the dim
        // onSurfaceVariant as its text colour.
        surfaceVariant = mix(panel, text, 0.03f), onSurfaceVariant = sc(textDim),
        inverseSurface = sc(text), inverseOnSurface = sc(background),
        outline = mix(textDim, accent, 0.4f), outlineVariant = mix(panel, accent, 0.25f),
        surfaceTint = sc(accent), scrim = StaticColor(0xFF000000.toInt()),
        surfaceDim = sc(background),
        surfaceBright = mix(panel, text, 0.12f),
        surfaceContainerLowest = mix(background, 0xFF000000, 0.4f),
        surfaceContainerLow = mix(background, panel, 0.6f),
        surfaceContainer = sc(panel),
        surfaceContainerHigh = mix(panel, text, 0.06f),
        surfaceContainerHighest = mix(panel, text, 0.12f),
    )
}

internal fun EdexPalette.toColors(): Colors {
    val scheme = toScheme()
    return Colors(
        id = id,
        builtIn = true,
        name = displayName,
        corePalette = EmptyCorePalette,
        lightColorScheme = scheme,
        darkColorScheme = scheme,
    )
}

internal val EdexColors: List<Colors> by lazy { EdexPaletteData.map { it.toColors() } }
internal fun edexColorsById(id: UUID): Colors? = EdexColors.firstOrNull { it.id == id }

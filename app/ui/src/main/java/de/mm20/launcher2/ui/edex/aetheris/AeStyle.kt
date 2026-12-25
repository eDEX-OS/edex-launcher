// SPDX-License-Identifier: AGPL-3.0-or-later
// Visual tokens mirrored from the Aetheris Android app (aetheris-app ui/theme/Theme.kt) so the launcher's
// Aetheris surfaces look like the app: dark ink, bone text, one blue accent, IBM Plex Sans/Mono.
package de.mm20.launcher2.ui.edex.aetheris

import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.R

object Ae {
    val ink = Color(0xFF070907)
    val ink2 = Color(0xFF0D100D)
    val ink3 = Color(0xFF151914)
    val bone = Color(0xFFE2DAC2)
    val paper = Color(0xFFB2AC94)
    val label = Color(0xFF8C8972)
    val line = Color(0xFF262A22)
    val lineStrong = Color(0xFF5F6357)
    val accent = Color(0xFF4AA8F5)
    val accentBright = Color(0xFF8DCBFA)
    val danger = Color(0xFFE5705C)

    val sans = FontFamily(
        Font(R.font.edex_plex_sans_regular, FontWeight.Normal),
        Font(R.font.edex_plex_sans_bold, FontWeight.Bold),
    )
    val mono = FontFamily(
        Font(R.font.edex_plex_mono_regular, FontWeight.Normal),
        Font(R.font.edex_plex_mono_bold, FontWeight.Bold),
    )

    val body = TextStyle(fontFamily = sans, fontSize = 16.sp, lineHeight = 25.sp, color = bone)
    val small = TextStyle(fontFamily = sans, fontSize = 14.sp, lineHeight = 20.sp, color = paper)
    val label12 = TextStyle(fontFamily = mono, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.08.em, color = label)
    val labelBold = label12.copy(fontWeight = FontWeight.Bold)
    val monoSmall = TextStyle(fontFamily = mono, fontSize = 12.sp, lineHeight = 17.sp, color = label)
    val control = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.02.em)
    /** The owner's prompt text and the prompt box: Plex Mono 14 sp. */
    val promptText = TextStyle(fontFamily = mono, fontSize = 14.sp, lineHeight = 21.sp, color = bone)
    /** The assistant's prose: Plex Sans 15 sp, line height 1.6. */
    val reply = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 24.sp, color = bone)
    val title = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 24.sp, color = bone)
}

/** MaterialTheme wrapper so shared components (markdown, fields) render in the Aetheris look. */
@Composable
fun AeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ae.accent, onPrimary = Ae.ink, secondary = Ae.accentBright,
            background = Ae.ink, onBackground = Ae.bone, surface = Ae.ink, onSurface = Ae.bone,
            surfaceVariant = Ae.ink2, onSurfaceVariant = Ae.paper, surfaceContainer = Ae.ink2,
            surfaceContainerHigh = Ae.ink3, surfaceContainerLow = Ae.ink2, outline = Ae.lineStrong,
            outlineVariant = Ae.line, error = Ae.danger, primaryContainer = Ae.ink3, onPrimaryContainer = Ae.bone,
            secondaryContainer = Ae.ink3, onSecondaryContainer = Ae.bone, tertiary = Ae.accentBright,
        ),
        typography = Typography(
            bodyLarge = Ae.reply, bodyMedium = Ae.reply, bodySmall = Ae.small,
            titleLarge = Ae.title, titleMedium = Ae.title.copy(fontSize = 16.sp),
            labelLarge = Ae.control, labelMedium = Ae.label12, labelSmall = Ae.monoSmall,
            headlineSmall = Ae.title, headlineMedium = Ae.title.copy(fontSize = 24.sp),
        ),
        content = content,
    )
}

private val SPINNER = listOf("·", "✢", "✳", "✶", "✻", "✽", "✻", "✶", "✳", "✢")
private val WORDS = listOf(
    "Combobulating", "Pondering", "Noodling", "Percolating", "Ruminating", "Cogitating",
    "Mulling", "Tinkering", "Synthesizing", "Marinating", "Brewing", "Untangling",
)

/**
 * The running-turn line: a cycling glyph in [glyphColor], a word that changes every 8 s in [wordColor],
 * then "(N s)" in [metaColor]. Mirrors the Aetheris transcript's live line.
 */
@Composable
fun AeLiveLine(
    startedAt: Long,
    glyphColor: Color = Ae.accent,
    wordColor: Color = Ae.accentBright,
    metaColor: Color = Ae.label,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
) {
    val nowState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(125); nowState.longValue = System.currentTimeMillis() }
    }
    val now = nowState.longValue
    val elapsed = ((now - startedAt) / 1000).coerceAtLeast(0)
    val glyph = SPINNER[((now / 125) % SPINNER.size).toInt()]
    val word = WORDS[((now - startedAt).coerceAtLeast(0) / 8000 % WORDS.size).toInt()]
    androidx.compose.material3.Text(
        androidx.compose.ui.text.buildAnnotatedString {
            withStyle(androidx.compose.ui.text.SpanStyle(color = glyphColor)) { append("$glyph ") }
            withStyle(androidx.compose.ui.text.SpanStyle(color = wordColor)) { append("$word…") }
            withStyle(androidx.compose.ui.text.SpanStyle(color = metaColor)) { append(" (${elapsed} s)") }
        },
        style = TextStyle(fontFamily = Ae.mono, fontSize = 13.sp, lineHeight = 20.sp),
        // Screen readers get a plain sentence, not the spinner glyph and the whimsical word.
        modifier = modifier.clearAndSetSemantics { contentDescription = "Aetheris is working, $elapsed seconds" },
    )
}


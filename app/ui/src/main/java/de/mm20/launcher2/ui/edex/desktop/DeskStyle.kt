// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop visual tokens: the eDEX house style (edex/themes/edex.toml): near-black, grey text, one accent.
package de.mm20.launcher2.ui.edex.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.R

object DeskStyle {
    val bg = Color(0xFF070907)
    val panel = Color(0xFF0D100D)
    val title = Color(0xFF111511)
    val titleFocused = Color(0xFF0F1A1D)
    val line = Color(0xFF262A22)
    val text = Color(0xFFE3E8E6)
    val dim = Color(0xFF9AA4A0)
    val accent = Color(0xFF00D4FF)
    val accentFaint = Color(0x2200D4FF)
    val error = Color(0xFFFF5C5C)

    val mono = FontFamily(
        Font(R.font.edex_plex_mono_regular, FontWeight.Normal),
        Font(R.font.edex_plex_mono_bold, FontWeight.Bold),
    )
    val label = TextStyle(fontFamily = mono, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.08.em, color = dim)
    val body = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp, color = text)
    val term = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 17.sp, color = text)
    val clock = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.1.em, color = text)
}

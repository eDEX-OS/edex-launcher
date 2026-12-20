// SPDX-License-Identifier: AGPL-3.0-or-later
// Places the Aetheris status card inside the clock widget's area at the user's chosen height, always in
// the free space between the clock (with its date) and the dock below; never over either.
package de.mm20.launcher2.ui.edex.aetheris

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import org.koin.compose.koinInject

object StatusCardSlot {
    /** Fractions for Top, Upper middle, Middle, Lower middle, Bottom. */
    private val FRACTIONS = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)

    /**
     * [clockAlignment]: 0 = clock at the top of the area, 1 = centred, 2 = at the bottom.
     * The free region is below the clock (top/centre) or above it (bottom); the card keeps a 16 dp gap
     * from the clock and the area's edges (the dock sits right below the area, the search bar above it).
     */
    @Composable
    fun BoxScope.Slot(clockAlignment: Int, clockHeightPx: Int) {
        val settings: EdexLookSettings = koinInject()
        val position by settings.aetherisStatusWidgetPosition.collectAsState()
        val gap = with(LocalDensity.current) { 16.dp.roundToPx() }
        val cardHeight = remember { mutableIntStateOf(0) }
        BoxWithConstraints(Modifier.matchParentSize()) {
            val h = constraints.maxHeight
            val (start, end) = when (clockAlignment) {
                0 -> clockHeightPx + gap to h - gap
                1 -> (h + clockHeightPx) / 2 + gap to h - gap
                else -> gap to h - clockHeightPx - gap
            }
            val room = end - start - cardHeight.intValue
            if (room < 0 && cardHeight.intValue > 0) return@BoxWithConstraints // not enough space: don't overlap
            val y = start + (room.coerceAtLeast(0) * FRACTIONS[position.coerceIn(0, 4)]).toInt()
            AetherisStatusCard(
                Modifier.align(Alignment.TopCenter)
                    .offset { IntOffset(0, y) }
                    .onSizeChanged { cardHeight.intValue = it.height }
            )
        }
    }
}

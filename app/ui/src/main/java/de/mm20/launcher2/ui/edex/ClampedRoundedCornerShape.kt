// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: theme rounded-corner shape whose interpolation never yields a negative corner.
package de.mm20.launcher2.ui.edex

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Draws exactly like [RoundedCornerShape], but [lerp] clamps every corner at 0.
 *
 * Material 3 morphs button, toggle, chip, list and menu shapes with a spring
 * (`material3.internal.rememberAnimatedShape`). A spring overshoots, so a morph into a theme shape
 * with 0 px corners (the "Rectangular" shapes, used by eDEX looks) briefly asks for a negative
 * corner and `CornerBasedShape.createOutline` throws "Corner size in Px can't be negative"
 * (upstream #2025, #2066). `Interpolatable.lerp` falls back to the target's `lerp` when the start
 * shape can't interpolate to it, so using this class for the theme shapes covers morphs in either
 * direction.
 */
class ClampedRoundedCornerShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline = Outliner.createOutline(size, topStart, topEnd, bottomEnd, bottomStart, layoutDirection)

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): ClampedRoundedCornerShape = ClampedRoundedCornerShape(topStart, topEnd, bottomEnd, bottomStart)

    override fun lerp(other: Any?, t: Float): Any? {
        val stop: CornerBasedShape = when (other) {
            null, RectangleShape -> Outliner
            is ClampedRoundedCornerShape, is RoundedCornerShape -> other as CornerBasedShape
            else -> return null
        }
        return ClampedRoundedCornerShape(
            topStart = ClampedLerpCornerSize(topStart, stop.topStart, t),
            topEnd = ClampedLerpCornerSize(topEnd, stop.topEnd, t),
            bottomEnd = ClampedLerpCornerSize(bottomEnd, stop.bottomEnd, t),
            bottomStart = ClampedLerpCornerSize(bottomStart, stop.bottomStart, t),
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClampedRoundedCornerShape) return false
        return topStart == other.topStart && topEnd == other.topEnd &&
                bottomEnd == other.bottomEnd && bottomStart == other.bottomStart
    }

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        return result
    }

    override fun toString(): String =
        "ClampedRoundedCornerShape(topStart = $topStart, topEnd = $topEnd, bottomEnd = $bottomEnd, bottomStart = $bottomStart)"

    private companion object {
        /** Its corner sizes are unused by the px overload of createOutline; it also stands in for a rectangle. */
        val Outliner = RoundedCornerShape(0.dp)
    }
}

private class ClampedLerpCornerSize(
    private val start: CornerSize,
    private val stop: CornerSize,
    private val fraction: Float,
) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float {
        val a = start.toPx(shapeSize, density)
        val b = stop.toPx(shapeSize, density)
        return (a + (b - a) * fraction).coerceAtLeast(0f)
    }
}

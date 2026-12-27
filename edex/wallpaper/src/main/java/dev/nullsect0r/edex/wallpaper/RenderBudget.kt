// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decides which display vsyncs get a frame. Animated scenes are capped at [intervalNanos] (30 fps) by
 * skipping vsyncs on 60/90/120/144 Hz displays; a parallax move may draw sooner, but no more often than
 * [urgentIntervalNanos]. [toleranceNanos] absorbs vsync timestamp jitter (two 60 Hz vsyncs are ~33.3 ms,
 * sometimes a little less). Pure logic, no Android types.
 */
class FramePacer(
    private val intervalNanos: Long = 1_000_000_000L / 30,
    private val urgentIntervalNanos: Long = 1_000_000_000L / 60,
    private val toleranceNanos: Long = 4_000_000L,
) {
    private var last = Long.MIN_VALUE

    /** Returns true if the vsync at [frameTimeNanos] should be drawn (and records it as drawn). */
    fun shouldDraw(frameTimeNanos: Long, urgent: Boolean = false): Boolean {
        if (last != Long.MIN_VALUE) {
            val since = frameTimeNanos - last
            val need = if (urgent) urgentIntervalNanos else intervalNanos
            // A negative gap means the clock went backwards (reset): draw and start over.
            if (since in 0 until need - toleranceNanos) return false
        }
        // Anchor to this vsync, not last + interval: after a stall we never burst to catch up.
        last = frameTimeNanos
        return true
    }

    /** Forget the last frame (loop stopped): the next vsync draws immediately. */
    fun reset() { last = Long.MIN_VALUE }
}

/** Decode-size math: images are decoded no larger than the surface needs, with a hard pixel cap. */
object DecodeSize {
    /** ARGB_8888: 4 bytes per pixel, so 8 MP is ~32 MB of heap per image. */
    const val MAX_PIXELS = 8_000_000L

    /** Longest side the renderer wants: the surface plus parallax headroom, at least a 1080p-class screen. */
    fun wantedSide(surfaceW: Int, surfaceH: Int): Int = (max(max(surfaceW, surfaceH), 1080) * 1.3f).roundToInt()

    /**
     * Target size for a [srcW]×[srcH] image: scaled down (never up) so the longest side is at most [maxSide]
     * and the area at most [maxPixels]; aspect ratio kept, each side at least 1.
     */
    fun target(srcW: Int, srcH: Int, maxSide: Int, maxPixels: Long = MAX_PIXELS): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return 1 to 1
        var s = minOf(1.0, maxSide.toDouble() / max(srcW, srcH))
        val area = srcW.toDouble() * srcH * s * s
        if (area > maxPixels) s *= Math.sqrt(maxPixels / area)
        return max(1, (srcW * s).toInt()) to max(1, (srcH * s).toInt())
    }

    /** Longest side of the copy whose colours are reported to the launcher (light or dark text). */
    const val TONE_SIDE = 128

    /** Size of that copy for a [srcW]×[srcH] image: aspect kept, never upscaled. */
    fun toneSample(srcW: Int, srcH: Int): Pair<Int, Int> = target(srcW, srcH, TONE_SIDE)

    /**
     * BitmapFactory inSampleSize (power of two) for a [srcW]×[srcH] image: the largest that still decodes at
     * least [wantSide] on the long side (no visible loss), then raised until the result fits the hard caps
     * [maxSide] (GL texture limit) and [maxPixels]. BitmapFactory can only subsample by powers of two.
     */
    fun sampleSize(srcW: Int, srcH: Int, wantSide: Int, maxSide: Int = Int.MAX_VALUE, maxPixels: Long = MAX_PIXELS): Int {
        if (srcW <= 0 || srcH <= 0) return 1
        val long = max(srcW, srcH)
        var n = 1
        while (long / (n * 2) >= wantSide) n *= 2
        while (long / n > maxSide || (srcW.toLong() / n) * (srcH.toLong() / n) > maxPixels) n *= 2
        return n
    }
}

/** Off-screen resolution for the procedural scenes (soft gradients and glows; upscaling is not visible). */
object RenderScale {
    /** Below this short side the scene renders at full resolution. */
    private const val MIN_SHORT_SIDE = 480

    fun of(scene: Scene): Float = when (scene) {
        Scene.Grid, Scene.Rain -> 0.6f
        // Thin perspective lines (Horizon), small stars and the 2 px noise (Stars) need more pixels.
        Scene.Horizon, Scene.Stars -> 0.75f
        else -> 1f
    }

    /** Buffer size for a [w]×[h] surface at [scale]; full size when the result would be too small or no gain. */
    fun size(w: Int, h: Int, scale: Float): Pair<Int, Int> {
        if (scale >= 1f || minOf(w, h) * scale < MIN_SHORT_SIDE) return w to h
        return max(1, (w * scale).roundToInt()) to max(1, (h * scale).roundToInt())
    }
}

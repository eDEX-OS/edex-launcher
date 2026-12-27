// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderBudgetTest {
    /** Frames drawn in one second of vsyncs at [hz], optionally with ±[jitterNs] alternating jitter. */
    private fun fps(hz: Double, jitterNs: Long = 0, urgent: Boolean = false): Int {
        val p = FramePacer()
        val period = 1e9 / hz
        var drawn = 0
        for (i in 0 until hz.toInt()) {
            val t = 5_000_000_000L + (i * period).toLong() + if (i % 2 == 0) jitterNs else -jitterNs
            if (p.shouldDraw(t, urgent)) drawn++
        }
        return drawn
    }

    @Test fun capsAt30OnCommonRefreshRates() {
        assertEquals(30, fps(60.0))
        assertEquals(30, fps(90.0))
        assertEquals(30, fps(120.0))
        // 144 Hz: every 5th vsync (28.8 fps), never above the cap.
        assertTrue(fps(144.0) in 28..30)
    }

    @Test fun jitterDoesNotHalveTheRate() {
        assertEquals(30, fps(60.0, jitterNs = 1_500_000))
    }

    @Test fun lowRefreshDrawsEveryVsync() {
        assertEquals(30, fps(30.0))
        assertEquals(24, fps(24.0))
    }

    @Test fun urgentFramesCapAt60() {
        assertEquals(60, fps(60.0, urgent = true))
        assertEquals(60, fps(120.0, urgent = true))
    }

    @Test fun firstFrameAndResetDrawImmediately() {
        val p = FramePacer()
        assertTrue(p.shouldDraw(1_000L))
        assertEquals(false, p.shouldDraw(2_000L))
        p.reset()
        assertTrue(p.shouldDraw(3_000L))
    }

    @Test fun stallDoesNotBurst() {
        val p = FramePacer()
        assertTrue(p.shouldDraw(0L))
        assertTrue(p.shouldDraw(500_000_000L))
        assertEquals(false, p.shouldDraw(516_666_667L))
    }

    @Test fun clockGoingBackwardsDraws() {
        val p = FramePacer()
        assertTrue(p.shouldDraw(10_000_000_000L))
        assertTrue(p.shouldDraw(1_000L))
    }

    @Test fun targetNeverUpscales() {
        assertEquals(800 to 600, DecodeSize.target(800, 600, 2000))
    }

    @Test fun targetFitsSurface() {
        assertEquals(1404 to 1053, DecodeSize.target(4000, 3000, 1404))
    }

    @Test fun targetHonoursPixelCap() {
        val (w, h) = DecodeSize.target(20000, 20000, 20000)
        assertTrue(w.toLong() * h <= DecodeSize.MAX_PIXELS)
        assertEquals(w, h)
    }

    @Test fun targetDegenerate() {
        assertEquals(1 to 1, DecodeSize.target(0, 100, 1000))
        assertEquals(1000 to 1, DecodeSize.target(100_000, 10, 1000))
    }

    @Test fun wantedSide() {
        assertEquals(3120, DecodeSize.wantedSide(1080, 2400))
        assertEquals(1404, DecodeSize.wantedSide(1, 1))
    }

    @Test fun sampleSizeKeepsAtLeastWanted() {
        assertEquals(1, DecodeSize.sampleSize(3000, 2000, 3120))
        assertEquals(2, DecodeSize.sampleSize(8000, 3000, 3120))
        assertEquals(4, DecodeSize.sampleSize(16000, 6000, 3120))
        // 16000x9000 at /4 is 9 MP: the pixel cap forces /8.
        assertEquals(8, DecodeSize.sampleSize(16000, 9000, 3120))
    }

    @Test fun sampleSizeEnforcesHardCaps() {
        // 12000x12000 at /2 is 36 MP: must go to /4 (9 MP) then /8 (2.25 MP) for the 8 MP cap.
        val n = DecodeSize.sampleSize(12000, 12000, 1404)
        assertTrue((12000L / n) * (12000L / n) <= DecodeSize.MAX_PIXELS)
        assertEquals(8, n)
        assertEquals(4, DecodeSize.sampleSize(8192, 1024, 8192, maxSide = 2048))
    }

    @Test fun renderScale() {
        assertEquals(648 to 1440, RenderScale.size(1080, 2400, 0.6f))
        assertEquals(720 to 1280, RenderScale.size(720, 1280, 0.6f))
        assertEquals(1080 to 2400, RenderScale.size(1080, 2400, 1f))
        assertEquals(1f, RenderScale.of(Scene.Picture))
    }

    @Test
    fun toneSampleIsSmallAndKeepsAspect() {
        assertEquals(128 to 96, DecodeSize.toneSample(4000, 3000))
        assertEquals(72 to 128, DecodeSize.toneSample(1080, 1920))
        assertEquals(100 to 50, DecodeSize.toneSample(100, 50))
    }
}

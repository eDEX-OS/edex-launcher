// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.content.SharedPreferences
import android.database.ContentObserver
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.GLES11Ext
import android.view.Surface
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Procedural eDEX live wallpaper. Renders on its own GL thread: procedural scenes at ~30 fps while
 * visible, still scenes (picture, depth pack) only when something changes, video per decoded frame.
 * The launcher passes page-scroll parallax through the standard wallpaper offsets.
 * With the system "Remove animations" setting on (animator duration scale 0), or a look without
 * animation (Minimal), it draws a single static frame, keeps video paused and ignores parallax.
 */
class EdexWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = EdexEngine()

    private inner class EdexEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val thread = HandlerThread("edex-wallpaper").apply { start() }
        private val gl = Handler(thread.looper)
        private var egl: EglCore? = null
        private var surface: EGLSurface? = null
        private var program: Program? = null
        private var texture = 0
        private var videoTex = 0
        private var depthTex = 0
        private var focus = 0.5f
        private var maxd = 0.6f
        private var videoSt: SurfaceTexture? = null
        private var videoSurface: Surface? = null
        private var player: MediaPlayer? = null
        private val stMatrix = FloatArray(16)
        private var texW = 1f
        private var texH = 1f
        private var width = 1
        private var height = 1
        /** System visibility (main thread writes, GL thread reads). Independent of the surface. */
        @Volatile private var visible = false
        /** GL thread only: an EGL surface exists and is current. */
        private var surfaceReady = false
        @Volatile private var parallax = 0f
        @Volatile private var parallaxY = 0f
        private var dirty = true
        /** Scene of the current program: only procedural scenes need a frame loop. */
        private var scene = Scene.Grid
        /** Shader setup failed: draw a plain colour instead of retrying every frame. */
        private var broken = false
        @Volatile private var reduced = false
        private var frozenTime = 0f
        private var renderPending = false
        /** GL thread: the frame loop is scheduled (it already picks up every change). */
        private var looping = false
        private val start = SystemClock.elapsedRealtime()
        private val prefs = EdexWallpaperPrefs.prefs(this@EdexWallpaperService)

        /** Procedural scenes animate; Picture/Pack change only with parallax and Video with its own frames. */
        private val animating get() = !reduced && !broken && scene in PROCEDURAL

        private val frame = object : Runnable {
            override fun run() {
                looping = false
                if (!visible || !surfaceReady) return
                val t0 = SystemClock.uptimeMillis()
                draw()
                if (animating) { looping = true; gl.postAtTime(this, t0 + FRAME_MS) }
            }
        }

        private val renderOnce = Runnable {
            renderPending = false
            if (surfaceReady && !looping) draw()
        }

        /** GL thread: (re)starts the frame loop; for still scenes it draws a single frame and stops. */
        private fun resume() {
            gl.removeCallbacks(frame); looping = false
            if (visible && surfaceReady) gl.post(frame)
        }

        /** GL thread: after a change, redraw (and restart the loop if visible). */
        private fun refresh() {
            if (!surfaceReady) return
            if (visible) resume() else draw()
        }

        /** Any thread: draw one frame soon (coalesced). No-op while the loop is running. */
        private fun requestRender() {
            gl.post {
                if (!renderPending) { renderPending = true; gl.post(renderOnce) }
            }
        }

        private val motionObserver = object : ContentObserver(gl) {
            override fun onChange(selfChange: Boolean) = applyMotionSetting()
        }

        /** System "Remove animations", or a look without animation (Minimal). */
        private fun motionReduced(): Boolean =
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                prefs.getBoolean(EdexWallpaperPrefs.KEY_STILL, false)

        /** Runs on the GL thread. Freezes or resumes the render loop and video. */
        private fun applyMotionSetting() {
            val r = motionReduced()
            if (r == reduced) return
            if (r) frozenTime = elapsed()
            reduced = r
            player?.let { runCatching { if (visible && !r) it.start() else it.pause() } }
            refresh()
        }

        private fun elapsed() = (SystemClock.elapsedRealtime() - start) / 1000f % 3600f

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)
            prefs.registerOnSharedPreferenceChangeListener(this)
            reduced = motionReduced()
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver,
            )
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            gl.post {
                try {
                    val core = egl ?: EglCore().also { egl = it }
                    val s = core.createWindowSurface(holder.surface)
                    if (s == EGL14.EGL_NO_SURFACE) { Log.w(TAG, "eglCreateWindowSurface failed"); return@post }
                    if (!core.makeCurrent(s)) {
                        Log.w(TAG, "eglMakeCurrent failed"); core.releaseSurface(s); return@post
                    }
                    surface = s
                    surfaceReady = true
                    dirty = true
                } catch (t: Throwable) {
                    // EGL/GLES3 unavailable: leave the surface empty rather than crash the launcher process.
                    Log.e(TAG, "egl", t)
                }
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            // The surface may be recreated while we stay visible: restart the loop, not just one frame.
            gl.post { width = w; height = h; refresh() }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            // Release synchronously: once this returns the surface is gone, and the GL thread must not draw into it.
            val done = CountDownLatch(1)
            gl.post {
                gl.removeCallbacks(frame); looping = false
                surfaceReady = false
                runCatching { releaseGl() }
                surface?.let { s -> runCatching { egl?.releaseSurface(s) } }
                surface = null
                done.countDown()
            }
            if (!done.await(SURFACE_RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) Log.w(TAG, "surface release timed out")
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            gl.post {
                player?.let { runCatching { if (v && !reduced) it.start() else it.pause() } }
                resume()
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPx: Int, yPx: Int) {
            val x = xOffset - 0.5f
            val y = yOffset - 0.5f
            if (x == parallax && y == parallaxY) return
            parallax = x
            parallaxY = y
            // Still scenes (picture, depth pack, paused video) redraw only when the parallax moves.
            if (!reduced) requestRender()
        }

        override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
            when (key) {
                EdexWallpaperPrefs.KEY_STILL -> gl.post { applyMotionSetting() }
                // Colours are read every frame: no rebuild (no re-decode, no video restart) for a theme change.
                EdexWallpaperPrefs.KEY_BG, EdexWallpaperPrefs.KEY_ACCENT -> requestRender()
                else -> gl.post { dirty = true; refresh() }
            }
        }

        override fun onDestroy() {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            contentResolver.unregisterContentObserver(motionObserver)
            visible = false
            gl.post {
                gl.removeCallbacks(frame)
                surfaceReady = false
                runCatching {
                    releaseGl()
                    surface?.let { egl?.releaseSurface(it) }
                    egl?.release()
                }
                surface = null; egl = null
                thread.quitSafely()
            }
            super.onDestroy()
        }

        private fun releaseGl() {
            program?.release(); program = null
            deleteTexture(texture); texture = 0
            player?.release(); player = null
            videoSurface?.release(); videoSurface = null
            videoSt?.release(); videoSt = null
            deleteTexture(videoTex); videoTex = 0
            deleteTexture(depthTex); depthTex = 0
        }

        private fun rebuild() {
            releaseGl()
            dirty = false
            broken = false
            var scene = EdexWallpaperPrefs.scene(this@EdexWallpaperService)
            if (scene == Scene.Picture) {
                val bmp = loadPicture()
                if (bmp == null) scene = Scene.Grid else {
                    texture = uploadBitmap(bmp); texW = bmp.width.toFloat(); texH = bmp.height.toFloat()
                    bmp.recycle()
                }
            }
            if (scene == Scene.Video && !startVideo()) scene = Scene.Grid
            if (scene == Scene.Pack && !loadPack()) scene = Scene.Grid
            program = try {
                Program(Scenes.VS, Scenes.fragment(scene))
            } catch (e: Exception) {
                Log.e(TAG, "shader", e)
                scene = Scene.Stars
                Program(Scenes.VS, Scenes.fragment(Scene.Stars))
            }
            this.scene = scene
        }

        /** Looping, muted video decoded by MediaPlayer into an external texture. Plays only while visible. */
        private fun startVideo(): Boolean {
            val uri = EdexWallpaperPrefs.video(this@EdexWallpaperService) ?: return false
            return try {
                videoTex = newTexture(GLES20.GL_LINEAR, GLES20.GL_CLAMP_TO_EDGE, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                val st = SurfaceTexture(videoTex).also { videoSt = it }
                // Draw when the decoder delivers a frame (also the first frame of a paused player) — no fixed loop.
                st.setOnFrameAvailableListener({ requestRender() }, gl)
                val surf = Surface(st).also { videoSurface = it }
                player = MediaPlayer().apply {
                    setDataSource(this@EdexWallpaperService, uri)
                    setSurface(surf)
                    isLooping = true
                    setVolume(0f, 0f)
                    setOnVideoSizeChangedListener { _, w, h -> texW = w.toFloat(); texH = h.toFloat() }
                    prepare()
                    texW = videoWidth.toFloat().coerceAtLeast(1f); texH = videoHeight.toFloat().coerceAtLeast(1f)
                    if (visible && !reduced) start() else seekTo(0)
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "video", e)
                player?.release(); player = null
                videoSurface?.release(); videoSurface = null
                videoSt?.release(); videoSt = null
                deleteTexture(videoTex); videoTex = 0
                false
            }
        }

        private fun loadPack(): Boolean = try {
            val dir = EdexWallpaperPrefs.packDir(this@EdexWallpaperService)
            val m = org.json.JSONObject(java.io.File(dir, "manifest.json").readText())
            focus = m.optDouble("focus", 0.5).toFloat()
            maxd = m.optDouble("maxd", 0.6).toFloat()
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
            val flat = android.graphics.BitmapFactory.decodeFile(java.io.File(dir, "flat.jpg").path, opts)!!
            val depth = android.graphics.BitmapFactory.decodeFile(java.io.File(dir, "depth.png").path)!!
            texture = uploadBitmap(flat); texW = flat.width.toFloat(); texH = flat.height.toFloat(); flat.recycle()
            depthTex = uploadBitmap(depth); depth.recycle()
            true
        } catch (e: Exception) {
            Log.w(TAG, "pack", e); false
        }

        private fun loadPicture(): Bitmap? {
            val uri = EdexWallpaperPrefs.picture(this@EdexWallpaperService) ?: return null
            if (Build.VERSION.SDK_INT < 28) return null
            return try {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxSide = maxOf(width, height, 1080) * 1.3f
                    val s = minOf(1f, maxSide / maxOf(info.size.width, info.size.height))
                    d.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                }
            } catch (e: Exception) {
                Log.w(TAG, "picture", e); null
            }
        }

        /**
         * GL thread. Never throws: the wallpaper runs in the launcher's process, so an uncaught error here
         * (lost context, out of memory decoding a picture, shader failure) would take the launcher down.
         */
        private fun draw() {
            val s = surface ?: return
            val core = egl ?: return
            try {
                if (dirty) rebuild()
                if (!broken) render(s, core) else clear(s, core)
            } catch (t: Throwable) {
                Log.e(TAG, "render", t)
                broken = true
                runCatching { releaseGl() }
                runCatching { clear(s, core) }
            }
        }

        /** Fallback: the theme background colour. */
        private fun clear(s: EGLSurface, core: EglCore) {
            val bg = prefs.getInt(EdexWallpaperPrefs.KEY_BG, 0xFF070907.toInt())
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(r(bg), g(bg), b(bg), 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            core.swap(s)
        }

        private fun render(s: EGLSurface, core: EglCore) {
            val p = program ?: return clear(s, core)
            GLES20.glViewport(0, 0, width, height)
            p.use()
            p.f2("uRes", width.toFloat(), height.toFloat())
            p.f("uTime", if (reduced) frozenTime else elapsed())
            p.f("uPar", if (reduced) 0f else parallax)
            p.f("uParY", if (reduced) 0f else parallaxY)
            val bg = prefs.getInt(EdexWallpaperPrefs.KEY_BG, 0xFF070907.toInt())
            val ac = prefs.getInt(EdexWallpaperPrefs.KEY_ACCENT, 0xFF00D4FF.toInt())
            p.f3("uBg", r(bg), g(bg), b(bg))
            p.f3("uAccent", r(ac), g(ac), b(ac))
            videoSt?.let { st ->
                runCatching { st.updateTexImage() }
                st.getTransformMatrix(stMatrix)
                p.tex("uTex", 0, videoTex, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                p.f2("uTexSize", texW, texH)
                p.m4("uSt", stMatrix)
            }
            if (texture != 0) {
                p.tex("uTex", 0, texture)
                p.f2("uTexSize", texW, texH)
                if (depthTex != 0) {
                    p.tex("uDepth", 1, depthTex)
                    p.f("uFocus", focus)
                    p.f("uMaxd", maxd)
                }
            }
            Quad.draw()
            core.swap(s)
        }

        private fun r(c: Int) = ((c shr 16) and 0xFF) / 255f
        private fun g(c: Int) = ((c shr 8) and 0xFF) / 255f
        private fun b(c: Int) = (c and 0xFF) / 255f
    }

    private companion object {
        const val TAG = "EdexWallpaper"
        const val FRAME_MS = 33L
        const val SURFACE_RELEASE_TIMEOUT_MS = 2000L
        val PROCEDURAL = setOf(Scene.Grid, Scene.Rain, Scene.Horizon, Scene.Stars)
    }
}

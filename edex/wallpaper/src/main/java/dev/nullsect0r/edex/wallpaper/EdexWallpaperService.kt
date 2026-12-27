// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.PowerManager
import android.view.Choreographer
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import java.util.concurrent.Executor
import android.provider.Settings
import android.app.WallpaperColors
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
 * Procedural eDEX live wallpaper. Renders on its own GL thread, paced by that thread's Choreographer:
 * procedural scenes at up to 30 fps while visible (vsyncs skipped on faster displays; parallax moves up to
 * 60 fps), into a smaller off-screen buffer that is upscaled; still scenes (picture, depth pack) only when
 * something changes; video per decoded frame. The launcher passes page-scroll parallax through the
 * standard wallpaper offsets.
 * With the system "Remove animations" setting on (animator duration scale 0), or a look without
 * animation (Minimal), it draws a single static frame, keeps video paused and ignores parallax.
 * Battery saver, thermal status severe or worse, or the launcher's drawer/search covering the home screen
 * also freeze it on a still frame (parallax still redraws on demand). Hidden for a while, it frees its GL
 * resources and video decoder and rebuilds them when shown again.
 * Runs in the launcher's process: every image and video is size-capped so it cannot OOM the home screen.
 */
class EdexWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = EdexEngine()

    private inner class EdexEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val thread = HandlerThread("edex-wallpaper").apply { start() }
        private val gl = Handler(thread.looper)
        private val mainHandler = Handler(android.os.Looper.getMainLooper())
        private var egl: EglCore? = null
        private var surface: EGLSurface? = null
        private var program: Program? = null
        /** Off-screen buffer of a procedural scene and the program that upscales it to the window. */
        private var fbo: Fbo? = null
        private var blit: Program? = null
        /** GL thread: the off-screen buffer failed once; draw straight to the window. */
        private var noFbo = false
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
        /** Motion off: system "Remove animations" or a still look. Freezes time and ignores parallax. */
        @Volatile private var reduced = false
        /** GL thread: battery saver / thermal / launcher sheet over the home screen. Freezes time only. */
        private var throttled = false
        private var powerSave = false
        private var thermalSevere = false
        private val start = SystemClock.elapsedRealtime()
        /** Scene clock: stopped while frozen (or hidden) so animation resumes where it stopped, without a jump. */
        private var pausedAt = -1L
        private var pausedTotal = 0L
        private val prefs = EdexWallpaperPrefs.prefs(this@EdexWallpaperService)
        /**
         * What the launcher reads to pick light or dark text over the home screen (search bar, clock). Without
         * it Android reports nothing and the launcher assumes a dark wallpaper: white text on a light picture.
         */
        @Volatile private var colors: WallpaperColors? = null

        /** Procedural scenes animate; Picture/Pack change only with parallax and Video with its own frames. */
        private val animating get() = !reduced && !throttled && !broken && scene in PROCEDURAL

        /** GL thread: a single frame is wanted (change, parallax, video frame). */
        private var pendingOnce = false
        /** GL thread: a Choreographer callback is posted. */
        private var scheduled = false
        /** GL thread: resources were freed after being hidden a while; rebuild only when visible again. */
        private var idleReleased = false
        private val pacer = FramePacer()
        /** Created on first use from the GL thread: Choreographer is per looper thread. */
        private val choreographer by lazy { Choreographer.getInstance() }

        private val frame = Choreographer.FrameCallback { t -> onVsync(t) }

        /** GL thread, once per scheduled vsync. Animated scenes draw every vsync the pacer allows. */
        private fun onVsync(frameTimeNanos: Long) {
            scheduled = false
            if (!surfaceReady) return
            // Hidden after an idle release: don't rebuild (decode, start video) for nobody; resume() redraws.
            if (!visible && idleReleased) return
            val loop = visible && animating
            if (loop || pendingOnce) {
                if (pacer.shouldDraw(frameTimeNanos, urgent = pendingOnce)) {
                    pendingOnce = false
                    draw()
                } else {
                    schedule(); return
                }
            }
            if (visible && animating) schedule()
        }

        private fun schedule() {
            if (scheduled) return
            scheduled = true
            choreographer.postFrameCallback(frame)
        }

        private fun cancelFrames() {
            if (scheduled) choreographer.removeFrameCallback(frame)
            scheduled = false
            pendingOnce = false
        }

        /** GL thread: (re)starts the frame loop; for still scenes it draws a single frame and stops. */
        private fun resume() {
            cancelFrames()
            pacer.reset()
            if (surfaceReady && visible) { pendingOnce = true; schedule() }
        }

        /** GL thread: after a change, redraw (and restart the loop if visible). */
        private fun refresh() {
            if (!surfaceReady) return
            if (visible) resume() else { pendingOnce = true; schedule() }
        }

        /** Any thread: draw one frame at the next allowed vsync (coalesced with the running loop). */
        private fun requestRender() {
            gl.post { if (surfaceReady) { pendingOnce = true; schedule() } }
        }

        /** Hidden for [IDLE_RELEASE_MS]: free textures, programs, buffers and the video decoder. */
        private val releaseIdle = Runnable {
            if (visible || !surfaceReady) return@Runnable
            cancelFrames()
            runCatching { releaseGl() }
            dirty = true
            idleReleased = true
        }

        private val powerReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                powerSave = powerManager.isPowerSaveMode
                applyThrottle()
            }
        }

        private val powerManager get() = getSystemService(PowerManager::class.java)

        private val thermalListener: Any? = if (Build.VERSION.SDK_INT >= 29) {
            PowerManager.OnThermalStatusChangedListener { status ->
                thermalSevere = status >= PowerManager.THERMAL_STATUS_SEVERE
                applyThrottle()
            }
        } else null

        private val coverListener: (Boolean) -> Unit = { gl.post { applyThrottle() } }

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
            reduced = r
            syncClockAndPlayer()
            refresh()
        }

        /** GL thread: battery saver, thermal status or the launcher's drawer/search changed. */
        private fun applyThrottle() {
            val t = powerSave || thermalSevere || EdexParallax.covered
            if (t == throttled) return
            throttled = t
            syncClockAndPlayer()
            refresh()
        }

        /** GL thread: stop/start the scene clock and play/pause video for the current state. */
        private fun syncClockAndPlayer() {
            val run = visible && !reduced && !throttled
            val now = SystemClock.elapsedRealtime()
            if (!run && pausedAt < 0) pausedAt = now
            if (run && pausedAt >= 0) { pausedTotal += now - pausedAt; pausedAt = -1 }
            player?.let { runCatching { if (run) it.start() else it.pause() } }
        }

        private fun sceneTime(): Float {
            val now = if (pausedAt >= 0) pausedAt else SystemClock.elapsedRealtime()
            return ((now - start - pausedTotal) / 1000.0 % 3600.0).toFloat()
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)
            prefs.registerOnSharedPreferenceChangeListener(this)
            reduced = motionReduced()
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver,
            )
            val pm = powerManager
            powerSave = pm.isPowerSaveMode
            ContextCompat.registerReceiver(
                this@EdexWallpaperService, powerReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                null, gl, ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            if (Build.VERSION.SDK_INT >= 29) {
                thermalSevere = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
                pm.addThermalStatusListener(Executor { gl.post(it) },
                    thermalListener as PowerManager.OnThermalStatusChangedListener)
            }
            EdexParallax.addCoverListener(coverListener)
            throttled = powerSave || thermalSevere || EdexParallax.covered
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
                cancelFrames()
                gl.removeCallbacks(releaseIdle)
                surfaceReady = false
                runCatching { releaseGl() }
                dirty = true; idleReleased = false
                surface?.let { s -> runCatching { egl?.releaseSurface(s) } }
                surface = null
                done.countDown()
            }
            if (!done.await(SURFACE_RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) Log.w(TAG, "surface release timed out")
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            gl.post {
                gl.removeCallbacks(releaseIdle)
                if (!v) gl.postDelayed(releaseIdle, IDLE_RELEASE_MS)
                idleReleased = idleReleased && !v
                syncClockAndPlayer()
                if (v) resume() else cancelFrames()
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
                EdexWallpaperPrefs.KEY_BG, EdexWallpaperPrefs.KEY_ACCENT -> {
                    requestRender()
                    gl.post { if (scene != Scene.Picture && scene != Scene.Pack) publishColors(null) }
                }
                else -> gl.post { dirty = true; refresh() }
            }
        }

        override fun onDestroy() {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            contentResolver.unregisterContentObserver(motionObserver)
            runCatching { unregisterReceiver(powerReceiver) }
            if (Build.VERSION.SDK_INT >= 29) runCatching {
                powerManager.removeThermalStatusListener(thermalListener as PowerManager.OnThermalStatusChangedListener)
            }
            EdexParallax.removeCoverListener(coverListener)
            visible = false
            gl.post {
                cancelFrames()
                gl.removeCallbacks(releaseIdle)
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
            fbo?.release(); fbo = null
            blit?.release(); blit = null
            deleteTexture(texture); texture = 0
            player?.release(); player = null
            videoSurface?.release(); videoSurface = null
            videoSt?.release(); videoSt = null
            deleteTexture(videoTex); videoTex = 0
            deleteTexture(depthTex); depthTex = 0
        }

        /** GL thread. Reports [colors] for [bmp] (a picture or the pack's flat image), or the theme background otherwise. */
        private fun publishColors(bmp: Bitmap?) {
            if (Build.VERSION.SDK_INT < 27) return
            val c = try {
                if (bmp != null) {
                    // A small copy: fromBitmap quantizes every pixel it is given.
                    val (w, h) = DecodeSize.toneSample(bmp.width, bmp.height)
                    val small = bmp.scale(w, h)
                    WallpaperColors.fromBitmap(small).also { if (small !== bmp) small.recycle() }
                } else {
                    // Procedural scenes are mostly the theme background, which is light with a light system
                    // theme (Modern). fromBitmap also sets the dark-text hint; the plain constructor never does.
                    val bg = prefs.getInt(EdexWallpaperPrefs.KEY_BG, 0xFF070907.toInt())
                    val solid = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
                    WallpaperColors.fromBitmap(solid).also { solid.recycle() }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "colors", t); return
            }
            if (c == colors) return
            colors = c
            mainHandler.post { notifyColorsChanged() }
        }

        @androidx.annotation.RequiresApi(27)
        override fun onComputeColors(): WallpaperColors? = colors

        private fun rebuild() {
            releaseGl()
            dirty = false
            broken = false
            idleReleased = false
            var scene = EdexWallpaperPrefs.scene(this@EdexWallpaperService)
            if (scene == Scene.Picture) {
                val bmp = loadPicture()
                if (bmp == null) scene = Scene.Grid else {
                    texture = uploadBitmap(bmp); texW = bmp.width.toFloat(); texH = bmp.height.toFloat()
                    publishColors(bmp)
                    bmp.recycle()
                }
            }
            if (scene == Scene.Video && !startVideo()) scene = Scene.Grid
            if (scene == Scene.Pack && !loadPack()) scene = Scene.Grid
            program = try {
                Program(Scenes.VS, Scenes.fragment(scene))
            } catch (e: Exception) {
                Log.e(TAG, "shader", e)
                // Free what the failed scene loaded: a video would otherwise keep decoding (and waking the
                // renderer per frame) behind the fallback, a picture would keep its texture.
                releaseGl()
                scene = Scene.Stars
                Program(Scenes.VS, Scenes.fragment(Scene.Stars))
            }
            if (scene != Scene.Picture && scene != Scene.Pack) publishColors(null)
            this.scene = scene
        }

        /** Looping, muted video decoded by MediaPlayer into an external texture. Plays only while visible. */
        private fun startVideo(): Boolean {
            val uri = EdexWallpaperPrefs.video(this@EdexWallpaperService) ?: return false
            if (!videoSizeOk(uri)) return false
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
                    // Second guard (the metadata may lack a size): refuse before decoding any frame.
                    check(videoWidth.toLong() * videoHeight <= MAX_VIDEO_PIXELS) { "video too large" }
                    texW = videoWidth.toFloat().coerceAtLeast(1f); texH = videoHeight.toFloat().coerceAtLeast(1f)
                    if (visible && !reduced) start() else seekTo(0)
                }
                true
            } catch (e: Throwable) {
                Log.w(TAG, "video", e)
                player?.release(); player = null
                videoSurface?.release(); videoSurface = null
                videoSt?.release(); videoSt = null
                deleteTexture(videoTex); videoTex = 0
                false
            }
        }

        /** Refuses videos above 4K before a decoder is created (8K would starve the launcher's process). */
        private fun videoSizeOk(uri: android.net.Uri): Boolean {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(this@EdexWallpaperService, uri)
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toLongOrNull() ?: 0L
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toLongOrNull() ?: 0L
                (w * h <= MAX_VIDEO_PIXELS).also { if (!it) Log.w(TAG, "video ${w}x$h too large") }
            } catch (e: Exception) {
                Log.w(TAG, "video metadata", e); true // let MediaPlayer decide (it checks the size again)
            } finally {
                runCatching { r.release() }
            }
        }

        /** GL thread: longest texture side worth decoding (surface + headroom, never above the GL limit). */
        private fun decodeSides(): Pair<Int, Int> {
            val max = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0)
            val glMax = if (max[0] > 0) max[0] else 4096
            return minOf(DecodeSize.wantedSide(width, height), glMax) to glMax
        }

        /** Subsampled decode: bounds first, then the smallest power-of-two that still covers the surface. */
        private fun decodeCapped(file: java.io.File, want: Int, glMax: Int): Bitmap {
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, b)
            check(b.outWidth > 0 && b.outHeight > 0) { "bad image ${file.name}" }
            val o = BitmapFactory.Options().apply {
                inSampleSize = DecodeSize.sampleSize(b.outWidth, b.outHeight, want, glMax)
            }
            return checkNotNull(BitmapFactory.decodeFile(file.path, o)) { "decode ${file.name}" }
        }

        private fun loadPack(): Boolean = try {
            val dir = EdexWallpaperPrefs.packDir(this@EdexWallpaperService)
            val m = org.json.JSONObject(java.io.File(dir, "manifest.json").readText())
            focus = m.optDouble("focus", 0.5).toFloat()
            maxd = m.optDouble("maxd", 0.6).toFloat()
            val (want, glMax) = decodeSides()
            val flat = decodeCapped(java.io.File(dir, "flat.jpg"), want, glMax)
            texture = uploadBitmap(flat); texW = flat.width.toFloat(); texH = flat.height.toFloat()
            publishColors(flat)
            flat.recycle()
            val depth = decodeCapped(java.io.File(dir, "depth.png"), want, glMax)
            depthTex = uploadBitmap(depth); depth.recycle()
            true
        } catch (e: Throwable) {
            // Includes OutOfMemoryError: fall back to a procedural scene rather than a broken background.
            Log.w(TAG, "pack", e)
            deleteTexture(texture); texture = 0
            deleteTexture(depthTex); depthTex = 0
            false
        }

        private fun loadPicture(): Bitmap? {
            val uri = EdexWallpaperPrefs.picture(this@EdexWallpaperService) ?: return null
            if (Build.VERSION.SDK_INT < 28) return null
            val (want, _) = decodeSides()
            return try {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    // Decoded straight to the target size (no full-size intermediate), capped in pixels too.
                    val (w, h) = DecodeSize.target(info.size.width, info.size.height, want)
                    d.setTargetSize(w, h)
                }
            } catch (e: Throwable) {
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
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(r(bg), g(bg), b(bg), 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            core.swap(s)
        }

        private fun render(s: EGLSurface, core: EglCore) {
            val p = program ?: return clear(s, core)
            val target = offscreen()
            if (target != null) target.bind() else GLES20.glViewport(0, 0, width, height)
            p.use()
            p.f2("uRes", width.toFloat(), height.toFloat())
            p.f("uScale", if (target != null) target.w / width.toFloat() else 1f)
            p.f("uTime", sceneTime())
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
            if (target != null) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, width, height)
                val b = blit ?: Program(Scenes.VS, Scenes.BLIT).also { blit = it }
                b.use()
                b.tex("uTex", 0, target.tex)
                Quad.draw()
            }
            core.swap(s)
        }

        /** GL thread: the reduced-size buffer for a procedural scene, or null to draw straight to the window. */
        private fun offscreen(): Fbo? {
            val (bw, bh) = RenderScale.size(width, height, RenderScale.of(scene))
            if (bw == width && bh == height) {
                fbo?.release(); fbo = null
                return null
            }
            fbo?.let { if (it.w == bw && it.h == bh) return it; it.release() }
            fbo = null
            if (noFbo) return null
            return try {
                Fbo(bw, bh).also { fbo = it }
            } catch (e: Exception) {
                // Incomplete framebuffer on this GPU: render at full resolution from now on.
                Log.w(TAG, "fbo", e); noFbo = true
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                null
            }
        }

        private fun r(c: Int) = ((c shr 16) and 0xFF) / 255f
        private fun g(c: Int) = ((c shr 8) and 0xFF) / 255f
        private fun b(c: Int) = (c and 0xFF) / 255f
    }

    private companion object {
        const val TAG = "EdexWallpaper"
        /** Hidden this long (another app in front, screen off): free GL resources and the video decoder. */
        const val IDLE_RELEASE_MS = 30_000L
        /** 3840×2160: larger videos are refused (decoder memory and bandwidth in the launcher's process). */
        const val MAX_VIDEO_PIXELS = 3840L * 2160L
        const val SURFACE_RELEASE_TIMEOUT_MS = 2000L
        val PROCEDURAL = setOf(Scene.Grid, Scene.Rain, Scene.Horizon, Scene.Stars)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.wallpaper

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.GLES11Ext
import android.view.Surface
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder

/**
 * Procedural eDEX live wallpaper. Renders on its own GL thread at ~30 fps only while visible;
 * the launcher passes page-scroll parallax through the standard wallpaper offsets.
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
        private var visible = false
        private var parallax = 0f
        private var parallaxY = 0f
        private var dirty = true
        private val start = SystemClock.elapsedRealtime()
        private val prefs = EdexWallpaperPrefs.prefs(this@EdexWallpaperService)

        private val frame = object : Runnable {
            override fun run() {
                if (!visible) return
                val t0 = SystemClock.uptimeMillis()
                draw()
                gl.postAtTime(this, t0 + FRAME_MS)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)
            prefs.registerOnSharedPreferenceChangeListener(this)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            gl.post {
                val core = egl ?: EglCore().also { egl = it }
                surface = core.createWindowSurface(holder.surface)
                core.makeCurrent(surface!!)
                dirty = true
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            gl.post { width = w; height = h; draw() }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            gl.removeCallbacks(frame)
            gl.post { releaseGl(); surface?.let { egl?.releaseSurface(it) }; surface = null }
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            gl.post { player?.let { runCatching { if (v) it.start() else it.pause() } } }
            gl.removeCallbacks(frame)
            if (v) gl.post(frame)
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPx: Int, yPx: Int) {
            parallax = xOffset - 0.5f
            parallaxY = yOffset - 0.5f
        }

        override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
            gl.post { dirty = true; if (!visible) draw() }
        }

        override fun onDestroy() {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            visible = false
            gl.removeCallbacks(frame)
            gl.post {
                releaseGl()
                surface?.let { egl?.releaseSurface(it) }
                egl?.release(); egl = null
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
                Log.e(TAG, "shader", e); Program(Scenes.VS, Scenes.fragment(Scene.Stars))
            }
            dirty = false
        }

        /** Looping, muted video decoded by MediaPlayer into an external texture. Plays only while visible. */
        private fun startVideo(): Boolean {
            val uri = EdexWallpaperPrefs.video(this@EdexWallpaperService) ?: return false
            return try {
                videoTex = newTexture(GLES20.GL_LINEAR, GLES20.GL_CLAMP_TO_EDGE, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                val st = SurfaceTexture(videoTex).also { videoSt = it }
                val surf = Surface(st).also { videoSurface = it }
                player = MediaPlayer().apply {
                    setDataSource(this@EdexWallpaperService, uri)
                    setSurface(surf)
                    isLooping = true
                    setVolume(0f, 0f)
                    setOnVideoSizeChangedListener { _, w, h -> texW = w.toFloat(); texH = h.toFloat() }
                    prepare()
                    texW = videoWidth.toFloat().coerceAtLeast(1f); texH = videoHeight.toFloat().coerceAtLeast(1f)
                    if (visible) start()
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

        private fun draw() {
            val s = surface ?: return
            val core = egl ?: return
            if (dirty || program == null) rebuild()
            val p = program ?: return
            GLES20.glViewport(0, 0, width, height)
            p.use()
            p.f2("uRes", width.toFloat(), height.toFloat())
            p.f("uTime", (SystemClock.elapsedRealtime() - start) / 1000f % 3600f)
            p.f("uPar", parallax)
            p.f("uParY", parallaxY)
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
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// From Evo X Live (dev.nullsect0r.evowall), same author.
package dev.nullsect0r.edex.wallpaper

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Minimal EGL (GLES 3) for rendering into the wallpaper's Surface from our own thread. */
class EglCore {
    val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val config: EGLConfig
    val context: EGLContext

    init {
        val v = IntArray(2)
        synchronized(EglCore) {
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
            users++
        }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 0,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) {
            terminate(); error("eglChooseConfig")
        }
        config = cfgs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) { terminate(); error("eglCreateContext") }
    }

    fun createWindowSurface(surface: Any): EGLSurface =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)

    fun makeCurrent(s: EGLSurface) = EGL14.eglMakeCurrent(display, s, s, context)
    fun swap(s: EGLSurface) = EGL14.eglSwapBuffers(display, s)
    fun releaseSurface(s: EGLSurface) {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, s)
    }
    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(display, context)
        terminate()
    }

    /**
     * The default EGLDisplay is one per process and shared by every engine (home screen plus the system
     * preview while the picker is open, all in the launcher's process). eglTerminate would invalidate the
     * other engine's context and surfaces, so only the last user terminates.
     */
    private fun terminate() = synchronized(EglCore) {
        if (--users == 0) EGL14.eglTerminate(display)
    }

    private companion object {
        /** Live EglCore instances (guarded by the companion's monitor). */
        var users = 0
    }
}

class Program(vs: String, fs: String) {
    val id: Int = GLES20.glCreateProgram()
    private val locs = HashMap<String, Int>()

    init {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        GLES20.glAttachShader(id, v); GLES20.glAttachShader(id, f)
        GLES20.glLinkProgram(id)
        val ok = IntArray(1); GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(id) }
        GLES20.glDeleteShader(v); GLES20.glDeleteShader(f)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "compile: " + GLES20.glGetShaderInfoLog(s) }
        return s
    }

    fun use() = GLES20.glUseProgram(id)
    fun loc(name: String) = locs.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }
    fun f(name: String, v: Float) = GLES20.glUniform1f(loc(name), v)
    fun f2(name: String, a: Float, b: Float) = GLES20.glUniform2f(loc(name), a, b)
    fun f3(name: String, a: Float, b: Float, c: Float) = GLES20.glUniform3f(loc(name), a, b, c)
    fun f4(name: String, a: Float, b: Float, c: Float, d: Float) = GLES20.glUniform4f(loc(name), a, b, c, d)
    fun i(name: String, v: Int) = GLES20.glUniform1i(loc(name), v)
    fun m4(name: String, m: FloatArray) = GLES20.glUniformMatrix4fv(loc(name), 1, false, m, 0)
    fun tex(name: String, unit: Int, tex: Int, target: Int = GLES20.GL_TEXTURE_2D) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(target, tex)
        i(name, unit)
    }
    fun release() = GLES20.glDeleteProgram(id)
}

/** Colour render target. */
class Fbo(val w: Int, val h: Int) {
    val tex: Int
    val fbo: Int

    init {
        tex = newTexture(GLES20.GL_LINEAR, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val ids = IntArray(1); GLES20.glGenFramebuffers(1, ids, 0); fbo = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "fbo" }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun bind() { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo); GLES20.glViewport(0, 0, w, h) }

    /** Copies this target into [dst] (same size). */
    fun blitTo(dst: Fbo) {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, dst.fbo)
        GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, dst.w, dst.h, GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun release() {
        GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
    }
}

fun newTexture(filter: Int, wrap: Int, target: Int = GLES20.GL_TEXTURE_2D): Int {
    val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0)
    GLES20.glBindTexture(target, ids[0])
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, filter)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, if (filter == GLES20.GL_LINEAR_MIPMAP_LINEAR) GLES20.GL_LINEAR else filter)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, wrap)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, wrap)
    return ids[0]
}

fun uploadBitmap(b: Bitmap, wrap: Int = GLES20.GL_CLAMP_TO_EDGE, mipmap: Boolean = false): Int {
    val t = newTexture(if (mipmap) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR, wrap)
    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
    if (mipmap) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
    return t
}

fun deleteTexture(t: Int) { if (t != 0) GLES20.glDeleteTextures(1, intArrayOf(t), 0) }

/** Full-screen triangle strip. */
object Quad {
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    fun draw() {
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}

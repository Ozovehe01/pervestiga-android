package app.pervestiga.ui

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30 as gl
import app.pervestiga.core.Trace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** One moment of a strike: how far the leader has come, the return stroke, and what stays lit; each 0 to 1. */
class Moment(val front: Float, val flash: Float, val rest: Float)

/**
 * The storm on OpenGL ES 3, as the web's lib/ui/storm/engine.ts, with the very same shaders (core's
 * resources/storm, written by scripts/web-fixtures.mjs). It draws only when asked, so a screen at rest
 * costs nothing. Everything here happens on one thread. `open` gives null where the graphics chip can't
 * hold light brighter than white.
 */
class StormGl private constructor(private val egl: Egl) {
    /** The drawing surface: a view's, or for a test one that is never seen (`window` null). */
    private class Egl(val config: EGLConfig, val context: EGLContext, val surface: EGLSurface)

    private class Target(val texture: Int, val frame: Int, val width: Int, val height: Int)

    private class Program(vertex: String, fragment: String) {
        private val id = gl.glCreateProgram()
        private val at = HashMap<String, Int>()

        init {
            for ((kind, name) in listOf(gl.GL_VERTEX_SHADER to vertex, gl.GL_FRAGMENT_SHADER to fragment)) {
                val s = gl.glCreateShader(kind)
                gl.glShaderSource(s, StormGl::class.java.getResource("/storm/$name.glsl")!!.readText())
                gl.glCompileShader(s)
                check(asked { gl.glGetShaderiv(s, gl.GL_COMPILE_STATUS, it, 0) } != 0) { "storm $name: ${gl.glGetShaderInfoLog(s)}" }
                gl.glAttachShader(id, s)
            }
            gl.glLinkProgram(id)
            check(asked { gl.glGetProgramiv(id, gl.GL_LINK_STATUS, it, 0) } != 0) { "storm: ${gl.glGetProgramInfoLog(id)}" }
        }

        fun use() = gl.glUseProgram(id)
        operator fun get(name: String) = at.getOrPut(name) { gl.glGetUniformLocation(id, name) }
    }

    private val channel = Program("channel_vertex", "channel_fragment")
    private val stand = Program("cover", "stand_fragment")
    private val cascade = Program("cover", "cascade_fragment")
    private val gather = Program("cover", "gather_fragment")
    private val ground = Program("cover", "ground_fragment")
    private val scene = Program("cover", "scene_fragment")

    private val none = asked { gl.glGenVertexArrays(1, it, 0) }
    private val pieces = asked { gl.glGenVertexArrays(1, it, 0) }
    private val buffer = asked { gl.glGenBuffers(1, it, 0) }
    private val letters = texture(mips = false)
    private var made: List<Target> = emptyList()
    private var count = 0
    private var width = 1f
    private var height = 1f
    private var scale = 1f
    private var pixels = 1 to 1
    private var grid = 1 to 1
    private var groundColour = floatArrayOf(0f, 0f, 0f)
    private var inkColour = floatArrayOf(1f, 1f, 1f)
    private var day = false

    init {
        gl.glBindVertexArray(pieces)
        gl.glBindBuffer(gl.GL_ARRAY_BUFFER, buffer)
        for ((i, many, off) in listOf(Triple(0, 4, 0), Triple(1, 3, 16))) {
            gl.glEnableVertexAttribArray(i)
            gl.glVertexAttribPointer(i, many, gl.GL_FLOAT, false, 28, off)
            gl.glVertexAttribDivisor(i, 1)
        }
        // Nothing stands in the light on this screen: one clear pixel.
        gl.glBindTexture(gl.GL_TEXTURE_2D, letters)
        gl.glTexImage2D(gl.GL_TEXTURE_2D, 0, gl.GL_RGBA, 1, 1, 0, gl.GL_RGBA, gl.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4))
    }

    private fun texture(mips: Boolean): Int {
        val t = asked { gl.glGenTextures(1, it, 0) }
        gl.glBindTexture(gl.GL_TEXTURE_2D, t)
        gl.glTexParameteri(gl.GL_TEXTURE_2D, gl.GL_TEXTURE_MIN_FILTER, if (mips) gl.GL_LINEAR_MIPMAP_LINEAR else gl.GL_LINEAR)
        gl.glTexParameteri(gl.GL_TEXTURE_2D, gl.GL_TEXTURE_MAG_FILTER, gl.GL_LINEAR)
        gl.glTexParameteri(gl.GL_TEXTURE_2D, gl.GL_TEXTURE_WRAP_S, gl.GL_CLAMP_TO_EDGE)
        gl.glTexParameteri(gl.GL_TEXTURE_2D, gl.GL_TEXTURE_WRAP_T, gl.GL_CLAMP_TO_EDGE)
        return t
    }

    private fun target(w: Int, h: Int, format: Int, mips: Boolean = false): Target {
        val t = texture(mips)
        gl.glTexStorage2D(gl.GL_TEXTURE_2D, if (mips) floor(ln(max(w, h).toDouble()) / ln(2.0)).toInt() + 1 else 1, format, w, h)
        val f = asked { gl.glGenFramebuffers(1, it, 0) }
        gl.glBindFramebuffer(gl.GL_FRAMEBUFFER, f)
        gl.glFramebufferTexture2D(gl.GL_FRAMEBUFFER, gl.GL_COLOR_ATTACHMENT0, gl.GL_TEXTURE_2D, t, 0)
        check(gl.glCheckFramebufferStatus(gl.GL_FRAMEBUFFER) == gl.GL_FRAMEBUFFER_COMPLETE) { "storm: this chip can't draw to format $format" }
        return Target(t, f, w, h)
    }

    private fun onto(t: Target?) {
        gl.glBindFramebuffer(gl.GL_FRAMEBUFFER, t?.frame ?: 0)
        gl.glViewport(0, 0, t?.width ?: pixels.first, t?.height ?: pixels.second)
    }

    private fun reads(unit: Int, texture: Int, where: Int) {
        gl.glActiveTexture(gl.GL_TEXTURE0 + unit)
        gl.glBindTexture(gl.GL_TEXTURE_2D, texture)
        gl.glUniform1i(where, unit)
    }

    private fun cover() = gl.glDrawArrays(gl.GL_TRIANGLES, 0, 3)

    /** The size, in dp, and how many pixels to one of them. */
    fun stage(w: Float, h: Float, s: Float) {
        width = w; height = h; scale = s
        pixels = (w * s).roundToInt() to (h * s).roundToInt()
        // The light grid: a probe every two dp, on a multiple of the widest spacing so every cascade fits.
        fun round(v: Float) = max(1, ceil(v / 2 / 32).toInt()) * 32
        grid = round(w) to round(h)
        for (t in made) { gl.glDeleteTextures(1, intArrayOf(t.texture), 0); gl.glDeleteFramebuffers(1, intArrayOf(t.frame), 0) }
        made = listOf(
            target(grid.first, grid.second, gl.GL_RG16F, mips = true),
            target(grid.first * 2, grid.second * 2, gl.GL_R16F),
            target(grid.first * 2, grid.second * 2, gl.GL_R16F),
            target(grid.first, grid.second, gl.GL_RGBA16F),
            target(pixels.first, pixels.second, gl.GL_R16F),
            target(pixels.first, pixels.second, gl.GL_RGBA8),
        )
        // The ground doesn't change, so it is made once.
        onto(made[5])
        gl.glBindVertexArray(none)
        ground.use()
        gl.glUniform2f(ground["size"], width, height)
        cover()
    }

    fun figure(t: Trace) {
        count = t.length - 1
        var top = 1f
        for (i in 1 until t.length) top = max(top, t.flow[i])
        val data = ByteBuffer.allocateDirect(max(1, count) * 28).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 1 until t.length) {
            val p = t.parent[i]
            data.put(t.x[p]).put(t.y[p]).put(t.x[i]).put(t.y[i]).put(t.flow[i] / top).put(t.at[p]).put(t.at[i])
        }
        data.rewind()
        gl.glBindBuffer(gl.GL_ARRAY_BUFFER, buffer)
        gl.glBufferData(gl.GL_ARRAY_BUFFER, count * 28, data, gl.GL_STATIC_DRAW)
    }

    /** The screen's own colours, 0 to 1. */
    fun look(ground: FloatArray, ink: FloatArray, day: Boolean) {
        fun linear(c: FloatArray) = FloatArray(3) { if (c[it] <= 0.04045f) c[it] / 12.92f else ((c[it] + 0.055f) / 1.055f).pow(2.4f) }
        groundColour = linear(ground); inkColour = linear(ink); this.day = day
    }

    private fun channels(t: Target, m: Moment, px: Float, gives: Boolean) {
        onto(t)
        channel.use()
        gl.glUniform2f(channel["size"], width, height)
        gl.glUniform1f(channel["front"], m.front)
        gl.glUniform1f(channel["flash"], m.flash)
        gl.glUniform1f(channel["rest"], m.rest)
        gl.glUniform1f(channel["gives"], if (gives) 1f else 0f)
        gl.glUniform1f(channel["least"], px)
        gl.glUniform1f(channel["soft"], px)
        gl.glBindVertexArray(pieces)
        gl.glEnable(gl.GL_BLEND)
        gl.glBlendEquation(gl.GL_MAX) // where channels meet, the hotter one shows
        gl.glDrawArraysInstanced(gl.GL_TRIANGLE_STRIP, 0, 4, count)
        gl.glDisable(gl.GL_BLEND)
        gl.glBindVertexArray(none)
    }

    fun draw(m: Moment) {
        val (lit, a, b, light, line) = made.ifEmpty { return }
        val earth = made[5]
        gl.glBindVertexArray(none)
        // What gives light and what stands in its way, on the light grid.
        onto(lit)
        gl.glDisable(gl.GL_BLEND)
        stand.use()
        reads(0, letters, stand["letters"])
        cover()
        channels(lit, m, width / grid.first, gives = true)
        gl.glActiveTexture(gl.GL_TEXTURE0)
        gl.glBindTexture(gl.GL_TEXTURE_2D, lit.texture)
        gl.glGenerateMipmap(gl.GL_TEXTURE_2D)
        // The light, carried down from the longest rays to the shortest.
        cascade.use()
        gl.glUniform2f(cascade["grid"], grid.first.toFloat(), grid.second.toFloat())
        gl.glUniform1i(cascade["last"], LAST)
        reads(0, lit.texture, cascade["scene"])
        var to = a
        var from = b
        for (n in LAST downTo 0) {
            onto(to)
            gl.glUniform1i(cascade["n"], n)
            reads(1, from.texture, cascade["above"])
            cover()
            val t = to; to = from; from = t
        }
        onto(light)
        gather.use()
        gl.glUniform2f(gather["grid"], grid.first.toFloat(), grid.second.toFloat())
        reads(0, from.texture, gather["cascade"])
        cover()
        // The channel at full size, then everything it lights.
        onto(line)
        gl.glClearColor(0f, 0f, 0f, 0f)
        gl.glClear(gl.GL_COLOR_BUFFER_BIT)
        channels(line, m, 1 / scale, gives = false)
        onto(null)
        scene.use()
        reads(0, light.texture, scene["light"])
        reads(1, line.texture, scene["channel"])
        reads(2, letters, scene["letters"])
        reads(3, earth.texture, scene["earth"])
        gl.glUniform2f(scene["size"], width, height)
        gl.glUniform3fv(scene["ground"], 1, groundColour, 0)
        gl.glUniform3fv(scene["ink"], 1, inkColour, 0)
        gl.glUniform1f(scene["day"], if (day) 1f else 0f)
        gl.glUniform1f(scene["live"], min(1f, m.flash * 1.4f + if (m.front < 1) 0.8f else 0f))
        cover()
    }

    /** Puts what was drawn on the screen. */
    fun show() { EGL14.eglSwapBuffers(display, egl.surface) }

    fun end() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, egl.surface)
        EGL14.eglDestroyContext(display, egl.context)
    }

    companion object {
        private const val LAST = 5
        private val display get() = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)

        private inline fun asked(ask: (IntArray) -> Unit): Int = IntArray(1).also(ask)[0]

        /** `window`: a Surface or SurfaceTexture; null draws where nothing shows it (`width` by `height`), for a test. */
        fun open(window: Any?, width: Int = 1, height: Int = 1): StormGl? {
            var egl: Egl? = null
            return try {
                egl = connect(window, width, height) ?: return null
                val can = gl.glGetString(gl.GL_EXTENSIONS).orEmpty()
                if ("EXT_color_buffer_float" !in can && "EXT_color_buffer_half_float" !in can) error("storm: no light brighter than white here")
                StormGl(egl)
            } catch (e: Exception) {
                android.util.Log.w("Storm", e) // the words are still there
                egl?.let {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(display, it.surface)
                    EGL14.eglDestroyContext(display, it.context)
                }
                null
            }
        }

        private fun connect(window: Any?, width: Int, height: Int): Egl? {
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
            val configs = arrayOfNulls<EGLConfig>(1)
            val found = IntArray(1)
            EGL14.eglChooseConfig(
                display,
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, if (window == null) EGL14.EGL_PBUFFER_BIT else EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
                ),
                0, configs, 0, 1, found, 0,
            )
            val config = configs[0] ?: return null
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null
            val surface = if (window == null) EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0)
            else EGL14.eglCreateWindowSurface(display, config, window, intArrayOf(EGL14.EGL_NONE), 0)
            if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) { EGL14.eglDestroyContext(display, context); return null }
            return Egl(config, context, surface)
        }
    }
}

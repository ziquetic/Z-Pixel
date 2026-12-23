package com.ziquetic.zpixel.engine

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.Surface
import com.ziquetic.zpixel.data.Lut
import com.ziquetic.zpixel.model.Adjust
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An EGL context drawing into an encoder's input surface. */
class EglCore(surface: Surface) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val window: android.opengl.EGLSurface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
        check(count[0] > 0) { "No EGL config" }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent failed" }
    }

    fun swap(presentationNs: Long) {
        EGLExt.eglPresentationTimeANDROID(display, window, presentationNs)
        EGL14.eglSwapBuffers(display, window)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, window)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

/** A drawable texture. [matrix] maps bottom-left based coordinates onto the texture. */
class Tex(val id: Int, val external: Boolean, val matrix: FloatArray, val width: Int = 0, val height: Int = 0)

object Gl {
    val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    /** Bitmaps are uploaded top row first, so their coordinates are flipped. */
    val bitmapMatrix = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        it[5] = -1f
        it[13] = 1f
    }

    private fun create(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(target, ids[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    fun externalTexture() = create(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)

    fun bitmapTexture(bitmap: Bitmap): Tex {
        val id = create(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        return Tex(id, false, bitmapMatrix, bitmap.width, bitmap.height)
    }

    fun lutTexture(lut: Lut): Pair<Int, Int> {
        val id = create(GLES20.GL_TEXTURE_2D)
        lut.pixels.position(0)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, lut.size * lut.size, lut.size, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, lut.pixels,
        )
        return id to lut.size
    }

    fun delete(id: Int) = GLES20.glDeleteTextures(1, intArrayOf(id), 0)
}

private const val VERTEX = """
attribute vec2 aPos;
uniform mat4 uMvp;
uniform mat4 uTex;
uniform vec4 uCrop;
uniform vec3 uS;
uniform vec3 uT;
varying vec2 vUv;
void main() {
    gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
    vec3 d = vec3(aPos + 0.5, 1.0);
    vec2 s = vec2(dot(uS, d), dot(uT, d));
    s = uCrop.xy + s * (vec2(1.0) - uCrop.xy - uCrop.zw);
    vUv = (uTex * vec4(s.x, 1.0 - s.y, 0.0, 1.0)).xy;
}
"""

private fun fragment(external: Boolean): String {
    val header = if (external) "#extension GL_OES_EGL_image_external : require\n" else ""
    val sampler = if (external) "samplerExternalOES" else "sampler2D"
    return header + """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vUv;
uniform $sampler sTex;
uniform sampler2D sLut;
uniform float uAlpha, uBright, uContrast, uSat, uTemp, uLutSize, uLutMix;
uniform float uKeyOn, uSim, uSmooth;
uniform vec3 uKey;
vec2 chroma(vec3 c) {
    return vec2(-0.1687 * c.r - 0.3313 * c.g + 0.5 * c.b, 0.5 * c.r - 0.4187 * c.g - 0.0813 * c.b);
}
vec3 slice(vec3 c, float z) {
    float n = uLutSize;
    return texture2D(sLut, vec2((z * n + c.r * (n - 1.0) + 0.5) / (n * n), (c.g * (n - 1.0) + 0.5) / n)).rgb;
}
void main() {
    vec4 t = texture2D(sTex, vUv);
    float a = t.a;
    vec3 c = a > 0.0 ? t.rgb / a : vec3(0.0);
    if (uKeyOn > 0.5) {
        float d = distance(chroma(c), chroma(uKey));
        a *= smoothstep(uSim, uSim + uSmooth + 0.001, d);
        float spill = 1.0 - smoothstep(uSim + uSmooth, uSim + uSmooth + 0.2, d);
        if (uKey.g > uKey.r && uKey.g > uKey.b) c.g = mix(c.g, min(c.g, max(c.r, c.b)), spill);
    }
    c += uBright;
    c = (c - 0.5) * uContrast + 0.5;
    c = mix(vec3(dot(c, vec3(0.299, 0.587, 0.114))), c, uSat);
    c.r += uTemp * 0.15;
    c.b -= uTemp * 0.15;
    c = clamp(c, 0.0, 1.0);
    if (uLutSize > 1.0) {
        float z = c.b * (uLutSize - 1.0);
        vec3 graded = mix(slice(c, floor(z)), slice(c, min(floor(z) + 1.0, uLutSize - 1.0)), fract(z));
        c = mix(c, graded, uLutMix);
    }
    a *= uAlpha;
    gl_FragColor = vec4(c * a, a);
}
"""
}

private class Program(external: Boolean) {
    val id: Int = GLES20.glCreateProgram()
    private val locations = HashMap<String, Int>()

    init {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(shader) }
            return shader
        }
        GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment(external)))
        GLES20.glBindAttribLocation(id, 0, "aPos")
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Link: " + GLES20.glGetProgramInfoLog(id) }
    }

    fun loc(name: String) = locations.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }
}

private class Target(val width: Int, val height: Int) {
    val texture: Int
    val buffer: Int

    init {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glGenFramebuffers(1, ids, 0)
        buffer = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, buffer)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0)
    }

    fun release() {
        GLES20.glDeleteFramebuffers(1, intArrayOf(buffer), 0)
        Gl.delete(texture)
    }
}

/** Composites a [Frame]. Used on the preview's GL thread and on the export thread. */
class Renderer {
    private val external = Program(true)
    private val flat = Program(false)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f))
        position(0)
    }
    private var targets: List<Target> = emptyList()

    private fun begin(framebuffer: Int, width: Int, height: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    fun draw(frame: Frame, width: Int, height: Int, texture: (Visual) -> Tex?, lut: (String) -> Pair<Int, Int>?) {
        val adjusting = frame.adjustments.isNotEmpty()
        if (adjusting && targets.firstOrNull()?.let { it.width != width || it.height != height } != false) {
            targets.forEach { it.release() }
            targets = listOf(Target(width, height), Target(width, height))
        }
        var current = 0
        begin(if (adjusting) targets[0].buffer else 0, width, height)
        frame.layers.forEach { layer(it, width, height, texture, lut) }

        frame.adjustments.forEachIndexed { i, adjust ->
            val source = targets[current]
            current = 1 - current
            val last = i == frame.adjustments.lastIndex
            begin(if (last) 0 else targets[current].buffer, width, height)
            full(Tex(source.texture, false, Gl.identity), width, height, adjust, lut)
        }
        frame.texts.forEach { layer(it, width, height, texture, lut) }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    /** Fills the whole output with [tex], unchanged. */
    fun blit(tex: Tex, width: Int, height: Int) {
        begin(0, width, height)
        full(tex, width, height, Adjust(), { null })
    }

    private fun full(tex: Tex, width: Int, height: Int, adjust: Adjust, lut: (String) -> Pair<Int, Int>?) {
        val mvp = FloatArray(16)
        Matrix.orthoM(mvp, 0, 0f, width.toFloat(), height.toFloat(), 0f, -1f, 1f)
        Matrix.translateM(mvp, 0, width / 2f, height / 2f, 0f)
        Matrix.scaleM(mvp, 0, width.toFloat(), height.toFloat(), 1f)
        val p = use(tex, adjust, lut)
        GLES20.glUniformMatrix4fv(p.loc("uMvp"), 1, false, mvp, 0)
        GLES20.glUniform4f(p.loc("uCrop"), 0f, 0f, 0f, 0f)
        GLES20.glUniform3f(p.loc("uS"), 1f, 0f, 0f)
        GLES20.glUniform3f(p.loc("uT"), 0f, 1f, 0f)
        GLES20.glUniform1f(p.loc("uAlpha"), 1f)
        GLES20.glUniform1f(p.loc("uKeyOn"), 0f)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun use(tex: Tex, adjust: Adjust, lut: (String) -> Pair<Int, Int>?): Program {
        val p = if (tex.external) external else flat
        GLES20.glUseProgram(p.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        val table = if (adjust.lut.isNotEmpty()) lut(adjust.lut) else null
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, table?.first ?: 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(if (tex.external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D, tex.id)
        GLES20.glUniform1i(p.loc("sTex"), 0)
        GLES20.glUniform1i(p.loc("sLut"), 1)
        GLES20.glUniform1f(p.loc("uLutSize"), table?.second?.toFloat() ?: 0f)
        GLES20.glUniform1f(p.loc("uLutMix"), adjust.lutMix)
        GLES20.glUniform1f(p.loc("uBright"), adjust.brightness)
        GLES20.glUniform1f(p.loc("uContrast"), adjust.contrast)
        GLES20.glUniform1f(p.loc("uSat"), adjust.saturation)
        GLES20.glUniform1f(p.loc("uTemp"), adjust.temperature)
        GLES20.glUniformMatrix4fv(p.loc("uTex"), 1, false, tex.matrix, 0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        return p
    }

    private fun layer(v: Visual, width: Int, height: Int, texture: (Visual) -> Tex?, lut: (String) -> Pair<Int, Int>?) {
        val alpha = v.alpha * v.transform.opacity
        if (alpha <= 0.001f || v.wipe <= 0f) return
        val tex = texture(v) ?: return
        val clip = v.clip
        val (w, h) = baseSize(v, tex, width, height) ?: return

        // Which source coordinate each output corner reads, after flips and quarter turns.
        var u = floatArrayOf(1f, 0f, 0f)
        var t = floatArrayOf(0f, 1f, 0f)
        if (clip.flipH) u = floatArrayOf(-1f, 0f, 1f)
        if (clip.flipV) t = floatArrayOf(0f, -1f, 1f)
        fun inverse(a: FloatArray) = floatArrayOf(-a[0], -a[1], 1f - a[2])
        val (s, r) = when (((clip.turns % 4) + 4) % 4) {
            1 -> t to inverse(u)
            2 -> inverse(u) to inverse(t)
            3 -> inverse(t) to u
            else -> u to t
        }

        val mvp = FloatArray(16)
        Matrix.orthoM(mvp, 0, 0f, width.toFloat(), height.toFloat(), 0f, -1f, 1f)
        Matrix.translateM(mvp, 0, width * (0.5f + v.transform.x + v.shiftX), height * (0.5f + v.transform.y), 0f)
        Matrix.rotateM(mvp, 0, v.transform.rotation, 0f, 0f, 1f)
        Matrix.scaleM(mvp, 0, w * v.transform.scale * v.zoom, h * v.transform.scale * v.zoom, 1f)

        if (v.wipe < 1f) {
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(0, 0, (width * v.wipe).toInt(), height)
        }
        val p = use(tex, clip.adjust, lut)
        GLES20.glUniformMatrix4fv(p.loc("uMvp"), 1, false, mvp, 0)
        GLES20.glUniform4f(p.loc("uCrop"), clip.crop.l, clip.crop.t, clip.crop.r, clip.crop.b)
        GLES20.glUniform3f(p.loc("uS"), s[0], s[1], s[2])
        GLES20.glUniform3f(p.loc("uT"), r[0], r[1], r[2])
        GLES20.glUniform1f(p.loc("uAlpha"), alpha)
        val key = clip.chroma
        GLES20.glUniform1f(p.loc("uKeyOn"), if (key != null) 1f else 0f)
        if (key != null) {
            GLES20.glUniform3f(
                p.loc("uKey"),
                ((key.color shr 16) and 255) / 255f, ((key.color shr 8) and 255) / 255f, (key.color and 255) / 255f,
            )
            GLES20.glUniform1f(p.loc("uSim"), key.similarity)
            GLES20.glUniform1f(p.loc("uSmooth"), key.smoothness)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    companion object {
        /** Size in canvas pixels at scale 1: media is fitted inside the canvas, text keeps its own size. */
        fun baseSize(v: Visual, tex: Tex, width: Int, height: Int): Pair<Float, Float>? {
            val clip = v.clip
            if (clip.text != null) return tex.width.toFloat() to tex.height.toFloat()
            var w = clip.width * (1 - clip.crop.l - clip.crop.r)
            var h = clip.height * (1 - clip.crop.t - clip.crop.b)
            if (clip.turns % 2 != 0) w = h.also { h = w }
            if (w <= 0f || h <= 0f) return null
            val k = minOf(width / w, height / h)
            return w * k to h * k
        }
    }
}

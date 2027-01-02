package com.xlab.camera.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import com.xlab.camera.Diagnostics
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.SmallPicture
import com.xlab.core.render.GRAIN
import com.xlab.core.render.grainCell
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

private const val VERTEX = """#version 300 es
uniform mat4 uTurn;
out vec2 vCamera;
out vec2 vView;
void main() {
    vec2 p = vec2(float((gl_VertexID & 1) * 2), float((gl_VertexID & 2)));
    vView = p;
    vCamera = (uTurn * vec4(p, 0.0, 1.0)).xy;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}"""

/**
 * The same table, vignette and grain that core's renderPhoto applies to the saved picture. It runs for every
 * frame, so it is kept light: the random numbers for the grain wait in a texture, and colors use half precision.
 */
private val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
precision mediump sampler3D;
uniform samplerExternalOES uCamera;
uniform sampler3D uTable;
uniform sampler2D uSpecks;
uniform float uSize;
uniform float uVignette;
uniform float uGrain;
uniform highp float uCell;
uniform highp vec2 uShift;
in highp vec2 vCamera;
in highp vec2 vView;
out vec4 color;

void main() {
    vec3 c = clamp(texture(uCamera, vCamera).rgb, 0.0, 1.0);
    c = texture(uTable, (c * (uSize - 1.0) + 0.5) / uSize).rgb;
    vec2 d = vView * 2.0 - 1.0;
    float r = dot(d, d) / 2.0;
    c *= 1.0 - 0.55 * uVignette * r * r;
    if (uGrain > 0.0) {
        highp vec2 g = vec2(dot(gl_FragCoord.xy, vec2(0.8, 0.6)), dot(gl_FragCoord.xy, vec2(-0.6, 0.8))) / uCell;
        highp vec2 i = floor(g);
        highp vec2 f = g - i;
        // the texture unit blends the four nearest numbers; bending the position makes the blend smooth
        f = f * f * (3.0 - 2.0 * f);
        float n = texture(uSpecks, (i + f + 0.5) / $SPECKS.0 + uShift).r - 0.5;
        float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
        c += n * $GRAIN * uGrain * sqrt(max(0.0, 4.0 * l * (1.0 - l)));
    }
    color = vec4(c, 1.0);
}"""

/** The bare camera picture, for [LookPreview.small]. Sixteen looks at the texture for each point keep the noise down. */
private const val SMALL_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uCamera;
in vec2 vCamera;
in vec2 vView;
out vec4 color;
void main() {
    vec2 across = dFdx(vCamera), down = dFdy(vCamera);
    float sum = 0.0;
    for (int i = 0; i < 16; i++) {
        vec2 at = (vec2(float(i & 3), float(i >> 2)) - 1.5) / 4.0;
        sum += dot(texture(uCamera, vCamera + at.x * across + at.y * down).rgb, vec3(0.25, 0.5, 0.25));
    }
    color = vec4(vec3(sum / 16.0), 1.0);
}"""

/** Points of a [SmallPicture], and how many points are drawn for each in either direction. */
private const val SMALL_LONG = 64
private const val SMALL_SHORT = 48
private const val FINER = 4

/** Side of the square of random numbers behind the grain. */
private const val SPECKS = 256

/** Live camera picture with the look applied on the GPU. */
@SuppressLint("ViewConstructor")
class LookPreview(
    context: Context,
    private val previewSize: () -> Size,
    private val onSurface: (Surface?) -> Unit,
    /** Runs what it is given once the camera has let go of the surface. */
    private val letGo: (Surface, () -> Unit) -> Unit,
) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private val main = Handler(Looper.getMainLooper())
    private var program = 0
    private var smallProgram = 0
    private var smallTarget = 0
    private val asked = AtomicReference<CompletableDeferred<SmallPicture?>?>(null)
    private var cameraTexture = 0
    private var tableTexture = 0
    private var specksTexture = 0
    private val places = HashMap<String, Int>()
    @Volatile private var texture: SurfaceTexture? = null
    @Volatile private var surface: Surface? = null
    private val turn = FloatArray(16)
    private var longSide = 1
    private var wide = 1
    private var high = 1
    private var lastTime = 0L

    @Volatile private var look = Look("neutral", "Neutral")
    @Volatile private var lut = CubeLut.identity(2)
    @Volatile private var lutChanged = true

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setLook(look: Look, lut: CubeLut) {
        if (lut === this.lut && look == this.look) return
        this.look = look
        this.lut = lut
        lutChanged = true
        requestRender()
    }

    /** Drawing more pixels than the camera delivers adds heat but no detail; the screen scales the rest for free. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = runCatching(previewSize).getOrNull() ?: return
        val short = minOf(size.width, size.height)
        if (minOf(w, h) > short) holder.setFixedSize(w * short / minOf(w, h), h * short / minOf(w, h)) else holder.setSizeFromLayout()
    }

    /** A tiny grey copy of the next live picture, or null when none comes. */
    suspend fun small(): SmallPicture? {
        val answer = CompletableDeferred<SmallPicture?>()
        asked.getAndSet(answer)?.complete(null)
        return withTimeoutOrNull(250) { answer.await() }
    }

    /** Call before the view goes away for good. */
    fun release() {
        asked.getAndSet(null)?.complete(null)
        onSurface(null)
        val oldSurface = surface
        val oldTexture = texture
        surface = null
        forgetTexture()
        if (oldSurface != null) letGo(oldSurface) {
            oldSurface.release()
            oldTexture?.release()
        }
    }

    /** After this no frame is being taken from the texture any more, so it can be released at any time. */
    @Synchronized
    private fun forgetTexture() {
        texture = null
    }

    @Synchronized
    private fun withNewFrame(): SurfaceTexture? = texture?.apply { updateTexImage() }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        surface?.release()
        texture?.release()
        program = link(FRAGMENT)
        smallProgram = 0
        smallTarget = 0
        places.clear()
        val ids = IntArray(3)
        GLES30.glGenTextures(3, ids, 0)
        cameraTexture = ids[0]
        tableTexture = ids[1]
        specksTexture = ids[2]
        val specks = ByteBuffer.allocateDirect(SPECKS * SPECKS).put(Random(1).nextBytes(SPECKS * SPECKS)).apply { position(0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, specksTexture)
        smooth(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, SPECKS, SPECKS, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, specks)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        smooth(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        lutChanged = true
        // the camera gets its surface all the same, as only opening it tells the person what is wrong
        val size = runCatching(previewSize).onFailure { Diagnostics.log("The live picture has no size", it) }.getOrNull()
        val t = SurfaceTexture(cameraTexture).apply {
            if (size != null) setDefaultBufferSize(size.width, size.height)
            setOnFrameAvailableListener { requestRender() }
        }
        val s = Surface(t)
        texture = t
        surface = s
        main.post { onSurface(s) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        wide = width
        high = height
        longSide = maxOf(width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val t = withNewFrame() ?: return
        t.getTransformMatrix(turn)
        if (lutChanged) {
            lutChanged = false
            upload(lut, tableTexture)
        }
        draw(look, lut.size, Random((t.timestamp / 1_000_000).toInt()))
        // drawn again for another reason, it is still the picture from before
        if (t.timestamp != lastTime) asked.getAndSet(null)?.let { lastTime = t.timestamp; it.complete(runCatching(::drawSmall).onFailure { e -> Diagnostics.log("No small picture", e) }.getOrNull()) }
        lastTime = t.timestamp
    }

    private fun drawSmall(): SmallPicture {
        val w = SMALL_SHORT * FINER
        val h = SMALL_LONG * FINER
        if (smallProgram == 0) {
            smallProgram = link(SMALL_FRAGMENT)
            val ids = IntArray(2)
            GLES30.glGenTextures(1, ids, 0)
            GLES30.glGenFramebuffers(1, ids, 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[1])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, ids[0], 0)
            smallTarget = ids[1]
        }
        val pixels = ByteBuffer.allocateDirect(w * h * 4)
        try {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, smallTarget)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Cannot draw a small picture" }
            GLES30.glViewport(0, 0, w, h)
            GLES30.glUseProgram(smallProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(smallProgram, "uCamera"), 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(smallProgram, "uTurn"), 1, false, turn, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "Cannot read a small picture" }
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, wide, high)
        }
        val light = FloatArray(SMALL_SHORT * SMALL_LONG)
        for (y in 0 until h) for (x in 0 until w) light[y / FINER * SMALL_SHORT + x / FINER] += (pixels.get((y * w + x) * 4).toInt() and 255) / (255f * FINER * FINER)
        return SmallPicture(SMALL_SHORT, SMALL_LONG, light, lastTime)
    }

    private fun draw(l: Look, tableSize: Int, random: Random) {
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tableTexture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, specksTexture)
        GLES30.glUniform1i(at("uCamera"), 0)
        GLES30.glUniform1i(at("uTable"), 1)
        GLES30.glUniform1i(at("uSpecks"), 2)
        GLES30.glUniformMatrix4fv(at("uTurn"), 1, false, turn, 0)
        GLES30.glUniform1f(at("uSize"), tableSize.toFloat())
        GLES30.glUniform1f(at("uVignette"), l.vignette)
        GLES30.glUniform1f(at("uGrain"), l.grain)
        GLES30.glUniform1f(at("uCell"), grainCell(l.grainSize, longSide))
        // another corner of the numbers for every frame, so the grain dances like film
        GLES30.glUniform2f(at("uShift"), random.nextInt(SPECKS) / SPECKS.toFloat(), random.nextInt(SPECKS) / SPECKS.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun upload(table: CubeLut, into: Int) {
        val data = ByteBuffer.allocateDirect(table.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(table.data).position(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, into)
        smooth(GLES30.GL_TEXTURE_3D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F, table.size, table.size, table.size, 0,
            GLES30.GL_RGB, GLES30.GL_FLOAT, data,
        )
    }

    private fun smooth(target: Int) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun link(fragment: String): Int {
        val p = GLES30.glCreateProgram()
        for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to VERTEX, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            GLES30.glGetShaderInfoLog(s).takeIf { it.isNotBlank() }?.let { Diagnostics.log("Shader: $it") }
            GLES30.glAttachShader(p, s)
        }
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Diagnostics.log("Preview shader failed: ${GLES30.glGetProgramInfoLog(p)}")
        return p
    }
}

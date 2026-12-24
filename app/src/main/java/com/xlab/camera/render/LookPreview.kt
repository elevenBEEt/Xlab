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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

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

/** The same table, vignette and grain that core's renderPhoto applies to the saved picture. */
private const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp int;
precision highp sampler3D;
uniform samplerExternalOES uCamera;
uniform sampler3D uTable;
uniform float uSize;
uniform float uVignette;
uniform float uGrain;
uniform float uCell;
uniform int uSeed;
in vec2 vCamera;
in vec2 vView;
out vec4 color;

float hash(ivec2 p) {
    uint h = uint(p.x) * 374761393u + uint(p.y) * 668265263u + uint(uSeed) * 1274126177u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return float((h ^ (h >> 16)) & 65535u) / 65535.0 - 0.5;
}

void main() {
    vec3 c = clamp(texture(uCamera, vCamera).rgb, 0.0, 1.0);
    c = texture(uTable, (c * (uSize - 1.0) + 0.5) / uSize).rgb;
    vec2 d = vView * 2.0 - 1.0;
    float r = dot(d, d) / 2.0;
    c *= 1.0 - 0.55 * uVignette * r * r;
    if (uGrain > 0.0) {
        vec2 g = gl_FragCoord.xy / uCell;
        ivec2 i = ivec2(floor(g));
        vec2 f = g - floor(g);
        float n = mix(mix(hash(i), hash(i + ivec2(1, 0)), f.x), mix(hash(i + ivec2(0, 1)), hash(i + ivec2(1, 1)), f.x), f.y);
        float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
        c += n * 0.22 * uGrain * sqrt(max(0.0, 4.0 * l * (1.0 - l)));
    }
    color = vec4(c, 1.0);
}"""

/** Live camera picture with the look applied on the GPU. */
@SuppressLint("ViewConstructor")
class LookPreview(
    context: Context,
    private val previewSize: () -> Size,
    private val onSurface: (Surface?) -> Unit,
) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private val main = Handler(Looper.getMainLooper())
    private var program = 0
    private var cameraTexture = 0
    private var tableTexture = 0
    @Volatile private var texture: SurfaceTexture? = null
    @Volatile private var surface: Surface? = null
    private val turn = FloatArray(16)
    private var longSide = 1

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

    /** Call before the view goes away for good. */
    fun release() {
        onSurface(null)
        val oldSurface = surface
        val oldTexture = texture
        surface = null
        texture = null
        // the camera needs a moment to let go of it
        main.postDelayed({
            oldSurface?.release()
            oldTexture?.release()
        }, 1_500)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        surface?.release()
        texture?.release()
        program = link()
        val ids = IntArray(2)
        GLES30.glGenTextures(2, ids, 0)
        cameraTexture = ids[0]
        tableTexture = ids[1]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        smooth(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        lutChanged = true
        val size = previewSize()
        val t = SurfaceTexture(cameraTexture).apply {
            setDefaultBufferSize(size.width, size.height)
            setOnFrameAvailableListener { requestRender() }
        }
        val s = Surface(t)
        texture = t
        surface = s
        main.post { onSurface(s) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        longSide = maxOf(width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val t = texture ?: return
        t.updateTexImage()
        t.getTransformMatrix(turn)
        if (lutChanged) {
            lutChanged = false
            upload(lut)
        }
        val l = look
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tableTexture)
        GLES30.glUniform1i(at("uCamera"), 0)
        GLES30.glUniform1i(at("uTable"), 1)
        GLES30.glUniformMatrix4fv(at("uTurn"), 1, false, turn, 0)
        GLES30.glUniform1f(at("uSize"), lut.size.toFloat())
        GLES30.glUniform1f(at("uVignette"), l.vignette)
        GLES30.glUniform1f(at("uGrain"), l.grain)
        GLES30.glUniform1f(at("uCell"), maxOf(1.01f, l.grainSize * longSide / 2200f))
        GLES30.glUniform1i(at("uSeed"), (t.timestamp / 1_000_000).toInt())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun at(name: String) = GLES30.glGetUniformLocation(program, name)

    private fun upload(table: CubeLut) {
        val data = ByteBuffer.allocateDirect(table.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(table.data).position(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tableTexture)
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

    private fun link(): Int {
        val p = GLES30.glCreateProgram()
        for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to VERTEX, GLES30.GL_FRAGMENT_SHADER to FRAGMENT)) {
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

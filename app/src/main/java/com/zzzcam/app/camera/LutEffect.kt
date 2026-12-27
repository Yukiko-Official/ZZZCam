package com.zzzcam.app.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import com.zzzcam.app.filter.CubeLut
import com.zzzcam.app.filter.Filter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor

/**
 * GPU 滤镜效果：CameraEffect(PREVIEW) + 自绘 GL 管线。
 *
 * 相机帧（OES 纹理）→ LUT 着色器 → 输出 Surface（下游 PreviewView）。
 * LUT 打包成 (N*N)×N 的 2D 图集（x = b*N + r，y = g），片元着色器内
 * 对 r/g 用硬件双线性、对 b 手动两层 mix，等价三线性插值。
 *
 * 效果常驻绑定（切换滤镜只换纹理/uniform，不重绑相机避免会话重建）；
 * 「原图」或直通模式时 uniform 关闭 LUT 直通输出。
 */
class LutEffect(context: Context) {

    private val appContext = context.applicationContext
    private val glThread = HandlerThread("LutGlThread").apply { start() }
    private val glHandler = Handler(glThread.looper)
    private val glExecutor = Executor { glHandler.post(it) }

    private val processor = Processor()

    val effect: CameraEffect =
        object : CameraEffect(
            CameraEffect.PREVIEW,
            glExecutor,
            processor,
            { t -> Log.e(TAG, "CameraEffect 错误", t) }
        ) {}

    /** 切换滤镜（异步加载 LUT → GL 线程上传纹理）；NONE 关闭 LUT 直通 */
    fun setFilter(filter: Filter) {
        if (filter == Filter.NONE) {
            glHandler.post { processor.lutEnabled = false }
            return
        }
        Thread {
            try {
                val lut = CubeLut.load(appContext, filter.lutAsset!!)
                val bytes = lut.textureBytes()
                glHandler.post { processor.uploadLut(bytes, lut.size) }
            } catch (e: Exception) {
                Log.e(TAG, "LUT 加载失败: $filter", e)
            }
        }.start()
    }

    /** 直通开关（抓原始帧生成缩略图时短暂开启） */
    fun setPassthrough(enabled: Boolean) {
        glHandler.post { processor.passthrough = enabled }
    }

    fun release() {
        glHandler.post { processor.releaseGl() }
        glThread.quitSafely()
    }

    private inner class Processor : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

        private var display: EGLDisplay? = null
        private var eglContext: EGLContext? = null
        private var config: EGLConfig? = null
        private var pbuffer: EGLSurface? = null

        private var program = 0
        private var locPos = 0
        private var locUV = 0
        private var locMat = 0
        private var locTex = 0
        private var locLut = 0
        private var locEnable = 0
        private var locSize = 0

        private var lutTex = 0
        private var lutSize = 0f
        private var lutLoaded = false
        @Volatile var lutEnabled = false
        @Volatile var passthrough = false

        // 输入（相机帧）
        private var inputSt: SurfaceTexture? = null
        private var inputTex = 0
        private var inputSurface: Surface? = null

        // 输出（PreviewView）
        private var outputSo: SurfaceOutput? = null
        private var outputSurface: Surface? = null
        private var outputEgl: EGLSurface? = null
        private var outputW = 0
        private var outputH = 0

        private val stMatrix = FloatArray(16)
        private val outMatrix = FloatArray(16)

        private val quadPos = floatBuffer(
            floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        )
        // 标准 UV 布局（左下角 = (0,0)），SurfaceTexture/CameraX 的变换矩阵按此约定设计
        private val quadUV = floatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

        // ---------- SurfaceProcessor ----------

        override fun onInputSurface(request: SurfaceRequest) {
            glHandler.post {
                try {
                    ensureEgl()
                    val res = request.resolution
                    val tex = IntArray(1)
                    GLES20.glGenTextures(1, tex, 0)
                    // OES 外部纹理必须显式设置过滤/环绕参数，否则采样输出黑色
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0])
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER,
                        GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER,
                        GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S,
                        GLES20.GL_CLAMP_TO_EDGE
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T,
                        GLES20.GL_CLAMP_TO_EDGE
                    )
                    val st = SurfaceTexture(tex[0])
                    st.setDefaultBufferSize(res.width, res.height)
                    val surface = Surface(st)
                    inputTex = tex[0]
                    inputSt = st
                    inputSurface = surface
                    request.provideSurface(surface, glExecutor) {
                        // CameraX 通知可安全释放（管线重配/关闭）
                        glHandler.post {
                            inputSt?.setOnFrameAvailableListener(null)
                            inputSt?.release()
                            inputSurface?.release()
                            if (inputTex != 0) GLES20.glDeleteTextures(1, intArrayOf(inputTex), 0)
                            inputSt = null
                            inputSurface = null
                            inputTex = 0
                        }
                    }
                    st.setOnFrameAvailableListener(this, glHandler)
                } catch (e: Exception) {
                    Log.e(TAG, "onInputSurface 失败", e)
                }
            }
        }

        override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
            glHandler.post {
                try {
                    ensureEgl()
                    releaseOutput()
                    val surface = surfaceOutput.getSurface(glExecutor) { event ->
                        if (event.eventCode == SurfaceOutput.Event.EVENT_REQUEST_CLOSE) {
                            glHandler.post {
                                event.surfaceOutput.close()
                                releaseOutput()
                            }
                        }
                    }
                    outputSo = surfaceOutput
                    outputSurface = surface
                    outputW = surfaceOutput.size.width
                    outputH = surfaceOutput.size.height
                    outputEgl = EGL14.eglCreateWindowSurface(
                        display, config, surface,
                        intArrayOf(EGL14.EGL_NONE, 0), 0
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "onOutputSurface 失败", e)
                }
            }
        }

        override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
            val st = inputSt ?: return
            if (surfaceTexture !== st) return
            val outEgl = outputEgl ?: return
            val so = outputSo ?: return
            try {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
                so.updateTransformMatrix(outMatrix, stMatrix)

                EGL14.eglMakeCurrent(display, outEgl, outEgl, eglContext)
                GLES20.glViewport(0, 0, outputW, outputH)
                draw()
                EGL14.eglSwapBuffers(display, outEgl)
            } catch (e: Exception) {
                Log.e(TAG, "渲染帧失败", e)
            }
        }

        // ---------- GL 资源 ----------

        private fun ensureEgl() {
            if (display != null) return
            val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglInitialize(disp, IntArray(1), 0, IntArray(1), 0)
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE, 0
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(disp, attribs, 0, configs, 0, 1, num, 0)
            val cfg = configs[0]
            val ctx = EGL14.eglCreateContext(
                disp, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE, 0), 0
            )
            val pb = EGL14.eglCreatePbufferSurface(
                disp, cfg,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE, 0), 0
            )
            EGL14.eglMakeCurrent(disp, pb, pb, ctx)
            display = disp
            config = cfg
            eglContext = ctx
            pbuffer = pb
            buildProgram()
            lutTex = IntArray(1).also {
                GLES20.glGenTextures(1, it, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, it[0])
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE
                )
            }[0]
        }

        private fun buildProgram() {
            val vs = """
                attribute vec2 aPos;
                attribute vec2 aUV;
                uniform mat4 uMat;
                varying vec2 vUV;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vUV = (uMat * vec4(aUV, 1.0, 1.0)).xy;
                }
            """.trimIndent()
            val fs = """
                #extension GL_OES_EGL_image_external : require
                precision highp float;
                varying vec2 vUV;
                uniform samplerExternalOES uTex;
                uniform sampler2D uLut;
                uniform float uEnable;
                uniform float uSize;
                vec3 applyLut(vec3 c) {
                    float n = uSize;
                    float last = n - 1.0;
                    c = clamp(c, 0.0, 1.0);
                    float bf = c.b * last;
                    float b0 = floor(bf);
                    float b1 = min(b0 + 1.0, last);
                    float t = bf - b0;
                    vec2 rc = vec2(c.r * last, c.g * last);
                    vec2 uv0 = (vec2(b0 * n, 0.0) + rc + 0.5) / vec2(n * n, n);
                    vec2 uv1 = (vec2(b1 * n, 0.0) + rc + 0.5) / vec2(n * n, n);
                    vec3 c0 = texture2D(uLut, uv0).rgb;
                    vec3 c1 = texture2D(uLut, uv1).rgb;
                    return mix(c0, c1, t);
                }
                void main() {
                    vec3 c = texture2D(uTex, vUV).rgb;
                    gl_FragColor = vec4(mix(c, applyLut(c), uEnable), 1.0);
                }
            """.trimIndent()
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(program)
            locPos = GLES20.glGetAttribLocation(program, "aPos")
            locUV = GLES20.glGetAttribLocation(program, "aUV")
            locMat = GLES20.glGetUniformLocation(program, "uMat")
            locTex = GLES20.glGetUniformLocation(program, "uTex")
            locLut = GLES20.glGetUniformLocation(program, "uLut")
            locEnable = GLES20.glGetUniformLocation(program, "uEnable")
            locSize = GLES20.glGetUniformLocation(program, "uSize")
        }

        private fun compile(type: Int, src: String): Int {
            val sh = GLES20.glCreateShader(type)
            GLES20.glShaderSource(sh, src)
            GLES20.glCompileShader(sh)
            val status = IntArray(1)
            GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(sh)
                throw IllegalStateException("shader 编译失败: $log")
            }
            return sh
        }

        private fun draw() {
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, inputTex)
            GLES20.glUniform1i(locTex, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
            GLES20.glUniform1i(locLut, 1)
            val enabled = lutEnabled && lutLoaded && !passthrough
            GLES20.glUniform1f(locEnable, if (enabled) 1f else 0f)
            GLES20.glUniform1f(locSize, lutSize)
            GLES20.glUniformMatrix4fv(locMat, 1, false, outMatrix, 0)
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 2, GLES20.GL_FLOAT, false, 0, quadPos)
            GLES20.glEnableVertexAttribArray(locUV)
            GLES20.glVertexAttribPointer(locUV, 2, GLES20.GL_FLOAT, false, 0, quadUV)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(locPos)
            GLES20.glDisableVertexAttribArray(locUV)
        }

        fun uploadLut(bytes: ByteArray, size: Int) {            ensureEgl()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                size * size, size, 0, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(bytes)
            )
            lutSize = size.toFloat()
            lutLoaded = true
            lutEnabled = true
        }

        private fun releaseOutput() {
            outputEgl?.let {
                EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
                EGL14.eglDestroySurface(display, it)
            }
            outputEgl = null
            outputSurface?.release()
            outputSurface = null
            outputSo = null
        }

        fun releaseGl() {
            releaseOutput()
            inputSt?.release()
            inputSurface?.release()
            if (program != 0) GLES20.glDeleteProgram(program)
            if (lutTex != 0) GLES20.glDeleteTextures(1, intArrayOf(lutTex), 0)
            display?.let {
                EGL14.eglDestroySurface(it, pbuffer)
                EGL14.eglDestroyContext(it, eglContext)
                EGL14.eglTerminate(it)
            }
        }
    }

    private fun floatBuffer(arr: FloatArray) =
        ByteBuffer.allocateDirect(arr.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(arr); position(0) }

    companion object {
        private const val TAG = "LutEffect"
    }
}

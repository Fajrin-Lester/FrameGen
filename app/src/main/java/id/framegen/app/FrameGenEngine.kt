package id.framegen.app

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Mesin frame generation (OpenGL ES 3.0).
 *
 * Alur: layar target (MediaProjection) -> SurfaceTexture -> estimasi gerak blok ->
 * frame interpolasi (factor-1 buah per frame asli) -> ditampilkan ke Surface overlay,
 * dipacu per-vsync lewat Choreographer.
 */
class FrameGenEngine(private val factor: Int, private val procScale: Float) {

    private class Target(val tex: Int, val fbo: Int, val w: Int, val h: Int)
    private class Pending(val atNs: Long, val t: Float)

    companion object {
        private const val TAG = "FrameGen"
        private const val RANGE = 6          // jangkauan pencarian gerak (texel luma)
        private const val MAX_GAP_NS = 70_000_000L
    }

    private val thread = HandlerThread("framegen-gl").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outW = 0
    private var outH = 0

    private var st: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var oesTex = 0
    private val stMatrix = FloatArray(16)

    private var progOes = 0
    private var progBlit = 0
    private var progLuma = 0
    private var progMv = 0
    private var progInterp = 0

    private var srcW = 0
    private var srcH = 0
    private val rgb = arrayOfNulls<Target>(2)
    private val luma = arrayOfNulls<Target>(2)
    private var mv: Target? = null

    private var cur = 0
    private var frames = 0
    private var lastTs = 0L
    private var lastArrival = 0L
    private var intervalNs = 16_666_667L

    private val queue = ArrayDeque<Pending>()
    private var choreographer: Choreographer? = null
    private var vsyncPosted = false
    private val vsync = Choreographer.FrameCallback { frameNs ->
        vsyncPosted = false
        onVsync(frameNs)
    }

    @Volatile private var active = true

    @Volatile private var refreshHz = 60f
    /** Faktor yang benar-benar dipakai (dibatasi refresh rate layar). */
    @Volatile var effFactor = 1
        private set

    fun setRefreshRate(hz: Float) { if (hz > 1f) refreshHz = hz }

    private val statSrc = AtomicInteger()
    private val statOut = AtomicInteger()

    /** (frame sumber, frame output) sejak pemanggilan terakhir; dipakai untuk HUD diagnosis. */
    fun takeStats(): Pair<Int, Int> = Pair(statSrc.getAndSet(0), statOut.getAndSet(0))

    // ---------------------------------------------------------------- API publik

    /** Menyiapkan GL dan mengembalikan Surface tujuan untuk VirtualDisplay. */
    fun start(w: Int, h: Int): Surface {
        val latch = CountDownLatch(1)
        handler.post {
            srcW = w; srcH = h
            initGl()
            latch.countDown()
        }
        latch.await()
        return inputSurface!!
    }

    private val oldSurfaces = ArrayList<Surface>()

    /**
     * Mengubah ukuran penyangga masukan dan mengembalikan Surface baru.
     * Surface ini harus dipasang ulang ke VirtualDisplay (setSurface) agar ukuran buffer benar-benar berubah.
     */
    fun resizeInput(w: Int, h: Int): Surface? {
        val latch = CountDownLatch(1)
        var result: Surface? = null
        handler.post {
            srcW = w; srcH = h
            val s = st
            if (s != null) {
                s.setDefaultBufferSize(w, h)
                inputSurface?.let { oldSurfaces.add(it) }
                result = Surface(s)
                inputSurface = result
            }
            latch.countDown()
        }
        latch.await(500, TimeUnit.MILLISECONDS)
        return result
    }

    fun setSourceSize(w: Int, h: Int) {
        handler.post {
            srcW = w; srcH = h
            st?.setDefaultBufferSize(w, h)
        }
    }

    fun setOutput(surface: Surface, w: Int, h: Int) {
        handler.post {
            destroyWindow()
            window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            outW = w; outH = h
            makeMain()
            EGL14.eglSwapInterval(display, 0)
        }
    }

    /** Dipanggil sebelum Surface overlay dihancurkan; menunggu sampai selesai. */
    fun clearOutput() {
        val latch = CountDownLatch(1)
        handler.post {
            queue.clear()
            destroyWindow()
            latch.countDown()
        }
        latch.await(500, TimeUnit.MILLISECONDS)
    }

    fun setActive(on: Boolean) {
        active = on
        if (!on) handler.post { queue.clear() }
    }

    fun release() {
        handler.post {
            queue.clear()
            choreographer?.removeFrameCallback(vsync)
            st?.setOnFrameAvailableListener(null)
            destroyWindow()
            freeTargets()
            inputSurface?.release()
            oldSurfaces.forEach { it.release() }
            st?.release()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            thread.quitSafely()
        }
    }

    // ---------------------------------------------------------------- inisialisasi

    private fun initGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(display, ver, 0, ver, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, attrs, 0, cfgs, 0, 1, n, 0)
        config = cfgs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)

        progOes = link(Shaders.VS_OES, Shaders.FS_OES)
        progBlit = link(Shaders.VS_PLAIN, Shaders.FS_BLIT)
        progLuma = link(Shaders.VS_PLAIN, Shaders.FS_LUMA)
        progMv = link(Shaders.VS_PLAIN, Shaders.FS_MV)
        progInterp = link(Shaders.VS_PLAIN, Shaders.FS_INTERP)

        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        oesTex = t[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        st = SurfaceTexture(oesTex).also {
            it.setDefaultBufferSize(srcW, srcH)
            it.setOnFrameAvailableListener({ onFrame() }, handler)
        }
        inputSurface = Surface(st)
        choreographer = Choreographer.getInstance()
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Shader gagal: " + GLES30.glGetShaderInfoLog(s))
            throw RuntimeException("Shader compile error")
        }
        return s
    }

    private fun link(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Link gagal: " + GLES30.glGetProgramInfoLog(p))
            throw RuntimeException("Program link error")
        }
        return p
    }

    // ---------------------------------------------------------------- target render

    private fun makeTarget(w: Int, h: Int, internal: Int, format: Int, filter: Int): Target {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, w, h, 0, format, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t[0], 0
        )
        return Target(t[0], f[0], w, h)
    }

    private fun freeTarget(t: Target?) {
        if (t == null) return
        GLES30.glDeleteTextures(1, intArrayOf(t.tex), 0)
        GLES30.glDeleteFramebuffers(1, intArrayOf(t.fbo), 0)
    }

    private fun freeTargets() {
        for (i in 0..1) { freeTarget(rgb[i]); rgb[i] = null; freeTarget(luma[i]); luma[i] = null }
        freeTarget(mv); mv = null
    }

    private fun ensureTargets() {
        val r0 = rgb[0]
        // Tangkapan selalu resolusi penuh; target pemrosesan diperkecil sesuai skala.
        val tw = maxOf(16, (srcW * procScale).toInt() and 1.inv())
        val th = maxOf(16, (srcH * procScale).toInt() and 1.inv())
        if (r0 != null && r0.w == tw && r0.h == th) return
        freeTargets()
        for (i in 0..1) rgb[i] = makeTarget(tw, th, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_LINEAR)
        val lw = (tw + 3) / 4
        val lh = (th + 3) / 4
        for (i in 0..1) luma[i] = makeTarget(lw, lh, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_NEAREST)
        mv = makeTarget((lw + 3) / 4, (lh + 3) / 4, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_LINEAR)
        frames = 0
        lastArrival = 0L
    }

    private fun bindTarget(t: Target) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        GLES30.glViewport(0, 0, t.w, t.h)
    }

    private fun makeMain() {
        val s = if (window != EGL14.EGL_NO_SURFACE) window else pbuffer
        EGL14.eglMakeCurrent(display, s, s, context)
    }

    private fun destroyWindow() {
        if (window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            EGL14.eglDestroySurface(display, window)
            window = EGL14.EGL_NO_SURFACE
        }
    }

    // ---------------------------------------------------------------- helper GL

    private fun quad() = GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

    private fun bindTex(unit: Int, tex: Int, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, tex)
    }

    private fun loc(p: Int, n: String) = GLES30.glGetUniformLocation(p, n)
    private fun u1i(p: Int, n: String, v: Int) = GLES30.glUniform1i(loc(p, n), v)
    private fun u1f(p: Int, n: String, v: Float) = GLES30.glUniform1f(loc(p, n), v)
    private fun u2f(p: Int, n: String, a: Float, b: Float) = GLES30.glUniform2f(loc(p, n), a, b)

    // ---------------------------------------------------------------- pipeline

    /** Frame baru dari layar target. */
    private fun onFrame() {
        val s = st ?: return
        makeMain()
        try { s.updateTexImage() } catch (e: Exception) { return }
        val ts = s.timestamp
        if (ts == lastTs) return
        lastTs = ts
        statSrc.incrementAndGet()
        if (!active || window == EGL14.EGL_NO_SURFACE || srcW == 0) return

        s.getTransformMatrix(stMatrix)
        ensureTargets()

        val now = System.nanoTime()
        val gap = if (lastArrival == 0L) 0L else now - lastArrival
        lastArrival = now
        if (gap in 6_000_000L..60_000_000L) intervalNs = (intervalNs * 0.7 + gap * 0.3).toLong()

        val prevIdx = cur
        cur = 1 - cur
        frames = minOf(frames + 1, 2)
        val c = rgb[cur]!!
        val l = luma[cur]!!

        // 1) OES -> RGBA
        bindTarget(c)
        GLES30.glUseProgram(progOes)
        GLES30.glUniformMatrix4fv(loc(progOes, "uUvMat"), 1, false, stMatrix, 0)
        bindTex(0, oesTex, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        u1i(progOes, "uTex", 0)
        quad()

        // 2) RGBA -> luma 1/4 resolusi
        bindTarget(l)
        GLES30.glUseProgram(progLuma)
        bindTex(0, c.tex)
        u1i(progLuma, "uTex", 0)
        u2f(progLuma, "uTexel", 1f / c.w, 1f / c.h)
        quad()

        // 3) Estimasi gerak (butuh dua frame)
        if (frames >= 2) {
            val pl = luma[prevIdx]!!
            bindTarget(mv!!)
            GLES30.glUseProgram(progMv)
            bindTex(0, l.tex)
            bindTex(1, pl.tex)
            u1i(progMv, "uCur", 0)
            u1i(progMv, "uPrev", 1)
            u1i(progMv, "uRange", RANGE)
            u1f(progMv, "uLambda", 0.02f)
            u1f(progMv, "uThresh", 0.12f)
            quad()
        }

        // 4) Jadwalkan penayangan: interp(1/N) ... interp((N-1)/N), lalu frame asli
        queue.clear()
        // Jangan membuat frame lebih banyak daripada yang bisa ditampilkan layar.
        val srcHz = 1e9f / intervalNs
        val eff = minOf(factor, maxOf(1, (refreshHz / srcHz + 0.25f).toInt()))
        effFactor = eff
        if (frames >= 2 && eff > 1 && gap in 1L..MAX_GAP_NS) {
            for (k in 1 until eff) {
                queue.add(Pending(now + (k - 1) * intervalNs / eff, k.toFloat() / eff))
            }
            queue.add(Pending(now + (eff - 1) * intervalNs / eff, 1f))
        } else {
            queue.add(Pending(now, 1f))
        }
        postVsync()
    }

    private fun postVsync() {
        if (vsyncPosted) return
        vsyncPosted = true
        choreographer?.postFrameCallback(vsync)
    }

    /** Maksimal satu presentasi per vsync: ambil yang terbaru yang sudah jatuh tempo. */
    private fun onVsync(frameNs: Long) {
        if (queue.isEmpty()) return
        val horizon = frameNs + 4_000_000L
        var chosen: Pending? = null
        while (queue.isNotEmpty() && queue.first().atNs <= horizon) chosen = queue.removeFirst()
        if (chosen != null) drawOut(chosen.t)
        if (queue.isNotEmpty()) postVsync()
    }

    private fun drawOut(t: Float) {
        if (window == EGL14.EGL_NO_SURFACE) return
        val c = rgb[cur] ?: return
        makeMain()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outW, outH)
        if (t >= 0.999f || frames < 2) {
            GLES30.glUseProgram(progBlit)
            bindTex(0, c.tex)
            u1i(progBlit, "uTex", 0)
        } else {
            val p = rgb[1 - cur] ?: return
            val m = mv ?: return
            val l = luma[cur] ?: return
            GLES30.glUseProgram(progInterp)
            bindTex(0, p.tex)
            bindTex(1, c.tex)
            bindTex(2, m.tex)
            u1i(progInterp, "uPrev", 0)
            u1i(progInterp, "uCur", 1)
            u1i(progInterp, "uMv", 2)
            u1f(progInterp, "uT", t)
            u1f(progInterp, "uRange", RANGE.toFloat())
            u2f(progInterp, "uLumaSize", l.w.toFloat(), l.h.toFloat())
        }
        quad()
        EGL14.eglSwapBuffers(display, window)
        statOut.incrementAndGet()
    }
}

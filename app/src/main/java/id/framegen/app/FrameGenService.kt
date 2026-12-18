package id.framegen.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.SurfaceHolder
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground service pemilik MediaProjection + mesin GL untuk SATU aplikasi target.
 * Ukuran tangkapan selalu mengikuti ukuran layar saat overlay tampil (resolusi penuh);
 * pengecilan (skala) dilakukan di dalam pipeline GL.
 */
class FrameGenService : Service() {

    companion object {
        const val ACTION_START = "id.framegen.app.START"
        const val ACTION_STOP = "id.framegen.app.STOP"
        private const val TAG = "FrameGen"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var engine: FrameGenEngine? = null
    private var target: String? = null
    private var factor = 2
    private var dpi = 320
    private var capW = 0
    private var capH = 0
    private var contentW = 0
    private var contentH = 0
    private var overlayShown = false
    private var lastFg: String? = null
    private var lastText = ""

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { main.post { stopSelf() } }
        override fun onCapturedContentResize(width: Int, height: Int) {
            main.post {
                contentW = width
                contentH = height
                Log.i(TAG, "Ukuran konten tangkapan: ${width}x$height")
            }
        }
    }

    private val holderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {}
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            engine?.setOutput(holder.surface, w, h)
            // Overlay menutupi layar penuh => ukuran layar saat ini = ukuran game.
            applyCaptureSize(w, h)
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            engine?.clearOutput()
        }
    }

    /** Tiap detik: statistik ke overlay dan notifikasi (untuk diagnosis). */
    private val ticker = object : Runnable {
        override fun run() {
            val e = engine ?: return
            val hz = getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
            e.setRefreshRate(hz)
            val (s, o) = e.takeStats()
            val text = when {
                !overlayShown -> "Menunggu target di depan. Terdeteksi: ${lastFg ?: "-"}"
                s == 0 -> "Tidak ada frame dari tangkapan. Pilih game di dialog \"Satu aplikasi\" (bukan layar penuh)."
                else -> "Sumber $s fps -> output $o fps (${factor}x, efektif ${e.effFactor}x, layar ${hz.toInt()} Hz)" +
                    " | tangkap ${capW}x$capH | konten ${contentW}x$contentH"
            }
            Log.i(TAG, text)
            FgAccessibilityService.instance?.setHud(text)
            if (text != lastText) {
                lastText = text
                updateNotification(text)
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra("data", Intent::class.java)
        val pkg = intent?.getStringExtra("pkg")
        if (data == null || pkg == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(1, buildNotification(pkg, "Memulai..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = true
        target = pkg
        factor = Prefs.factor(this)
        val scale = Prefs.scale(this)

        // Ukuran awal = layar saat ini; akan dikoreksi saat overlay tampil.
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
        dpi = dm.densityDpi
        // Ukuran HARUS cocok dengan orientasi game sejak awal; mengubahnya belakangan tidak andal.
        val longE = max(dm.widthPixels, dm.heightPixels)
        val shortE = min(dm.widthPixels, dm.heightPixels)
        val landscape = Prefs.landscape(this)
        capW = (if (landscape) longE else shortE) and 1.inv()
        capH = (if (landscape) shortE else longE) and 1.inv()

        val eng = FrameGenEngine(factor, scale)
        engine = eng
        val input = eng.start(capW, capH)

        val proj = try {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection gagal", e)
            stopSelf()
            return START_NOT_STICKY
        }
        projection = proj
        proj.registerCallback(projectionCallback, main)
        virtualDisplay = proj.createVirtualDisplay(
            "framegen", capW, capH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null
        )
        Log.i(TAG, "Sesi dimulai: target=$pkg ${capW}x$capH faktor=$factor skala=$scale")

        FgAccessibilityService.listener = { p -> main.post { onForeground(p) } }
        onForeground(FgAccessibilityService.lastExternalPackage)
        main.postDelayed(ticker, 1000)
        return START_NOT_STICKY
    }

    private fun applyCaptureSize(w: Int, h: Int) {
        val cw = w and 1.inv()
        val ch = h and 1.inv()
        if (cw < 2 || ch < 2 || (cw == capW && ch == capH)) return
        capW = cw
        capH = ch
        val ns = engine?.resizeInput(cw, ch)
        virtualDisplay?.resize(cw, ch, dpi)
        if (ns != null) virtualDisplay?.setSurface(ns)
        Log.i(TAG, "Ukuran tangkapan disesuaikan ke layar: ${cw}x$ch")
    }

    private fun onForeground(pkg: String?) {
        lastFg = pkg
        val acc = FgAccessibilityService.instance ?: return
        val want = pkg != null && pkg == target
        if (want && !overlayShown) {
            overlayShown = true
            engine?.setActive(true)
            acc.showOverlay(holderCallback, Prefs.showStats(this))
        } else if (!want && overlayShown) {
            overlayShown = false
            engine?.setActive(false)
            acc.hideOverlay()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(1, buildNotification(target ?: "", text))
    }

    private fun buildNotification(pkg: String, text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("framegen", "Framegen", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, FrameGenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "framegen")
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Framegen: $pkg")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_tile), "Hentikan", stop
                ).build()
            )
            .build()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(ticker)
        FgAccessibilityService.listener = null
        FgAccessibilityService.instance?.hideOverlay()
        overlayShown = false
        virtualDisplay?.release()
        projection?.let {
            it.unregisterCallback(projectionCallback)
            it.stop()
        }
        engine?.release()
        super.onDestroy()
    }
}

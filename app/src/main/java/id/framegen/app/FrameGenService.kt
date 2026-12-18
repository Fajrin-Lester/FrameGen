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
import android.view.Display
import android.view.SurfaceHolder
import kotlin.math.max

/**
 * Foreground service pemilik MediaProjection + mesin GL.
 * Overlay hanya ditampilkan ketika aplikasi target berada di depan.
 */
class FrameGenService : Service() {

    companion object {
        const val ACTION_START = "id.framegen.app.START"
        const val ACTION_STOP = "id.framegen.app.STOP"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var engine: FrameGenEngine? = null
    private var target: String? = null
    private var scale = 0.75f
    private var dpi = 320
    private var overlayShown = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { main.post { stopSelf() } }
        override fun onCapturedContentResize(width: Int, height: Int) {
            main.post { resizeCapture(width, height) }
        }
    }

    private val holderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {}
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            engine?.setOutput(holder.surface, w, h)
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            engine?.clearOutput()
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

        startForeground(1, buildNotification(pkg), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = true
        target = pkg

        val profile = Prefs.profile(this, pkg)
        scale = profile.scale

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
        dpi = dm.densityDpi
        val sw = scaled(dm.widthPixels)
        val sh = scaled(dm.heightPixels)

        val eng = FrameGenEngine(profile.factor)
        engine = eng
        val input = eng.start(sw, sh)

        val proj = try {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = proj
        proj.registerCallback(projectionCallback, main)
        virtualDisplay = proj.createVirtualDisplay(
            "framegen", sw, sh, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null
        )

        FgAccessibilityService.listener = { p -> main.post { onForeground(p) } }
        onForeground(FgAccessibilityService.lastExternalPackage)
        return START_NOT_STICKY
    }

    private fun scaled(v: Int): Int = max(2, (v * scale).toInt() and 1.inv())

    private fun resizeCapture(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val sw = scaled(width)
        val sh = scaled(height)
        engine?.setSourceSize(sw, sh)
        virtualDisplay?.resize(sw, sh, dpi)
    }

    private fun onForeground(pkg: String?) {
        val acc = FgAccessibilityService.instance ?: return
        val want = pkg != null && pkg == target
        if (want && !overlayShown) {
            overlayShown = true
            engine?.setActive(true)
            acc.showOverlay(holderCallback)
        } else if (!want && overlayShown) {
            overlayShown = false
            engine?.setActive(false)
            acc.hideOverlay()
        }
    }

    private fun buildNotification(pkg: String): Notification {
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
            .setContentTitle("Framegen aktif")
            .setContentText("Target: $pkg")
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

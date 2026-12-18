package id.framegen.app

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager

/**
 * Dua tugas:
 * 1. Mengetahui aplikasi yang sedang di depan (hanya nama paket dari event window).
 * 2. Menjadi pemilik jendela overlay (TYPE_ACCESSIBILITY_OVERLAY) agar sentuhan
 *    tetap diteruskan ke game dan tidak diblokir aturan "untrusted touch" Android 12+.
 */
class FgAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: FgAccessibilityService? = null
        @Volatile var currentPackage: String? = null
        @Volatile var lastExternalPackage: String? = null
        @Volatile var listener: ((String?) -> Unit)? = null
    }

    private var overlay: SurfaceView? = null
    private var overlayChangedAt = 0L
    private val imePackages = HashSet<String>()

    override fun onServiceConnected() {
        instance = this
        refreshIme()
    }

    private fun refreshIme() {
        val imm = getSystemService(InputMethodManager::class.java)
        imePackages.clear()
        imm.enabledInputMethodList.forEach { imePackages.add(it.packageName) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = event.packageName?.toString() ?: return
        if (p == "com.android.systemui" || p in imePackages) return
        // Abaikan event yang kemungkinan berasal dari overlay kita sendiri.
        if (p == packageName && SystemClock.uptimeMillis() - overlayChangedAt < 600) return
        currentPackage = p
        if (p != packageName) lastExternalPackage = p
        listener?.invoke(p)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        hideOverlay()
        instance = null
        return super.onUnbind(intent)
    }

    fun showOverlay(callback: SurfaceHolder.Callback) {
        if (overlay != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val sv = SurfaceView(this)
        sv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        sv.holder.addCallback(callback)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        overlayChangedAt = SystemClock.uptimeMillis()
        wm.addView(sv, lp)
        overlay = sv
    }

    fun hideOverlay() {
        val sv = overlay ?: return
        overlayChangedAt = SystemClock.uptimeMillis()
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(sv)
        } catch (_: Exception) {
        }
        overlay = null
    }
}

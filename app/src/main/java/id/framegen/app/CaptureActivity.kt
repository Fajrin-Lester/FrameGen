package id.framegen.app

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Activity transparan: meminta izin tangkap layar (pilih "Satu aplikasi" lalu pilih target),
 * kemudian menjalankan FrameGenService untuk aplikasi target yang tersimpan.
 */
class CaptureActivity : ComponentActivity() {

    private var target: String? = null
    private var launchTarget = false

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        val pkg = target
        if (r.resultCode == RESULT_OK && data != null && pkg != null) {
            startForegroundService(
                Intent(this, FrameGenService::class.java)
                    .setAction(FrameGenService.ACTION_START)
                    .putExtra("code", r.resultCode)
                    .putExtra("data", data)
                    .putExtra("pkg", pkg)
            )
            if (launchTarget) {
                packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (FgAccessibilityService.instance == null) {
            Toast.makeText(this, "Aktifkan layanan aksesibilitas Framegen dulu", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        if (FrameGenService.running) { finish(); return }

        target = Prefs.target(this)
        launchTarget = intent.getBooleanExtra("launch", false)
        val pkg = target
        if (pkg == null) {
            Toast.makeText(this, "Pilih aplikasi target di Framegen dulu", Toast.LENGTH_LONG).show()
            finish(); return
        }
        // Lewat tile: pastikan aplikasi target memang sedang di depan.
        if (!launchTarget && FgAccessibilityService.lastExternalPackage != pkg) {
            Toast.makeText(this, "Buka aplikasi target dulu, lalu ketuk tile Framegen", Toast.LENGTH_LONG).show()
            finish(); return
        }
        Toast.makeText(this, "Pilih \"Satu aplikasi\", lalu pilih aplikasi targetnya", Toast.LENGTH_LONG).show()
        launcher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
}

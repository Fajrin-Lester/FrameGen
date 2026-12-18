package id.framegen.app

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Activity transparan: meminta izin tangkap layar (pilih "Satu aplikasi" lalu pilih game),
 * kemudian menjalankan FrameGenService untuk paket target.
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

        target = intent.getStringExtra("pkg") ?: FgAccessibilityService.lastExternalPackage
        launchTarget = intent.getBooleanExtra("launch", false)

        val pkg = target
        if (pkg == null || !Prefs.profile(this, pkg).enabled) {
            Toast.makeText(
                this, "Aplikasi di depan belum diaktifkan di daftar Framegen", Toast.LENGTH_LONG
            ).show()
            finish(); return
        }
        Toast.makeText(this, "Pilih \"Satu aplikasi\", lalu pilih aplikasi targetnya", Toast.LENGTH_LONG).show()
        launcher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
}

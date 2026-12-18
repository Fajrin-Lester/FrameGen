package id.framegen.app

import android.content.Context

/** Profil per aplikasi target. */
data class Profile(
    val enabled: Boolean = false,
    val factor: Int = 2,        // 2x, 3x, 4x
    val scale: Float = 0.75f    // skala resolusi tangkapan (0.5 / 0.75 / 1.0)
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("framegen", Context.MODE_PRIVATE)

    fun profile(c: Context, pkg: String): Profile {
        val s = sp(c)
        return Profile(
            enabled = s.getBoolean("en:$pkg", false),
            factor = s.getInt("f:$pkg", 2),
            scale = s.getFloat("s:$pkg", 0.75f)
        )
    }

    fun showStats(c: Context): Boolean = sp(c).getBoolean("stats", true)

    fun setShowStats(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("stats", v).apply()
    }

    fun save(c: Context, pkg: String, p: Profile) {
        sp(c).edit()
            .putBoolean("en:$pkg", p.enabled)
            .putInt("f:$pkg", p.factor)
            .putFloat("s:$pkg", p.scale)
            .apply()
    }
}

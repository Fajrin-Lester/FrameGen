package id.framegen.app

import android.content.Context

/** Pengaturan global: hanya SATU aplikasi target. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("framegen", Context.MODE_PRIVATE)

    fun target(c: Context): String? = sp(c).getString("target", null)
    fun setTarget(c: Context, pkg: String) = sp(c).edit().putString("target", pkg).apply()

    fun factor(c: Context): Int = sp(c).getInt("factor", 2)
    fun setFactor(c: Context, v: Int) = sp(c).edit().putInt("factor", v).apply()

    /** Skala resolusi pemrosesan internal (0.5 / 0.75 / 1.0). Tangkapan selalu resolusi penuh. */
    fun scale(c: Context): Float = sp(c).getFloat("scale", 0.75f)
    fun setScale(c: Context, v: Float) = sp(c).edit().putFloat("scale", v).apply()

    /** Orientasi aplikasi target. Ukuran tangkapan harus benar sejak awal (default: landscape). */
    fun landscape(c: Context): Boolean = sp(c).getBoolean("landscape", true)
    fun setLandscape(c: Context, v: Boolean) = sp(c).edit().putBoolean("landscape", v).apply()

    fun showStats(c: Context): Boolean = sp(c).getBoolean("stats", true)
    fun setShowStats(c: Context, v: Boolean) = sp(c).edit().putBoolean("stats", v).apply()
}

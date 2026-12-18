# Framegen (Android)

Frame generation berbasis tangkapan layar: menangkap aplikasi target lewat MediaProjection
(mode "Satu aplikasi", Android 14+), membuat frame interpolasi dengan estimasi gerak blok di
OpenGL ES 3.0, lalu menampilkannya di overlay yang tembus sentuhan.

## Build
1. Buka folder `FrameGen` di Android Studio (Ladybug atau lebih baru), tunggu Gradle sync.
2. Run ke perangkat Android 14+ (minSdk 34).

## Pemakaian
1. Buka app, aktifkan **layanan aksesibilitas** Framegen.
2. Di daftar, aktifkan aplikasi target, atur faktor (2x/3x/4x) dan skala tangkapan.
3. Buka game, tarik panel Quick Settings, ketuk tile **Framegen** (tambahkan lewat tombol edit).
   Atau ketuk "Mulai sesi & buka aplikasi" di dalam app.
4. Di dialog izin pilih **Satu aplikasi** lalu pilih game tersebut.
5. Overlay hanya tampil saat aplikasi target di depan; berhenti lewat notifikasi atau tile.

## Struktur
- `FrameGenEngine.kt` / `Shaders.kt`: pipeline GL (luma -> block matching -> warp interpolasi), pacing per-vsync.
- `FrameGenService.kt`: foreground service pemilik MediaProjection dan VirtualDisplay.
- `FgAccessibilityService.kt`: deteksi aplikasi di depan + jendela overlay tembus sentuh.
- `CaptureActivity.kt` / `FrameGenTileService.kt`: alur izin dan tile.

## Build lewat GitHub (tanpa Android Studio)
1. Buat repo kosong di GitHub, lalu dari folder proyek:
   ```
   git init -b main
   git add .
   git commit -m "FrameGen awal"
   git remote add origin https://github.com/USERNAME/FrameGen.git
   git push -u origin main
   ```
2. Buka tab **Actions** -> workflow **Build APK**. Setelah hijau, unduh artifact **FrameGen-debug-apk**.
3. Untuk membuat Release otomatis berisi APK: `git tag v0.1 && git push origin v0.1`.
4. Bisa juga dijalankan manual: Actions -> Build APK -> **Run workflow**.

APK yang dihasilkan adalah debug build (ditandatangani kunci debug), cukup untuk dipasang sendiri.

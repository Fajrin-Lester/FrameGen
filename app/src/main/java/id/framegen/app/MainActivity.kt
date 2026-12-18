package id.framegen.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

data class AppItem(val label: String, val pkg: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { App() }
                }
            }
        }
    }
}

private fun loadApps(ctx: Context): List<AppItem> {
    val pm = ctx.packageManager
    val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(q, PackageManager.ResolveInfoFlags.of(0))
        .map { AppItem(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
        .filter { it.pkg != ctx.packageName }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
}

@Composable
fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val icon = remember(pkg) {
        runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
    if (icon != null) Image(icon, null, Modifier.size(40.dp))
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var accOn by remember { mutableStateOf(FgAccessibilityService.instance != null) }
    var running by remember { mutableStateOf(FrameGenService.running) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                accOn = FgAccessibilityService.instance != null
                running = FrameGenService.running
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val apps = remember { loadApps(ctx) }
    var target by remember { mutableStateOf(Prefs.target(ctx)) }
    var factor by remember { mutableStateOf(Prefs.factor(ctx)) }
    var scale by remember { mutableStateOf(Prefs.scale(ctx)) }
    var stats by remember { mutableStateOf(Prefs.showStats(ctx)) }
    var landscape by remember { mutableStateOf(Prefs.landscape(ctx)) }
    var picking by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val shown = remember(query) {
        apps.filter { it.label.contains(query, true) || it.pkg.contains(query, true) }
    }
    val targetItem = apps.firstOrNull { it.pkg == target }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { Text("Framegen", style = MaterialTheme.typography.headlineMedium) }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (accOn) {
                        Text("✓ Layanan aksesibilitas aktif")
                    } else {
                        Text("Layanan aksesibilitas belum aktif. Diperlukan untuk mendeteksi aplikasi di depan dan menampilkan overlay.")
                        Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                            Text("Buka pengaturan aksesibilitas")
                        }
                    }
                    Text(
                        if (running) "Framegen sedang berjalan." else "Framegen tidak berjalan.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Aplikasi target", style = MaterialTheme.typography.titleMedium)
                    val t = target
                    if (t == null) {
                        Text("Belum dipilih.")
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppIcon(t)
                            Column {
                                Text(targetItem?.label ?: t, style = MaterialTheme.typography.titleSmall)
                                Text(t, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Button(onClick = { picking = !picking }) {
                        Text(if (picking) "Tutup daftar" else if (t == null) "Pilih aplikasi target" else "Ganti target")
                    }
                }
            }
        }

        if (picking) {
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Cari aplikasi") }, singleLine = true
                )
            }
            items(shown, key = { it.pkg }) { app ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            Prefs.setTarget(ctx, app.pkg)
                            target = app.pkg
                            picking = false
                        }
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIcon(app.pkg)
                    Column {
                        Text(app.label, style = MaterialTheme.typography.titleSmall)
                        Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pengaturan", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Faktor")
                        listOf(2, 3, 4).forEach { f ->
                            FilterChip(
                                selected = factor == f,
                                onClick = { factor = f; Prefs.setFactor(ctx, f) },
                                label = { Text("${f}x") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Skala")
                        listOf(0.5f, 0.75f, 1f).forEach { s ->
                            FilterChip(
                                selected = scale == s,
                                onClick = { scale = s; Prefs.setScale(ctx, s) },
                                label = { Text("${(s * 100).toInt()}%") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Orientasi")
                        FilterChip(
                            selected = landscape,
                            onClick = { landscape = true; Prefs.setLandscape(ctx, true) },
                            label = { Text("Landscape") }
                        )
                        FilterChip(
                            selected = !landscape,
                            onClick = { landscape = false; Prefs.setLandscape(ctx, false) },
                            label = { Text("Portrait") }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Tampilkan statistik di overlay", Modifier.weight(1f))
                        Switch(checked = stats, onCheckedChange = { stats = it; Prefs.setShowStats(ctx, it) })
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (running) {
                        Button(onClick = {
                            ctx.startService(Intent(ctx, FrameGenService::class.java).setAction(FrameGenService.ACTION_STOP))
                        }) { Text("Hentikan") }
                    } else {
                        Button(
                            enabled = accOn && target != null,
                            onClick = {
                                ctx.startActivity(Intent(ctx, CaptureActivity::class.java).putExtra("launch", true))
                            }
                        ) { Text("Mulai sesi & buka aplikasi") }
                        Text(
                            "Atau buka aplikasi target sendiri, tarik panel Quick Settings, lalu ketuk tile \"Framegen\" " +
                                "(tambahkan lewat tombol edit panel). Pada dialog izin pilih \"Satu aplikasi\" lalu aplikasi targetnya.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

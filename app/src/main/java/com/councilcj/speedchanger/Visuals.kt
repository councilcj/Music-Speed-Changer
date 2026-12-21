@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.speedchanger

import android.Manifest
import android.media.audiofx.Visualizer
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.*
import java.io.File
import kotlin.math.*

val styles = listOf("Bars", "Mirror", "Radial", "Blob", "Wave", "Rings", "Starfield", "Tunnel", "Dots", "Spiral")

@Composable
fun VisualizerScreen(onClose: () -> Unit) {
    val c = LocalContext.current; val prefs = c.getSharedPreferences("s", 0)
    var allowed by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.RECORD_AUDIO) }
    val bins = remember { FloatArray(64) }; val wave = remember { FloatArray(128) }
    var time by remember { mutableFloatStateOf(0f) }
    var style by remember { mutableIntStateOf(prefs.getInt("viz", 2)) }
    val dir = remember { File(c.filesDir, "viz").apply { mkdirs() } }
    var custom by remember { mutableStateOf(dir.listFiles()?.sortedBy { it.name } ?: emptyList()) }
    val milk = remember { File("milk") }
    var html by remember { mutableStateOf<File?>(milk) }
    val add = rememberLauncherForActivityResult(OpenDocument()) { u -> if (u != null) {
        val f = File(dir, "custom${System.currentTimeMillis()}.html")
        c.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
        custom = dir.listFiles()!!.sortedBy { it.name }; html = f } }
    DisposableEffect(allowed) {
        val v = if (!allowed) null else runCatching { Visualizer(prefs.getInt("sid", 0)).apply {
            captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024); enabled = true } }.getOrNull()
        val raw = v?.let { ByteArray(it.captureSize) }
        val job = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(n: Long) {
                if (v != null && raw != null) {
                    v.getWaveForm(raw); for (i in wave.indices) wave[i] = ((raw[i * raw.size / wave.size].toInt() and 255) - 128) / 128f
                    v.getFft(raw)
                    for (i in bins.indices) { val k = 1 + (i.toFloat() / bins.size).pow(1.7f).times(raw.size / 2 - 2).toInt()
                        val m = (ln(1f + hypot(raw[2 * k].toFloat(), raw[2 * k + 1].toFloat())) / 4.6f).coerceIn(0f, 1f)
                        bins[i] = max(m, bins[i] * 0.86f) }
                }
                time = n / 1e9f % 1000f
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        android.view.Choreographer.getInstance().postFrameCallback(job)
        onDispose { android.view.Choreographer.getInstance().removeFrameCallback(job); v?.release() }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val file = html
            if (file != null) AndroidView({ WebView(it).apply { settings.javaScriptEnabled = true; settings.blockNetworkLoads = true; settings.allowFileAccess = false
                setBackgroundColor(0) } }, Modifier.fillMaxSize(), onRelease = { it.destroy() }) { web ->
                if (web.tag != file.name) { web.tag = file.name; web.loadDataWithBaseURL(null, (if (file == milk) c.assets.open("milkdrop.html").bufferedReader().readText() else file.readText()), "text/html", "utf-8", null) }
                if (time >= 0f) web.evaluateJavascript("window.onAudio&&onAudio([${bins.joinToString(",")}],[${wave.joinToString(",")}])", null)
            } else Canvas(Modifier.fillMaxSize().clickable { style = (style + 1) % styles.size; prefs.edit().putInt("viz", style).apply() }) { draw(style, bins, wave, time) }
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!allowed) Button({ ask.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Allow audio access to animate") }
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                    ToggleButton(html == milk, { html = milk }) { Text("MilkDrop") }
                    styles.forEachIndexed { i, n -> ToggleButton(html == null && style == i, { html = null; style = i; prefs.edit().putInt("viz", i).apply() }) { Text(n) } }
                    custom.forEachIndexed { i, f -> ToggleButton(html == f, { html = f }) { Text("Custom ${i + 1}") } }
                    Button({ add.launch(arrayOf("text/html")) }) { Text("Add your own") }
                    if (html != null && html != milk) TextButton({ html?.delete(); html = null; custom = dir.listFiles()!!.sortedBy { it.name } }) { Text("Remove") }
                    TextButton(onClose) { Text("Close") }
                }
            }
        }
    }
}

private fun DrawScope.draw(style: Int, b: FloatArray, w: FloatArray, t: Float) {
    val mid = center; val r = size.minDimension / 4; val n = b.size; val bass = (b[0] + b[1] + b[2] + b[3]) / 4; val bw = size.width / n
    fun hue(i: Float) = Color.hsv(((i * 360 + t * 30) % 360 + 360) % 360, 0.75f, 1f)
    fun polar(a: Float, d: Float) = Offset(mid.x + cos(a) * d, mid.y + sin(a) * d)
    when (style) {
        0 -> for (i in 0 until n) { val h = b[i] * size.height * 0.6f; drawRoundRect(hue(i / 64f), Offset(i * bw, size.height * 0.8f - h), Size(bw * 0.7f, h + 4), CornerRadius(bw)) }
        1 -> for (i in 0 until n) { val h = b[i] * size.height * 0.35f; drawLine(hue(i / 64f), Offset(i * bw, mid.y - h), Offset(i * bw, mid.y + h + 4), bw * 0.6f, StrokeCap.Round) }
        2 -> for (i in 0 until n * 2) { val v = b[if (i < n) i else 2 * n - 1 - i]; val a = (i / 128f) * 2 * PI.toFloat() + t * 0.2f
            drawLine(hue(i / 128f), polar(a, r), polar(a, r + 6 + v * r), 8f, StrokeCap.Round) }
        3 -> for (k in 3 downTo 1) { val p = Path(); for (i in 0..128) { val a = i / 128f * 2 * PI.toFloat()
                val d = r * (0.5f + k * 0.2f + bass * 0.3f) + b[(abs(i - 64) / 2).coerceAtMost(63)] * r * 0.5f * sin(a * k * 2 + t * k).let { 0.6f + it * 0.4f }
                val o = polar(a, d); if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y) }
            p.close(); drawPath(p, hue(k * 0.13f).copy(alpha = 0.45f)) }
        4 -> for (k in 0..2) { val p = Path(); for (i in w.indices) { val x = i * size.width / (w.size - 1); val y = mid.y + (k - 1) * r * 0.5f + w[i] * r * 1.5f
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }; drawPath(p, hue(k * 0.3f), style = Stroke(6f, cap = StrokeCap.Round)) }
        5 -> for (i in 0 until 16) drawCircle(hue(i / 16f), r * 0.15f * (i + 1) * (1 + b[i * 4] * 0.35f), mid, style = Stroke(3 + b[i * 4] * 24))
        6 -> for (i in 0 until 240) { val d = ((i * 0.6180339f + t * (0.05f + (i % 5) * 0.03f)) % 1f); val a = i * 2.39996f
            drawCircle(hue(i / 240f).copy(alpha = d), 2 + d * 8 * (1 + b[i % 64] * 2), polar(a, d * d * size.maxDimension * 0.7f)) }
        7 -> for (i in 0 until 18) { val d = ((i / 18f + t * 0.15f) % 1f); val s = d * d * size.maxDimension * (1 + bass * 0.2f)
            rotate(t * 20 + i * 10) { drawRoundRect(hue(d).copy(alpha = d), Offset(mid.x - s / 2, mid.y - s / 2), Size(s, s), CornerRadius(s / 5), Stroke(3 + bass * 14)) } }
        8 -> for (x in 0 until 8) for (y in 0 until 16) { val v = b[(x * 3 + y * 3) % 64]
            drawCircle(hue((x + y) / 24f), 4 + v * size.width / 20, Offset((x + 0.5f) * size.width / 8, (y + 0.5f) * size.height / 16)) }
        else -> for (i in 0 until 300) { val v = b[i % 64]; val d = i / 300f * size.minDimension * 0.55f
            drawCircle(hue(i / 100f), 3 + v * 16, polar(i * 0.21f + t, d * (1 + bass * 0.25f))) }
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.councilcj.speedchanger

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.*

/** Our own seek bar: the wave only travels while playing, and the thumb follows the finger. */
@Composable
fun WaveBar(pos: Float, playing: Boolean, modifier: Modifier, height: Float = 6f, rainbow: Boolean = false, onSeek: ((Float) -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    val seek by rememberUpdatedState(onSeek)
    var drag by remember { mutableStateOf<Float?>(null) }
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) { var last = 0L
        while (playing) withFrameNanos { if (last != 0L) phase = (phase + (it - last) / 1e9f * 6f) % (2 * PI.toFloat()); last = it } }
    val amp by animateFloatAsState(if (playing && drag == null) height else 0f, label = "amp")
    val touch = if (onSeek == null) Modifier else Modifier
        .pointerInput(Unit) { detectTapGestures { seek?.invoke((it.x / size.width).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures(
            onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
            onDragEnd = { drag?.let { seek?.invoke(it) }; drag = null }, onDragCancel = { drag = null }
        ) { ch, _ -> drag = (ch.position.x / size.width).coerceIn(0f, 1f) } }
    Canvas(modifier.then(touch)) {
        val y = size.height / 2; val end = size.width * (drag ?: pos).coerceIn(0f, 1f); val w = 4.dp.toPx()
        val brush = if (rainbow) Brush.horizontalGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Magenta)) else SolidColor(cs.primary)
        drawLine(cs.secondaryContainer, Offset(end, y), Offset(size.width, y), w, StrokeCap.Round)
        val path = Path().apply { moveTo(0f, y)
            var x = 0f; while (x <= end) { lineTo(x, y + sin(x / 36.dp.toPx() * 2 * PI.toFloat() - phase) * amp.dp.toPx()); x += 4f } }
        drawPath(path, brush, style = Stroke(w, cap = StrokeCap.Round))
        if (seek != null) drawCircle(cs.primary, 9.dp.toPx(), Offset(end, y))
    }
}

private fun su(cmd: String): String = try {
    val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText(); p.waitFor()
    out.take(4000).ifBlank { "Done (exit ${p.exitValue()})" }
} catch (e: Exception) { "Root isn't available: ${e.message}" }

@Composable
fun SecretPanel(s: Settings, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("") }; var cmd by remember { mutableStateOf("") }
    fun run(c: String) { scope.launch { log = "Running"; log = withContext(Dispatchers.IO) { su(c) } } }
    ModalBottomSheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(10.dp)) {
            Text("Lab", style = MaterialTheme.typography.headlineMediumEmphasized)
            Text("Wave height ${s.wave}")
            Slider(s.wave.toFloat(), { s.wave = it.roundToInt() }, valueRange = 0f..16f)
            Text("Cover size ${s.artSize}%")
            Slider(s.artSize.toFloat(), { s.artSize = it.roundToInt() }, valueRange = 50f..130f)
            Text("Cover spin time ${s.spinSecs} seconds")
            Slider(s.spinSecs.toFloat(), { s.spinSecs = it.roundToInt() }, valueRange = 1f..30f)
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Extreme speed, 0.05× to 8×", Modifier.weight(1f)); Switch(s.extreme == 1, { s.extreme = if (it) 1 else 0 }) }
            Text("Debug", style = MaterialTheme.typography.titleLargeEmphasized)
            val r = Runtime.getRuntime()
            Text("${Build.MANUFACTURER} ${Build.MODEL}\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\nHeap ${(r.totalMemory() - r.freeMemory()) / 1048576} of ${r.maxMemory() / 1048576} MB", fontFamily = FontFamily.Monospace)
            Text("Root", style = MaterialTheme.typography.titleLargeEmphasized)
            Button({ run("id") }) { Text("Check root access") }
            FilledTonalButton({ run("dumpsys media.audio_flinger | grep -iE 'sample rate|format|output thread' | head -40") }) { Text("Show audio output info") }
            FilledTonalButton({ run("dumpsys deviceidle whitelist +com.councilcj.speedchanger") }) { Text("Stop battery optimization killing playback") }
            FilledTonalButton({ run("for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do echo performance > \$f; done") }) { Text("Performance CPU for faster renders") }
            FilledTonalButton({ run("for f in /sys/devices/system/cpu/cpufreq/policy*; do grep -qw schedutil \$f/scaling_available_governors && echo schedutil > \$f/scaling_governor; done") }) { Text("CPU back to schedutil") }
            FilledTonalButton({ run("killall audioserver") }) { Text("Restart audio server") }
            OutlinedTextField(cmd, { cmd = it }, Modifier.fillMaxWidth(), label = { Text("Root command") })
            Button({ run(cmd) }, enabled = cmd.isNotBlank()) { Text("Run as root") }
            Text(log, fontFamily = FontFamily.Monospace)
        }
    }
}

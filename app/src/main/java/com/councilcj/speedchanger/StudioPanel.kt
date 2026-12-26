@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.speedchanger

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.*

@Composable private fun Chips(labels: List<String>, sel: Int, set: (Int) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { labels.forEachIndexed { i, n -> ToggleButton(sel == i, { set(i) }) { Text(n) } } }
@Composable private fun Flag(label: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, set) }
@Composable private fun Head(t: String) = Text(t, style = MaterialTheme.typography.titleMediumEmphasized)

/** Export settings and master compensation. Everything persists in SharedPreferences. */
@Composable
fun StudioPanel(track: Track, speed: Float, pitch: Float, corner: Int) {
    val c = LocalContext.current; val p = remember { c.getSharedPreferences("s", 0) }
    var version by remember { mutableIntStateOf(0) }
    fun f(k: String, d: Float) = version.let { p.getFloat(k, d) }
    fun i(k: String, d: Int) = version.let { p.getInt(k, d) }
    fun b(k: String, d: Boolean) = version.let { p.getBoolean(k, d) }
    fun put(block: android.content.SharedPreferences.Editor.() -> Unit) { p.edit().apply(block).apply(); version++ }
    var custom by remember { mutableStateOf("") }; var exact by remember { mutableStateOf("") }
    var vSpeed by remember { mutableFloatStateOf(speed) }
    val vari = i("x_mode", 0) == 1
    val orig = track.details.firstOrNull { it.first == "Sample rate" }?.second?.substringBefore(' ')?.toIntOrNull() ?: 44100
    val mime = track.details.firstOrNull { it.first == "Format" }?.second.orEmpty()
    val isFlac = "flac" in mime; val headerCapable = isFlac || "wav" in mime || track.name.endsWith(".wav", true)
    val rates = listOf(0, 22050, 44100, 48000, 96000)
    val target = custom.toIntOrNull() ?: i("x_rate", 0)
    val saved = exact.toIntOrNull() ?: (orig * vSpeed).roundToInt()
    val valid = if (vari) saved in 2000..768000 else custom.isEmpty() || target in 8000..384000
    val reverb = p.getInt("reverb", 0)
    val bitExact = vari && reverb == 0 && headerCapable

    fun start(dst: android.net.Uri) {
        val s = if (vari) 1f else speed; val pt = if (vari) 1f else pitch
        val pre = !vari && b("x_pre", false); val tail = if (pre) 2.0 / min(speed, 1f) else 2.0
        val bits = if (vari) 16 else i("x_bits", 24)
        val master = masterArray(p, speed); if (vari) master[0] = 0.0
        val cfg = doubleArrayOf(2.0, 44100.0, 44100.0, 0.0, s.toDouble(), pt.toDouble(), i("x_quality", 1).toDouble(), i("x_fft", 4096).toDouble(),
            reverb / 100.0, if (pre) 1.0 else 0.0, tail, *master, bits.toDouble(), if (vari) 0.0 else 1.0, if (!vari && b("x_norm", false)) 1.0 else 0.0)
        ExportState.job = ExportJob(track.uri, dst, cfg, if (vari) saved else 0, bitExact, if (vari) 0 else target)
        c.startForegroundService(Intent(c, ExportService::class.java))
    }
    val saver = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { it?.let(::start) }

    Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(corner.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Render to a file", style = MaterialTheme.typography.titleLargeEmphasized)
            Chips(listOf("Quality", "Varispeed"), if (vari) 1 else 0) { put { putInt("x_mode", it) } }
            if (vari) {
                Text("%.3f×".format(saved.toFloat() / orig), style = MaterialTheme.typography.displaySmallEmphasized, color = MaterialTheme.colorScheme.primary)
                val lo = if (p.getInt("extreme", 0) == 1) 0.05f else 0.25f; val hi = if (p.getInt("extreme", 0) == 1) 8f else 3f
                fun nudge(d: Int) { exact = ""; vSpeed = (((vSpeed * 100).roundToInt() + d) / 100f).coerceIn(lo, hi) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ nudge(-1) }) { Text("−") }
                    ESlider(vSpeed, { exact = ""; vSpeed = (it * 100).roundToInt() / 100f }, lo..hi, Modifier.weight(1f), description = "Varispeed")
                    FilledTonalButton({ nudge(1) }) { Text("+") }
                }
                TextButton({ exact = ""; vSpeed = speed }) { Text("Match the playback speed") }
                Text("Original $orig Hz\nSaved $saved Hz\nSpeed %.3f×, pitch %+.2f semitones".format(saved.toFloat() / orig, 12 * log2(saved.toFloat() / orig)))
                OutlinedTextField(exact, { exact = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("Exact rate, 2000 to 768000 Hz (optional)") },
                    singleLine = true, isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (saved !in listOf(44100, 48000, 88200, 96000, 176400, 192000)) AssistChip({}, { Text("Non-standard rate: Android may resample it") })
                Text(if (bitExact) "Bit-exact: only the sample rate in the ${if (isFlac) "FLAC" else "WAV"} header changes."
                     else if (reverb > 0) "Reverb is on, so samples are processed. Set reverb to 0 for a bit-exact copy."
                     else "This source isn't WAV or FLAC, so the decoded samples are written unchanged into a 16-bit WAV.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Head("Sample rate")
                Chips(rates.map { if (it == 0) "Original" else "${it / 1000.0}k" }, if (custom.isEmpty()) rates.indexOf(i("x_rate", 0)) else -1) { custom = ""; put { putInt("x_rate", rates[it]) } }
                OutlinedTextField(custom, { custom = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("Custom rate, 8000 to 384000 Hz") },
                    singleLine = true, isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Head("Resampler")
                Chips(listOf("Fast", "High", "Mastering"), i("x_quality", 1)) { put { putInt("x_quality", it) } }
                Head("Bit depth")
                val depths = listOf(16, 24, 32)
                Chips(listOf("16-bit", "24-bit", "32-bit float"), depths.indexOf(i("x_bits", 24))) { put { putInt("x_bits", depths[it]) } }
                if (i("x_bits", 24) == 16) Text("TPDF dither is applied for 16-bit.", style = MaterialTheme.typography.bodySmall)
                Head("Vocoder FFT size (when pitch is kept)")
                val ffts = listOf(2048, 4096, 8192, 16384)
                Chips(ffts.map { "$it" }, ffts.indexOf(i("x_fft", 4096))) { put { putInt("x_fft", ffts[it]) } }
                Head("Reverb routing")
                Chips(listOf("After speed + 2 s tail", "Match live"), if (b("x_pre", false)) 1 else 0) { put { putBoolean("x_pre", it == 1) } }
                Flag("Normalize volume", b("x_norm", false)) { put { putBoolean("x_norm", it) } }
            }
            val st = ExportState
            if (st.running) {
                ContainedLoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
                Text("${st.stage} ${(st.progress * 100).toInt()}%  ${st.eta}")
                LinearWavyProgressIndicator({ ExportState.progress }, Modifier.fillMaxWidth())
                OutlinedButton({ st.stop() }, Modifier.fillMaxWidth()) { Text("Cancel render") }
            } else {
                Button({ saver.launch("${track.title} (%.2fx).${if (bitExact && isFlac) "flac" else "wav"}".format(if (vari) saved.toFloat() / orig else speed)) },
                    Modifier.fillMaxWidth().height(56.dp), enabled = valid) { Text("Render and save") }
                st.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
    Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(corner.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text("Master compensation", style = MaterialTheme.typography.titleLargeEmphasized)
            Text("Rebalances tone for slowed or sped-up audio. Not used by varispeed export.", style = MaterialTheme.typography.bodyMedium)
            Flag("On for renders", b("x_master", false)) { put { putBoolean("x_master", it) } }
            if (b("x_master", false)) {
                Flag("Also apply to live playback", b("x_live", false)) { put { putBoolean("x_live", it) } }
                Flag("Auto-scale by speed", b("x_auto", true)) { put { putBoolean("x_auto", it) } }
                if (!b("x_auto", true)) {
                    listOf(Triple("x_hpf", "Sub-rumble high-pass (0 = off), Hz", 0f..40f), Triple("x_mud", "Low-mid dip, dB", -4f..0f), Triple("x_air", "Air shelf, dB", 0f..4f),
                        Triple("x_low", "Bass shelf, dB", 0f..4f), Triple("x_pres", "Presence dip, dB", -4f..0f)).forEach { (k, label, range) ->
                        Text("$label: %.1f".format(f(k, 0f))); ESlider(f(k, 0f), { v -> put { putFloat(k, v) } }, range, trackHeight = 24.dp, description = label) }
                    TextButton({ put { putBoolean("x_auto", true); listOf("x_hpf", "x_mud", "x_air", "x_low", "x_pres").forEach { remove(it) } } }) { Text("Reset to Auto") }
                }
                Flag("Mid/side low-end focus", b("x_ms", false)) { put { putBoolean("x_ms", it) } }
                if (b("x_ms", false)) { Text("Side high-pass: ${f("x_shpf", 100f).roundToInt()} Hz"); ESlider(f("x_shpf", 100f), { v -> put { putFloat("x_shpf", v) } }, 60f..180f, trackHeight = 24.dp, description = "Side high-pass") }
                Flag("True-peak limiter", b("x_lim", true)) { put { putBoolean("x_lim", it) } }
                if (b("x_lim", true)) { Text("Ceiling: %.1f dBTP".format(f("x_ceil", -1f))); ESlider(f("x_ceil", -1f), { v -> put { putFloat("x_ceil", (v * 10).roundToInt() / 10f) } }, -3f..-0.1f, trackHeight = 24.dp, description = "Limiter ceiling") }
            }
        }
    }
}

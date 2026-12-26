@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.speedchanger

import android.content.SharedPreferences
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/** Live settings, written by the playback service and read on the audio thread. */
object Studio {
    @Volatile var on = false
    @Volatile var quality = 1
    @Volatile var fft = 4096
    @Volatile var reverbAfterSpeed = false
    @Volatile var reverb = 0.0
    @Volatile var master = DoubleArray(12)
    @Volatile var failed = false

    fun read(p: SharedPreferences, speed: Float) {
        on = p.getBoolean("x_studio", false) && !failed
        quality = p.getInt("x_lq", 1); fft = p.getInt("x_fft", 4096); reverbAfterSpeed = p.getBoolean("x_lpost", false)
        reverb = p.getInt("reverb", 0) / 100.0
        val m = masterArray(p, speed); if (!p.getBoolean("x_live", false)) m[0] = 0.0
        if (!m.contentEquals(master)) master = m
    }
}

/** Replaces Android's speed stage: reverb, vocoder, resampler and master all run in the same C++ graph as export. */
class StudioProcessor : BaseAudioProcessor() {
    @Volatile var active = false
    @Volatile var speed = 1f
    @Volatile var pitch = 1f
    private var handle = 0L
    private var signature: List<Any>? = null
    private var appliedReverb = -1.0
    private var appliedMaster: DoubleArray? = null
    private var pcm = ShortArray(0)

    override fun onConfigure(f: AudioProcessor.AudioFormat) =
        if (f.encoding == C.ENCODING_PCM_16BIT && f.channelCount <= 2) f else AudioProcessor.AudioFormat.NOT_SET

    private fun release() { if (handle != 0L) Native.liveDestroy(handle); handle = 0; signature = null; appliedReverb = -1.0; appliedMaster = null }
    override fun onFlush() = release()
    override fun onReset() = release()

    private fun engine(): Long {
        val m = Studio.master
        val sig = listOf<Any>(speed, pitch, Studio.quality, Studio.fft, Studio.reverbAfterSpeed, m[0], m[9])
        if (handle == 0L || sig != signature) {
            release(); signature = sig
            val sr = inputAudioFormat.sampleRate.toDouble(); val ch = inputAudioFormat.channelCount.toDouble()
            val cfg = doubleArrayOf(ch, sr, sr, 0.0, speed.toDouble(), pitch.toDouble(), Studio.quality.toDouble(), Studio.fft.toDouble(),
                Studio.reverb, if (Studio.reverbAfterSpeed) 0.0 else 1.0, 0.0, *m, 16.0, 1.0, 0.0)
            handle = Native.liveCreate(cfg)
        }
        if (appliedReverb != Studio.reverb || appliedMaster !== m) { appliedReverb = Studio.reverb; appliedMaster = m; Native.liveSet(handle, Studio.reverb, m) }
        return handle
    }

    private fun emit(data: ShortArray) {
        val out = replaceOutputBuffer(data.size * 2); for (s in data) out.putShort(s); out.flip()
    }

    override fun queueInput(input: ByteBuffer) {
        val bytes = input.remaining(); if (bytes == 0) return
        if (!active) { val out = replaceOutputBuffer(bytes); out.put(input); out.flip(); return }
        val n = bytes / 2; if (pcm.size < n) pcm = ShortArray(n)
        for (i in 0 until n) pcm[i] = input.short
        try { emit(Native.liveProcess(engine(), pcm, n / inputAudioFormat.channelCount, false)) }
        catch (e: Throwable) { Studio.failed = true; Studio.on = false; active = false; release() } // fall back to Android's engine
    }

    override fun onQueueEndOfStream() {
        if (active && handle != 0L) { emit(Native.liveProcess(handle, ShortArray(0), 0, true)); release() }
    }
}

@Composable
fun StudioEngineSettings() {
    val c = LocalContext.current; val p = remember { c.getSharedPreferences("s", 0) }
    var v by remember { mutableIntStateOf(0) }
    fun put(f: SharedPreferences.Editor.() -> Unit) { p.edit().apply(f).apply(); v++ }
    val on = v.let { p.getBoolean("x_studio", false) }
    @Composable fun chips(title: String, names: List<String>, sel: Int, set: (Int) -> Unit) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { names.forEachIndexed { i, n -> ToggleButton(sel == i, { set(i) }) { Text(n) } } }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text("Studio Engine", style = MaterialTheme.typography.titleMediumEmphasized)
            Text("Live playback through the same code as export. Uses more battery.", style = MaterialTheme.typography.bodyMedium) }
        Switch(on, { put { putBoolean("x_studio", it) }; Studio.failed = false })
    }
    if (on) {
        v.let {
            chips("Live quality", listOf("Fast", "High", "Mastering"), p.getInt("x_lq", 1)) { put { putInt("x_lq", it) } }
            val ffts = listOf(2048, 4096, 8192, 16384)
            chips("Vocoder FFT size", ffts.map { "$it" }, ffts.indexOf(p.getInt("x_fft", 4096))) { put { putInt("x_fft", ffts[it]) } }
            chips("Live reverb", listOf("Before speed", "After speed"), if (p.getBoolean("x_lpost", false)) 1 else 0) { put { putBoolean("x_lpost", it == 1) } }
        }
    }
}

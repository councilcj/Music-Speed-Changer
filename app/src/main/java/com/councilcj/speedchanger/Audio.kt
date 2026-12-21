package com.councilcj.speedchanger

import android.content.Context
import android.net.Uri
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import org.json.*
import java.io.File
import java.nio.ByteBuffer

/** Schroeder/Freeverb style reverb, shared by live playback and rendering. */
class Reverb(rate: Int, channels: Int) {
    private class Line(n: Int) { val b = FloatArray(n); var i = 0; var low = 0f }
    private val combs = Array(channels) { c -> intArrayOf(1116, 1188, 1277, 1356, 1422, 1491).map { Line((it + c * 23) * rate / 44100) } }
    private val passes = Array(channels) { c -> intArrayOf(556, 441, 341).map { Line((it + c * 23) * rate / 44100) } }
    fun process(c: Int, x: Float, amount: Float): Float {
        var y = 0f
        for (l in combs[c]) { val o = l.b[l.i]; l.low = o * 0.7f + l.low * 0.3f; l.b[l.i] = x * 0.1f + l.low * 0.84f; l.i = (l.i + 1) % l.b.size; y += o }
        for (l in passes[c]) { val o = l.b[l.i]; l.b[l.i] = y + o * 0.5f; l.i = (l.i + 1) % l.b.size; y = o - y }
        return x * (1f - amount * 0.3f) + y * amount
    }
}

fun addReverb(ch: Array<FloatArray>, rate: Int, amount: Float): Array<FloatArray> {
    if (amount <= 0f) return ch
    val r = Reverb(rate, ch.size)
    return Array(ch.size) { c -> FloatArray(ch[c].size + rate * 2) { i -> r.process(c, if (i < ch[c].size) ch[c][i] else 0f, amount) } }
}

class ReverbProcessor : BaseAudioProcessor() {
    @Volatile var amount = 0f
    private var fx: Reverb? = null
    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != androidx.media3.common.C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(f)
        return f
    }
    override fun onFlush() { fx = Reverb(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) }
    override fun queueInput(input: ByteBuffer) {
        val out = replaceOutputBuffer(input.remaining()); val n = inputAudioFormat.channelCount; val a = amount
        var c = 0
        while (input.remaining() >= 2) {
            val s = input.short
            out.putShort(if (a <= 0f) s else (fx!!.process(c, s / 32768f, a).coerceIn(-1f, 1f) * 32767).toInt().toShort())
            c = (c + 1) % n
        }
        out.flip()
    }
}

object Playlists {
    private fun file(c: Context) = File(c.filesDir, "playlists.json")
    fun load(c: Context): Map<String, List<String>> = runCatching {
        val o = JSONObject(file(c).readText())
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> List(a.length()) { a.getString(it) } } }
    }.getOrDefault(emptyMap())
    fun save(c: Context, m: Map<String, List<String>>) = file(c).writeText(JSONObject(m.mapValues { JSONArray(it.value) }).toString())
}

fun parseLrc(text: String): List<Pair<Long, String>> = text.lines().flatMap { line ->
    val stamps = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]").findAll(line).toList()
    val words = line.substring(stamps.lastOrNull()?.range?.last?.plus(1) ?: 0).trim()
    stamps.map { (it.groupValues[1].toLong() * 60000 + (it.groupValues[2].toFloat() * 1000).toLong()) to words }
}.sortedBy { it.first }

/** Looks for a .lrc with the same name beside a library song. */
fun sideLyrics(c: Context, uri: String): List<Pair<Long, String>> = runCatching {
    val u = Uri.parse(uri)
    val id = android.provider.DocumentsContract.getDocumentId(u).substringBeforeLast('.') + ".lrc"
    val l = android.provider.DocumentsContract.buildDocumentUriUsingTree(u, id)
    parseLrc(c.contentResolver.openInputStream(l)!!.bufferedReader().readText())
}.getOrDefault(emptyList())

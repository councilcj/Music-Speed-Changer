package com.councilcj.speedchanger

import android.content.Context
import android.media.*
import android.net.Uri
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class Pcm(val ch: Array<FloatArray>, val rate: Int)

private class Buf { var a = FloatArray(1 shl 18); var n = 0
    fun add(v: Float) { if (n == a.size) a = a.copyOf(n + n / 2); a[n++] = v } }

fun decode(c: Context, uri: Uri, progress: (Float) -> Unit): Pcm {
    val ex = MediaExtractor().apply { setDataSource(c, uri, null) }
    val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
    var f = ex.getTrackFormat(track); ex.selectTrack(track)
    val dur = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
    val codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(f, null, null, 0); codec.start()
    var rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); var n = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    var float = false; var out: Array<Buf>? = null
    val info = MediaCodec.BufferInfo(); var inDone = false
    try {
        while (true) {
            if (!inDone) { val i = codec.dequeueInputBuffer(10000); if (i >= 0) {
                val size = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                if (size < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                else { codec.queueInputBuffer(i, 0, size, ex.sampleTime, 0); ex.advance() } } }
            val o = codec.dequeueOutputBuffer(info, 10000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                f = codec.outputFormat; rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); n = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            } else if (o >= 0) {
                val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()); b.position(info.offset); b.limit(info.offset + info.size)
                val dst = out ?: Array(min(n, 2)) { Buf() }.also { out = it }
                val bytes = if (float) 4 else 2
                while (b.remaining() >= bytes * n) for (k in 0 until n) {
                    val v = if (float) b.float else b.short / 32768f
                    if (k < dst.size) dst[k].add(v) }
                codec.releaseOutputBuffer(o, false)
                if (dur > 0) progress((info.presentationTimeUs.toFloat() / dur).coerceIn(0f, 1f))
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    } finally { codec.release(); ex.release() }
    return Pcm(out!!.map { it.a.copyOf(it.n) }.toTypedArray(), rate)
}

/** Windowed-sinc resampler. step = input samples consumed per output sample. */
fun resample(x: FloatArray, step: Double, progress: (Float) -> Unit = {}): FloatArray {
    if (abs(step - 1.0) < 1e-9) return x
    val taps = 32; val res = 512; val cut = min(1.0, 1.0 / step) * 0.97
    val table = FloatArray(taps * res + 2) { i ->
        val t = i.toDouble() / res; if (t >= taps) 0f else {
            val s = if (t == 0.0) 1.0 else sin(PI * cut * t) / (PI * cut * t)
            val w = 0.42 + 0.5 * cos(PI * t / taps) + 0.08 * cos(2 * PI * t / taps)
            (cut * s * w).toFloat() } }
    val out = FloatArray((x.size / step).toInt())
    for (i in out.indices) {
        val p = i * step; val c = p.toInt(); var sum = 0f
        for (j in max(0, c - taps + 1)..min(x.size - 1, c + taps)) {
            val d = abs(p - j) * res; val k = d.toInt()
            if (k < taps * res) sum += x[j] * (table[k] + (table[k + 1] - table[k]) * (d - k).toFloat()) }
        out[i] = sum
        if (i and 65535 == 0) progress(i.toFloat() / out.size)
    }
    return out
}

private fun fft(re: DoubleArray, im: DoubleArray, inv: Boolean) {
    val n = re.size; var j = 0
    for (i in 1 until n) { var bit = n shr 1
        while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j or bit
        if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } } }
    var len = 2
    while (len <= n) { val a = (if (inv) 2 else -2) * PI / len; val wr = cos(a); val wi = sin(a)
        for (i in 0 until n step len) { var cr = 1.0; var ci = 0.0
            for (k in 0 until len / 2) { val u = i + k; val v = u + len / 2
                val tr = re[v] * cr - im[v] * ci; val ti = re[v] * ci + im[v] * cr
                re[v] = re[u] - tr; im[v] = im[u] - ti; re[u] += tr; im[u] += ti
                cr = (cr * wr - ci * wi).also { ci = cr * wi + ci * wr } } }
        len = len shl 1 }
}

/** Phase vocoder with identity phase locking. Phase comes from the mid signal so stereo stays intact. */
fun stretch(ch: Array<FloatArray>, factor: Double, progress: (Float) -> Unit): Array<FloatArray> {
    if (abs(factor - 1.0) < 1e-6) return ch
    val n = 4096; val half = n / 2; val hs = n / 8; val ha = hs / factor
    val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }
    val len = ch[0].size; val outLen = (len * factor).toInt()
    val out = Array(ch.size) { FloatArray(outLen) }; val norm = FloatArray(outLen)
    val re = Array(ch.size) { DoubleArray(n) }; val im = Array(ch.size) { DoubleArray(n) }
    val mag = DoubleArray(half + 1); val ph = DoubleArray(half + 1); val last = DoubleArray(half + 1)
    val syn = DoubleArray(half + 1); val rot = DoubleArray(half + 1); val peaks = IntArray(half + 1)
    var prevPos = 0; var frame = 0
    while (true) {
        val start = frame * hs - half; if (start >= outLen) break
        val pos = (frame * ha - half / factor).roundToInt()
        for (c in ch.indices) { for (i in 0 until n) { val s = pos + i; re[c][i] = if (s in 0 until len) ch[c][s] * win[i] else 0.0; im[c][i] = 0.0 }
            fft(re[c], im[c], false) }
        for (k in 0..half) { var r = 0.0; var m = 0.0; for (c in ch.indices) { r += re[c][k]; m += im[c][k] }
            mag[k] = hypot(r, m); ph[k] = atan2(m, r) }
        var count = 0
        for (k in 2..half - 2) if (mag[k] > mag[k - 1] && mag[k] > mag[k - 2] && mag[k] >= mag[k + 1] && mag[k] >= mag[k + 2]) peaks[count++] = k
        val hop = pos - prevPos
        for (p in 0 until count) { val k = peaks[p]; val w = 2 * PI * k / n
            var d = ph[k] - last[k] - w * hop; d -= 2 * PI * round(d / (2 * PI))
            val target = if (frame == 0 || hop == 0) ph[k] else syn[k] + (w + d / hop) * hs
            val from = if (p == 0) 0 else (peaks[p - 1] + k) / 2 + 1
            val to = if (p == count - 1) half else (k + peaks[p + 1]) / 2
            for (b in from..to) rot[b] = target - ph[k] }
        if (count == 0) rot.fill(0.0)
        for (k in 0..half) { syn[k] = ph[k] + rot[k]; last[k] = ph[k] }
        for (c in ch.indices) {
            for (k in 0..half) { val cr = cos(rot[k]); val ci = sin(rot[k]); val r = re[c][k]; val m = im[c][k]
                re[c][k] = r * cr - m * ci; im[c][k] = r * ci + m * cr
                if (k in 1 until half) { re[c][n - k] = re[c][k]; im[c][n - k] = -im[c][k] } }
            fft(re[c], im[c], true)
            for (i in 0 until n) { val t = start + i; if (t in 0 until outLen) out[c][t] += (re[c][i] / n * win[i]).toFloat() } }
        for (i in 0 until n) { val t = start + i; if (t in 0 until outLen) norm[t] += (win[i] * win[i]).toFloat() }
        prevPos = pos; frame++
        if (frame and 63 == 0) progress((start.toFloat() / outLen).coerceIn(0f, 1f))
    }
    for (c in out) for (i in c.indices) if (norm[i] > 1e-6f) c[i] /= norm[i]
    return out
}

fun writeWav(os: OutputStream, ch: Array<FloatArray>, rate: Int, bits: Int, normalize: Boolean) {
    var peak = 1e-9f; for (c in ch) for (v in c) peak = max(peak, abs(v))
    val gain = if (normalize || peak > 1f) 0.989f / peak else 1f
    val bytes = bits / 8; val data = ch[0].size * ch.size * bytes
    val b = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1)
        .putShort(ch.size.toShort()).putInt(rate).putInt(rate * ch.size * bytes).putShort((ch.size * bytes).toShort())
        .putShort(bits.toShort()).put("data".toByteArray()).putInt(data)
    val max = (1 shl (bits - 1)) - 1
    for (i in ch[0].indices) for (c in ch) {
        if (b.remaining() < 4) { os.write(b.array(), 0, b.position()); b.clear() }
        val s = (c[i] * gain * max).roundToInt().coerceIn(-max - 1, max)
        for (k in 0 until bytes) b.put((s shr (8 * k)).toByte())
    }
    os.write(b.array(), 0, b.position())
}

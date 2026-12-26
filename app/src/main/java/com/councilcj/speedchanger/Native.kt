package com.councilcj.speedchanger

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.*
import java.nio.ByteBuffer

fun interface Progress { fun onProgress(p: Float) }

/** JNI bridge to the shared C++ DSP core (app/src/main/cpp). */
object Native {
    init { System.loadLibrary("studio") }
    external fun create(cfg: DoubleArray, spoolPath: String): Long
    external fun push(h: Long, interleaved: FloatArray, frames: Int): Boolean
    external fun finish(h: Long): Boolean
    external fun finalizeWav(h: Long, path: String, progress: Progress): Boolean
    external fun cancel(h: Long)
    external fun destroy(h: Long)
    external fun sniff(fd: Int): Int
    external fun rewriteHeader(inFd: Int, outFd: Int, rate: Int): Int
    external fun masterCreate(sampleRate: Int, channels: Int): Long
    external fun masterSet(h: Long, params: DoubleArray)
    external fun masterProcess(h: Long, pcm: ShortArray, frames: Int)
    external fun masterDestroy(h: Long)
    external fun liveCreate(cfg: DoubleArray): Long
    external fun liveProcess(h: Long, pcm: ShortArray, frames: Int, end: Boolean): ShortArray
    external fun liveSet(h: Long, reverb: Double, master: DoubleArray)
    external fun liveDestroy(h: Long)
}

/** enabled, auto, hpf, mud, air, low, pres, ms, sHpf, limiter, ceiling, speed */
fun masterArray(p: SharedPreferences, speed: Float) = doubleArrayOf(
    if (p.getBoolean("x_master", false)) 1.0 else 0.0, if (p.getBoolean("x_auto", true)) 1.0 else 0.0,
    p.getFloat("x_hpf", 0f).toDouble(), p.getFloat("x_mud", 0f).toDouble(), p.getFloat("x_air", 0f).toDouble(),
    p.getFloat("x_low", 0f).toDouble(), p.getFloat("x_pres", 0f).toDouble(), if (p.getBoolean("x_ms", false)) 1.0 else 0.0,
    p.getFloat("x_shpf", 100f).toDouble(), if (p.getBoolean("x_lim", true)) 1.0 else 0.0, p.getFloat("x_ceil", -1f).toDouble(), speed.toDouble())

/** Live master compensation, running the same native code as the export. */
class MasterProcessor : BaseAudioProcessor() {
    @Volatile var params: DoubleArray? = null
    private var handle = 0L
    private var applied: DoubleArray? = null
    private var pcm = ShortArray(0)
    override fun onConfigure(f: AudioProcessor.AudioFormat) =
        if (f.encoding == C.ENCODING_PCM_16BIT && f.channelCount <= 2) f else AudioProcessor.AudioFormat.NOT_SET
    override fun onFlush() { release() }
    override fun onReset() { release() }
    private fun release() { if (handle != 0L) Native.masterDestroy(handle); handle = 0; applied = null }
    override fun queueInput(input: ByteBuffer) {
        val bytes = input.remaining(); if (bytes == 0) return
        val out = replaceOutputBuffer(bytes); val p = params
        if (p == null) { out.put(input); out.flip(); return }
        val n = bytes / 2; val ch = inputAudioFormat.channelCount
        if (pcm.size < n) pcm = ShortArray(n)
        for (i in 0 until n) pcm[i] = input.short
        if (handle == 0L) handle = Native.masterCreate(inputAudioFormat.sampleRate, ch)
        if (applied !== p) { Native.masterSet(handle, p); applied = p }
        Native.masterProcess(handle, pcm, n / ch)
        for (i in 0 until n) out.putShort(pcm[i])
        out.flip()
    }
}

/** reverb (pre-speed, as before) -> Sonic speed/pitch -> master compensation. */
class StudioChain(pre: AudioProcessor, post: AudioProcessor) : AudioProcessorChain {
    private val sonic = SonicAudioProcessor()
    private val studio = StudioProcessor()
    private val all = arrayOf(pre, sonic, studio, post)
    override fun getAudioProcessors(): Array<AudioProcessor> = all
    // Exactly one of the two speed stages is engaged.
    override fun applyPlaybackParameters(p: PlaybackParameters): PlaybackParameters {
        val useStudio = Studio.on
        studio.active = useStudio; studio.speed = p.speed; studio.pitch = p.pitch
        sonic.setSpeed(if (useStudio) 1f else p.speed); sonic.setPitch(if (useStudio) 1f else p.pitch)
        return p
    }
    override fun applySkipSilenceEnabled(enabled: Boolean) = false
    override fun getMediaDuration(playoutDuration: Long) =
        if (studio.active) (playoutDuration * studio.speed.toDouble()).toLong() else sonic.getMediaDuration(playoutDuration)
    override fun getSkippedOutputFrameCount() = 0L
}

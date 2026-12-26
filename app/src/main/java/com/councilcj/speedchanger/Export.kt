package com.councilcj.speedchanger

import android.app.*
import android.content.*
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import androidx.compose.runtime.*
import java.io.File
import java.nio.ByteOrder
import kotlin.math.min

/** cfg layout matches jni.cpp create(); channels and source rate are filled in once the decoder reports them. */
class ExportJob(val src: Uri, val dst: Uri, val cfg: DoubleArray, val varispeedRate: Int, val bitExactHeader: Boolean, val targetRate: Int)

object ExportState {
    var running by mutableStateOf(false); var progress by mutableFloatStateOf(0f)
    var stage by mutableStateOf(""); var eta by mutableStateOf(""); var message by mutableStateOf<String?>(null)
    @Volatile var job: ExportJob? = null
    @Volatile var cancel = false
    @Volatile var handle = 0L
    fun stop() { cancel = true; synchronized(this) { if (handle != 0L) Native.cancel(handle) } }
}

private class Cancelled : Exception()

/** Streaming decode: fixed 65,536-frame float blocks, never the whole file. */
private fun decodeStream(c: Context, uri: Uri, progress: (Float) -> Unit, block: (FloatArray, Int, Int, Int) -> Unit) {
    val ex = MediaExtractor().apply { setDataSource(c, uri, null) }
    val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
    var f = ex.getTrackFormat(track); ex.selectTrack(track)
    val dur = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
    val codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
    var rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); var n = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); var float = false
    val frames = 65536; var buf = FloatArray(0); var fill = 0
    try {
        codec.configure(f, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo(); var inDone = false
        while (true) {
            if (ExportState.cancel) throw Cancelled()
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
                val ch = min(n, 2); if (buf.isEmpty()) buf = FloatArray(frames * ch)
                val bytes = if (float) 4 else 2
                while (b.remaining() >= bytes * n) {
                    for (k in 0 until n) { val v = if (float) b.float else b.short / 32768f; if (k < ch) buf[fill * ch + k] = v }
                    if (++fill == frames) { block(buf, fill, rate, ch); fill = 0 }
                }
                codec.releaseOutputBuffer(o, false)
                if (dur > 0) progress((info.presentationTimeUs.toFloat() / dur).coerceIn(0f, 1f))
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        if (fill > 0) block(buf, fill, rate, min(n, 2))
    } finally { codec.release(); ex.release() }
}

class ExportService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private var started = 0L

    private fun note(p: Int): Notification {
        val cancel = PendingIntent.getService(this, 9, Intent(this, ExportService::class.java).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "export").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Rendering your track")
            .setContentText(ExportState.eta).setProgress(100, p, false).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build()).build()
    }
    private var lastPost = 0L
    private fun report(p: Float, stage: String) {
        ExportState.progress = p; ExportState.stage = stage
        val now = SystemClock.elapsedRealtime(); if (now - lastPost < 400) return; lastPost = now
        if (p > 0.03f) { val s = ((now - started) / p * (1 - p) / 1000).toLong(); ExportState.eta = "About %d:%02d left".format(s / 60, s % 60) }
        nm.notify(77, note((p * 100).toInt()))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel") { ExportState.stop(); return START_NOT_STICKY }
        val job = ExportState.job ?: return START_NOT_STICKY.also { stopSelf() }
        ExportState.job = null
        nm.createNotificationChannel(NotificationChannel("export", "Exports", NotificationManager.IMPORTANCE_LOW))
        startForeground(77, note(0))
        ExportState.running = true; ExportState.cancel = false; ExportState.message = null; ExportState.eta = ""; started = SystemClock.elapsedRealtime()
        RootHelper.update(this, false)
        val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "speed:export").apply { acquire(6 * 3600_000L) }
        Thread {
            var result: String
            try { run(job); result = "Saved your new track" }
            catch (e: Throwable) {
                runCatching { DocumentsContract.deleteDocument(contentResolver, job.dst) }
                result = if (e is Cancelled || ExportState.cancel) "Render cancelled" else "Render failed: ${e.message}"
            } finally { File(cacheDir, "render.f32").delete(); File(cacheDir, "render.wav").delete(); if (wake.isHeld) wake.release() }
            ExportState.message = result; ExportState.running = false
            RootHelper.update(this, false)
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    private fun run(job: ExportJob) {
        // 1. Header-only varispeed: every audio byte copied untouched.
        if (job.bitExactHeader) {
            report(0.05f, "Rewriting header")
            val rc = contentResolver.openFileDescriptor(job.src, "r")!!.use { i ->
                contentResolver.openFileDescriptor(job.dst, "wt")!!.use { o -> Native.rewriteHeader(i.fd, o.fd, job.varispeedRate) } }
            if (rc == 0) return
            if (rc == -2) error("FLAC can't store a rate above 1,048,575 Hz")
            // unusual file layout: fall through and write the decoded samples into a WAV instead
        }
        val spool = File(cacheDir, "render.f32"); val tmp = File(cacheDir, "render.wav"); var h = 0L
        try {
            decodeStream(this, job.src, { report(it * 0.85f, "Processing") }) { pcm, frames, rate, ch ->
                if (h == 0L) {
                    val cfg = job.cfg.copyOf(); cfg[0] = ch.toDouble(); cfg[1] = rate.toDouble()
                    cfg[2] = (if (job.varispeedRate > 0 || job.targetRate == 0) rate else job.targetRate).toDouble()
                    cfg[3] = job.varispeedRate.toDouble()
                    h = Native.create(cfg, spool.path); check(h != 0L) { "Couldn't create the temporary file" }
                    synchronized(ExportState) { ExportState.handle = h }
                }
                if (!Native.push(h, pcm, frames)) { if (ExportState.cancel) throw Cancelled(); error("Not enough free storage") }
            }
            check(h != 0L) { "No audio found in that file" }
            if (!Native.finish(h)) { if (ExportState.cancel) throw Cancelled(); error("Not enough free storage") }
            if (!Native.finalizeWav(h, tmp.path) { report(0.85f + it * 0.12f, "Writing WAV") }) { if (ExportState.cancel) throw Cancelled(); error("Couldn't write the file") }
            spool.delete()
            val total = tmp.length().coerceAtLeast(1); var done = 0L
            contentResolver.openOutputStream(job.dst, "wt")!!.use { out -> tmp.inputStream().use { input ->
                val b = ByteArray(1 shl 20)
                while (true) { if (ExportState.cancel) throw Cancelled(); val k = input.read(b); if (k < 0) break; out.write(b, 0, k); done += k; report(0.97f + 0.03f * done / total, "Saving") }
            } }
        } finally { synchronized(ExportState) { ExportState.handle = 0 }; if (h != 0L) Native.destroy(h) }
    }
}

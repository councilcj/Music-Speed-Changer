package com.councilcj.speedchanger

import android.app.PendingIntent
import android.content.Intent
import android.os.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var main: ExoPlayer
    private lateinit var tail: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    private enum class Fade { IDLE, WAITING, FADING }
    private var fade = Fade.IDLE
    private var fadeStart = 0L; private var fadeMs = 0L; private var waitStart = 0L; private var lastTick = 0L
    private var internalSeek = false
    private val reverbTail = ReverbProcessor()
    private val masterMain = MasterProcessor()
    private val masterTail = MasterProcessor()

    private var eq: android.media.audiofx.Equalizer? = null
    private var bass: android.media.audiofx.BassBoost? = null
    private var fx = -1 to -1

    private val reverb = ReverbProcessor()
    private var ticks = 0
    private var rootTicks = 0

    private val tick = object : Runnable { override fun run() {
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        val sleep = prefs.getLong("sleepAt", 0)
        if (sleep > 0 && System.currentTimeMillis() >= sleep) { main.pause(); prefs.edit().remove("sleepAt").apply() }
        val want = prefs.getInt("eq", 0) to prefs.getInt("bass", 0)
        if (want != fx) { fx = want
            runCatching { eq?.let { q -> if (want.first > 0) q.usePreset((want.first - 1).toShort()); q.enabled = want.first > 0 } }
            runCatching { bass?.let { b -> b.setStrength((want.second * 333).toShort()); b.enabled = want.second > 0 } } }
        val wasStudio = Studio.on
        Studio.read(prefs, main.playbackParameters.speed)
        // switching engines needs a pipeline flush; a seek to the same spot does that
        if (wasStudio != Studio.on && main.mediaItemCount > 0) main.seekTo(main.currentPosition)
        reverb.amount = if (Studio.on) 0f else prefs.getInt("reverb", 0) / 100f   // the Studio graph has its own reverb
        val a = prefs.getLong("a", -1); val b = prefs.getLong("b", -1)
        if (a >= 0 && b > a && main.currentPosition >= b) main.seekTo(a)
        if (main.isPlaying && ++ticks >= 25) { ticks = 0; val st = getSharedPreferences("stats", MODE_PRIVATE)
            st.edit().putLong("seconds", st.getLong("seconds", 0) + 1).apply() }
        val cross = prefs.getInt("crossfade", 0) * 1000L
        val now = SystemClock.elapsedRealtime(); val dt = now - lastTick; lastTick = now
        reverbTail.amount = reverb.amount
        if (++rootTicks >= 125) { rootTicks = 0; RootHelper.update(this@PlaybackService, main.isPlaying) }
        val live = if (!Studio.on && prefs.getBoolean("x_master", false) && prefs.getBoolean("x_live", false)) masterArray(prefs, main.playbackParameters.speed) else null
        if (live == null) { masterMain.params = null; masterTail.params = null }
        else if (masterMain.params?.contentEquals(live) != true) { masterMain.params = live; masterTail.params = live }
        when (fade) {
            Fade.IDLE -> {
                // Gentle volume ramp for the last seconds of a sleep timer.
                val left = if (sleep > 0) sleep - System.currentTimeMillis() else Long.MAX_VALUE
                val v = if (left < 8000) (left / 8000f).coerceIn(0f, 1f) else 1f
                if (main.volume != v) main.volume = v
                if (cross > 0 && main.isPlaying && main.mediaItemCount > 1 && main.hasNextMediaItem() && main.duration > cross * 3
                    && main.repeatMode != Player.REPEAT_MODE_ONE) {
                    val rem = ((main.duration - main.currentPosition) / main.playbackParameters.speed).toLong()
                    if (rem in 150..(cross + LEAD)) begin(main.currentMediaItem!!, main.currentPosition, cross, true)
                }
            }
            Fade.WAITING -> {
                // Hold the old song at full volume until the new one is genuinely producing sound.
                if ((main.playbackState == Player.STATE_READY && main.isPlaying) || now - waitStart > 1500) { fade = Fade.FADING; fadeStart = now }
                else if (!main.playWhenReady) waitStart += dt
            }
            Fade.FADING -> {
                if (!main.playWhenReady) fadeStart += dt      // paused: freeze the fade
                if (tail.playWhenReady != main.playWhenReady) tail.playWhenReady = main.playWhenReady
                if (tail.playbackParameters != main.playbackParameters) tail.playbackParameters = main.playbackParameters
                val t = ((now - fadeStart).toFloat() / fadeMs).coerceIn(0f, 1f)
                val (o, i) = gains(t, prefs.getInt("xcurve", 0))
                tail.volume = o; main.volume = i
                if (t >= 1f || main.playbackState == Player.STATE_ENDED) endFade()
            }
        }
        handler.postDelayed(this, if (fade == Fade.IDLE) 40 else 16)
    } }

    private fun gains(t: Float, curve: Int): Pair<Float, Float> {
        fun smooth(x: Float) = x * x * (3 - 2 * x)
        val h = Math.PI.toFloat() / 2
        return when (curve) {
            1 -> (1 - t) to t
            2 -> smooth(t).let { kotlin.math.cos(it * h) to kotlin.math.sin(it * h) }
            3 -> (1 - smooth((t * 2).coerceAtMost(1f))) to smooth(((t - 0.5f) * 2).coerceAtLeast(0f))
            else -> kotlin.math.cos(t * h) to kotlin.math.sin(t * h)
        }
    }

    /** Hands the song that was playing to the second player and fades it out under the new one. */
    private fun begin(old: MediaItem, pos: Long, length: Long, advance: Boolean) {
        if (fade != Fade.IDLE) endFade()
        tail.setMediaItem(old, pos)
        tail.playbackParameters = main.playbackParameters
        tail.volume = 1f; tail.prepare(); tail.play()
        main.volume = 0f
        fadeMs = length.coerceAtMost((main.duration.takeIf { it > 0 } ?: length) / 3).coerceAtLeast(300)
        waitStart = SystemClock.elapsedRealtime(); lastTick = waitStart; fade = Fade.WAITING
        if (advance) { internalSeek = true; main.seekToNextMediaItem(); internalSeek = false }
    }

    private fun endFade() { fade = Fade.IDLE; main.volume = 1f; tail.volume = 0f; tail.stop(); tail.clearMediaItems() }

    companion object { const val LEAD = 300L }

    override fun onCreate() {
        super.onCreate()
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val factory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, float: Boolean, params: Boolean) =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).setAudioProcessorChain(StudioChain(reverb, masterMain)).build()
        }
        main = ExoPlayer.Builder(this, factory).setAudioAttributes(attrs, true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL).build()
        val tailFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, float: Boolean, params: Boolean) =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).setAudioProcessorChain(StudioChain(reverbTail, masterTail)).build()
        }
        tail = ExoPlayer.Builder(this, tailFactory).setAudioAttributes(attrs, false).build()
        val sid = (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).generateAudioSessionId()
        main.audioSessionId = sid; tail.audioSessionId = sid
        eq = runCatching { android.media.audiofx.Equalizer(0, sid) }.getOrNull()
        bass = runCatching { android.media.audiofx.BassBoost(0, sid) }.getOrNull()
        getSharedPreferences("s", MODE_PRIVATE).edit().putInt("sid", sid).remove("a").remove("b").apply()
        main.addListener(object : Player.Listener {
            override fun onMediaItemTransition(m: MediaItem?, reason: Int) {
                getSharedPreferences("s", MODE_PRIVATE).edit().remove("a").remove("b").apply()
                m ?: return
                val st = getSharedPreferences("stats", MODE_PRIVATE)
                val k = "p:" + (m.mediaMetadata.title?.toString() ?: m.mediaId.substringAfterLast('/'))
                st.edit().putInt(k, st.getInt(k, 0) + 1).apply()
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (internalSeek || reason != Player.DISCONTINUITY_REASON_SEEK) return
                val prefs = getSharedPreferences("s", MODE_PRIVATE); val cross = prefs.getInt("crossfade", 0) * 1000L
                if (old.mediaItemIndex != new.mediaItemIndex && old.mediaItem != null) {
                    if (cross > 0 && prefs.getInt("xskip", 1) == 1 && main.playWhenReady && old.positionMs > 1500)
                        begin(old.mediaItem!!, old.positionMs, cross.coerceAtMost(5000), false)
                    else if (fade != Fade.IDLE) endFade()
                } else if (fade != Fade.IDLE) endFade()    // seeking inside a song cancels any fade
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { RootHelper.update(this@PlaybackService, isPlaying) }
            override fun onEvents(p: Player, events: Player.Events) = PlayerWidget.push(this@PlaybackService, p)
        })
        val saved = getSharedPreferences("s", MODE_PRIVATE)
        Studio.failed = false
        Studio.read(saved, saved.getFloat("speed", 1f))
        main.playbackParameters = PlaybackParameters(saved.getFloat("speed", 1f), saved.getFloat("pitch", 1f))
        main.repeatMode = Player.REPEAT_MODE_ALL
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, main).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>) =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList())
        }).build()
        handler.post(tick)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) { "toggle" -> if (main.isPlaying) main.pause() else main.play()
            "next" -> main.seekToNext(); "prev" -> main.seekToPrevious() }
        return super.onStartCommand(intent, flags, startId)
    }
    override fun onGetSession(c: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: Intent?) { if (!main.playWhenReady || main.mediaItemCount == 0) stopSelf() }
    override fun onDestroy() { RootHelper.update(this, false); handler.removeCallbacks(tick); session?.release(); eq?.release(); bass?.release(); main.release(); tail.release(); super.onDestroy() }
}

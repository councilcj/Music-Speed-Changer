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
    private var fadeStart = 0L
    private var fadeMs = 0L

    private var eq: android.media.audiofx.Equalizer? = null
    private var bass: android.media.audiofx.BassBoost? = null
    private var fx = -1 to -1

    private val reverb = ReverbProcessor()
    private var ticks = 0

    private val tick = object : Runnable { override fun run() {
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        val sleep = prefs.getLong("sleepAt", 0)
        if (sleep > 0 && System.currentTimeMillis() >= sleep) { main.pause(); prefs.edit().remove("sleepAt").apply() }
        val want = prefs.getInt("eq", 0) to prefs.getInt("bass", 0)
        if (want != fx) { fx = want
            runCatching { eq?.let { q -> if (want.first > 0) q.usePreset((want.first - 1).toShort()); q.enabled = want.first > 0 } }
            runCatching { bass?.let { b -> b.setStrength((want.second * 333).toShort()); b.enabled = want.second > 0 } } }
        reverb.amount = prefs.getInt("reverb", 0) / 100f
        val a = prefs.getLong("a", -1); val b = prefs.getLong("b", -1)
        if (a >= 0 && b > a && main.currentPosition >= b) main.seekTo(a)
        if (main.isPlaying && ++ticks >= 25) { ticks = 0; val st = getSharedPreferences("stats", MODE_PRIVATE)
            st.edit().putLong("seconds", st.getLong("seconds", 0) + 1).apply() }
        val cross = prefs.getInt("crossfade", 0) * 1000L
        if (fadeMs > 0) {
            val t = ((SystemClock.elapsedRealtime() - fadeStart).toFloat() / fadeMs).coerceIn(0f, 1f)
            main.volume = kotlin.math.sin(t * Math.PI / 2).toFloat()
            tail.volume = kotlin.math.cos(t * Math.PI / 2).toFloat()
            if (t >= 1f || !main.isPlaying && main.playbackState != Player.STATE_BUFFERING) stopFade()
        } else if (cross > 0 && main.isPlaying && main.duration > cross * 2 && main.hasNextMediaItem()
            && main.repeatMode != Player.REPEAT_MODE_ONE) {
            val left = ((main.duration - main.currentPosition) / main.playbackParameters.speed).toLong()
            if (left in 200..cross) {
                tail.setMediaItem(main.currentMediaItem!!, main.currentPosition)
                tail.playbackParameters = main.playbackParameters
                tail.volume = 1f; tail.prepare(); tail.play()
                main.volume = 0f; main.seekToNextMediaItem()
                fadeStart = SystemClock.elapsedRealtime(); fadeMs = left
            }
        }
        handler.postDelayed(this, 40)
    } }

    private fun stopFade() { fadeMs = 0; main.volume = 1f; tail.stop(); tail.clearMediaItems() }

    override fun onCreate() {
        super.onCreate()
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val factory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, float: Boolean, params: Boolean) =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(reverb)).build()
        }
        main = ExoPlayer.Builder(this, factory).setAudioAttributes(attrs, true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL).build()
        tail = ExoPlayer.Builder(this).setAudioAttributes(attrs, false).build()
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
            override fun onEvents(p: Player, events: Player.Events) = PlayerWidget.push(this@PlaybackService, p)
        })
        val saved = getSharedPreferences("s", MODE_PRIVATE)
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
    override fun onDestroy() { handler.removeCallbacks(tick); session?.release(); eq?.release(); bass?.release(); main.release(); tail.release(); super.onDestroy() }
}

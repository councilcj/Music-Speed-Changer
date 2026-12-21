package com.councilcj.speedchanger

import android.app.PendingIntent
import android.appwidget.*
import android.content.*
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import androidx.media3.common.Player

class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = push(c, null)
    companion object {
        fun push(c: Context, p: Player?) {
            val v = RemoteViews(c.packageName, R.layout.widget)
            v.setTextViewText(R.id.title, p?.mediaMetadata?.title ?: "Speed Changer")
            v.setTextViewText(R.id.artist, p?.mediaMetadata?.artist ?: "Tap to open")
            v.setImageViewResource(R.id.play, if (p?.isPlaying == true) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            val art = p?.mediaMetadata?.artworkData?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 4 }) }
            if (art != null) v.setImageViewBitmap(R.id.art, art) else v.setImageViewResource(R.id.art, android.R.drawable.ic_media_play)
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.root, open)
            listOf(R.id.prev to "prev", R.id.play to "toggle", R.id.next to "next").forEachIndexed { i, (id, a) ->
                v.setOnClickPendingIntent(id, if (p == null) open else
                    PendingIntent.getService(c, i + 1, Intent(c, PlaybackService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)) }
            AppWidgetManager.getInstance(c).updateAppWidget(ComponentName(c, PlayerWidget::class.java), v)
        }
    }
}

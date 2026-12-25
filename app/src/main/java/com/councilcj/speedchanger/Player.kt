@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.councilcj.speedchanger

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player

fun favorites(c: Context): Set<String> = c.getSharedPreferences("s", 0).getStringSet("fav", emptySet())!!.toSet()
private fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
fun NowPlaying(player: Player, set: Settings, track: Track?, playing: Boolean, pos: Float, speed: Float,
               modifier: Modifier, onSeek: (Float) -> Unit, onOpen: () -> Unit, onTune: () -> Unit) {
    val c = LocalContext.current; val cs = MaterialTheme.colorScheme; val calm = set.reduce == 1
    var favs by remember { mutableStateOf(favorites(c)) }
    var shuffle by remember { mutableStateOf(player.shuffleModeEnabled) }
    var repeat by remember { mutableIntStateOf(player.repeatMode) }
    var queue by remember { mutableStateOf(false) }; var party by remember { mutableStateOf(false) }
    var viz by remember { mutableStateOf(false) }; var lyrics by remember { mutableStateOf(false) }
    var loopA by remember(track?.uri) { mutableLongStateOf(-1) }; var looping by remember(track?.uri) { mutableStateOf(false) }
    if (viz) VisualizerScreen { viz = false }
    if (lyrics) LyricsSheet(player) { lyrics = false }
    fun favorite() { val id = player.currentMediaItem?.mediaId ?: return
        favs = if (id in favs) favs - id else favs + id
        c.getSharedPreferences("s", 0).edit().putStringSet("fav", favs).apply() }
    fun toggle() { if (playing) player.pause() else { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() } }
    fun loopTap() {
        val p = c.getSharedPreferences("s", 0).edit()
        if (looping) { p.remove("a").remove("b"); looping = false; loopA = -1 }
        else if (loopA < 0) loopA = player.currentPosition
        else if (player.currentPosition > loopA + 500) { p.putLong("a", loopA).putLong("b", player.currentPosition); looping = true }
        p.apply()
    }
    val artColor = remember(track?.art) { track?.art?.let { Color(android.graphics.Bitmap.createScaledBitmap(it.asAndroidBitmap(), 1, 1, true).getPixel(0, 0)) } }
    val halo by animateColorAsState((artColor ?: cs.primary).copy(alpha = 0.55f * set.gradient / 100f), tween(900), label = "halo")

    BoxWithConstraints(modifier.fillMaxSize()) {
        val art = minOf(maxWidth - 32.dp, minOf(maxWidth - 72.dp, maxHeight * 0.40f) * (set.artSize / 100f))
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 20.dp, vertical = 8.dp),
            Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconButton(onOpen) { Icon(Icons.Rounded.FileOpen, "Open a file") }
                AssistChip(onTune, { Text(if (party) "Party time 🎉" else if (speed == 2f) "Chipmunk mode 🐿️" else "%.2f×".format(speed)) },
                    leadingIcon = { Icon(Icons.Rounded.Speed, null, Modifier.size(18.dp)) })
                IconButton({ queue = true }) { Icon(Icons.Rounded.QueueMusic, "Queue") }
            }
            val spin = remember { Animatable(0f) }
            LaunchedEffect(playing, speed, set.spin, set.spinSecs, party, calm) { while (playing && (set.spin == 1 || party) && !calm) spin.animateTo(spin.value + 360f, tween(if (party) 900 else (set.spinSecs * 1000 / speed).toInt(), easing = LinearEasing)) }
            val scale by animateFloatAsState(if (playing || calm) 1f else 0.88f, spring(0.45f, 300f), label = "art")
            var drag by remember { mutableFloatStateOf(0f) }
            val shape = listOf(MaterialShapes.Cookie12Sided, MaterialShapes.Circle, MaterialShapes.Clover8Leaf, MaterialShapes.Sunny, MaterialShapes.Square)[set.shape].toShape()
            Box(Modifier.size(art * 1.25f), Alignment.Center) {
                Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(halo, Color.Transparent))))
                AnimatedContent(track, transitionSpec = { (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 1.2f) + fadeOut()) }, label = "track") { t ->
                    Box(Modifier.size(art).scale(scale).offset { IntOffset((drag / 3).toInt(), 0) }.rotate(spin.value).clip(shape).background(cs.tertiaryContainer)
                        .pointerInput(Unit) { detectHorizontalDragGestures(onDragEnd = { if (drag < -150) player.seekToNext() else if (drag > 150) player.seekToPrevious(); drag = 0f }) { _, d -> drag += d } }
                        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { favorite() }) }, Alignment.Center) {
                        t?.art?.let { Image(it, "Cover art", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            ?: Icon(Icons.Rounded.MusicNote, null, Modifier.size(96.dp), cs.onTertiaryContainer)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconToggleButton(shuffle, { shuffle = it; player.shuffleModeEnabled = it }, colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = cs.primary)) { Icon(Icons.Rounded.Shuffle, "Shuffle") }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(track?.title ?: "Pick a song", Modifier.basicMarquee(), style = MaterialTheme.typography.headlineMediumEmphasized, maxLines = 1)
                    Text(track?.artist ?: "Open the Music tab or a file", style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val fav = player.currentMediaItem?.mediaId in favs
                IconToggleButton(fav, { favorite() }, colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = cs.tertiary)) { Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favorite") }
            }
            Column {
                WaveBar(pos, playing, Modifier.fillMaxWidth().height(44.dp), set.wave.toFloat(), party, onSeek)
                val dur = player.duration.coerceAtLeast(0)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(time((pos * dur).toLong()), style = MaterialTheme.typography.labelLarge)
                    Text("-" + time(dur - (pos * dur).toLong()), style = MaterialTheme.typography.labelLarge) }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconButton(onTune, Modifier.size(48.dp), enabled = track != null) { Icon(Icons.Rounded.Tune, "Speed, pitch and render") }
                FilledTonalIconButton({ player.seekToPrevious() }, Modifier.size(64.dp, 56.dp)) { Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(28.dp)) }
                val corner by animateIntAsState(if (playing) 29 else 50, spring(0.4f, 350f), label = "morph")
                Surface(Modifier.size(96.dp), RoundedCornerShape(percent = corner), cs.primary, cs.onPrimary, shadowElevation = 6.dp) {
                    Box(Modifier.combinedClickable(onClick = { toggle() }, onLongClick = { party = !party }), Alignment.Center) {
                        AnimatedContent(playing, transitionSpec = { scaleIn() togetherWith scaleOut() }, label = "icon") {
                            Icon(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", Modifier.size(44.dp)) } }
                }
                FilledTonalIconButton({ player.seekToNext() }, Modifier.size(64.dp, 56.dp)) { Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(28.dp)) }
                IconToggleButton(repeat != Player.REPEAT_MODE_OFF, {
                    repeat = when (repeat) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
                    player.repeatMode = repeat }, Modifier.size(48.dp), colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = cs.primary)) {
                    Icon(if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat") }
            }
            // Floating toolbar: 64dp tall, 8dp between items (M3 toolbars spec)
            Surface(shape = CircleShape, color = cs.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 2.dp) {
                Row(Modifier.height(64.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    IconButton({ viz = true }) { Icon(Icons.Rounded.GraphicEq, "Visualizer") }
                    IconButton({ lyrics = true }) { Icon(Icons.Rounded.Lyrics, "Lyrics") }
                    ToggleButton(looping || loopA >= 0, { loopTap() }) { Icon(Icons.Rounded.Loop, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                        Text(if (looping) "Clear loop" else if (loopA >= 0) "Set B" else "Set A") }
                }
            }
        }
    }
    if (queue) ModalBottomSheet({ queue = false }) {
        var version by remember { mutableIntStateOf(0) }
        val items = remember(version) { List(player.mediaItemCount) { player.getMediaItemAt(it) } }
        Text("Up next", Modifier.padding(start = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmallEmphasized)
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(items) { i, m ->
                val now = i == player.currentMediaItemIndex
                ListItem(headlineContent = { Text(m.mediaMetadata.title?.toString() ?: "Opened file", maxLines = 1) },
                    modifier = Modifier.clip(if (now) RoundedCornerShape(16.dp) else groupShape(i, items.size)).clickable { player.seekTo(i, 0); player.play() },
                    colors = ListItemDefaults.colors(containerColor = if (now) cs.primaryContainer else cs.surfaceContainerHigh, headlineColor = if (now) cs.onPrimaryContainer else cs.onSurface),
                    leadingContent = { if (now) Icon(Icons.Rounded.GraphicEq, "Playing") else Text("${i + 1}") },
                    trailingContent = { IconButton({ player.removeMediaItem(i); version++ }) { Icon(Icons.Rounded.Close, "Remove from queue") } })
            }
        }
    }
}

@Composable
fun MiniPlayer(player: Player, track: Track, playing: Boolean, pos: Float, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column {
            ListItem(headlineContent = { Text(track.title, maxLines = 1) }, supportingContent = { Text(track.artist, maxLines = 1) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                trailingContent = { Row {
                    FilledIconButton({ if (playing) player.pause() else player.play() }) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause") }
                    IconButton({ player.seekToNext() }) { Icon(Icons.Rounded.SkipNext, "Next") } } })
            WaveBar(pos, playing, Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp).height(14.dp), 3f)
        }
    }
}

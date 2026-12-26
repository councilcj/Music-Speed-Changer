@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.councilcj.speedchanger

import android.graphics.BitmapFactory
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.*
import androidx.media3.session.*
import android.content.ComponentName
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.*
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import kotlin.math.*

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s); enableEdgeToEdge()
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        controller = future
        val incoming = if (s == null) intent?.data else null
        setContent {
            var player by remember { mutableStateOf<Player?>(null) }
            LaunchedEffect(Unit) { future.addListener({ player = runCatching { future.get() }.getOrNull() }, mainExecutorCompat()) }
            val c = LocalContext.current; val set = remember { Settings(c) }
            val dark = if (set.theme == 0) isSystemInDarkTheme() else set.theme == 2
            var colors = if (set.accent == 0 && Build.VERSION.SDK_INT >= 31) (if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c))
                else if (dark) darkColorScheme() else expressiveLightColorScheme()
            if (set.accent != 0) { val a = accents[set.accent]
                val on = if (dark) Color.Black else Color.White; val main = if (dark) lerp(a, Color.White, 0.45f) else a
                val box = lerp(a, if (dark) Color.Black else Color.White, if (dark) 0.55f else 0.78f); val onBox = if (dark) Color.White else Color.Black
                colors = colors.copy(primary = main, onPrimary = on, primaryContainer = box, onPrimaryContainer = onBox,
                    secondaryContainer = box, onSecondaryContainer = onBox, tertiary = main, tertiaryContainer = box, onTertiaryContainer = onBox) }
            if (dark && set.amoled == 1) colors = colors.copy(background = Color.Black, surface = Color.Black)
            MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive()) {
                AppBackground(set.gradient, set.reduce == 1) {
                    if (set.onboarded == 0) Onboarding(set) { set.onboarded = 1 }
                    else player?.let { App(it, set, incoming) } ?: Box(Modifier.fillMaxSize(), Alignment.Center) { ContainedLoadingIndicator() }
                }
            }
        }
    }
    private var controller: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private fun mainExecutorCompat() = java.util.concurrent.Executor { Handler(Looper.getMainLooper()).post(it) }
    override fun onDestroy() { controller?.let { MediaController.releaseFuture(it) }; super.onDestroy() }
}

private val tagKeys = listOf(FieldKey.TITLE to "Title", FieldKey.ARTIST to "Artist", FieldKey.ALBUM to "Album",
    FieldKey.GENRE to "Genre", FieldKey.YEAR to "Year", FieldKey.TRACK to "Track")

data class Track(val uri: Uri, val name: String, val details: List<Pair<String, String>>, val title: String, val artist: String, val art: ImageBitmap?)

private fun load(c: android.content.Context, uri: Uri): Track {
    var name = "audio"; var size = 0L
    c.contentResolver.query(uri, null, null, null, null)?.use { if (it.moveToFirst()) {
        name = it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)); size = it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)) } }
    val m = MediaMetadataRetriever().apply { setDataSource(c, uri) }
    fun g(k: Int) = m.extractMetadata(k)
    val ex = MediaExtractor().apply { setDataSource(c, uri, null) }
    val f = (0 until ex.trackCount).map { ex.getTrackFormat(it) }.first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
    val sec = (g(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0) / 1000
    val d = listOfNotNull("File" to name, "Format" to f.getString(MediaFormat.KEY_MIME)!!,
        "Length" to "%d:%02d".format(sec / 60, sec % 60), "Size" to "%.2f MB".format(size / 1e6),
        "Sample rate" to "${f.getInteger(MediaFormat.KEY_SAMPLE_RATE)} Hz", "Channels" to "${f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)}",
        g(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let { "Bitrate" to "${it.toInt() / 1000} kbps" },
        g(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.let { "Album" to it },
        g(MediaMetadataRetriever.METADATA_KEY_GENRE)?.let { "Genre" to it })
    val art = m.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    val t = Track(uri, name, d, g(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: name.substringBeforeLast('.'),
        g(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Unknown artist", art)
    ex.release(); m.release(); return t
}

/** Edits tags on a cache copy, then writes it back over the original. */
private fun tags(c: android.content.Context, t: Track, new: Map<FieldKey, String>?): Map<FieldKey, String> {
    val tmp = File(c.cacheDir, "tag." + t.name.substringAfterLast('.', "mp3").lowercase())
    c.contentResolver.openInputStream(t.uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
    val af = AudioFileIO.read(tmp); val tag = af.tagOrCreateAndSetDefault
    if (new != null) {
        for ((k, v) in new) if (v.isBlank()) tag.deleteField(k) else tag.setField(k, v)
        af.commit()
        c.contentResolver.openOutputStream(t.uri, "wt")!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
    }
    return tagKeys.associate { it.first to tag.getFirst(it.first) }
}

@Composable
fun App(player: Player, set: Settings, initial: Uri?) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
    var tab by remember { mutableIntStateOf(if (player.mediaItemCount > 0 || initial != null) 1 else 0) }
    var current by remember { mutableStateOf(player.currentMediaItem?.mediaId) }
    var custom by remember { mutableStateOf("") }
    var sheet by remember { mutableStateOf(false) }
    var vari by remember { mutableStateOf(false) }
    var vSpeed by remember { mutableFloatStateOf(1f) }
    var track by remember { mutableStateOf<Track?>(null) }
    var speed by remember { mutableFloatStateOf(player.playbackParameters.speed) }; var semis by remember { mutableFloatStateOf(12f * log2(player.playbackParameters.pitch)) }
    var tape by remember { mutableStateOf(player.playbackParameters.pitch != 1f && player.playbackParameters.pitch == player.playbackParameters.speed) }; var loop by remember { mutableStateOf(player.repeatMode == Player.REPEAT_MODE_ONE) }
    var playing by remember { mutableStateOf(false) }; var pos by remember { mutableFloatStateOf(0f) }
    var rate by remember { mutableIntStateOf(0) }; var bits by remember { mutableIntStateOf(24) }; var norm by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }; var stage by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<Map<FieldKey, String>?>(null) }
    fun say(s: String) { scope.launch { snack.showSnackbar(s) } }
    fun open(u: Uri) { player.setMediaItem(MediaItem.Builder().setMediaId(u.toString()).setUri(u).build()); player.prepare(); tab = 1 }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(current, reload) { current?.let { id ->
        try { track = withContext(Dispatchers.IO) { load(c, Uri.parse(id)) } }
        catch (e: Exception) { track = null; say("Couldn't read that file. Try another audio file.") } } }
    LaunchedEffect(initial) { initial?.let(::open) }
    val pitch = if (tape) speed else 2f.pow(semis / 12f)
    LaunchedEffect(speed, pitch) { player.playbackParameters = PlaybackParameters(speed, pitch)
        c.getSharedPreferences("s", 0).edit().putFloat("speed", speed).putFloat("pitch", pitch).apply() }
        LaunchedEffect(Unit) { while (true) { playing = player.isPlaying; current = player.currentMediaItem?.mediaId
        if (player.duration > 0) pos = player.currentPosition.toFloat() / player.duration; delay(100) } }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { it?.let(::open) }
    val cs = MaterialTheme.colorScheme
    var back by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(tab != 1) { events ->
        try { events.collect { back = it.progress }; tab = 1 } finally { back = 0f }
    }
    Scaffold(containerColor = Color.Transparent, snackbarHost = { SnackbarHost(snack) },
        bottomBar = { Column {
            val now = track
            AnimatedVisibility(tab != 1 && now != null) { now?.let { MiniPlayer(player, it, playing, pos) { tab = 1 } } }
            ShortNavigationBar(containerColor = cs.surfaceContainer.copy(alpha = 0.94f)) {
                listOf("Music" to Icons.Rounded.Folder, "Player" to Icons.Rounded.PlayCircle, "Settings" to Icons.Rounded.Settings).forEachIndexed { i, (n, ic) ->
                    ShortNavigationBarItem(tab == i, { tab = i }, { Icon(ic, null) }, { Text(n) }) } } } }
        ) { pad ->
        if (tab == 0) LibraryScreen(player, Modifier.padding(pad).graphicsLayer { scaleX = 1f - back * 0.1f; scaleY = scaleX; alpha = 1f - back * 0.3f }) { tab = 1 }
        else if (tab == 2) SettingsScreen(set, Modifier.padding(pad).graphicsLayer { scaleX = 1f - back * 0.1f; scaleY = scaleX; alpha = 1f - back * 0.3f })
        else NowPlaying(player, set, track, playing, pos, speed, Modifier.padding(pad),
            { pos = it; player.seekTo((it * player.duration.coerceAtLeast(0)).toLong()) },
            { picker.launch(arrayOf("audio/*")) }) { sheet = true }
    }
    val t = track
    if (sheet && t != null) ModalBottomSheet({ sheet = false }, containerColor = cs.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp), Arrangement.spacedBy(12.dp)) {
            Text("Sound studio", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.headlineMediumEmphasized)
            val top = if (set.extreme == 1) 8f else 3f; val bottom = if (set.extreme == 1) 0.05f else 0.25f
            Panel(set.corner) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("%.2f×".format(speed), Modifier.weight(1f), style = MaterialTheme.typography.displayMediumEmphasized, color = cs.primary)
                    FilledTonalIconButton({ speed = ((speed * 100).roundToInt() - 1).coerceAtLeast((bottom * 100).roundToInt()) / 100f }, Modifier.size(56.dp)) { Icon(Icons.Rounded.Remove, "Slower") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalIconButton({ speed = ((speed * 100).roundToInt() + 1).coerceAtMost((top * 100).roundToInt()) / 100f }, Modifier.size(56.dp)) { Icon(Icons.Rounded.Add, "Faster") }
                }
                ESlider(speed, { speed = (it * 100).roundToInt() / 100f }, bottom..top, description = "Playback speed")
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    listOf("Slowed" to 0.85f, "Normal" to 1f, "Sped up" to 1.25f, "Nightcore" to 1.35f, "Half" to 0.5f, "Double" to 2f).forEach { (n, v) ->
                        ToggleButton(speed == v, { speed = v; if (n == "Slowed" || n == "Nightcore") tape = true; if (n == "Normal") semis = 0f }) { Text(n) } } }
                Toggle("Tape mode (pitch follows speed)", tape) { tape = it }
                AnimatedVisibility(!tape) { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Pitch %+d semitones".format(semis.roundToInt()), style = MaterialTheme.typography.titleMedium)
                    ESlider(semis, { semis = it.roundToInt().toFloat() }, -12f..12f, steps = 23, description = "Pitch in semitones") } }
            }
            Panel(set.corner) {
                val prefs = c.getSharedPreferences("s", 0)
                var verb by remember { mutableIntStateOf(prefs.getInt("reverb", 0)) }
                fun reverbTo(v: Int) { verb = v; prefs.edit().putInt("reverb", v).apply() }
                Text("Reverb $verb%", style = MaterialTheme.typography.titleLargeEmphasized)
                ESlider(verb.toFloat(), { reverbTo(it.roundToInt()) }, 0f..100f, description = "Reverb amount")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ speed = 0.85f; tape = true; reverbTo(45) }) { Text("Slowed + reverb") }
                    TextButton({ speed = 1f; tape = false; semis = 0f; reverbTo(0) }) { Text("Reset sound") } }
            }
            StudioPanel(t, speed, pitch, set.corner)
            Panel(set.corner) {
                Text("About this file", style = MaterialTheme.typography.titleLargeEmphasized)
                t.details.forEach { (k, v) -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) { Text(k, color = cs.onSurfaceVariant); Spacer(Modifier.weight(1f)); Text(v) } }
                FilledTonalButton({ scope.launch { try { edit = withContext(Dispatchers.IO) { tags(c, t, null) } }
                    catch (e: Throwable) { say("Tags in this format can't be edited.") } } }) { Text("Edit tags") }
            }
        }
    }
    edit?.let { values -> ModalBottomSheet({ edit = null }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(10.dp)) {
            tagKeys.forEach { (k, label) -> OutlinedTextField(values[k].orEmpty(), { edit = values + (k to it) }, Modifier.fillMaxWidth(), label = { Text(label) }) }
            Button({ val t = track!!; player.stop(); scope.launch {
                try { withContext(Dispatchers.IO) { tags(c, t, values) }; say("Saved tags"); reload++; player.prepare() }
                catch (e: Throwable) { say("Couldn't write to this file. Open it from local storage and try again."); player.prepare() }
                edit = null } }, Modifier.fillMaxWidth()) { Text("Save tags") }
        }
    } }
}

@Composable private fun Panel(corner: Int, content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(corner.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) { Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), content = content) }
@Composable private fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, set) }
@Composable private fun Choices(all: List<Int>, sel: Int, label: (Int) -> String, set: (Int) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { all.forEach { v -> ToggleButton(sel == v, { set(v) }) { Text(label(v)) } } }

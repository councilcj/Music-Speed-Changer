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
    val saver = rememberLauncherForActivityResult(CreateDocument("audio/wav")) { dst ->
        val t = track ?: return@rememberLauncherForActivityResult; if (dst == null) return@rememberLauncherForActivityResult
        val s = speed.toDouble(); val p = pitch.toDouble()
        player.pause()
        scope.launch {
            try { withContext(Dispatchers.Default) {
                fun step(name: String): (Float) -> Unit = { stage = name; progress = it }
                val pcm = decode(c, t.uri, step("Decoding"))
                val reverbAmt = c.getSharedPreferences("s", 0).getInt("reverb", 0) / 100f
                val out: Array<FloatArray>; val outRate: Int
                if (vari) {
                    // Varispeed: keep every sample, just stamp a different sample rate on the file.
                    outRate = (if (custom.isEmpty()) (pcm.rate * vSpeed).roundToInt() else rate).coerceIn(2000, 768000)
                    out = addReverb(pcm.ch, outRate, reverbAmt)
                } else {
                    outRate = if (rate == 0) pcm.rate else rate.coerceIn(8000, 384000)
                    val st = stretch(pcm.ch, p / s, step("Stretching time"))
                    val dry = st.map { resample(it, p * pcm.rate / outRate, step("Resampling")) }.toTypedArray()
                    out = addReverb(dry, outRate, reverbAmt)
                }
                stage = "Saving"
                c.contentResolver.openOutputStream(dst, "wt")!!.use { writeWav(it, out, outRate, bits, norm) }
            }; say("Saved your new track") }
            catch (e: OutOfMemoryError) { say("This file is too long to render on this phone.") }
            catch (e: Exception) { say("Render failed: ${e.message}") }
            progress = null
        }
    }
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
            Panel(set.corner) {
                Text("Render to a file", style = MaterialTheme.typography.titleLargeEmphasized)
                Choices(listOf(0, 1), if (vari) 1 else 0, { if (it == 0) "Quality" else "Varispeed" }) { vari = it == 1 }
                val orig = t.details.firstOrNull { it.first == "Sample rate" }?.second?.substringBefore(' ')?.toIntOrNull() ?: 44100
                if (vari) {
                    val target = if (custom.isEmpty()) orig * vSpeed else rate.toFloat()
                    val x = target / orig
                    Text("Varispeed changes the file's actual sample rate, so speed and pitch move together like tape. " +
                        "Original: $orig Hz. Saved at ${target.roundToInt()} Hz, which plays at %.3f× (%+.1f semitones).".format(x, 12 * log2(x)), style = MaterialTheme.typography.bodyMedium)
                    Text("%.2f×".format(if (custom.isEmpty()) vSpeed else rate.toFloat() / orig), style = MaterialTheme.typography.displaySmallEmphasized, color = cs.primary)
                    ESlider(vSpeed, { custom = ""; vSpeed = (it * 100).roundToInt() / 100f }, bottom..top, description = "Varispeed amount")
                    TextButton({ custom = ""; vSpeed = speed }) { Text("Match the playback speed") }
                } else Text("Takes its time and saves a new WAV. Output sample rate:", style = MaterialTheme.typography.bodyMedium)
                if (!vari) Choices(listOf(0, 22050, 44100, 48000, 96000), rate, { if (it == 0) "Original" else "${it / 1000.0}k" }) { rate = it; custom = "" }
                OutlinedTextField(custom, { v -> custom = v.filter(Char::isDigit).take(6); rate = custom.toIntOrNull() ?: 0 }, Modifier.fillMaxWidth(),
                    label = { Text(if (vari) "Or type an exact rate in Hz (optional)" else "Custom rate in Hz, 8000 to 384000") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                    isError = custom.isNotEmpty() && rate !in (if (vari) 2000..768000 else 8000..384000),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                Choices(listOf(16, 24), bits, { "$it-bit" }) { bits = it }
                Toggle("Normalize volume", norm) { norm = it }
                val p = progress
                if (p == null) Button(enabled = custom.isEmpty() || rate in (if (vari) 2000..768000 else 8000..384000), onClick = { saver.launch("${t.title} (%.2fx).wav".format(speed)) },
                    modifier = Modifier.fillMaxWidth().height(56.dp)) { Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Render and save") }
                else { ContainedLoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
                    Text("$stage ${(p * 100).toInt()}%", style = MaterialTheme.typography.titleMedium); LinearWavyProgressIndicator({ p }, Modifier.fillMaxWidth()) }
            }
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

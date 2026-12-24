@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.councilcj.speedchanger

import android.content.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract as D
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.roundToInt

class Settings(c: Context) {
    private val p = c.getSharedPreferences("s", Context.MODE_PRIVATE)
    private fun int(k: String, d: Int) = object {
        var s = mutableIntStateOf(p.getInt(k, d))
        operator fun getValue(a: Any?, b: Any?) = s.intValue
        operator fun setValue(a: Any?, b: Any?, v: Int) { s.intValue = v; p.edit().putInt(k, v).apply() }
    }
    var theme by int("theme", 0); var accent by int("accent", 0); var amoled by int("amoled", 0)
    var shape by int("shape", 0); var corner by int("corner", 36); var spin by int("spin", 1)
    var gradient by int("gradient", 1); var xcurve by int("xcurve", 0); var xskip by int("xskip", 1); var wave by int("wave", 6); var artSize by int("artSize", 100); var spinSecs by int("spinSecs", 12); var extreme by int("extreme", 0); var eq by int("eq", 0); var bass by int("bass", 0); var crossfade by int("crossfade", 0)
    fun sleep(min: Int) = p.edit().putLong("sleepAt", if (min == 0) 0 else System.currentTimeMillis() + min * 60000L).apply()
}

data class Song(val uri: String, val title: String, val artist: String, val album: String, val folder: String)

fun item(s: Song) = MediaItem.Builder().setMediaId(s.uri).setUri(s.uri)
    .setMediaMetadata(MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).build()).build()

private fun cache(c: Context) = File(c.filesDir, "library.tsv")
fun cached(c: Context) = if (!cache(c).exists()) emptyList() else cache(c).readLines().mapNotNull {
    val a = it.split('\t'); if (a.size == 5) Song(a[0], a[1], a[2], a[3], a[4]) else null }

private fun scan(c: Context, tree: Uri, onCount: (Int) -> Unit): List<Song> {
    val out = mutableListOf<Song>(); val m = MediaMetadataRetriever()
    fun walk(id: String, folder: String) {
        val cols = arrayOf(D.Document.COLUMN_DOCUMENT_ID, D.Document.COLUMN_DISPLAY_NAME, D.Document.COLUMN_MIME_TYPE)
        c.contentResolver.query(D.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use { q ->
            while (q.moveToNext()) {
                val child = q.getString(0); val name = q.getString(1); val mime = q.getString(2) ?: ""
                if (mime == D.Document.MIME_TYPE_DIR) walk(child, name)
                else if (mime.startsWith("audio/") && !mime.contains("mpegurl")) {
                    val u = D.buildDocumentUriUsingTree(tree, child)
                    val ok = runCatching { m.setDataSource(c, u) }.isSuccess
                    fun g(k: Int, d: String) = ((if (ok) m.extractMetadata(k) else null) ?: d).replace('\t', ' ').replace('\n', ' ')
                    out += Song(u.toString(), g(MediaMetadataRetriever.METADATA_KEY_TITLE, name.substringBeforeLast('.')),
                        g(MediaMetadataRetriever.METADATA_KEY_ARTIST, "Unknown artist"),
                        g(MediaMetadataRetriever.METADATA_KEY_ALBUM, "Unknown album"), folder)
                    onCount(out.size)
                }
            }
        }
    }
    walk(D.getTreeDocumentId(tree), "Music"); m.release()
    return out
}

@Composable
fun LibraryScreen(player: Player, modifier: Modifier, onPlay: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var songs by remember { mutableStateOf(cached(c)) }
    var query by remember { mutableStateOf("") }; var group by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<String?>(null) }; var count by remember { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        count = 0
        scope.launch {
            songs = withContext(Dispatchers.IO) {
                val found = runCatching { scan(c, tree) { count = it } }.getOrDefault(emptyList())
                val all = (songs + found).associateBy { it.uri }.values.sortedBy { it.title.lowercase() }
                cache(c).writeText(all.joinToString("\n") { "${it.uri}\t${it.title}\t${it.artist}\t${it.album}\t${it.folder}" })
                all
            }
            count = null
        }
    }
    val key: (Song) -> String = { when (group) { 1 -> it.artist; 2 -> it.album; else -> it.folder } }
    val favs = favorites(c)
    val shown = songs.filter { (group != 4 || it.uri in favs) && (open == null || key(it) == open) && (it.title + it.artist + it.album).contains(query, true) }
    var menu by remember { mutableStateOf<String?>(null) }; var info by remember { mutableStateOf<Song?>(null) }; var doomed by remember { mutableStateOf<Song?>(null) }
    var liked by remember { mutableStateOf(favs) }
    fun save(list: List<Song>) { songs = list; cache(c).writeText(list.joinToString("\n") { "${it.uri}\t${it.title}\t${it.artist}\t${it.album}\t${it.folder}" }) }
    androidx.activity.compose.BackHandler(open != null) { open = null }
    info?.let { AlertDialog({ info = null }, { TextButton({ info = null }) { Text("Close") } }, title = { Text(it.title) },
        text = { Text("Artist: ${it.artist}\nAlbum: ${it.album}\nFolder: ${it.folder}\n\n${Uri.decode(it.uri).substringAfterLast(':')}") }) }
    doomed?.let { s -> AlertDialog({ doomed = null }, { TextButton({
            if (runCatching { D.deleteDocument(c.contentResolver, Uri.parse(s.uri)) }.getOrDefault(false)) save(songs - s)
            doomed = null }) { Text("Delete") } }, dismissButton = { TextButton({ doomed = null }) { Text("Cancel") } },
        title = { Text("Delete this file?") }, text = { Text("${s.title} will be removed from your phone.") }) }
    fun play(list: List<Song>, i: Int, shuffle: Boolean) {
        player.shuffleModeEnabled = shuffle
        player.setMediaItems(list.map(::item), i, 0); player.prepare(); player.play(); onPlay()
    }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search ${songs.size} songs") }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) })
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            listOf("Songs", "Artists", "Albums", "Folders", "Favorites", "Playlists").forEachIndexed { i, n -> ToggleButton(group == i, { group = i; open = null }) { Text(n) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ picker.launch(null) }) { Text("Add folder") }
            if (shown.isNotEmpty()) FilledTonalButton({ play(shown, shown.indices.random(), true) }) { Text("Shuffle") }
            if (songs.isNotEmpty()) TextButton({ songs = emptyList(); cache(c).delete() }) { Text("Clear") }
        }
        count?.let { Text("Scanning, $it found"); LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
        if (songs.isEmpty() && count == null) Text("Add a folder to see your music here.")
        if (group == 5) PlaylistView(player, songs, Modifier.weight(1f), onPlay)
        else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (group in 1..3 && open == null) items(shown.groupBy(key).toList().sortedBy { it.first.lowercase() }) { (name, list) ->
                Card(onClick = { open = name; query = "" }, Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(name) }, supportingContent = { Text("${list.size} songs") }) }
            } else {
                if (open != null) item { TextButton({ open = null }) { Text("Back to all") } }
                itemsIndexed(shown) { i, s -> Card(Modifier.fillMaxWidth().clip(CardDefaults.shape).combinedClickable(onClick = { play(shown, i, false) }, onLongClick = { menu = s.uri })) {
                    DropdownMenu(menu == s.uri, { menu = null }, shape = MaterialTheme.shapes.extraLarge) {
                        fun done(f: () -> Unit): () -> Unit = { menu = null; f() }
                        DropdownMenuItem({ Text("Play now") }, done { play(shown, i, false) })
                        DropdownMenuItem({ Text("Play next") }, done { player.addMediaItem(if (player.mediaItemCount == 0) 0 else player.currentMediaItemIndex + 1, item(s)) })
                        DropdownMenuItem({ Text("Add to queue") }, done { player.addMediaItem(item(s)) })
                        DropdownMenuItem({ Text(if (s.uri in liked) "Remove favorite" else "Add to favorites") }, done {
                            liked = if (s.uri in liked) liked - s.uri else liked + s.uri
                            c.getSharedPreferences("s", 0).edit().putStringSet("fav", liked).apply() })
                        Playlists.load(c).keys.forEach { k -> DropdownMenuItem({ Text("Add to $k") }, done {
                            val all = Playlists.load(c); Playlists.save(c, all + (k to (all[k]!! + s.uri).distinct())) }) }
                        DropdownMenuItem({ Text("Share") }, done { c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/*")
                            .putExtra(Intent.EXTRA_STREAM, Uri.parse(s.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share song")) })
                        DropdownMenuItem({ Text("File info") }, done { info = s })
                        DropdownMenuItem({ Text("Remove from library") }, done { save(songs - s) })
                        DropdownMenuItem({ Text("Delete file") }, done { doomed = s })
                    }
                    ListItem(headlineContent = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(s.artist, maxLines = 1) },
                        leadingContent = { Icon(Icons.Rounded.MusicNote, null) },
                        trailingContent = { IconButton({ player.addMediaItem(item(s)) }) { Icon(Icons.Rounded.AddToQueue, "Add to queue") } }) } }
            }
        }
    }
}

val accents = listOf(Color.Unspecified, Color(0xFFD81B60), Color(0xFF7C4DFF), Color(0xFF1E88E5), Color(0xFF00897B), Color(0xFFF4511E))

@Composable
fun SettingsScreen(s: Settings, modifier: Modifier) {
    var sleep by remember { mutableIntStateOf(0) }
    var taps by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf(false) }
    if (stats) StatsDialog { stats = false }
    if (taps >= 7) SecretPanel(s) { taps = 0 }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp)) {
        @Composable fun pick(title: String, names: List<String>, sel: Int, set: (Int) -> Unit) {
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                names.forEachIndexed { i, n -> ToggleButton(sel == i, { set(i) }) { Text(n) } } }
        }
        pick("Theme", listOf("System", "Light", "Dark"), s.theme) { s.theme = it }
        pick("Accent color", listOf("Wallpaper", "Rose", "Violet", "Blue", "Teal", "Orange"), s.accent) { s.accent = it }
        pick("Pure black in dark mode", listOf("Off", "On"), s.amoled) { s.amoled = it }
        pick("Cover shape", listOf("Cookie", "Circle", "Clover", "Sunny", "Square"), s.shape) { s.shape = it }
        pick("Spinning cover", listOf("Off", "On"), s.spin) { s.spin = it }
        pick("Gradient background", listOf("Off", "On"), s.gradient) { s.gradient = it }
        Text("Card roundness ${s.corner}")
        Slider(s.corner.toFloat(), { s.corner = it.roundToInt() }, valueRange = 0f..48f)
        Text(if (s.crossfade == 0) "Crossfade off" else "Crossfade ${s.crossfade} seconds", style = MaterialTheme.typography.titleMediumEmphasized)
        Slider(s.crossfade.toFloat(), { s.crossfade = it.roundToInt() }, valueRange = 0f..20f, steps = 19)
        if (s.crossfade > 0) {
            pick("Fade curve", listOf("Equal power", "Linear", "Smooth S", "Dip"), s.xcurve) { s.xcurve = it }
            pick("Crossfade when you skip", listOf("Off", "On"), s.xskip) { s.xskip = it }
            Text(when (s.xcurve) { 0 -> "Keeps loudness steady through the blend. Best for most songs."
                1 -> "Simple straight fade. Can dip in volume mid-blend."
                2 -> "Slow start and end with a quicker middle. Very smooth."
                else -> "Fades out, then in, with little overlap. Good for very different songs." }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        pick("Equalizer", listOf("Off", "Normal", "Classical", "Dance", "Flat", "Folk", "Heavy metal", "Hip hop", "Jazz", "Pop", "Rock"), s.eq) { s.eq = it }
        pick("Bass boost", listOf("Off", "Low", "Medium", "High"), s.bass) { s.bass = it }
        pick("Sleep timer", listOf("Off", "15 min", "30 min", "60 min"), sleep) { sleep = it; s.sleep(listOf(0, 15, 30, 60)[it]) }
        Button({ stats = true }) { Text("Listening stats") }
        Text("Speed Changer 6.0", Modifier.clickable { taps++ }.padding(vertical = 24.dp))
    }
}

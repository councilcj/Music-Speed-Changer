@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.councilcj.speedchanger

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player

@Composable
fun LyricsSheet(player: Player, onClose: () -> Unit) {
    val c = LocalContext.current; val id = player.currentMediaItem?.mediaId
    var lines by remember(id) { mutableStateOf(id?.let { sideLyrics(c, it) } ?: emptyList()) }
    var now by remember { mutableLongStateOf(0) }
    LaunchedEffect(Unit) { while (true) { now = player.currentPosition; kotlinx.coroutines.delay(100) } }
    val pick = rememberLauncherForActivityResult(OpenDocument()) { u -> if (u != null) lines = runCatching { parseLrc(c.contentResolver.openInputStream(u)!!.bufferedReader().readText()) }.getOrDefault(emptyList()) }
    val at = lines.indexOfLast { it.first <= now }
    val state = rememberLazyListState()
    LaunchedEffect(at) { if (at >= 0) state.animateScrollToItem((at - 3).coerceAtLeast(0)) }
    ModalBottomSheet(onClose) {
        TextButton({ pick.launch(arrayOf("*/*")) }, Modifier.padding(horizontal = 16.dp)) { Text("Load .lrc file") }
        if (lines.isEmpty()) Text("No lyrics found. Put a .lrc file with the same name beside the song, or load one.", Modifier.padding(24.dp))
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), state) {
            itemsIndexed(lines) { i, l -> Text(l.second.ifBlank { "♪" }, Modifier.fillMaxWidth().clickable { player.seekTo(l.first) }.padding(vertical = 10.dp),
                style = if (i == at) MaterialTheme.typography.headlineMediumEmphasized else MaterialTheme.typography.titleMedium,
                color = if (i == at) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        }
    }
}

@Composable
fun PlaylistView(player: Player, songs: List<Song>, modifier: Modifier, onPlay: () -> Unit) {
    val c = LocalContext.current
    var all by remember { mutableStateOf(Playlists.load(c)) }
    var open by remember { mutableStateOf<String?>(null) }; var name by remember { mutableStateOf("") }
    fun save(m: Map<String, List<String>>) { all = m; Playlists.save(c, m) }
    androidx.activity.compose.BackHandler(open != null) { open = null }
    val list = open?.let { all[it] }
    if (list == null) LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("New playlist") }, singleLine = true)
            IconButton({ if (name.isNotBlank() && name !in all) { save(all + (name to emptyList())); name = "" } }) { Icon(Icons.Rounded.Add, "Create") } } }
        items(all.keys.toList()) { k -> Card(onClick = { open = k }, Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text(k) }, supportingContent = { Text("${all[k]!!.size} songs") },
                trailingContent = { IconButton({ save(all - k) }) { Icon(Icons.Rounded.Delete, "Delete playlist") } }) } }
    } else {
        val found = list.mapNotNull { u -> songs.find { it.uri == u } }
        fun set(l: List<Song>) = save(all + (open!! to l.map { it.uri }))
        val current by rememberUpdatedState(found)
        Column(modifier) {
            Row { TextButton({ open = null }) { Text("Back") }
                Button({ if (found.isNotEmpty()) { player.setMediaItems(found.map(::item)); player.prepare(); player.play(); onPlay() } }) { Text("Play all") } }
            if (found.isEmpty()) Text("Hold a song and choose Add to playlist.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) { items(found, key = { it.uri }) { s ->
                var moved by remember { mutableFloatStateOf(0f) }
                Card(Modifier.fillMaxWidth().animateItem()) { ListItem(headlineContent = { Text(s.title, maxLines = 1) },
                    leadingContent = { Icon(Icons.Rounded.DragHandle, "Drag to reorder", Modifier.size(40.dp).pointerInput(s.uri) {
                        detectVerticalDragGestures(onDragEnd = { moved = 0f }) { ch, d -> ch.consume(); moved += d
                            val step = 72.dp.toPx(); val i = current.indexOfFirst { it.uri == s.uri }
                            val j = if (moved > step) i + 1 else if (moved < -step) i - 1 else i
                            if (j != i && j in current.indices) { set(current.toMutableList().apply { add(j, removeAt(i)) }); moved = 0f } } }) },
                    trailingContent = { IconButton({ set(found - s) }) { Icon(Icons.Rounded.Close, "Remove") } }) }
            } }
        }
    }
}

@Composable
fun StatsDialog(onClose: () -> Unit) {
    val c = LocalContext.current; val p = c.getSharedPreferences("stats", 0)
    val plays = p.all.filterKeys { it.startsWith("p:") }.map { it.key.drop(2) to it.value as Int }.sortedByDescending { it.second }
    val mins = p.getLong("seconds", 0) / 60
    AlertDialog(onClose, { TextButton(onClose) { Text("Close") } }, title = { Text("Your listening") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("${mins / 60}h ${mins % 60}m", style = MaterialTheme.typography.displayMediumEmphasized, color = MaterialTheme.colorScheme.primary)
            Text("${plays.sumOf { it.second }} plays across ${plays.size} songs")
            plays.take(10).forEachIndexed { i, (n, k) -> ListItem(headlineContent = { Text(Uri.decode(n), maxLines = 1) }, leadingContent = { Text("${i + 1}") }, trailingContent = { Text("$k") }) }
        } })
}

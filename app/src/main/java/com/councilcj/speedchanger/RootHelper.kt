@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.speedchanger

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.DataInputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Talks to the optional root helper. The app listens, the helper connects, and each side checks the other's UID. */
object RootHelper {
    var status by mutableStateOf("Off")
    var audioStatus by mutableStateOf("")
    var devices by mutableStateOf<List<Triple<Int, Int, String>>>(emptyList())
    private val worker = Executors.newSingleThreadExecutor()
    private var boostLink: Link? = null
    private var boosted = false
    @Volatile private var audioLink: Link? = null

    private class Link(val socket: LocalSocket, val proc: java.lang.Process) {
        fun line(): String? { val b = StringBuilder(); while (true) { val k = socket.inputStream.read(); if (k < 0) return null; if (k == '\n'.code) return b.toString(); b.append(k.toChar()) } }
        fun send(s: String) { socket.outputStream.write((s + "\n").toByteArray()); socket.outputStream.flush() }
        fun close() { runCatching { socket.shutdownInput() }; runCatching { socket.shutdownOutput() }; runCatching { socket.close() } }
    }

    private fun open(c: Context): Link {
        val name = "speedhelper-" + UUID.randomUUID()
        val server = LocalServerSocket(name)
        try {
            val exe = c.applicationInfo.nativeLibraryDir + "/libroothelper.so"
            val p = ProcessBuilder("su", "-c", "exec '$exe' ${android.os.Process.myUid()} $name").redirectErrorStream(true).start()
            val connected = AtomicBoolean(false)
            thread { // unblocks accept() if su is denied or never answers
                var waited = 0
                while (!connected.get() && waited++ < 300 && runCatching { p.exitValue() }.isFailure) Thread.sleep(100)
                if (!connected.get()) runCatching { LocalSocket().use { it.connect(LocalSocketAddress(name)) } }
            }
            val s = server.accept(); connected.set(true)
            if (s.peerCredentials.uid != 0) { s.close(); p.destroy(); error("root access wasn't granted") }
            return Link(s, p)
        } finally { server.close() }
    }

    /** Boost is held only while music plays or a render runs, and released the moment neither does. */
    fun update(c: Context, playing: Boolean) {
        val app = c.applicationContext
        worker.execute {
            val prefs = app.getSharedPreferences("s", 0)
            val enabled = prefs.getBoolean("root_boost", false)
            try {
                if (enabled && (playing || ExportState.running)) {
                    val l = boostLink ?: open(app).also { boostLink = it }
                    l.send("BOOST ${android.os.Process.myPid()}")
                    val r = l.line() ?: error("helper stopped")
                    boosted = true; status = "Boosting ${r.removePrefix("OK ")} app threads"
                } else if (boosted) { boostLink?.let { it.send("UNBOOST"); it.line() }; boosted = false; status = "Idle, normal scheduling restored" }
                if (!enabled) { boostLink?.close(); boostLink = null; status = "Off" }
            } catch (e: Exception) {
                boostLink?.close(); boostLink = null; boosted = false
                prefs.edit().putBoolean("root_boost", false).apply(); status = "Unavailable: ${e.message}"
            }
        }
    }

    fun list(c: Context) = thread {
        try {
            val l = open(c.applicationContext)
            try {
                l.send("LIST"); val out = mutableListOf<Triple<Int, Int, String>>()
                while (true) { val s = l.line() ?: break; if (s == "END") break
                    val m = Regex("(\\d+)-(\\d+): ([^:]*)").find(s) ?: continue
                    out += Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].trim()) }
                devices = out; audioStatus = if (out.isEmpty()) "No playback devices reported" else "${out.size} playback devices"
            } finally { l.close() }
        } catch (e: Exception) { audioStatus = "Unavailable: ${e.message}" }
    }.let {}

    /** Streams a WAV's samples to the helper, which writes them straight to the ALSA device. */
    fun play(c: Context, uri: Uri, card: Int, device: Int) {
        stop()
        thread {
            var link: Link? = null
            try {
                c.contentResolver.openInputStream(uri)!!.buffered().use { raw ->
                    val input = DataInputStream(raw)
                    fun le(n: Int): Long { var v = 0L; for (i in 0 until n) v = v or (input.readUnsignedByte().toLong() shl (8 * i)); return v }
                    fun tag() = ByteArray(4).also { input.readFully(it) }.decodeToString()
                    require(tag() in listOf("RIFF", "RF64")) { "pick a WAV file" }; le(4); require(tag() == "WAVE") { "pick a WAV file" }
                    var rate = 0; var ch = 0; var bits = 0; var fmt = 0
                    while (true) {
                        val id = tag(); var size = le(4)
                        if (id == "data") break
                        if (id == "fmt ") { fmt = le(2).toInt(); ch = le(2).toInt(); rate = le(4).toInt(); le(6); bits = le(2).toInt(); size -= 16 }
                        var skip = size + (size and 1)
                        while (skip > 0) { input.readByte(); skip-- }
                    }
                    require((fmt == 1 && (bits == 16 || bits == 24)) || (fmt == 3 && bits == 32)) { "use a 16-bit, 24-bit or 32-bit float WAV" }
                    val l = open(c.applicationContext).also { link = it; audioLink = it }
                    l.send("PLAY $rate $ch $bits $card $device")
                    val reply = l.line() ?: error("helper stopped")
                    check(reply == "OK") { reply.removePrefix("ERR ") }
                    audioStatus = "Playing directly: $rate Hz, $bits-bit"
                    val buf = ByteArray(16384)
                    while (audioLink === l) { val k = input.read(buf); if (k < 0) break; l.socket.outputStream.write(buf, 0, k) }
                }
                if (audioLink === link) audioStatus = "Finished"
            } catch (e: Exception) { if (link == null || audioLink === link) audioStatus = "Direct output failed: ${e.message}. Normal playback still works." }
            finally { link?.close(); if (audioLink === link) audioLink = null }
        }
    }
    fun stop() { val l = audioLink ?: return; audioLink = null; l.close(); audioStatus = "Stopped" }
}

@Composable
fun RootSection(corner: Int) {
    val c = LocalContext.current; val prefs = remember { c.getSharedPreferences("s", 0) }
    var on by remember(RootHelper.status) { mutableStateOf(prefs.getBoolean("root_boost", false)) }
    var sel by remember { mutableIntStateOf(0) }
    val pick = rememberLauncherForActivityResult(OpenDocument()) { u ->
        val d = RootHelper.devices.getOrNull(sel); if (u != null && d != null) RootHelper.play(c, u, d.first, d.second) }
    Section("Root (optional)", corner) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Performance boost while playing or rendering", Modifier.weight(1f))
            Switch(on, { on = it; prefs.edit().putBoolean("root_boost", it).apply(); RootHelper.update(c, false) })
        }
        Text("${RootHelper.status}. Uses more battery. Everything is undone on pause or exit.", style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        Text("Direct ALSA output (experimental)", style = MaterialTheme.typography.titleMediumEmphasized)
        Text("Plays a WAV straight to a sound device, skipping Android's mixer. On many phones it is silent or busy. Turn your volume down and pause other audio first.", style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton({ RootHelper.list(c) }) { Text("Find output devices") }
        RootHelper.devices.forEachIndexed { i, d ->
            Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(sel == i, { sel = i }); Text("${d.first},${d.second}  ${d.third}") } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ pick.launch(arrayOf("audio/*")) }, enabled = RootHelper.devices.isNotEmpty()) { Text("Play a WAV") }
            OutlinedButton({ RootHelper.stop() }) { Text("Stop") }
        }
        if (RootHelper.audioStatus.isNotEmpty()) Text(RootHelper.audioStatus)
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.councilcj.speedchanger

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun Onboarding(set: Settings, onFinish: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val cs = MaterialTheme.colorScheme
    val count = 5; val pager = rememberPagerState { count }; val last = pager.currentPage == count - 1
    BackHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
    var notif by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == 0) }
    var mic by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0) }
    val askNotif = rememberLauncherForActivityResult(RequestPermission()) { notif = it }
    val askMic = rememberLauncherForActivityResult(RequestPermission()) { mic = it }
    var demo by remember { mutableFloatStateOf(1f) }
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(30000, easing = LinearEasing)), label = "s")

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), Arrangement.End, Alignment.CenterVertically) {
            if (!last) TextButton(onFinish) { Text("Skip") }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { page ->
            val (shape, icon) = listOf(
                MaterialShapes.Cookie12Sided to Icons.Rounded.MusicNote, MaterialShapes.Clover8Leaf to Icons.Rounded.Speed,
                MaterialShapes.Sunny to Icons.Rounded.Folder, MaterialShapes.Circle to Icons.Rounded.Palette,
                MaterialShapes.Square to Icons.Rounded.Notifications)[page]
            val (title, body) = listOf(
                "Your music, your speed" to "Speed Changer plays your own songs and lets you slow them, speed them up or shift their pitch, then save the result.",
                "Change speed and pitch" to "Tape mode moves speed and pitch together. Pitch mode keeps the voice natural. Try the slider.",
                "Bring your library" to "Choose the folders your music lives in. Songs are found automatically, with search, favorites and playlists.",
                "Make it yours" to "Pick a look. You can change any of this later in Settings.",
                "Two quick permissions" to "Notifications let playback keep going with the screen off. Audio access lets the visualizer react to your music.")[page]
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Box(Modifier.size(200.dp).graphicsLayer { val o = (pager.currentPage - page) + pager.currentPageOffsetFraction
                    rotationZ = o * 40f; alpha = 1f - abs(o) * 0.7f; scaleX = 1f - abs(o) * 0.2f; scaleY = scaleX }
                    .rotate(if (set.reduce == 1) 0f else spin * 0.1f).clip(shape.toShape())
                    .background(Brush.linearGradient(listOf(cs.primaryContainer, cs.tertiaryContainer))), Alignment.Center) {
                    Icon(icon, null, Modifier.size(88.dp), cs.onPrimaryContainer) }
                Spacer(Modifier.height(32.dp))
                Text(title, style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(body, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                when (page) {
                    1 -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("%.2f×".format(demo), style = MaterialTheme.typography.displayMediumEmphasized, color = cs.primary)
                        ESlider(demo, { demo = (it * 100).roundToInt() / 100f }, 0.25f..3f, description = "Demo speed")
                    }
                    3 -> Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("System", "Light", "Dark").forEachIndexed { i, n -> ToggleButton(set.theme == i, { set.theme = i }) { Text(n) } } }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            accents.forEachIndexed { i, col ->
                                val on = set.accent == i
                                Box(Modifier.size(44.dp).clip(CircleShape)
                                    .background(if (col == Color.Unspecified) Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Magenta, Color.Red)) else SolidColor(col))
                                    .border(if (on) 3.dp else 0.dp, cs.onSurface, CircleShape).clickable { set.accent = i }, Alignment.Center) {
                                    if (on) Icon(Icons.Rounded.Check, "Selected", tint = Color.White) } } }
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            listOf("Cookie", "Circle", "Clover", "Sunny", "Square").forEachIndexed { i, n -> ToggleButton(set.shape == i, { set.shape = i }) { Text(n) } } }
                    }
                    4 -> Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        FilledTonalButton({ if (Build.VERSION.SDK_INT >= 33) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS) }, enabled = !notif) {
                            Icon(if (notif) Icons.Rounded.Check else Icons.Rounded.Notifications, null); Spacer(Modifier.width(8.dp)); Text(if (notif) "Notifications allowed" else "Allow notifications") }
                        FilledTonalButton({ askMic.launch(Manifest.permission.RECORD_AUDIO) }, enabled = !mic) {
                            Icon(if (mic) Icons.Rounded.Check else Icons.Rounded.GraphicEq, null); Spacer(Modifier.width(8.dp)); Text(if (mic) "Audio access allowed" else "Allow audio access") }
                        Text("Audio access is only used to draw the visualizer. Nothing is recorded.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            PageDots(pager.currentPage, count)
            if (last) ExtendedFloatingActionButton(onFinish, icon = { Icon(Icons.Rounded.PlayArrow, null) }, text = { Text("Get started") })
            else FilledIconButton({ scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, Modifier.size(56.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Next") }
        }
    }
}

private fun Float.roundToInt() = kotlin.math.round(this).toInt()

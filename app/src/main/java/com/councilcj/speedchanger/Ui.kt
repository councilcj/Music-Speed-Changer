@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.speedchanger

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

/** Grouped list rows: 16dp outer corners, 4dp inner corners, per the M3 lists spec. */
fun groupShape(i: Int, n: Int, big: Int = 16, small: Int = 4) = RoundedCornerShape(
    topStart = (if (i == 0) big else small).dp, topEnd = (if (i == 0) big else small).dp,
    bottomStart = (if (i == n - 1) big else small).dp, bottomEnd = (if (i == n - 1) big else small).dp)

/** Soft drifting gradient behind every screen. strength is 0..100. */
@Composable
fun AppBackground(strength: Int, calm: Boolean, content: @Composable BoxScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    val drift by rememberInfiniteTransition(label = "drift").animateFloat(0f, 1f, infiniteRepeatable(tween(20000, easing = LinearEasing), RepeatMode.Reverse), label = "d")
    val d = if (calm) 0.5f else drift; val a = strength / 100f
    Box(Modifier.fillMaxSize().background(cs.surface).drawBehind {
        if (a > 0f) {
            drawRect(Brush.radialGradient(listOf(cs.primaryContainer.copy(alpha = 0.95f * a), Color.Transparent),
                Offset(size.width * (0.1f + 0.3f * d), size.height * 0.05f), size.width * 1.2f))
            drawRect(Brush.radialGradient(listOf(cs.tertiaryContainer.copy(alpha = 0.8f * a), Color.Transparent),
                Offset(size.width * (0.95f - 0.3f * d), size.height * (0.5f + 0.1f * d)), size.width * 1.1f))
            drawRect(Brush.radialGradient(listOf(cs.secondaryContainer.copy(alpha = 0.7f * a), Color.Transparent),
                Offset(size.width * 0.2f, size.height * 0.95f), size.width))
        }
    }, content = content)
}

/** Expressive slider: 40dp track, 4dp handle with a 6dp gap, handle narrows while pressed (M3 sliders spec, size M). */
@Composable
fun ESlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier,
            steps: Int = 0, trackHeight: Dp = 40.dp, description: String = "") {
    val cs = MaterialTheme.colorScheme
    val change by rememberUpdatedState(onChange)
    var w by remember { mutableFloatStateOf(1f) }
    var down by remember { mutableStateOf(false) }
    val span = range.endInclusive - range.start
    fun at(x: Float): Float {
        var v = range.start + (x / w).coerceIn(0f, 1f) * span
        if (steps > 0) { val s = span / (steps + 1); v = range.start + ((v - range.start) / s).roundToInt() * s }
        return v.coerceIn(range.start, range.endInclusive)
    }
    val frac = ((value - range.start) / span).coerceIn(0f, 1f)
    val handleW by animateDpAsState(if (down) 2.dp else 4.dp, spring(0.6f, 800f), label = "handle")
    val corner = when { trackHeight <= 24.dp -> 8.dp; trackHeight <= 40.dp -> 12.dp; trackHeight <= 56.dp -> 16.dp; else -> 28.dp }
    Canvas(modifier.fillMaxWidth().height(trackHeight + 12.dp).onSizeChanged { w = it.width.toFloat() }
        .semantics { contentDescription = description }
        .pointerInput(Unit) { detectTapGestures(onPress = { down = true; change(at(it.x)); tryAwaitRelease(); down = false }) }
        .pointerInput(Unit) { detectHorizontalDragGestures(onDragStart = { down = true }, onDragEnd = { down = false }, onDragCancel = { down = false }) { ch, _ -> ch.consume(); change(at(ch.position.x)) } }) {
        val th = trackHeight.toPx(); val top = (size.height - th) / 2; val r = CornerRadius(corner.toPx())
        val hw = handleW.toPx(); val gap = 6.dp.toPx()
        val x = (frac * size.width).coerceIn(hw / 2, size.width - hw / 2)
        drawRoundRect(cs.secondaryContainer, Offset(0f, top), Size(size.width, th), r)
        val aw = x - hw / 2 - gap
        if (aw > 0) drawRoundRect(cs.primary, Offset(0f, top), Size(aw, th), r)
        drawRoundRect(cs.primary, Offset(x - hw / 2, 0f), Size(hw, size.height), CornerRadius(hw / 2))
    }
}

@Composable
fun PageDots(current: Int, count: Int) {
    val cs = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val w by animateDpAsState(if (i == current) 28.dp else 8.dp, spring(0.6f, 500f), label = "dot")
            Box(Modifier.height(8.dp).width(w).background(if (i == current) cs.primary else cs.outlineVariant, RoundedCornerShape(50)))
        }
    }
}

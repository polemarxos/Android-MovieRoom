package com.polemarxos.movieroom.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polemarxos.movieroom.Reaction
import com.polemarxos.movieroom.RoomUi
import com.polemarxos.movieroom.SubtitleStyle
import com.polemarxos.movieroom.core.SyncMath
import kotlinx.coroutines.delay

/** "<i>Hello</i> there" → italics where the subtitle file asks for them. */
fun subtitleText(s: String): AnnotatedString = buildAnnotatedString {
    var rest = s
    var italic = false
    while (rest.isNotEmpty()) {
        val tag = if (italic) "</i>" else "<i>"
        val at = rest.indexOf(tag, ignoreCase = true)
        val part = if (at < 0) rest else rest.substring(0, at)
        if (italic) withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(part) } else append(part)
        if (at < 0) break
        rest = rest.substring(at + tag.length)
        italic = !italic
    }
}

@Composable
fun SubtitleOverlay(text: String?, style: SubtitleStyle, modifier: Modifier = Modifier, scale: Float = 1f) {
    if (text.isNullOrBlank()) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val bottom: Dp = maxHeight * (style.heightPct / 100f)
        val t = subtitleText(text)
        val size = style.sizeSp * scale
        val base = TextStyle(fontSize = size.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, lineHeight = (size * 1.18f).sp)
        val strokePx = with(LocalDensity.current) { (2.6f * scale).dp.toPx() }
        val boxMod = if (style.box) Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xB3000000)).padding(horizontal = 8.dp, vertical = 3.dp) else Modifier
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottom, start = 12.dp, end = 12.dp).then(boxMod)) {
            if (style.outline) Text(t, style = base.copy(color = Color.Black, drawStyle = Stroke(width = strokePx)))
            Text(t, style = base.copy(color = Color(style.color), shadow = if (style.outline) null else Shadow(Color.Black, blurRadius = 6f)))
        }
    }
}

/** Emoji floating up from the bottom of the picture. */
@Composable
fun ReactionsOverlay(reactions: List<Pair<Reaction, Float>>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        for ((r, x) in reactions) {
            key(r.id) {
                var p by remember { mutableFloatStateOf(0f) }
                LaunchedEffect(r.id) {
                    val start = System.nanoTime()
                    while (p < 1f) {
                        p = ((System.nanoTime() - start) / 2_600_000_000f).coerceAtMost(1f)
                        delay(16)
                    }
                }
                val y: Dp = maxHeight * (0.85f - 0.75f * p)
                val left: Dp = maxWidth * x - 28.dp
                val fade = if (p < 0.7f) 1f else (1f - p) / 0.3f
                Column(Modifier.offset(x = left, y = y - 28.dp).alpha(fade), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(r.emoji, fontSize = 34.sp)
                    Text(r.name, fontSize = 10.sp, color = Color.White,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 1.dp))
                }
            }
        }
    }
}

/**
 * The picture with everything on top of it: subtitles, reactions, the room's banner, and the controls that appear on
 * a tap (play/pause, the seek bar, full screen).
 */
@Composable
fun VideoArea(
    ui: RoomUi,
    subtitle: String?,
    style: SubtitleStyle,
    reactions: List<Pair<Reaction, Float>>,
    fullscreen: Boolean,
    pip: Boolean,
    video: @Composable (Modifier) -> Unit,
    onToggle: () -> Unit,
    onSeek: (Double) -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    topBar: @Composable (() -> Unit)? = null,
    startWithControls: Boolean = false,
) {
    var controls by remember { mutableStateOf(startWithControls) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var dragging by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(controls, lastTouch, ui.playing) {
        if (controls && ui.playing && !startWithControls) {
            delay(3500)
            if (dragging == null) controls = false
        }
    }
    Box(
        modifier.background(Color.Black).pointerInput(Unit) {
            detectTapGestures(
                onTap = { controls = !controls; lastTouch = System.currentTimeMillis() },
                onDoubleTap = { onToggle(); lastTouch = System.currentTimeMillis() },
            )
        },
    ) {
        video(Modifier.fillMaxSize())
        val subScale = if (pip) 0.55f else if (fullscreen) 1.15f else 0.85f
        SubtitleOverlay(subtitle, style, Modifier.fillMaxSize(), scale = subScale)
        if (!pip) {
            ReactionsOverlay(reactions)
            if (ui.banner.isNotBlank()) {
                Text(
                    ui.banner,
                    Modifier.align(Alignment.TopCenter).padding(top = if (fullscreen) 56.dp else 12.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xCC111827)).padding(horizontal = 14.dp, vertical = 6.dp),
                    color = Color.White, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
                Controls(ui, fullscreen, topBar, dragging, { dragging = it; lastTouch = System.currentTimeMillis() }, onSeek,
                    { onToggle(); lastTouch = System.currentTimeMillis() }, onFullscreen)
            }
        }
    }
}

@Composable
private fun Controls(
    ui: RoomUi, fullscreen: Boolean, topBar: @Composable (() -> Unit)?, dragging: Double?, onDrag: (Double?) -> Unit,
    onSeek: (Double) -> Unit, onToggle: () -> Unit, onFullscreen: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color(0x55000000))) {
        if (topBar != null) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))) { topBar() }
        }
        // big play/pause in the middle (a little above, clear of the seek bar)
        val big: Dp = if (fullscreen) 68.dp else 52.dp
        val lift: Dp = if (fullscreen) 0.dp else (-16).dp
        Box(
            Modifier.align(Alignment.Center).offset(y = lift).size(big).clip(CircleShape).background(Color(0x99000000))
                .clickable(enabled = ui.currentItemId >= 0, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (ui.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (ui.playing) "Pause" else "Play",
                Modifier.size(big * 0.6f), tint = if (ui.canControl) Color.White else Color(0x88FFFFFF),
            )
        }
        val dur: Double = ui.duration
        val shown: Double = dragging ?: ui.position
        val fraction: Float = if (dur > 0) (shown / dur).toFloat().coerceIn(0f, 1f) else 0f
        val slider: @Composable (Modifier) -> Unit = { m ->
            Slider(
                value = fraction,
                onValueChange = { f: Float -> onDrag(f.toDouble() * dur) },
                onValueChangeFinished = { val d = dragging; if (d != null) onSeek(d); onDrag(null) },
                enabled = dur > 0 && ui.canControl,
                modifier = m,
                colors = SliderDefaults.colors(
                    thumbColor = C.Red, activeTrackColor = C.Red, inactiveTrackColor = Color(0x55FFFFFF),
                    disabledThumbColor = Color(0x99FFFFFF), disabledActiveTrackColor = Color(0x99FFFFFF), disabledInactiveTrackColor = Color(0x33FFFFFF),
                ),
            )
        }
        val fullButton: @Composable () -> Unit = {
            IconButton(onClick = onFullscreen) {
                Icon(if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, "Full screen", tint = Color.White)
            }
        }
        val bar = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
        if (fullscreen) {
            // wide: everything in one row
            Row(bar.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(SyncMath.formatTime(shown), color = Color.White, style = MaterialTheme.typography.labelMedium)
                slider(Modifier.weight(1f).padding(horizontal = 10.dp).height(32.dp))
                Text(SyncMath.formatTime(dur), color = Color.White, style = MaterialTheme.typography.labelMedium)
                fullButton()
            }
        } else {
            Column(bar.padding(start = 12.dp, end = 4.dp)) {
                slider(Modifier.fillMaxWidth().padding(end = 8.dp).height(22.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${SyncMath.formatTime(shown)} / ${SyncMath.formatTime(dur)}", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    fullButton()
                }
            }
        }
    }
}

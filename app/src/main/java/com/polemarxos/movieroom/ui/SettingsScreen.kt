package com.polemarxos.movieroom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polemarxos.movieroom.Settings
import com.polemarxos.movieroom.SubtitleStyle
import com.polemarxos.movieroom.core.Signaling

interface SettingsActions {
    fun change(s: Settings) {}
    fun checkUpdates() {}
    fun copyLog() {}
    fun openGitHub() {}
    object None : SettingsActions
}

private val subColors = listOf(0xFFFFFFFF, 0xFFFDE047, 0xFF67E8F9, 0xFF86EFAC, 0xFFFDBA74)

@Composable
fun SettingsScreen(s: Settings, version: String, log: String, a: SettingsActions, onBack: () -> Unit, startLog: Boolean = false) {
    var showLog by remember { mutableStateOf(startLog) }
    var server by remember { mutableStateOf(s.signalServer) }
    Column(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().imePadding()) {
        SimpleTopBar("Settings", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            OutlinedTextField(s.name, { if (it.length <= 24) a.change(s.copy(name = it)) }, label = { Text("Your name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))

            SectionTitle("Subtitles (only for you)")
            SubtitlePreview(s.subs)
            Spacer(Modifier.height(10.dp))
            LabeledSlider("Size", "${s.subs.sizeSp}", s.subs.sizeSp.toFloat(), 12f..40f) { a.change(s.copy(subs = s.subs.copy(sizeSp = it.toInt()))) }
            LabeledSlider("Height", "${s.subs.heightPct}%", s.subs.heightPct.toFloat(), 0f..35f) { a.change(s.copy(subs = s.subs.copy(heightPct = it.toInt()))) }
            Text("Colour", style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (c in subColors) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(c)).border(2.dp, if (s.subs.color == c) C.Red else C.Border, CircleShape)
                            .clickable { a.change(s.copy(subs = s.subs.copy(color = c))) },
                        contentAlignment = Alignment.Center,
                    ) { if (s.subs.color == c) Icon(Icons.Default.Check, null, tint = Color.Black) }
                }
            }
            SwitchRow("Black outline", null, s.subs.outline, { a.change(s.copy(subs = s.subs.copy(outline = it))) })
            SwitchRow("Dark box behind the text", null, s.subs.box, { a.change(s.copy(subs = s.subs.copy(box = it))) })
            Text("Timing", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp))
            Text("Subtitle files only. If the lines come too early or too late, move them.", style = MaterialTheme.typography.bodySmall, color = C.Muted)
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { a.change(s.copy(subs = s.subs.copy(delayMs = s.subs.delayMs - 250))) }) { Text("Earlier") }
                Text(delayText(s.subs.delayMs), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                OutlinedButton(onClick = { a.change(s.copy(subs = s.subs.copy(delayMs = s.subs.delayMs + 250))) }) { Text("Later") }
            }
            if (s.subs.delayMs != 0) TextButton(onClick = { a.change(s.copy(subs = s.subs.copy(delayMs = 0))) }) { Text("Reset timing") }

            SectionTitle("Voice")
            LabeledSlider("Friends' voices", "${(s.voiceVolume * 100).toInt()}%", s.voiceVolume, 0f..2f) { a.change(s.copy(voiceVolume = it)) }
            Text("Hold the microphone button to talk. Everyone in the room hears you.", style = MaterialTheme.typography.bodySmall, color = C.Muted)

            SectionTitle("Connection")
            OutlinedTextField(
                server, { server = it }, label = { Text("Signalling service") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                supportingText = { Text("Rooms find each other through ntfy.sh, end-to-end encrypted. Everyone in a room must use the same service.") },
            )
            if (server.trim().trimEnd('/') != s.signalServer) {
                Row { TextButton(onClick = { a.change(s.copy(signalServer = Signaling.base(server))) }) { Text("Save") }
                    TextButton(onClick = { server = Signaling.DEFAULT_SERVER; a.change(s.copy(signalServer = Signaling.DEFAULT_SERVER)) }) { Text("Default") } }
            }

            SectionTitle("Updates")
            SwitchRow("Check for updates automatically", "When the app opens, at most twice a day", s.autoUpdate, { a.change(s.copy(autoUpdate = it)) })
            OutlinedButton(onClick = a::checkUpdates) { Text("Check now") }

            SectionTitle("About")
            Text("MovieRoom $version", style = MaterialTheme.typography.bodyLarge)
            Text("Works with MovieRoom for Windows: phones and PCs can share a room.", style = MaterialTheme.typography.bodySmall, color = C.Muted)
            Row(Modifier.padding(vertical = 6.dp)) {
                TextButton(onClick = a::openGitHub) { Text("GitHub") }
                TextButton(onClick = { showLog = true }) { Text("Debug log") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("Debug log") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(log.ifBlank { "Nothing yet." }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = C.Muted)
                }
            },
            confirmButton = { TextButton(onClick = { a.copyLog(); showLog = false }) { Text("Copy") } },
            dismissButton = { TextButton(onClick = { showLog = false }) { Text("Close") } },
        )
    }
}

private fun delayText(ms: Int) = when {
    ms == 0 -> "On time"
    ms > 0 -> String.format(java.util.Locale.US, "%.2f s later", ms / 1000.0)
    else -> String.format(java.util.Locale.US, "%.2f s earlier", -ms / 1000.0)
}

@Composable
private fun LabeledSlider(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, color = C.Muted)
    }
    Slider(v, onChange, valueRange = range)
}

@Composable
private fun SubtitlePreview(style: SubtitleStyle) {
    Box(
        Modifier.fillMaxWidth().aspectRatio(16f / 7f).clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF7C2D12), Color(0xFF111827)))),
    ) {
        SubtitleOverlay("This is how subtitles look.\n<i>Αυτοί είναι οι υπότιτλοι.</i>", style, scale = 0.8f)
    }
}

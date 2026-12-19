package com.polemarxos.movieroom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polemarxos.movieroom.RecentRoom
import com.polemarxos.movieroom.core.RoomInfo

// ======================================================================= Home

@Composable
fun HomeScreen(
    name: String,
    onName: (String) -> Unit,
    recent: List<RecentRoom>,
    onHost: () -> Unit,
    onJoin: () -> Unit,
    onRecent: (RecentRoom) -> Unit,
    onSettings: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings", tint = C.Muted) }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AppIcon(96.dp)
            Spacer(Modifier.height(14.dp))
            Text("MovieRoom", style = MaterialTheme.typography.headlineMedium)
            Text("Watch movies together, in sync", color = C.Muted, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = name, onValueChange = { if (it.length <= 24) onName(it) },
            label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            leadingIcon = { Icon(Icons.Default.Person, null) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            shape = RoundedCornerShape(14.dp),
        )
        Spacer(Modifier.height(18.dp))
        BigChoice(Icons.Default.Cast, "Host a room", "Play a movie from this phone, or watch the same file together", C.Red, onHost)
        Spacer(Modifier.height(12.dp))
        BigChoice(Icons.AutoMirrored.Filled.Login, "Join a room", "Enter a code or invite, or pick a room nearby", C.Blue, onJoin)
        if (recent.isNotEmpty()) {
            SectionTitle("Recent rooms")
            for (r in recent.take(5)) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onRecent(r) }.padding(vertical = 10.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.History, null, tint = C.Faint, modifier = Modifier.size(20.dp))
                    Text(r.name.ifBlank { "Room" }, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.code, color = C.Muted, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}


@Composable
private fun BigChoice(icon: ImageVector, title: String, text: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.22f), C.Surface)))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(color), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodySmall, color = C.Muted)
        }
        Icon(Icons.Default.ChevronRight, null, tint = C.Muted)
    }
}

// ======================================================================= Join

class JoinState {
    var text by mutableStateOf("")
    var password by mutableStateOf("")
    var busy by mutableStateOf(false)
    var progress by mutableStateOf("")
    var error by mutableStateOf("")
    var lan by mutableStateOf<List<RoomInfo>>(emptyList())
    var recent by mutableStateOf<List<RoomInfo>>(emptyList())
    var public by mutableStateOf<List<RoomInfo>>(emptyList())
    var publicLoading by mutableStateOf(false)
    var publicError by mutableStateOf("")
}

@Composable
fun JoinScreen(s: JoinState, onBack: () -> Unit, onJoin: () -> Unit, onCancel: () -> Unit, onPaste: () -> Unit,
               onPick: (RoomInfo) -> Unit, onRefreshPublic: () -> Unit) {
    var showPw by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().imePadding()) {
        SimpleTopBar("Join a room", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            OutlinedTextField(
                value = s.text, onValueChange = { s.text = it; s.error = "" },
                label = { Text("Room code or invite") }, placeholder = { Text("K7PQ-2XMD") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !s.busy,
                trailingIcon = { IconButton(onClick = onPaste, enabled = !s.busy) { Icon(Icons.Default.ContentPaste, "Paste") } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Next),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = s.password, onValueChange = { s.password = it; s.error = "" },
                label = { Text("Password (if any)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !s.busy,
                visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { showPw = !showPw }) { Icon(if (showPw) Icons.Default.VisibilityOff else Icons.Default.Visibility, "Show password") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { if (!s.busy) onJoin() }),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(16.dp))
            if (s.busy) {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text(s.progress.ifBlank { "Joining..." }, Modifier.weight(1f).padding(horizontal = 12.dp))
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
            } else {
                PrimaryButton("Join", onJoin, Modifier.fillMaxWidth(), enabled = s.text.isNotBlank(),
                    icon = { Icon(Icons.AutoMirrored.Filled.Login, null) })
            }
            if (s.error.isNotBlank()) { Spacer(Modifier.height(12.dp)); ErrorBox(s.error) }

            SectionTitle("On this network")
            if (s.lan.isEmpty()) Hint("Rooms hosted on the same Wi-Fi appear here by themselves.")
            s.lan.forEach { RoomRow(it) { onPick(it) }; Spacer(Modifier.height(8.dp)) }
            if (s.recent.isNotEmpty()) {
                SectionTitle("Rooms you joined before")
                s.recent.forEach { RoomRow(it) { onPick(it) }; Spacer(Modifier.height(8.dp)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Public rooms", Modifier.weight(1f))
                if (s.publicLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRefreshPublic) { Icon(Icons.Default.Refresh, "Refresh", tint = C.Muted) }
            }
            when {
                s.publicError.isNotBlank() -> Hint(s.publicError)
                s.public.isEmpty() && !s.publicLoading -> Hint("No public rooms right now.")
            }
            s.public.forEach { RoomRow(it) { onPick(it) }; Spacer(Modifier.height(8.dp)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = C.Faint, modifier = Modifier.padding(bottom = 6.dp))

// ======================================================================= Host

class HostState {
    var roomName by mutableStateOf("")
    var sync by mutableStateOf(false)
    var password by mutableStateOf("")
    var hostOnly by mutableStateOf(false)
    var autoPause by mutableStateOf(true)
    var lan by mutableStateOf(true)
    var public by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var progress by mutableStateOf("")
    var error by mutableStateOf("")
}

@Composable
fun HostScreen(s: HostState, myName: String, onBack: () -> Unit, onOpen: () -> Unit) {
    Column(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().imePadding()) {
        SimpleTopBar("Host a room", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            OutlinedTextField(
                value = s.roomName, onValueChange = { if (it.length <= 40) s.roomName = it },
                label = { Text("Room name") }, placeholder = { Text("${myName.ifBlank { "My" }}'s room") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            SectionTitle("How to watch")
            ModeCard(!s.sync, Icons.Default.Podcasts, "Stream", "This phone sends the movie. Friends need no file.") { s.sync = false }
            Spacer(Modifier.height(10.dp))
            ModeCard(s.sync, Icons.Default.Sync, "Sync", "Everyone has the same file. Only play, pause and seeking are shared.") { s.sync = true }
            SectionTitle("Room")
            OutlinedTextField(
                value = s.password, onValueChange = { s.password = it },
                label = { Text("Password (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                leadingIcon = { Icon(Icons.Default.Lock, null) },
            )
            Spacer(Modifier.height(6.dp))
            SwitchRow("Only I control playback", "Friends can still chat and react", s.hostOnly, { s.hostOnly = it })
            SwitchRow("Wait for anyone who is loading", "The movie pauses by itself and carries on", s.autoPause, { s.autoPause = it })
            SwitchRow("Show on this network", "Phones and PCs on the same Wi-Fi see the room", s.lan, { s.lan = it })
            SwitchRow("Show in the public list", "Anyone using MovieRoom can find it. Use a password to keep strangers out.", s.public, { s.public = it })
            if (!s.sync) {
                Spacer(Modifier.height(8.dp))
                Hint("Stream mode uses this phone's upload: on mobile data a movie can use several GB.")
            }
            Spacer(Modifier.height(16.dp))
            if (s.busy) {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text(s.progress.ifBlank { "Opening the room..." }, Modifier.padding(start = 12.dp))
                    }
                }
            } else PrimaryButton("Open the room", onOpen, Modifier.fillMaxWidth(), icon = { Icon(Icons.Default.MeetingRoom, null) })
            if (s.error.isNotBlank()) { Spacer(Modifier.height(12.dp)); ErrorBox(s.error) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ModeCard(selected: Boolean, icon: ImageVector, title: String, text: String, onClick: () -> Unit) {
    val border = if (selected) C.Red else C.Border
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (selected) C.Red.copy(alpha = 0.12f) else C.Surface)
            .border(if (selected) 2.dp else 1.dp, border, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (selected) C.Red else C.Muted)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodySmall, color = C.Muted)
        }
        RadioButton(selected, onClick)
    }
}

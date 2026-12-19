package com.polemarxos.movieroom.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polemarxos.movieroom.ChatLine
import com.polemarxos.movieroom.Reaction
import com.polemarxos.movieroom.RoomUi
import com.polemarxos.movieroom.SubtitleStyle
import com.polemarxos.movieroom.TextTrack
import com.polemarxos.movieroom.core.Member
import com.polemarxos.movieroom.core.Room
import com.polemarxos.movieroom.core.RoomMode
import com.polemarxos.movieroom.core.SyncMath
import kotlinx.coroutines.delay

/** What the room screen can ask for (the activity does it; the screenshot tests pass a stub). */
interface RoomActions {
    fun toggle() {}
    fun seek(seconds: Double) {}
    fun chat(text: String) {}
    fun react(emoji: String) {}
    /** Push-to-talk: false when the microphone couldn't start. */
    fun talk(on: Boolean): Boolean = false
    fun leave() {}
    fun share() {}
    fun fullscreen() {}
    fun addMovies() {}
    fun subtitleFile() {}
    fun subtitleTrack(t: TextTrack) {}
    fun subtitlesOff() {}
    fun playItem(id: Int) {}
    fun removeItem(id: Int) {}
    fun moveItem(id: Int, delta: Int) {}
    fun setHostOnly(v: Boolean) {}
    fun setAutoPause(v: Boolean) {}
    fun startReadyCheck() {}
    fun cancelReadyCheck() {}
    fun ready(v: Boolean) {}
    fun kick(id: Int) {}
    fun chooseFile() {}
    fun chatVisible(v: Boolean) {}

    object None : RoomActions
}

enum class RoomTab(val title: String) { CHAT("Chat"), PEOPLE("People"), PLAYLIST("Playlist") }

@Composable
fun RoomScreen(
    ui: RoomUi,
    chat: List<ChatLine>,
    subtitle: String?,
    style: SubtitleStyle,
    reactions: List<Pair<Reaction, Float>>,
    unread: Int,
    landscape: Boolean,
    pip: Boolean,
    a: RoomActions,
    video: @Composable (Modifier) -> Unit,
    startTab: RoomTab = RoomTab.CHAT,
    startChatOpen: Boolean = false,
    startControls: Boolean = false,
) {
    var tab by remember { mutableStateOf(startTab) }
    var confirmLeave by remember { mutableStateOf(false) }
    if (pip) {
        VideoArea(ui, subtitle, style, emptyList(), fullscreen = true, pip = true, video = video, onToggle = {}, onSeek = {}, onFullscreen = {},
            modifier = Modifier.fillMaxSize())
        return
    }
    androidx.activity.compose.BackHandler(enabled = !landscape) { confirmLeave = true }
    if (landscape) {
        LandscapeRoom(ui, chat, subtitle, style, reactions, unread, a, video, { confirmLeave = true }, startChatOpen, startControls)
    } else {
        LaunchedEffect(tab) { a.chatVisible(tab == RoomTab.CHAT) }
        Column(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().imePadding()) {
            RoomTopBar(ui, onLeave = { confirmLeave = true }, onShare = a::share)
            VideoArea(
                ui, subtitle, style, reactions, fullscreen = false, pip = false, video = video,
                onToggle = a::toggle, onSeek = a::seek, onFullscreen = a::fullscreen,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                startWithControls = startControls,
            )
            TabRow(tab.ordinal, containerColor = C.Bg, contentColor = C.Text, indicator = { pos ->
                with(TabRowDefaults) { SecondaryIndicator(Modifier.tabIndicatorOffset(pos[tab.ordinal]), color = C.Red) }
            }) {
                for (t in RoomTab.entries) {
                    Tab(tab == t, onClick = { tab = t }, text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t.title, maxLines = 1, softWrap = false)
                            val count = when {
                                t == RoomTab.PEOPLE -> "${ui.members.size}"
                                t == RoomTab.CHAT && unread > 0 && tab != RoomTab.CHAT -> if (unread > 99) "99+" else "$unread"
                                else -> null
                            }
                            if (count != null) {
                                Spacer(Modifier.width(4.dp))
                                Text(count, Modifier.clip(RoundedCornerShape(50)).background(if (t == RoomTab.CHAT) C.Red else C.Surface2)
                                    .padding(horizontal = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (t == RoomTab.CHAT) Color.White else C.Muted, maxLines = 1)
                            }
                            if (t == RoomTab.PLAYLIST && ui.needFile) Box(Modifier.padding(start = 4.dp).size(7.dp).clip(CircleShape).background(C.Red))
                        }
                    })
                }
            }
            Box(Modifier.weight(1f)) {
                when (tab) {
                    RoomTab.CHAT -> ChatPanel(chat, a, ui.talking, Modifier.fillMaxSize())
                    RoomTab.PEOPLE -> PeoplePanel(ui, a)
                    RoomTab.PLAYLIST -> PlaylistPanel(ui, a)
                }
            }
        }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(if (ui.isHost) "Close the room?" else "Leave the room?") },
            text = { Text(if (ui.isHost) "Everyone in the room will be disconnected." else "You can join again with the same code while the room is open.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; a.leave() }) { Text(if (ui.isHost) "Close room" else "Leave", color = C.Red) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Stay") } },
        )
    }
}

@Composable
private fun RoomTopBar(ui: RoomUi, onLeave: () -> Unit, onShare: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(ui.roomName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = buildList {
                add(if (ui.mode == RoomMode.SYNC) "Sync" else "Stream")
                if (ui.isHost) add("You host") else if (ui.pingMs > 0) add("${ui.pingMs} ms")
                if (ui.status.isNotBlank() && ui.isHost) add(ui.status)
            }.joinToString(" · ")
            Text(sub, style = MaterialTheme.typography.bodySmall, color = C.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(C.Surface2).clickable(onClick = onShare).padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(ui.code, style = MaterialTheme.typography.labelMedium, letterSpacing = 0.5.sp, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(5.dp))
            Icon(Icons.Default.Share, "Invite friends", Modifier.size(16.dp), tint = C.Muted)
        }
        IconButton(onClick = onLeave) { Icon(Icons.AutoMirrored.Filled.ExitToApp, if (ui.isHost) "Close room" else "Leave", tint = C.Muted) }
    }
}

// ======================================================================= chat

@Composable
fun ChatPanel(chat: List<ChatLine>, a: RoomActions, talking: Boolean, modifier: Modifier = Modifier, compact: Boolean = false) {
    val list = rememberLazyListState()
    LaunchedEffect(chat.size) { if (chat.isNotEmpty()) list.animateScrollToItem(chat.size - 1) }
    var text by remember { mutableStateOf("") }
    val send = { if (text.isNotBlank()) { a.chat(text); text = "" } }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            items(chat, key = { it.id }) { ChatRow(it) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (e in Room.REACTIONS) {
                Box(Modifier.size(40.dp).clip(CircleShape).clickable { a.react(e) }, contentAlignment = Alignment.Center) { Text(e, fontSize = 20.sp) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            TalkButton(talking, a)
            Spacer(Modifier.width(8.dp))
            TextField(
                value = text, onValueChange = { if (it.length <= 500) text = it },
                placeholder = { Text("Message") }, modifier = Modifier.weight(1f), maxLines = if (compact) 2 else 4,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = C.Surface2, unfocusedContainerColor = C.Surface2),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            IconButton(onClick = send, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = if (text.isNotBlank()) C.Red else C.Faint) }
        }
    }
}

@Composable
private fun ChatRow(l: ChatLine) {
    when (l.kind) {
        ChatLine.Kind.CHAT -> Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalAlignment = if (l.isMe) Alignment.End else Alignment.Start) {
            if (!l.isMe) Text(l.name, style = MaterialTheme.typography.labelSmall, color = nameColor(l.name), modifier = Modifier.padding(start = 10.dp, bottom = 1.dp))
            Text(
                l.text,
                Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).background(if (l.isMe) Color(0xFF1E3A8A) else C.Surface2)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        else -> Text(
            l.text, Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = if (l.kind == ChatLine.Kind.SYSTEM) C.BlueSoft else C.Faint,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

private val palette = listOf(Color(0xFFF87171), Color(0xFFFBBF24), Color(0xFF34D399), Color(0xFF60A5FA), Color(0xFFA78BFA), Color(0xFFF472B6), Color(0xFF2DD4BF))
fun nameColor(name: String): Color {
    var h = 0
    for (c in name) h = (h * 31 + c.code) and 0x7fffffff
    return palette[h % palette.size]
}

/** Hold to talk. */
@Composable
fun TalkButton(talking: Boolean, a: RoomActions, big: Boolean = false) {
    val size = if (big) 56.dp else 44.dp
    Box(
        Modifier.size(size).clip(CircleShape).background(if (talking) C.Green else C.Surface2)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val ok = a.talk(true)
                    waitForUpOrCancellation()
                    if (ok) a.talk(false)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (talking) Icons.Default.Mic else Icons.Default.MicNone, "Hold to talk", tint = if (talking) Color.White else C.Text)
    }
}

// ======================================================================= people

@Composable
fun PeoplePanel(ui: RoomUi, a: RoomActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (ui.readyCheck) {
            Panel {
                Text("Ready check", style = MaterialTheme.typography.titleSmall)
                Text("The movie starts when everyone is ready.", style = MaterialTheme.typography.bodySmall, color = C.Muted)
                Spacer(Modifier.height(10.dp))
                Row {
                    if (ui.myReady) OutlinedButton(onClick = { a.ready(false) }) { Text("Not ready") }
                    else Button(onClick = { a.ready(true) }, colors = ButtonDefaults.buttonColors(containerColor = C.Green)) {
                        Icon(Icons.Default.Check, null); Spacer(Modifier.width(6.dp)); Text("I'm ready")
                    }
                    if (ui.isHost) { Spacer(Modifier.width(8.dp)); TextButton(onClick = a::cancelReadyCheck) { Text("Cancel check") } }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        for (m in ui.members) MemberRow(m, ui, a)
        if (!ui.isHost && ui.connectedVia.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Hint("Connected to the host: ${viaText(ui.connectedVia)}${if (ui.pingMs > 0) " · ${ui.pingMs} ms" else ""}")
        }
        if (ui.isHost) {
            SectionTitle("Room settings")
            Panel {
                SwitchRow("Only I control playback", null, ui.hostOnly, a::setHostOnly)
                SwitchRow("Wait for anyone who is loading", null, ui.autoPause, a::setAutoPause)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = a::startReadyCheck, enabled = !ui.readyCheck && ui.currentItemId >= 0, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.HowToReg, null); Spacer(Modifier.width(8.dp)); Text("Start a ready check")
                }
            }
        }
    }
}

private fun viaText(v: String): String = when {
    v.contains("UDP") -> "through both routers (UDP)"
    v.contains("connected back") -> "the host connected to you"
    v.contains("TCP through") -> "through both routers (TCP)"
    else -> "directly"
}

@Composable
private fun MemberRow(m: Member, ui: RoomUi, a: RoomActions) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(nameColor(m.name).copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
            Text(m.name.take(1).uppercase(), color = nameColor(m.name), fontWeight = FontWeight.Bold)
            if (m.id in ui.speaking) Box(Modifier.matchParentSize().border(2.dp, C.Green, CircleShape))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.name + if (m.id == ui.myId) " (you)" else "", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (m.isHost) Icon(Icons.Default.Star, "Host", Modifier.padding(start = 4.dp).size(16.dp), tint = C.Amber)
            }
            val state = when {
                m.id in ui.speaking -> "Talking"
                m.buffering -> "Loading..."
                ui.mode == RoomMode.SYNC && !m.hasFile && !m.isHost -> "Choosing their copy"
                ui.readyCheck && m.ready -> "Ready"
                ui.readyCheck -> "Not ready yet"
                else -> if (m.isHost) "Host" else "Watching"
            }
            Text(state, style = MaterialTheme.typography.bodySmall, color = when (state) { "Ready", "Talking" -> C.Green; "Loading..." -> C.Amber; else -> C.Muted })
        }
        if (m.buffering) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        if (ui.readyCheck && m.ready) Icon(Icons.Default.CheckCircle, null, tint = C.Green)
        if (ui.isHost && !m.isHost) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More", tint = C.Muted) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Remove from the room") }, onClick = { menu = false; a.kick(m.id) },
                        leadingIcon = { Icon(Icons.Default.PersonRemove, null) })
                }
            }
        }
    }
}

// ======================================================================= playlist

@Composable
fun PlaylistPanel(ui: RoomUi, a: RoomActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (ui.needFile) {
            Panel {
                Text("Choose your copy", style = MaterialTheme.typography.titleSmall)
                Text("This room plays files everyone has. Pick the same movie on your phone: ${ui.playlist.firstOrNull { it.id == ui.currentItemId }?.title ?: ""}",
                    style = MaterialTheme.typography.bodySmall, color = C.Muted)
                if (ui.fileMismatch.isNotBlank()) { Spacer(Modifier.height(8.dp)); ErrorBox(ui.fileMismatch) }
                Spacer(Modifier.height(10.dp))
                Button(onClick = a::chooseFile) { Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Choose file") }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (ui.isHost) {
            PrimaryButton("Add movies", a::addMovies, Modifier.fillMaxWidth(), icon = { Icon(Icons.Default.Add, null) })
            Spacer(Modifier.height(12.dp))
        }
        if (ui.playlist.isEmpty()) Hint(if (ui.isHost) "Add one or more movies from your phone. They play one after another." else "The host hasn't added a movie yet.")
        ui.playlist.forEachIndexed { i, it ->
            val current = it.id == ui.currentItemId
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (current) C.Red.copy(alpha = 0.14f) else C.Surface)
                    .clickable(enabled = ui.isHost && !current) { a.playItem(it.id) }.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (current) Icons.Default.PlayCircle else Icons.Default.Movie, null, tint = if (current) C.Red else C.Muted)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(it.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    val info = listOfNotNull(
                        if (it.duration > 0) SyncMath.formatTime(it.duration) else null,
                        if (it.size > 0) formatSize(it.size) else null,
                        if (current) "Now showing" else null,
                    ).joinToString(" · ")
                    Text(info, style = MaterialTheme.typography.bodySmall, color = C.Muted)
                }
                if (ui.isHost) {
                    IconButton(onClick = { a.moveItem(it.id, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move up") }
                    IconButton(onClick = { a.removeItem(it.id) }) { Icon(Icons.Default.Close, "Remove", tint = C.Muted) }
                }
            }
        }
        SectionTitle("Subtitles")
        Panel {
            Text(when (ui.subs.kind) { "file", "track" -> ui.subs.name.ifBlank { "On" }; else -> "Off" }, style = MaterialTheme.typography.bodyLarge)
            Text(if (ui.isHost) "The subtitles you choose appear for everyone. Each viewer sets their own size and colour in Settings."
                 else "The host chooses the subtitles. Set their size, colour and timing in Settings.",
                style = MaterialTheme.typography.bodySmall, color = C.Muted)
            if (ui.isHost) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = a::subtitleFile, enabled = ui.currentItemId >= 0) { Text("Subtitle file") }
                    if (ui.subs.kind != "none") TextButton(onClick = a::subtitlesOff) { Text("Off") }
                }
                if (ui.textTracks.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Inside the movie:", style = MaterialTheme.typography.labelMedium, color = C.Muted)
                    for (t in ui.textTracks) {
                        val on = ui.subs.kind == "track" && ui.subs.trackId == t.trackId
                        Row(Modifier.fillMaxWidth().clickable { a.subtitleTrack(t) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(on, { a.subtitleTrack(t) })
                            Text(t.label)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

fun formatSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", b / (1024.0 * 1024))
    else -> String.format(java.util.Locale.US, "%.0f KB", b / 1024.0)
}

// ======================================================================= landscape

@Composable
private fun LandscapeRoom(
    ui: RoomUi, chat: List<ChatLine>, subtitle: String?, style: SubtitleStyle, reactions: List<Pair<Reaction, Float>>, unread: Int,
    a: RoomActions, video: @Composable (Modifier) -> Unit, onLeave: () -> Unit, startChatOpen: Boolean, startControls: Boolean,
) {
    var chatOpen by remember { mutableStateOf(startChatOpen) }
    var panel by remember { mutableStateOf<RoomTab?>(null) }
    LaunchedEffect(chatOpen) { a.chatVisible(chatOpen) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
      Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
        VideoArea(
            ui, subtitle, style, reactions, fullscreen = true, pip = false, video = video,
            onToggle = a::toggle, onSeek = a::seek, onFullscreen = a::fullscreen, modifier = Modifier.fillMaxSize(),
            startWithControls = startControls,
            topBar = {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onLeave) { Icon(Icons.AutoMirrored.Filled.ExitToApp, "Leave", tint = Color.White) }
                    Text(ui.roomName, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = a::share) { Text(ui.code, color = Color.White, letterSpacing = 1.sp, maxLines = 1, softWrap = false); Spacer(Modifier.width(6.dp)); Icon(Icons.Default.Share, null, Modifier.size(16.dp), tint = Color.White) }
                    IconButton(onClick = { panel = RoomTab.PEOPLE }) { Icon(Icons.Default.Groups, "People", tint = Color.White) }
                    IconButton(onClick = { panel = RoomTab.PLAYLIST }) {
                        BadgedBox(badge = { if (ui.needFile) Badge() }) { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, "Playlist", tint = Color.White) }
                    }
                }
            },
        )
        // recent chat floats over the picture while the chat is closed
        if (!chatOpen) FloatingChat(chat, Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 16.dp, top = 60.dp).widthIn(max = 340.dp))
        // always at hand: talk and chat
        if (!chatOpen) Column(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TalkButton(ui.talking, a, big = true)
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(Color(0x99111827)).clickable { chatOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
                    Icon(Icons.AutoMirrored.Filled.Chat, "Chat", tint = Color.White)
                }
            }
        }
        }
        AnimatedVisibility(chatOpen, Modifier.fillMaxHeight(), enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) {
            Column(Modifier.fillMaxHeight().width(320.dp).background(C.Bg).navigationBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Chat", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { chatOpen = false }) { Icon(Icons.Default.Close, "Close chat") }
                }
                ChatPanel(chat, a, ui.talking, Modifier.weight(1f), compact = true)
            }
        }
      }
        panel?.let { p ->
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable { panel = null }) {
                Column(
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(380.dp).background(C.Bg).clickable(enabled = false) {}
                        .navigationBarsPadding(),
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (p == RoomTab.PEOPLE) "People · ${ui.members.size}" else "Playlist", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        IconButton(onClick = { panel = null }) { Icon(Icons.Default.Close, "Close") }
                    }
                    Box(Modifier.weight(1f)) { if (p == RoomTab.PEOPLE) PeoplePanel(ui, a) else PlaylistPanel(ui, a) }
                }
            }
        }
    }
}

@Composable
private fun FloatingChat(chat: List<ChatLine>, modifier: Modifier) {
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(500) } }
    val shownSince = remember { HashMap<Long, Long>() }
    val recent = chat.filter { it.kind == ChatLine.Kind.CHAT }.takeLast(4)
    for (l in recent) shownSince.getOrPut(l.id) { now }
    val visible = recent.filter { now - (shownSince[it.id] ?: now) < 8000 }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (l in visible) {
            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text(l.name + "  ", color = nameColor(l.name), style = MaterialTheme.typography.labelMedium)
                Text(l.text, color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

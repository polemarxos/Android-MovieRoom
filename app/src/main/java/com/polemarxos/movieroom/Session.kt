package com.polemarxos.movieroom

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.polemarxos.movieroom.core.*
import com.polemarxos.movieroom.voice.VoiceChat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One line in the chat panel: a message, or a room event ("Maria paused at 1:02:14"). */
data class ChatLine(val id: Long, val name: String, val text: String, val kind: Kind, val isMe: Boolean = false) {
    enum class Kind { CHAT, ACTIVITY, SYSTEM }
}

data class Reaction(val id: Long, val name: String, val emoji: String)

data class TextTrack(val trackId: Int, val label: String)

/** Everything the room screen shows, rebuilt whenever something changes. */
data class RoomUi(
    val code: String = "",
    val roomName: String = "",
    val isHost: Boolean = false,
    val myId: Int = 0,
    val mode: RoomMode = RoomMode.STREAM,
    val members: List<Member> = emptyList(),
    val speaking: Set<Int> = emptySet(),
    val playlist: List<PlaylistItem> = emptyList(),
    val currentItemId: Int = -1,
    val playing: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val buffered: Double = 0.0,
    val banner: String = "",
    val subs: SubtitleState = SubtitleState(),
    val hostOnly: Boolean = false,
    val autoPause: Boolean = true,
    val readyCheck: Boolean = false,
    val myReady: Boolean = false,
    val pingMs: Long = 0,
    val status: String = "",
    /** Sync mode guest: this movie still needs the viewer's own copy. */
    val needFile: Boolean = false,
    val fileMismatch: String = "",
    val textTracks: List<TextTrack> = emptyList(),
    val talking: Boolean = false,
    val invite: String = "",
    val connectedVia: String = "",
    val videoAspect: Float = 16f / 9f,
    val canControl: Boolean = true,
)

/**
 * The room the app is in, kept outside the screen so turning the phone, picture-in-picture and the app going to the
 * background don't drop it. Runs the player and keeps it on the room's clock (a port of the Windows app's sync loop).
 */
@OptIn(UnstableApi::class)
object Session : RoomListener {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: Context

    @Volatile var room: Room? = null; private set
    var player: ExoPlayer? = null; private set
    var voice: VoiceChat? = null; private set

    private val _ui = MutableStateFlow(RoomUi())
    val ui: StateFlow<RoomUi> = _ui
    private val _chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val chat: StateFlow<List<ChatLine>> = _chat
    private val _reactions = MutableSharedFlow<Reaction>(extraBufferCapacity = 32)
    val reactions: SharedFlow<Reaction> = _reactions
    private val _subtitle = MutableStateFlow<String?>(null)
    val subtitle: StateFlow<String?> = _subtitle
    /** Set when the room ends on its own (host closed it, connection lost); the screen shows it and goes home. */
    private val _ended = MutableStateFlow<String?>(null)
    val ended: StateFlow<String?> = _ended
    /** New chat while the chat isn't visible. */
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread
    var chatVisible = false
        set(v) { field = v; if (v) _unread.value = 0 }

    private var lineId = 0L
    /** Each viewer's subtitle timing (from Settings), kept here so the 10-a-second check doesn't read the settings. */
    @Volatile var subDelayMs = 0
    /** The name of the room being joined, when it came from a list (guests aren't told it otherwise). */
    var joiningRoomName = ""
    private var guestRoomName = ""

    // ---------- player state (the sync loop) ----------
    private var loadedItemId = -1
    private var loadedSource: String? = null
    private var fileReady = false
    private var appliedSubsVersion = -1
    private var endedItemId = -1
    private var lastSeekMs = 0L
    private var bufferingSinceMs = -1L
    private var notBufferingSinceMs = -1L
    private var bufferingReported = false
    private var ticks = 0
    private var cues: List<Cue> = emptyList()
    private var exoCueText: String? = null
    private var status = ""
    private var fileMismatch = ""
    /** Sync mode: the copy of each playlist item this viewer picked. */
    private val syncFiles = HashMap<Int, Uri>()
    private var hasFileReported: Boolean? = null
    private var playerError = false

    fun init(context: Context) {
        app = context.applicationContext
    }

    val inRoom: Boolean get() = room != null

    // ---------- entering and leaving ----------

    suspend fun host(name: String, options: HostOptions): HostRoom {
        val h = HostRoom(name, options)
        withContext(Dispatchers.IO) {
            try {
                h.start()
            } catch (e: Exception) {
                h.close()
                throw e
            }
        }
        attach(h)
        return h
    }

    suspend fun join(name: String, options: JoinOptions, progress: (String) -> Unit, cancelled: () -> Boolean): GuestRoom {
        val g = withContext(Dispatchers.IO) {
            GuestRoom.join(name, options, { p -> main.post { progress(p) } }, cancelled)
        }
        if (cancelled()) {
            g.close()
            throw InterruptedException()
        }
        attach(g)
        return g
    }

    private fun attach(r: Room) {
        leaveQuietly()
        room = r
        _ended.value = null
        _chat.value = emptyList()
        _unread.value = 0
        lineId = 0
        status = ""
        fileMismatch = ""
        syncFiles.clear()
        hasFileReported = null
        resetPlayerState()
        voice = VoiceChat(r).also { it.volume = Prefs.load().voiceVolume }
        // the stream comes from the host over the internet: give it time instead of failing after 8 s
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(45_000)
        val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(app, http))
        player = ExoPlayer.Builder(app).setMediaSourceFactory(sources).build().also { p ->
            p.addListener(playerListener)
            p.playWhenReady = false
        }
        r.addListener(this)
        val saved = Prefs.load()
        subDelayMs = saved.subs.delayMs
        guestRoomName = joiningRoomName.ifBlank { saved.recent.firstOrNull { it.code == r.code }?.name ?: "" }
        joiningRoomName = ""
        if (r is GuestRoom) Prefs.rememberRoom(r.code, guestRoomName)
        system(if (r is HostRoom) "Room ${r.code} is open. Share the code or the invite with your friends." else "You joined room ${r.code}.")
        if (r is GuestRoom && r.connectedVia.contains("UDP")) Log.write("Connected through both routers (UDP)")
        ContextCompat.startForegroundService(app, Intent(app, RoomService::class.java))
        refresh()
        scope.launch { tickLoop(r) }
    }

    private fun resetPlayerState() {
        loadedItemId = -1
        loadedSource = null
        fileReady = false
        appliedSubsVersion = -1
        endedItemId = -1
        bufferingSinceMs = -1
        notBufferingSinceMs = -1
        bufferingReported = false
        cues = emptyList()
        exoCueText = null
        playerError = false
        _subtitle.value = null
    }

    /** Leaves the room (the host closes it for everyone). */
    fun leave() {
        leaveQuietly()
        _ended.value = null
    }

    private fun leaveQuietly() {
        val r = room ?: return
        room = null
        r.removeListener(this)
        try { r.close() } catch (_: Exception) {}
        voice?.close()
        voice = null
        player?.release()
        player = null
        app.stopService(Intent(app, RoomService::class.java))
        _ui.value = RoomUi()
    }

    // ---------- room events (background threads) ----------

    override fun roomChanged() = main.post { refresh() }.let {}
    override fun playbackChanged() = main.post { refresh() }.let {}
    override fun subtitlesChanged() = main.post { appliedSubsVersion = -1; applySubtitles(); refresh() }.let {}
    override fun chat(name: String, text: String, isMe: Boolean) = main.post {
        add(ChatLine(0, name, text, ChatLine.Kind.CHAT, isMe))
        if (!chatVisible && !isMe) _unread.value++
    }.let {}
    override fun reaction(name: String, emoji: String) = main.post { _reactions.tryEmit(Reaction(++lineId, name, emoji)) }.let {}
    override fun activity(text: String) = main.post { add(ChatLine(0, "", text, ChatLine.Kind.ACTIVITY)) }.let {}
    override fun voice(memberId: Int, data: ByteArray) { voice?.receive(memberId, data) }
    override fun status(text: String) = main.post { status = text; refresh() }.let {}
    override fun disconnected(reason: String) = main.post {
        if (room == null) return@post
        Log.write("Room ended: $reason")
        leaveQuietly()
        _ended.value = reason
    }.let {}

    private fun add(l: ChatLine) {
        val list = _chat.value
        _chat.value = (if (list.size > 300) list.drop(list.size - 300) else list) + l.copy(id = ++lineId)
    }

    fun system(text: String) = add(ChatLine(0, "", text, ChatLine.Kind.SYSTEM))

    fun endedSeen() { _ended.value = null }

    // ---------- actions from the screen ----------

    fun command(action: String, pos: Double = 0.0) {
        val r = room ?: return
        if (r.state().hostOnly && !r.isHost) {
            system("Only the host can control playback in this room.")
            return
        }
        r.command(action, pos)
    }

    fun sendChat(text: String) = room?.sendChat(text)
    fun sendReaction(e: String) = room?.sendReaction(e)
    fun setReady(v: Boolean) = room?.setReady(v)

    fun talk(on: Boolean): Boolean {
        val v = voice ?: return false
        val ok = if (on) v.startTalking() else { v.stopTalking(); true }
        refresh()
        return ok
    }

    fun setVoiceVolume(v: Float) { voice?.volume = v }

    /** Sync mode: the viewer picked their copy of the current movie. */
    fun chooseSyncFile(itemId: Int, uri: Uri) {
        val r = room ?: return
        val item = r.state().findItem(itemId) ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val f = ContentFile.from(app, uri) ?: return@withContext "This file can't be read."
                if (item.size > 0 && f.size != item.size) return@withContext "This isn't the same file as the host's (different size)."
                if (item.fingerprint.isNotEmpty() && FileTools.fingerprint(f) != item.fingerprint) return@withContext "This isn't the same file as the host's."
                ""
            }
            if (ok == "") {
                syncFiles[itemId] = uri
                fileMismatch = ""
                loadedItemId = -1          // load it on the next tick
            } else {
                fileMismatch = ok
                system(ok)
            }
            refresh()
        }
    }

    fun hostAddFiles(uris: List<Uri>) {
        val h = room as? HostRoom ?: return
        scope.launch {
            val files = withContext(Dispatchers.IO) { uris.mapNotNull { ContentFile.from(app, it) } }
            if (files.size < uris.size) system("Some files couldn't be read and were left out.")
            withContext(Dispatchers.IO) { h.addFiles(files) }
        }
    }

    fun hostSubtitleFile(uri: Uri) {
        val h = room as? HostRoom ?: return
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    val f = ContentFile.from(app, uri) ?: return@withContext "This file can't be read."
                    if (f.size > 3 * 1024 * 1024) return@withContext "The subtitle file is too big (over 3 MB)."
                    val bytes = f.openAt(0).use { it.readBytes() }
                    h.setSubtitleText(f.name, FileTools.decodeSubtitle(bytes))
                    ""
                } catch (e: Exception) {
                    e.message ?: "Couldn't read the subtitles."
                }
            }
            if (err != "") system(err)
        }
    }

    // ---------- the sync loop ----------

    private suspend fun tickLoop(r: Room) {
        while (room === r) {
            try { tick(r) } catch (e: Exception) { Log.write("Sync tick failed", e) }
            kotlinx.coroutines.delay(100)
        }
    }

    private fun tick(r: Room) {
        ticks++
        val p = player ?: return
        updateSubtitleText(p, r)
        if (ticks % 2 != 0) return            // the rest every 200 ms, like Windows

        val pb = r.currentPlayback()
        val item = r.currentItem()
        if (item == null) {
            if (loadedItemId != -1) {
                p.stop()
                p.clearMediaItems()
                loadedItemId = -1
                fileReady = false
            }
        } else if (item.id != loadedItemId) {
            loadItem(r, item)
        } else if (fileReady) {
            follow(r, pb, item, p)
        }
        reportBuffering(r, item, p)
        if (ticks % 100 == 0) logStatus(r, p)
        if (ticks % 5 == 0 || item == null) refresh()
        else updateClock(r, p, item, pb)
    }

    private var lastStreamBytes = 0L
    private var retries = 0

    /** Every 10 s a line for the debug log: connection, stream speed and what the player is doing. */
    private fun logStatus(r: Room, p: ExoPlayer) {
        val parts = ArrayList<String>()
        if (r is GuestRoom) {
            parts.add("ping ${r.pingMs} ms")
            val b = r.streamBytes
            if (b > lastStreamBytes || lastStreamBytes > 0) parts.add("stream ${(b - lastStreamBytes) / 10 / 1024} KB/s")
            lastStreamBytes = b
        } else if (r is HostRoom) parts.add("${r.peerCount} connected")
        if (loadedItemId >= 0) {
            val state = when (p.playbackState) { Player.STATE_BUFFERING -> "loading"; Player.STATE_READY -> if (p.isPlaying) "playing" else "paused"; Player.STATE_ENDED -> "ended"; else -> "idle" }
            parts.add("player $state at ${SyncMath.formatTime(p.currentPosition / 1000.0)} (room ${SyncMath.formatTime(r.expectedPosition())}), buffered ${(p.bufferedPosition - p.currentPosition) / 1000} s")
        }
        Log.write("Status: " + parts.joinToString(", "))
    }

    private fun loadItem(r: Room, item: PlaylistItem) {
        val p = player ?: return
        var source: String? = null
        if (r is HostRoom) {
            source = hostSourceOf(r, item.id)
        } else if (r is GuestRoom) {
            if (r.state().mode == RoomMode.STREAM) source = r.streamUrl(item)
            else {
                val mine = syncFiles[item.id]
                if (mine == null) {
                    reportHasFile(r, false)
                    refresh()
                    return
                }
                source = mine.toString()
                reportHasFile(r, true)
            }
        }
        if (source == null) return
        if (bufferingReported) {
            bufferingReported = false        // the host forgets loading states when a movie starts: report again
            bufferingSinceMs = -1
        }
        loadedItemId = item.id
        loadedSource = source
        retries = 0
        fileReady = false
        appliedSubsVersion = -1
        endedItemId = -1
        playerError = false
        cues = emptyList()
        exoCueText = null
        p.setMediaItem(MediaItem.fromUri(source))
        p.prepare()
        p.playWhenReady = false
        Log.write("Loading item ${item.id} (${item.title})")
        refresh()
    }

    private fun hostSourceOf(h: HostRoom, itemId: Int): String? = h.hostSource(itemId)?.let { (it as? ContentFile)?.uri?.toString() ?: (it as? DiskFile)?.file?.let { f -> Uri.fromFile(f).toString() } }

    private fun reportHasFile(r: Room, v: Boolean) {
        if (hasFileReported == v) return
        hasFileReported = v
        r.reportHasFile(v)
    }

    private fun durationSec(p: Player): Double = if (p.duration == C.TIME_UNSET || p.duration <= 0) 0.0 else p.duration / 1000.0

    /** Keeps this player on the room's clock. */
    private fun follow(r: Room, pb: Playback, item: PlaylistItem, p: ExoPlayer) {
        if (!r.clockReady) return
        val dur = durationSec(p)
        if (r is HostRoom && dur > 0 && Math.abs(item.duration - dur) > 0.5) r.setDuration(item.id, dur)
        var expected = r.expectedPosition()
        if (dur > 0) expected = minOf(expected, dur - 0.05)

        // the end: the host moves on to the next movie
        if (pb.playing && dur > 0 && r.expectedPosition() >= dur - 0.25) {
            if (r is HostRoom && endedItemId != item.id) {
                endedItemId = item.id
                r.itemEnded(item.id)
            }
            return
        }

        val wantPlay = pb.playing
        if (p.playWhenReady != wantPlay) p.playWhenReady = wantPlay
        val now = Room.localMs()
        val actual = p.currentPosition / 1000.0
        val d = SyncMath.decide(expected, actual, pb.playing)
        if (d.seek) {
            if (now - lastSeekMs > 1500) {
                lastSeekMs = now
                p.playbackParameters = PlaybackParameters(1f)
                p.seekTo((d.seekTo * 1000).toLong())
            }
        } else if (Math.abs(p.playbackParameters.speed - d.speed) > 0.001) {
            p.playbackParameters = PlaybackParameters(d.speed.toFloat())
        }
    }

    /** Tells the room when this player is loading (debounced so short hiccups don't pause everyone). */
    private fun reportBuffering(r: Room, item: PlaylistItem?, p: ExoPlayer) {
        val now = Room.localMs()
        val buffering = item != null && loadedItemId == item.id && !playerError &&
            (!fileReady || p.playbackState == Player.STATE_BUFFERING)
        if (buffering) {
            notBufferingSinceMs = -1
            if (bufferingSinceMs < 0) bufferingSinceMs = now
            if (!bufferingReported && now - bufferingSinceMs > 700) {
                bufferingReported = true
                r.reportBuffering(true)
            }
        } else {
            bufferingSinceMs = -1
            if (notBufferingSinceMs < 0) notBufferingSinceMs = now
            if (bufferingReported && now - notBufferingSinceMs > 400) {
                bufferingReported = false
                r.reportBuffering(false)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val p = player ?: return
            val r = room ?: return
            if (state == Player.STATE_READY && !fileReady && loadedItemId >= 0) {
                fileReady = true
                Log.write("Movie ready (${SyncMath.formatTime(durationSec(p))})")
                applySubtitles()
                val dur = durationSec(p)
                if (r is HostRoom && dur > 0) r.setDuration(loadedItemId, dur)
                refresh()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.write("Player error: ${error.errorCodeName}", error)
            val item = loadedItemId
            val network = error.errorCode in 2000..2999          // ERROR_CODE_IO_*: the stream, not the file
            if (network && room is GuestRoom && retries < 8) {
                // a slow or interrupted stream: try again by itself where it was
                retries++
                main.postDelayed({
                    val p = player ?: return@postDelayed
                    if (loadedItemId != item || room == null) return@postDelayed
                    Log.write("Loading the movie again (try $retries)")
                    p.prepare()
                }, 2000)
                return
            }
            playerError = true
            system("The player could not open this movie (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')}).")
        }

        override fun onCues(cueGroup: CueGroup) {
            exoCueText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").ifBlank { null }
        }

        override fun onTracksChanged(tracks: Tracks) {
            // the movie's subtitle tracks are known only now: select the room's one if it isn't yet
            val s = room?.subtitles()
            if (s != null && s.kind == "track") {
                val t = textTracks().firstOrNull { it.first.trackId == s.trackId }
                if (t != null && !t.second.isSelected) applySubtitles(force = true)
            }
            refresh()
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = refresh()
    }

    private fun subsKind(): String = room?.subtitles()?.kind ?: "none"

    /** Embedded subtitle tracks of the loaded movie, numbered from 1 like mpv's "sid" (what the Windows app sends). */
    private fun textTracks(): List<Pair<TextTrack, Tracks.Group>> {
        val p = player ?: return emptyList()
        val list = ArrayList<Pair<TextTrack, Tracks.Group>>()
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            val f = g.getTrackFormat(0)
            val n = list.size + 1
            val lang = f.language?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { it } }
            val label = listOfNotNull(f.label, lang).distinct().joinToString(" · ").ifBlank { "Track $n" }
            list.add(TextTrack(n, label) to g)
        }
        return list
    }

    private fun applySubtitles(force: Boolean = false) {
        val r = room ?: return
        val p = player ?: return
        val s = r.subtitles()
        if (!force && appliedSubsVersion == s.version) return
        appliedSubsVersion = s.version
        when (s.kind) {
            "file" -> {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                val text = s.content
                val fmt = s.format
                scope.launch {
                    cues = withContext(Dispatchers.Default) { try { SubtitleParser.parse(text, fmt) } catch (e: Exception) { emptyList() } }
                }
            }
            "track" -> {
                cues = emptyList()
                val t = textTracks().firstOrNull { it.first.trackId == s.trackId }
                val b = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                if (t != null) b.setOverrideForType(TrackSelectionOverride(t.second.mediaTrackGroup, 0))
                p.trackSelectionParameters = b.build()
            }
            else -> {
                cues = emptyList()
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
        }
    }

    private fun updateSubtitleText(p: ExoPlayer, r: Room) {
        val kind = subsKind()
        val text = when {
            loadedItemId < 0 -> null
            kind == "file" -> SubtitleParser.at(cues, p.currentPosition - subDelayMs)
            kind == "track" -> exoCueText
            else -> null
        }
        if (_subtitle.value != text) _subtitle.value = text
    }

    // ---------- what the screen shows ----------

    private fun updateClock(r: Room, p: ExoPlayer, item: PlaylistItem?, pb: Playback) {
        val u = _ui.value
        val dur = if (durationSec(p) > 0) durationSec(p) else item?.duration ?: 0.0
        val pos = if (item == null) 0.0 else minOf(r.expectedPosition(), if (dur > 0) dur else Double.MAX_VALUE)
        _ui.value = u.copy(position = pos, duration = dur, playing = pb.playing, buffered = maxOf(pos, p.bufferedPosition / 1000.0),
            talking = voice?.talking == true, speaking = voice?.speaking() ?: emptySet())
    }

    fun refresh() {
        val r = room ?: return
        val p = player
        val st = r.state()
        val pb = r.currentPlayback()
        val item = st.findItem(pb.itemId)
        val dur = if (p != null && durationSec(p) > 0) durationSec(p) else item?.duration ?: 0.0
        val pos = if (item == null) 0.0 else minOf(r.expectedPosition(), if (dur > 0) dur else Double.MAX_VALUE)
        val me = st.findMember(r.myId)
        val needFile = r is GuestRoom && st.mode == RoomMode.SYNC && item != null && !syncFiles.containsKey(item.id)
        val vs = p?.videoSize
        val aspect = if (vs != null && vs.width > 0 && vs.height > 0) vs.width * vs.pixelWidthHeightRatio / vs.height else 16f / 9f
        _ui.value = RoomUi(
            code = r.code,
            roomName = (r as? HostRoom)?.roomName ?: guestRoomName.ifBlank { null }
                ?: (st.members.firstOrNull { it.isHost }?.name?.let { "$it's room" } ?: "Room"),
            isHost = r is HostRoom,
            myId = r.myId,
            mode = st.mode,
            members = st.members,
            speaking = voice?.speaking() ?: emptySet(),
            playlist = st.playlist,
            currentItemId = pb.itemId,
            playing = pb.playing,
            position = pos,
            duration = dur,
            buffered = if (p != null) maxOf(pos, p.bufferedPosition / 1000.0) else pos,
            banner = banner(r, pb, item, st, needFile),
            subs = r.subtitles().also { it.content = "" },
            hostOnly = st.hostOnly,
            autoPause = st.autoPause,
            readyCheck = st.readyCheck,
            myReady = me?.ready == true,
            pingMs = (r as? GuestRoom)?.pingMs ?: 0,
            status = status,
            needFile = needFile,
            fileMismatch = fileMismatch,
            textTracks = if (r is HostRoom) textTracks().map { it.first } else emptyList(),
            talking = voice?.talking == true,
            invite = (r as? HostRoom)?.inviteText() ?: "",
            connectedVia = (r as? GuestRoom)?.connectedVia ?: "",
            videoAspect = aspect.coerceIn(0.5f, 3f),
            canControl = r is HostRoom || !st.hostOnly,
        )
    }

    private fun banner(r: Room, pb: Playback, item: PlaylistItem?, st: RoomState, needFile: Boolean): String {
        if (item == null) return if (r is HostRoom) "Add a movie in the Playlist to start" else "Waiting for the host to pick a movie"
        if (needFile) return "Choose your copy of ${item.title}"
        if (st.readyCheck) return "Ready check: ${st.members.count { it.ready }} of ${st.members.size} ready"
        if (pb.reason == "buffering") {
            val who = st.members.filter { it.buffering }.map { it.name }
            return if (who.isEmpty()) "Loading..." else "Waiting for ${who.joinToString(", ")}..."
        }
        if (!fileReady && loadedItemId == item.id && !playerError) return "Loading the movie..."
        return ""
    }
}

package com.polemarxos.movieroom.core

import java.util.concurrent.CopyOnWriteArrayList

/** What the screen hears from a room. Called on background threads. */
interface RoomListener {
    fun roomChanged() {}
    fun playbackChanged() {}
    fun subtitlesChanged() {}
    fun chat(name: String, text: String, isMe: Boolean) {}
    fun reaction(name: String, emoji: String) {}
    fun activity(text: String) {}
    fun voice(memberId: Int, data: ByteArray) {}
    fun disconnected(reason: String) {}
    fun status(text: String) {}
}

/**
 * What the screen sees of a room, the same for the host and for guests. The host's app keeps the room's clock;
 * every player (the host's too) follows it.
 */
abstract class Room {
    protected val gate = Any()
    protected var state = RoomState()
    protected var pb = Playback()
    protected var subs = SubtitleState()
    private val listeners = CopyOnWriteArrayList<RoomListener>()

    @Volatile var myId = 0
    @Volatile var myName = ""
    @Volatile var code = ""
    val isHost: Boolean get() = this is HostRoom

    fun addListener(l: RoomListener) { listeners.add(l) }
    fun removeListener(l: RoomListener) { listeners.remove(l) }

    companion object {
        private val base = System.nanoTime()
        /** Monotonic local milliseconds. */
        fun localMs(): Long = (System.nanoTime() - base) / 1_000_000L + 1_000_000L

        val REACTIONS = listOf("\u2764", "😂", "😮", "👏", "🔥", "👍")

        fun cleanChat(text: String?): String {
            if (text == null) return ""
            val t = text.replace("\r", "").trim()
            return if (t.length > 500) t.substring(0, 500) else t
        }

        fun cleanName(name: String?): String {
            var t = (name ?: "").replace('\r', ' ').replace('\n', ' ').trim()
            if (t.length > 24) t = t.substring(0, 24).trim()
            if (t.isEmpty()) t = "Guest"
            return t
        }
    }

    /** The room clock (the host's local clock). */
    abstract fun hostNowMs(): Long

    /** False until a guest knows how far its clock is from the host's. */
    open val clockReady: Boolean get() = true

    fun state(): RoomState = synchronized(gate) { state.copy() }
    fun currentPlayback(): Playback = synchronized(gate) { pb.copy() }
    fun subtitles(): SubtitleState = synchronized(gate) { subs.copy() }
    fun expectedPosition(): Double = synchronized(gate) { pb.positionAt(hostNowMs()) }
    fun currentItem(): PlaylistItem? = synchronized(gate) { state.findItem(pb.itemId)?.copy() }
    fun memberName(id: Int): String = synchronized(gate) { state.findMember(id)?.name ?: "Someone" }

    // ---------- actions every member can take (the host checks them) ----------

    /** action: play / pause / toggle / seek (pos in seconds). */
    abstract fun command(action: String, pos: Double = 0.0)
    abstract fun sendChat(text: String)
    abstract fun sendReaction(emoji: String)
    abstract fun setReady(ready: Boolean)
    abstract fun reportBuffering(buffering: Boolean)
    abstract fun sendVoice(data: ByteArray)
    abstract fun reportHasFile(hasFile: Boolean)
    abstract fun close()

    // ---------- raising events ----------

    protected fun onRoomChanged() = listeners.forEach { safe { it.roomChanged() } }
    protected fun onPlaybackChanged() = listeners.forEach { safe { it.playbackChanged() } }
    protected fun onSubtitlesChanged() = listeners.forEach { safe { it.subtitlesChanged() } }
    protected fun onChat(name: String, text: String, isMe: Boolean) = listeners.forEach { safe { it.chat(name, text, isMe) } }
    protected fun onReaction(name: String, emoji: String) = listeners.forEach { safe { it.reaction(name, emoji) } }
    protected fun onActivity(text: String) = listeners.forEach { safe { it.activity(text) } }
    protected fun onVoice(memberId: Int, data: ByteArray) = listeners.forEach { safe { it.voice(memberId, data) } }
    protected fun onDisconnected(reason: String) = listeners.forEach { safe { it.disconnected(reason) } }
    protected fun onStatus(text: String) = listeners.forEach { safe { it.status(text) } }

    private inline fun safe(f: () -> Unit) {
        try { f() } catch (e: Exception) { Log.write("Room listener failed", e) }
    }
}

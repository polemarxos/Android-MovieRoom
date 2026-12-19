package com.polemarxos.movieroom.core

import org.json.JSONArray
import org.json.JSONObject

enum class RoomMode { STREAM, SYNC }

class Member(
    var id: Int = 0,
    var name: String = "",
    var isHost: Boolean = false,
    var ready: Boolean = false,
    var buffering: Boolean = false,
    var hasFile: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("n", name).put("h", isHost).put("r", ready)
        .put("b", buffering).put("f", hasFile)

    fun copy() = Member(id, name, isHost, ready, buffering, hasFile)

    companion object {
        fun fromJson(o: JSONObject) = Member(
            Json.int(o, "id").toInt(), Json.str(o, "n"), Json.bool(o, "h"), Json.bool(o, "r"),
            Json.bool(o, "b"), Json.bool(o, "f", true),
        )
    }
}

class PlaylistItem(
    var id: Int = 0,
    var title: String = "",
    var size: Long = 0,
    var fingerprint: String = "",
    var duration: Double = 0.0,
    /** Host only: where the file is (never sent). */
    var source: MediaFile? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("n", title).put("s", size).put("fp", fingerprint)
        .put("d", Json.d(duration))

    fun copy() = PlaylistItem(id, title, size, fingerprint, duration, source)

    /** ".mkv" — used in stream URLs so the player recognises the format. */
    fun extension(): String {
        val dot = title.lastIndexOf('.')
        if (dot < 0 || title.length - dot > 6 || dot == title.length - 1) return ".bin"
        return title.substring(dot).lowercase(java.util.Locale.ROOT)
    }

    fun titleWithoutExtension(): String {
        val dot = title.lastIndexOf('.')
        return if (dot > 0 && title.length - dot <= 6) title.substring(0, dot) else title
    }

    companion object {
        fun fromJson(o: JSONObject) = PlaylistItem(
            Json.int(o, "id").toInt(), Json.str(o, "n"), Json.int(o, "s"), Json.str(o, "fp"), Json.num(o, "d"),
        )
    }
}

class Playback(
    var playing: Boolean = false,
    /** seconds, valid at hostMs */
    var position: Double = 0.0,
    var hostMs: Long = 0,
    var itemId: Int = -1,
    /** why it is paused: "" / "buffering" / "ready" */
    var reason: String = "",
) {
    fun toJson(): JSONObject = Json.msg("pb").put("p", playing).put("x", Json.d(position)).put("h", hostMs)
        .put("i", itemId).put("r", reason)

    fun copy() = Playback(playing, position, hostMs, itemId, reason)

    fun positionAt(nowMs: Long): Double = if (!playing) position else position + maxOf(0L, nowMs - hostMs) / 1000.0

    companion object {
        fun fromJson(o: JSONObject) = Playback(
            Json.bool(o, "p"), Json.num(o, "x"), Json.int(o, "h"), Json.int(o, "i", -1).toInt(), Json.str(o, "r"),
        )
    }
}

class SubtitleState(
    var kind: String = "none",       // none / file / track
    var name: String = "",
    var content: String = "",
    var format: String = "srt",
    /** Embedded track: number among the movie's subtitle tracks, from 1 (mpv's "sid"). */
    var trackId: Int = 0,
    var version: Int = 0,
) {
    fun toJson(): JSONObject = Json.msg("subs").put("k", kind).put("n", name).put("c", content).put("fm", format)
        .put("tr", trackId).put("v", version)

    fun copy() = SubtitleState(kind, name, content, format, trackId, version)

    companion object {
        fun fromJson(o: JSONObject) = SubtitleState(
            Json.str(o, "k", "none"), Json.str(o, "n"), Json.str(o, "c"), Json.str(o, "fm", "srt"),
            Json.int(o, "tr").toInt(), Json.int(o, "v").toInt(),
        )
    }
}

/** Everything about the room except the playback clock and the subtitles (sent as "room"). */
class RoomState(
    var mode: RoomMode = RoomMode.STREAM,
    var hostOnly: Boolean = false,
    var autoPause: Boolean = true,
    var readyCheck: Boolean = false,
    val members: MutableList<Member> = ArrayList(),
    val playlist: MutableList<PlaylistItem> = ArrayList(),
) {
    fun toJson(): JSONObject {
        val o = Json.msg("room").put("m", if (mode == RoomMode.SYNC) "sync" else "stream")
            .put("ho", hostOnly).put("ap", autoPause).put("rc", readyCheck)
        o.put("mem", JSONArray().also { a -> members.forEach { a.put(it.toJson()) } })
        o.put("pl", JSONArray().also { a -> playlist.forEach { a.put(it.toJson()) } })
        return o
    }

    fun copy() = RoomState(mode, hostOnly, autoPause, readyCheck, members.map { it.copy() }.toMutableList(),
        playlist.map { it.copy() }.toMutableList())

    fun findItem(id: Int) = playlist.firstOrNull { it.id == id }
    fun findMember(id: Int) = members.firstOrNull { it.id == id }

    companion object {
        fun fromJson(o: JSONObject): RoomState {
            val r = RoomState(
                if (Json.str(o, "m") == "sync") RoomMode.SYNC else RoomMode.STREAM,
                Json.bool(o, "ho"), Json.bool(o, "ap", true), Json.bool(o, "rc"),
            )
            (o.opt("mem") as? JSONArray)?.let { a -> for (i in 0 until a.length()) (a.opt(i) as? JSONObject)?.let { r.members.add(Member.fromJson(it)) } }
            (o.opt("pl") as? JSONArray)?.let { a -> for (i in 0 until a.length()) (a.opt(i) as? JSONObject)?.let { r.playlist.add(PlaylistItem.fromJson(it)) } }
            return r
        }
    }
}

/** How a player that drifted away from the room's clock is brought back. */
data class SyncDecision(val seek: Boolean = false, val seekTo: Double = 0.0, val speed: Double = 1.0)

object SyncMath {
    const val SEEK_THRESHOLD = 1.5
    const val NUDGE_THRESHOLD = 0.12
    const val MAX_NUDGE = 0.06

    /** Positive drift = this player is behind. */
    fun decide(expected: Double, actual: Double, playing: Boolean): SyncDecision {
        val drift = expected - actual
        if (!playing) {
            return if (Math.abs(drift) > 0.25) SyncDecision(true, maxOf(0.0, expected)) else SyncDecision()
        }
        if (Math.abs(drift) > SEEK_THRESHOLD) return SyncDecision(true, maxOf(0.0, expected + 0.15))
        if (Math.abs(drift) > NUDGE_THRESHOLD) return SyncDecision(speed = 1.0 + maxOf(-MAX_NUDGE, minOf(MAX_NUDGE, drift * 0.1)))
        return SyncDecision()
    }

    /** "1:02:14" or "4:05". */
    fun formatTime(seconds: Double): String {
        val s = if (seconds.isNaN() || seconds < 0) 0L else Math.floor(seconds).toLong()
        val h = s / 3600
        val m = (s / 60) % 60
        val sec = s % 60
        return if (h >= 1) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(java.util.Locale.US, "%d:%02d", m, sec)
    }
}

/** Clock offset to the host from ping/pong pairs (the answers with the shortest round trip are the most exact). */
class ClockSync {
    private val samples = ArrayList<Pair<Long, Long>>()   // rtt, offset

    fun addSample(sentLocalMs: Long, hostMs: Long, receivedLocalMs: Long) {
        val rtt = receivedLocalMs - sentLocalMs
        if (rtt < 0 || rtt > 10000) return
        val offset = hostMs - (sentLocalMs + rtt / 2)
        synchronized(samples) {
            samples.add(rtt to offset)
            if (samples.size > 12) samples.removeAt(0)
        }
    }

    val hasSamples: Boolean get() = synchronized(samples) { samples.isNotEmpty() }
    val offsetMs: Long get() = synchronized(samples) { samples.minByOrNull { it.first }?.second ?: 0 }
    val rttMs: Long get() = synchronized(samples) { samples.minOfOrNull { it.first } ?: 0 }
}

/** A room shown in the Join list. */
class RoomInfo(
    var code: String = "",
    var name: String = "",
    var hostName: String = "",
    var title: String = "",
    var mode: RoomMode = RoomMode.STREAM,
    var locked: Boolean = false,
    var people: Int = 0,
    var candidates: MutableList<String> = ArrayList(),
    var source: Source = Source.LAN,
    var seenMs: Long = System.currentTimeMillis(),
    var closed: Boolean = false,
) {
    enum class Source { LAN, RECENT, PUBLIC }

    fun toJson(): JSONObject {
        val o = JSONObject().put("mr", 1).put("code", code).put("name", name).put("host", hostName).put("title", title)
            .put("mode", if (mode == RoomMode.SYNC) "sync" else "stream").put("lock", locked).put("n", people)
            .put("ts", Signaling.nowSeconds())
        if (closed) o.put("closed", true)
        o.put("c", Json.array(candidates))
        return o
    }

    /** An invite (with addresses) for rooms on this network, the code otherwise. */
    fun joinText(): String = if (candidates.isNotEmpty()) RoomCode.makeInvite(code, candidates) else code

    companion object {
        fun fromJson(o: JSONObject?, source: Source): RoomInfo? {
            if (o == null || Json.int(o, "mr") != 1L) return null
            val code = RoomCode.normalize(Json.str(o, "code"))
            if (!RoomCode.isValid(code)) return null
            val r = RoomInfo(
                code, clip(Json.str(o, "name"), 40), clip(Json.str(o, "host"), 24), clip(Json.str(o, "title"), 120),
                if (Json.str(o, "mode") == "sync") RoomMode.SYNC else RoomMode.STREAM, Json.bool(o, "lock"),
                Json.int(o, "n").coerceIn(0, 99).toInt(), source = source, closed = Json.bool(o, "closed"),
            )
            val ts = Json.int(o, "ts")
            if (ts > 0) r.seenMs = minOf(ts, Signaling.nowSeconds()) * 1000
            for (c in Json.strings(o.opt("c")).take(8)) if (NetUtil.parseEndpoint(c) != null) r.candidates.add(c)
            return r
        }

        private fun clip(s: String, n: Int): String {
            val t = s.replace('\r', ' ').replace('\n', ' ').trim()
            return if (t.length > n) t.substring(0, n) else t
        }
    }
}

/** A movie file the host offers (a file on the phone or, in tests, on disk). */
interface MediaFile {
    val name: String
    val size: Long
    /** Opens the file for reading from offset. */
    fun openAt(offset: Long): java.io.InputStream
}

class DiskFile(val file: java.io.File) : MediaFile {
    override val name: String get() = file.name
    override val size: Long get() = file.length()
    override fun openAt(offset: Long): java.io.InputStream {
        val s = java.io.FileInputStream(file)
        s.channel.position(offset)
        return s
    }
}

package com.polemarxos.movieroom

import android.content.Context
import android.content.SharedPreferences
import com.polemarxos.movieroom.core.Servers
import com.polemarxos.movieroom.core.SignalServer
import com.polemarxos.movieroom.core.Signaling
import org.json.JSONArray
import org.json.JSONObject

/** How each viewer likes the subtitles (not shared with the room). */
data class SubtitleStyle(
    val sizeSp: Int = 20,
    val color: Long = 0xFFFFFFFF,
    val outline: Boolean = true,
    val box: Boolean = false,
    /** Distance from the bottom of the picture, % of its height. */
    val heightPct: Int = 6,
    /** + shows them later, − earlier (ms). */
    val delayMs: Int = 0,
)

data class RecentRoom(val code: String, val name: String, val atMs: Long)

data class Settings(
    val name: String = "",
    val subs: SubtitleStyle = SubtitleStyle(),
    val voiceVolume: Float = 1f,
    /** The server in use (one of servers). */
    val signalServer: String = Signaling.DEFAULT_SERVER,
    val servers: List<SignalServer> = listOf(Servers.DEFAULT),
    val autoUpdate: Boolean = true,
    val lastUpdateCheck: Long = 0,
    val recent: List<RecentRoom> = emptyList(),
    /** Last host options, so "Host a room" starts the way it was left. */
    val hostSync: Boolean = false,
    val hostOnly: Boolean = false,
    val hostAutoPause: Boolean = true,
    val hostLan: Boolean = true,
    val hostPublic: Boolean = false,
    val hostRoomName: String = "",
)

object Prefs {
    private lateinit var sp: SharedPreferences
    @Volatile private var testValue: Settings? = null

    fun init(context: Context) {
        sp = context.getSharedPreferences("movieroom", Context.MODE_PRIVATE)
    }

    fun setForTest(s: Settings) { testValue = s }

    fun load(): Settings {
        testValue?.let { return it }
        if (!::sp.isInitialized) return Settings()
        val recent = try {
            val a = JSONArray(sp.getString("recent", "[]"))
            (0 until a.length()).map { a.getJSONObject(it) }.map { RecentRoom(it.getString("c"), it.optString("n"), it.optLong("t")) }
        } catch (e: Exception) { emptyList() }
        val servers = try {
            val a = JSONArray(sp.getString("servers", "[]"))
            (0 until a.length()).map { a.getJSONObject(it) }.map { SignalServer(it.optString("name"), it.optString("url")) }
        } catch (e: Exception) { emptyList() }
        val (list, chosen) = Servers.ensure(servers, sp.getString("server", Signaling.DEFAULT_SERVER))
        return Settings(
            name = sp.getString("name", "") ?: "",
            subs = SubtitleStyle(
                sp.getInt("subSize", 20), sp.getLong("subColor", 0xFFFFFFFF), sp.getBoolean("subOutline", true),
                sp.getBoolean("subBox", false), sp.getInt("subHeight", 6), sp.getInt("subDelay", 0),
            ),
            voiceVolume = sp.getFloat("voiceVolume", 1f),
            signalServer = chosen,
            servers = list,
            autoUpdate = sp.getBoolean("autoUpdate", true),
            lastUpdateCheck = sp.getLong("lastUpdateCheck", 0),
            recent = recent,
            hostSync = sp.getBoolean("hostSync", false),
            hostOnly = sp.getBoolean("hostOnly", false),
            hostAutoPause = sp.getBoolean("hostAutoPause", true),
            hostLan = sp.getBoolean("hostLan", true),
            hostPublic = sp.getBoolean("hostPublic", false),
            hostRoomName = sp.getString("hostRoomName", "") ?: "",
        )
    }

    fun save(s: Settings) {
        if (testValue != null) { testValue = s; return }
        if (!::sp.isInitialized) return
        val recent = JSONArray()
        s.recent.take(8).forEach { recent.put(JSONObject().put("c", it.code).put("n", it.name).put("t", it.atMs)) }
        sp.edit()
            .putString("name", s.name)
            .putInt("subSize", s.subs.sizeSp).putLong("subColor", s.subs.color).putBoolean("subOutline", s.subs.outline)
            .putBoolean("subBox", s.subs.box).putInt("subHeight", s.subs.heightPct).putInt("subDelay", s.subs.delayMs)
            .putFloat("voiceVolume", s.voiceVolume)
            .putString("server", s.signalServer)
            .putString("servers", JSONArray().also { a -> s.servers.forEach { a.put(JSONObject().put("name", it.name).put("url", it.url)) } }.toString())
            .putBoolean("autoUpdate", s.autoUpdate)
            .putLong("lastUpdateCheck", s.lastUpdateCheck)
            .putString("recent", recent.toString())
            .putBoolean("hostSync", s.hostSync).putBoolean("hostOnly", s.hostOnly).putBoolean("hostAutoPause", s.hostAutoPause)
            .putBoolean("hostLan", s.hostLan).putBoolean("hostPublic", s.hostPublic).putString("hostRoomName", s.hostRoomName)
            .apply()
    }

    fun update(f: (Settings) -> Settings): Settings {
        val s = f(load())
        save(s)
        return s
    }

    fun rememberRoom(code: String, name: String) = update { s ->
        s.copy(recent = (listOf(RecentRoom(code, name, System.currentTimeMillis())) + s.recent.filter { it.code != code }).take(8))
    }
}

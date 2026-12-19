package com.polemarxos.movieroom.core

import org.json.JSONObject
import java.io.Closeable
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Lets the host and a guest swap their addresses once at the start, through a free public message service
 * (ntfy.sh). The topic comes from the room code and every message is encrypted with a key from the room code, so the
 * service only sees random-looking text. No video, chat or voice goes through it.
 */
class Signaling(server: String?, code: String) : Closeable {
    companion object {
        const val DEFAULT_SERVER = "https://ntfy.sh"
        fun nowSeconds(): Long = System.currentTimeMillis() / 1000
        fun base(server: String?): String = if (server.isNullOrBlank()) DEFAULT_SERVER else server.trim().trimEnd('/')

        fun httpGet(url: String, timeoutMs: Int = 15000): String {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                c.disconnect()
            }
        }

        fun httpPost(url: String, body: String, timeoutMs: Int = 15000) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            c.setRequestProperty("X-Title", "MovieRoom")
            try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                try { (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } } catch (_: Exception) {}
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
            } finally {
                c.disconnect()
            }
        }
    }

    private val server = base(server)
    private val topic = RoomCode.topic(code)
    private val key = RoomCode.signalKey(code)
    @Volatile private var closed = false
    @Volatile private var conn: HttpURLConnection? = null
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(JSONObject) -> Unit>()

    fun addListener(l: (JSONObject) -> Unit) {
        listeners.add(l)
    }

    fun publish(msg: JSONObject) {
        msg.put("ts", nowSeconds())
        httpPost("$server/$topic", RoomCode.seal(key, msg.toString()))
    }

    /** Decrypts one line of ntfy's JSON stream; null for other events, other rooms or old messages. */
    fun parseLine(line: String, maxAgeSeconds: Int = 900): JSONObject? = try {
        val o = JSONObject(line)
        if (Json.str(o, "event") != "message") null
        else {
            val text = Json.str(o, "message")
            val plain = if (text.isEmpty()) null else RoomCode.open(key, text)
            val m = plain?.let { JSONObject(it) }
            if (m == null || Math.abs(nowSeconds() - Json.int(m, "ts")) > maxAgeSeconds) null else m
        }
    } catch (e: Exception) {
        null
    }

    /** Messages already stored for the room (the host's latest offer, for example). */
    fun poll(sinceSeconds: Int): List<JSONObject> {
        val text = httpGet("$server/$topic/json?poll=1&since=${sinceSeconds}s")
        return text.split('\n').filter { it.isNotBlank() }.mapNotNull { parseLine(it) }
    }

    /** Listens for new messages until close (reconnects by itself). */
    fun startListening() {
        thread(isDaemon = true, name = "signal-listen") {
            var since = "10s"
            while (!closed) {
                try {
                    val c = URL("$server/$topic/json?since=$since").openConnection() as HttpURLConnection
                    c.connectTimeout = 15000
                    c.readTimeout = 90000         // ntfy sends a keepalive event every 45 s
                    conn = c
                    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                    c.inputStream.bufferedReader(Charsets.UTF_8).use { rd ->
                        while (!closed) {
                            val line = rd.readLine() ?: break
                            try {
                                val raw = JSONObject(line)
                                if (raw.has("id")) since = raw.getString("id")
                            } catch (_: Exception) {}
                            val m = parseLine(line) ?: continue
                            for (l in listeners) try { l(m) } catch (e: Exception) { Log.write("Signal handler failed", e) }
                        }
                    }
                } catch (e: Exception) {
                    if (!closed) Log.write("Signalling connection dropped", e)
                } finally {
                    conn?.disconnect()
                }
                var waited = 0
                while (!closed && waited < 2000) { Thread.sleep(100); waited += 100 }
            }
        }
    }

    override fun close() {
        closed = true
        thread(isDaemon = true) { try { conn?.disconnect() } catch (_: Exception) {} }
    }
}

package com.polemarxos.movieroom

import com.polemarxos.movieroom.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Phone ↔ PC: the Android code against the Windows app's own Core code (built for Linux from the MovieRoom repo by
 * tools/interop). Runs only when MR_INTEROP points at Interop.dll:
 *   MR_INTEROP=/path/Interop.dll ./gradlew testDebugUnitTest --tests '*InteropTests*'
 */
class InteropTests {
    private val dll: String? = System.getProperty("interop")
    private lateinit var movie: File

    @Before fun setUp() {
        assumeTrue("interop partner not given", dll != null && File(dll).exists())
        Log.echo = true
        val dir = File(System.getProperty("java.io.tmpdir"), "mr-interop").apply { mkdirs() }
        movie = File(dir, "Test Movie.mkv")
        if (!movie.exists() || movie.length() != 6_000_000L) movie.writeBytes(ByteArray(6_000_000) { ((it * 31) xor (it ushr 9)).toByte() })
        File(dir, "Test Movie.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nΓεια σας\n", Charsets.UTF_8)
    }

    private class Partner(vararg args: String) {
        val proc: Process = ProcessBuilder(listOf(System.getenv("DOTNET_BIN") ?: "/opt/dotnet/dotnet", System.getProperty("interop")) + args).redirectErrorStream(true).start()
        val lines = LinkedBlockingQueue<String>()
        val all = StringBuffer()
        init {
            thread(isDaemon = true) {
                BufferedReader(InputStreamReader(proc.inputStream)).forEachLine { println("  [win] $it"); all.append(it).append('\n'); lines.add(it) }
            }
        }
        fun await(prefix: String, seconds: Long = 60): String {
            val until = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < until) {
                val l = lines.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (l.startsWith("ERROR")) fail("partner: $l")
                if (l.startsWith(prefix)) return l.substring(prefix.length).trim()
            }
            fail("partner never said $prefix. Output:\n$all")
            return ""
        }
        fun send(line: String) { proc.outputStream.write((line + "\n").toByteArray()); proc.outputStream.flush() }
        fun stop() { try { send("quit") } catch (_: Exception) {}; proc.waitFor(5, TimeUnit.SECONDS); proc.destroy() }
    }

    private fun sha(b: ByteArray) = Crypto.hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun expectedRange() = sha(movie.readBytes().copyOfRange(1000, 1000 + 3_000_000))

    private fun fetch(url: String): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Range", "bytes=1000-${1000 + 3_000_000 - 1}")
        c.readTimeout = 30000
        return c.responseCode to c.inputStream.readBytes()
    }

    private fun checkGuest(g: GuestRoom) {
        val chats = LinkedBlockingQueue<String>()
        var activity = 0
        g.addListener(object : RoomListener {
            override fun chat(name: String, text: String, isMe: Boolean) { if (!isMe) chats.add("$name|$text") }
            override fun activity(text: String) { activity++ }
        })
        val st = g.state()
        assertEquals(2, st.members.size)
        assertEquals("Test Movie.mkv", st.playlist[0].title)
        assertEquals("file", g.subtitles().kind)
        assertTrue(g.subtitles().content.contains("Γεια σας"))
        g.sendChat("hello from android ✓")
        assertEquals("WinHost|pong:hello from android ✓", chats.poll(10, TimeUnit.SECONDS))
        val (code, data) = fetch(g.streamUrl(g.currentItem()!!)!!)
        assertEquals(206, code)
        assertEquals(expectedRange(), sha(data))
        val until = System.currentTimeMillis() + 5000
        while (!g.clockReady && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue(g.clockReady)
    }

    @Test fun windowsHost_androidGuest_invite() {
        val p = Partner("host", "http://127.0.0.1:9", "stream", "pw", movie.path, "0")
        try {
            val invite = p.await("INVITE")
            val g = GuestRoom.join("Droid", JoinOptions(invite, "pw"), { println("progress: $it") }, { false })
            checkGuest(g)
            g.command("play")
            assertTrue(p.await("PB").startsWith("True"))
            g.sendVoice(ByteArray(640))
            p.await("VOICE")
            g.close()
        } finally { p.stop() }
    }

    @Test fun windowsHost_wrongPassword() {
        val p = Partner("host", "http://127.0.0.1:9", "stream", "pw", movie.path, "0")
        try {
            val invite = p.await("INVITE")
            try {
                GuestRoom.join("Droid", JoinOptions(invite, "nope"), {}, { false })
                fail("joined with a wrong password")
            } catch (e: JoinException) {
                assertEquals("Wrong room password.", e.message)
            }
        } finally { p.stop() }
    }

    @Test fun windowsHost_syncFingerprint() {
        val p = Partner("host", "http://127.0.0.1:9", "sync", "-", movie.path, "0")
        try {
            assertEquals(FileTools.fingerprint(DiskFile(movie)), p.await("FP"))
        } finally { p.stop() }
    }

    private fun androidHost(routersOnly: Boolean, signal: String = "http://127.0.0.1:9"): HostRoom {
        val h = HostRoom("DroidHost", HostOptions(password = "pw", localOnly = true, testRoutersOnly = routersOnly, port = 0, showOnLan = false, signalServer = signal))
        h.start()
        h.addFiles(listOf(DiskFile(movie)))
        h.setSubtitleText("Test Movie.srt", File(movie.parentFile, "Test Movie.srt").readText())
        h.addListener(object : RoomListener {
            override fun chat(name: String, text: String, isMe: Boolean) { if (!isMe) h.sendChat("pong:$text") }
        })
        return h
    }

    private fun checkWindowsGuest(p: Partner, h: HostRoom, via: String? = null) {
        val joined = p.await("JOINED", 90)
        if (via != null) assertTrue("joined via $joined", joined.contains(via))
        assertEquals("2 1 file Test Movie.srt", p.await("ROOM"))
        assertEquals("DroidHost|pong:hello from windows", p.await("REPLY", 15))
        assertEquals("206 3000000 ${expectedRange()}", p.await("STREAM", 60))
        assertEquals("True True", p.await("PB"))
        assertTrue(h.currentPlayback().playing)
        p.await("DONE")
    }

    @Test fun androidHost_windowsGuest_invite() {
        val h = androidHost(false)
        var voice = 0
        h.addListener(object : RoomListener { override fun voice(memberId: Int, data: ByteArray) { voice += data.size } })
        val p = Partner("join", "http://127.0.0.1:9", h.inviteText(), "pw", "0")
        try {
            checkWindowsGuest(p, h)
            assertEquals(640, voice)
        } finally { p.stop(); h.close() }
    }

    @Test fun throughRouters_udp_windowsHost_androidGuest() {
        val n = Partner("ntfy")
        val url = n.await("NTFY")
        val p = Partner("host", url, "stream", "pw", movie.path, "1")
        try {
            val code = p.await("CODE")
            Thread.sleep(1500)
            val g = GuestRoom.join("Droid", JoinOptions(code, "pw", url, testUdpOnly = true), { println("progress: $it") }, { false })
            assertTrue(g.connectedVia, g.connectedVia.contains("UDP"))
            checkGuest(g)
            g.close()
        } finally { p.stop(); n.stop() }
    }

    @Test fun throughRouters_udp_androidHost_windowsGuest() {
        val n = Partner("ntfy")
        val url = n.await("NTFY")
        val h = androidHost(true, url)
        Thread.sleep(1500)
        val p = Partner("join", url, h.code, "pw", "1")
        try {
            checkWindowsGuest(p, h, "UDP")
        } finally { p.stop(); h.close(); n.stop() }
    }

    @Test fun serversFile_bothWays() {
        val p = Partner("servers-export")
        val json = String(java.util.Base64.getDecoder().decode(p.await("SERVERS")), Charsets.UTF_8)
        assertEquals(listOf(Servers.DEFAULT, SignalServer("My Oracle server", "http://203.0.113.10:8085")), Servers.parse(json))
        val mine = Servers.export(listOf(SignalServer("Phone's server", "10.0.0.5:8085"), Servers.DEFAULT))
        val q = Partner("servers-import", java.util.Base64.getEncoder().encodeToString(mine.toByteArray()))
        assertEquals("Phone's server=http://10.0.0.5:8085 | ntfy.sh (public)=https://ntfy.sh", q.await("PARSED"))
    }

    @Test fun androidHost_androidGuest_local() {
        val h = androidHost(false)
        try {
            val g = GuestRoom.join("Droid2", JoinOptions(h.inviteText(), "pw"), {}, { false })
            val chats = LinkedBlockingQueue<String>()
            g.addListener(object : RoomListener { override fun chat(name: String, text: String, isMe: Boolean) { if (!isMe) chats.add(text) } })
            g.sendChat("hi")
            assertEquals("pong:hi", chats.poll(5, TimeUnit.SECONDS))
            val (code, data) = fetch(g.streamUrl(g.currentItem()!!)!!)
            assertEquals(206, code)
            assertEquals(expectedRange(), sha(data))
            g.close()
        } finally { h.close() }
    }
}

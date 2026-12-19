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

/**
 * Chat and sync must stay quick while the movie is sent over a slow UDP path (the 7-second ping on mobile data:
 * stream data piled up in the link's own send queue in front of every message).
 */
class SlowLinkTests {
    /** A UDP relay between two local ports that lets only `bytesPerSec` through in each direction (like a slow line). */
    class SlowRelay(private val bytesPerSec: Int, private val delayMs: Int = 0, private val jitterMs: Int = 0, private val lossPct: Double = 0.0) : AutoCloseable {
        private val rnd = java.util.Random(7)
        val socket = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
        @Volatile var a: java.net.SocketAddress? = null
        @Volatile var b: java.net.SocketAddress? = null
        @Volatile private var closed = false
        private val delayed = java.util.concurrent.Executors.newScheduledThreadPool(1)
        private val queues = HashMap<java.net.SocketAddress, java.util.concurrent.LinkedBlockingQueue<java.net.DatagramPacket>>()

        fun start(aPort: Int, bPort: Int) {
            a = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), aPort)
            b = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), bPort)
            for (to in listOf(a!!, b!!)) {
                val q = java.util.concurrent.LinkedBlockingQueue<java.net.DatagramPacket>()
                queues[to] = q
                thread(isDaemon = true) {
                    var budget = 0.0
                    var last = System.nanoTime()
                    while (!closed) {
                        val p = q.poll(50, TimeUnit.MILLISECONDS) ?: continue
                        while (true) {
                            val now = System.nanoTime()
                            budget = minOf(bytesPerSec * 0.05, budget + (now - last) / 1e9 * bytesPerSec)
                            last = now
                            if (budget >= p.length) break
                            Thread.sleep(2)
                        }
                        budget -= p.length
                        if (lossPct > 0 && rnd.nextDouble() * 100 < lossPct) continue
                        if (delayMs > 0 || jitterMs > 0) {
                            val d = (delayMs + (if (jitterMs > 0) rnd.nextInt(2 * jitterMs + 1) - jitterMs else 0)).coerceAtLeast(0)
                            val pk = p
                            delayed.schedule({ try { socket.send(java.net.DatagramPacket(pk.data, pk.length, to)) } catch (_: Exception) {} }, d.toLong(), TimeUnit.MILLISECONDS)
                            continue
                        }
                        try { socket.send(java.net.DatagramPacket(p.data, p.length, to)) } catch (_: Exception) {}
                    }
                }
            }
            thread(isDaemon = true) {
                while (!closed) {
                    val buf = ByteArray(2048)
                    val p = java.net.DatagramPacket(buf, buf.size)
                    try { socket.receive(p) } catch (e: Exception) { break }
                    val to = if (p.socketAddress == a) b!! else a!!
                    val q = queues[to]!!
                    // a router buffer of about 100 KB: beyond that packets are lost
                    if (q.size < 90) q.add(java.net.DatagramPacket(p.data.copyOf(p.length), p.length)) 
                }
            }
        }

        override fun close() { closed = true; socket.close(); delayed.shutdownNow() }
    }

    private fun measure(host: Link, guest: Link, partner: (() -> Unit)? = null): List<Long> {
        val key = RoomCode.roomKey("K7PQ-2XMD", "")
        var hostPeer: PeerConnection? = null
        val t = thread { hostPeer = SecureChannel.handshake(host, PeerRole.HOST, key) }
        val g = SecureChannel.handshake(guest, PeerRole.GUEST, key)
        t.join()
        val pongs = LinkedBlockingQueue<Long>()
        var received = 0L
        g.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: org.json.JSONObject) {
                if (Json.str(msg, "t") == "pong") pongs.add(Room.localMs() - Json.int(msg, "c"))
            }
            override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) { received += data.size }
        }
        g.start()
        hostPeer!!.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: org.json.JSONObject) {
                if (Json.str(msg, "t") == "ping") peer.sendJson(Json.msg("pong").put("c", Json.int(msg, "c")))
            }
        }
        hostPeer!!.start()
        thread(isDaemon = true) { while (!hostPeer!!.isClosed) try { hostPeer!!.sendData(ByteArray(16 + 65536)) } catch (e: Exception) { break } }
        return pingWhileStreaming(g) { received }
    }

    private fun pingWhileStreaming(g: PeerConnection, received: () -> Long): List<Long> {
        val pongs = LinkedBlockingQueue<Long>()
        val old = g.listener
        g.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: org.json.JSONObject) {
                if (Json.str(msg, "t") == "pong") pongs.add(Room.localMs() - Json.int(msg, "c")) else old?.onJson(peer, msg)
            }
            override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) { old?.onBinary(peer, kind, data) }
        }
        Thread.sleep(4000)               // let the movie data fill everything up
        val rtts = ArrayList<Long>()
        repeat(12) {
            g.sendJson(Json.msg("ping").put("c", Room.localMs()))
            pongs.poll(15, TimeUnit.SECONDS)?.let { rtts.add(it) }
            Thread.sleep(250)
        }
        println("ping while streaming: $rtts ms, received ${received() / 1024} KB")
        assertTrue("movie data must flow (${received()} bytes)", received() > 300_000)
        return rtts
    }

    @Test fun androidBothEnds_slowUdp() {
        SlowRelay(400_000).use { relay ->
            val s1 = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            val s2 = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            relay.start(s1.localPort, s2.localPort)
            val r = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), relay.socket.localPort)
            val rtts = measure(UdpLink.open(s1, r, "LATENCYTEST"), UdpLink.open(s2, r, "LATENCYTEST"))
            assertTrue("ping stayed high: $rtts", rtts.size >= 10 && rtts.sorted()[rtts.size / 2] < 1200)
        }
    }

    @Test fun windowsHost_mobileLikeUdp() = windowsHost(SlowRelay(2_000_000, delayMs = 40, jitterMs = 15, lossPct = 1.0), minKBs = 300)

    @Test fun androidBothEnds_mobileLikeUdp() {
        SlowRelay(2_000_000, delayMs = 40, jitterMs = 15, lossPct = 1.0).use { relay ->
            val s1 = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            val s2 = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            relay.start(s1.localPort, s2.localPort)
            val r = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), relay.socket.localPort)
            val start = System.currentTimeMillis()
            val rtts = measure(UdpLink.open(s1, r, "LATENCYTEST"), UdpLink.open(s2, r, "LATENCYTEST"))
            assertTrue("ping stayed high: $rtts", rtts.sorted()[rtts.size / 2] < 1200)
        }
    }

    private fun windowsHost(relay0: SlowRelay, minKBs: Int) {
        val dll = System.getProperty("interop")
        assumeTrue(dll != null && File(dll).exists())
        relay0.use { relay ->
            val guestSock = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            val p = ProcessBuilder(listOf(System.getenv("DOTNET_BIN") ?: "/opt/dotnet/dotnet", dll, "kcp-host", relay.socket.localPort.toString()))
                .redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(p.inputStream))
            try {
                val port = generateSequence { out.readLine() }.first { it.startsWith("PORT ") }.substring(5).toInt()
                relay.start(port, guestSock.localPort)
                val r = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), relay.socket.localPort)
                val g = SecureChannel.handshake(UdpLink.open(guestSock, r, "LATENCYTEST"), PeerRole.GUEST, RoomCode.roomKey("K7PQ-2XMD", ""))
                var received = 0L
                g.listener = object : PeerConnection.Listener {
                    override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) { received += data.size }
                }
                g.start()
                g.sendJson(Json.msg("start"))
                val t0 = System.currentTimeMillis()
                Thread.sleep(8000)
                val kbs = received / 1024 / ((System.currentTimeMillis() - t0) / 1000.0)
                println("windows host → android: ${kbs.toInt()} KB/s")
                val rtts = pingWhileStreaming(g) { received }
                assertTrue("movie data too slow: ${kbs.toInt()} KB/s", kbs >= minKBs)
                assertTrue("ping stayed high: $rtts", rtts.size >= 10 && rtts.sorted()[rtts.size / 2] < 1200)
                g.close("done")
            } finally {
                p.destroy()
            }
        }
    }

    @Test fun windowsHost_slowUdp() {
        val dll = System.getProperty("interop")
        assumeTrue(dll != null && File(dll).exists())
        SlowRelay(400_000).use { relay ->
            val guestSock = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
            val p = ProcessBuilder(listOf(System.getenv("DOTNET_BIN") ?: "/opt/dotnet/dotnet", dll, "kcp-host", relay.socket.localPort.toString()))
                .redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(p.inputStream))
            try {
                val port = out.readLine().let { l -> generateSequence(l) { out.readLine() }.first { it.startsWith("PORT ") } }.substring(5).toInt()
                relay.start(port, guestSock.localPort)
                val r = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), relay.socket.localPort)
                val g = SecureChannel.handshake(UdpLink.open(guestSock, r, "LATENCYTEST"), PeerRole.GUEST, RoomCode.roomKey("K7PQ-2XMD", ""))
                var received = 0L
                g.listener = object : PeerConnection.Listener {
                    override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) { received += data.size }
                }
                g.start()
                g.sendJson(Json.msg("start"))
                val rtts = pingWhileStreaming(g) { received }
                assertTrue("ping stayed high: $rtts", rtts.size >= 10 && rtts.sorted()[rtts.size / 2] < 1200)
                g.close("done")
            } finally {
                p.destroy()
            }
        }
    }
}

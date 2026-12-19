package com.polemarxos.movieroom

import com.polemarxos.movieroom.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class CoreTests {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun codes() {
        repeat(50) { assertTrue(RoomCode.isValid(RoomCode.newCode())) }
        assertEquals("K7PQ-2XMD", RoomCode.normalize(" k7pq2xmd "))
        assertFalse(RoomCode.isValid("K7PQ-2XM0"))
        assertEquals("K7PQ-2XMD", RoomCode.parseJoinText("Join my MovieRoom: k7pq-2xmd")?.code)
        val inv = RoomCode.makeInvite("K7PQ-2XMD", listOf("192.168.1.5:47800", "[2a02::1]:47800"))
        val p = RoomCode.parseJoinText("Join here: $inv thanks")!!
        assertEquals("K7PQ-2XMD", p.code)
        assertEquals(listOf("192.168.1.5:47800", "[2a02::1]:47800"), p.candidates)
        assertNull(RoomCode.parseJoinText("hello there"))
    }

    @Test fun hkdfRfc5869() {
        val okm = Crypto.hkdf(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), 42, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"))
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", Crypto.hex(okm))
    }

    @Test fun pbkdf2Vector() {
        // RFC 7914 test vector for PBKDF2-HMAC-SHA256
        val k = Crypto.pbkdf2("passwd".toByteArray(), "salt".toByteArray(), 1, 64)
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783", Crypto.hex(k))
    }

    @Test fun sealOpen() {
        val k = RoomCode.signalKey("K7PQ-2XMD")
        val s = RoomCode.seal(k, "{\"k\":\"offer\"}")
        assertEquals("{\"k\":\"offer\"}", RoomCode.open(k, s))
        assertNull(RoomCode.open(RoomCode.signalKey("K7PQ-2XME"), s))
        assertTrue(RoomCode.topic("k7pq2xmd").startsWith("movieroom-") && RoomCode.topic("K7PQ-2XMD").length == 42)
    }

    @Test fun endpoints() {
        assertEquals("1.2.3.4:5000", NetUtil.format(NetUtil.parseEndpoint("1.2.3.4:5000")!!))
        assertEquals("[2a02::1]:5000", NetUtil.format(NetUtil.parseEndpoint("[2a02::1]:5000")!!))
        assertEquals("[2a02:587:1:2::5]:80", NetUtil.format(NetUtil.parseEndpoint("[2a02:0587:1:2:0:0:0:5]:80")!!))
        assertNull(NetUtil.parseEndpoint("example.com:80"))
        assertNull(NetUtil.parseEndpoint("1.2.3.4"))
        assertTrue(NetUtil.isPrivateV4(InetAddress.getByName("100.70.1.1")))
        assertFalse(NetUtil.isPrivateV4(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun stunParse() {
        val tx = ByteArray(12) { it.toByte() }
        val resp = ByteArray(32)
        resp[0] = 1; resp[1] = 1; resp[3] = 12
        resp[4] = 0x21; resp[5] = 0x12; resp[6] = 0xA4.toByte(); resp[7] = 0x42
        System.arraycopy(tx, 0, resp, 8, 12)
        resp[20] = 0; resp[21] = 0x20; resp[23] = 8; resp[25] = 1
        val port = 50000 xor 0x2112
        resp[26] = (port ushr 8).toByte(); resp[27] = port.toByte()
        val ip = byteArrayOf(203.toByte(), 0, 113, 7)
        val key = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)
        for (i in 0..3) resp[28 + i] = (ip[i].toInt() xor key[i].toInt()).toByte()
        assertEquals(InetSocketAddress(InetAddress.getByName("203.0.113.7"), 50000), NetUtil.parseStunResponse(resp, resp.size, tx))
    }

    @Test fun syncMath() {
        assertTrue(SyncMath.decide(10.0, 5.0, true).seek)
        assertEquals(1.0, SyncMath.decide(10.0, 9.95, true).speed, 1e-9)
        assertTrue(SyncMath.decide(10.0, 9.7, true).speed > 1.0)
        assertEquals("1:02:14", SyncMath.formatTime(3734.9))
        assertEquals("4:05", SyncMath.formatTime(245.0))
    }

    @Test fun subtitles() {
        val srt = "1\n00:00:01,000 --> 00:00:02,500\n<i>Hello</i> <b>there</b>\n\n2\n00:00:03,000 --> 00:00:04,000\nΓεια σου\nκόσμε\n"
        val c = SubtitleParser.parse(srt, "srt")
        assertEquals(2, c.size)
        assertEquals("<i>Hello</i> there", c[0].text)
        assertEquals("Γεια σου\nκόσμε", SubtitleParser.at(c, 3500))
        assertNull(SubtitleParser.at(c, 2700))
        val ass = "[Script Info]\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:05.10,0:00:07.00,Default,,0,0,0,,{\\an8}Top line\\Nsecond, with comma\n"
        val a = SubtitleParser.parse(ass, "ass")
        assertEquals(1, a.size)
        assertEquals(5100L, a[0].startMs)
        assertEquals("Top line\nsecond, with comma", a[0].text)
        val vtt = "WEBVTT\n\n00:01.000 --> 00:02.000 align:start\nShort\n"
        assertEquals(1000L, SubtitleParser.parse(vtt, "vtt")[0].startMs)
        val greek = "Καλησπέρα".toByteArray(charset("windows-1253"))
        assertEquals("Καλησπέρα", FileTools.decodeSubtitle(greek))
    }

    @Test fun fingerprintMatchesWindowsLayout() {
        val f = File.createTempFile("mroom", ".bin")
        f.writeBytes(ByteArray(3_500_000) { (it * 7).toByte() })
        val fp = FileTools.fingerprint(DiskFile(f))
        assertEquals(24, fp.length)
        assertEquals(fp, FileTools.fingerprint(DiskFile(f)))
        f.delete()
    }

    @Test fun kcpOverLossyChannel() {
        val rnd = java.util.Random(1)
        lateinit var b: Kcp
        lateinit var a: Kcp
        val toB = ArrayList<ByteArray>()
        val toA = ArrayList<ByteArray>()
        a = Kcp(77) { buf, len -> if (rnd.nextInt(10) > 1) toB.add(buf.copyOf(len)) }
        b = Kcp(77) { buf, len -> if (rnd.nextInt(10) > 1) toA.add(buf.copyOf(len)) }
        for (k in listOf(a, b)) { k.setMtu(1200); k.setNodelay(1, 10, 2, 0); k.setWndSize(512, 512); k.stream = true }
        val data = ByteArray(300_000) { (it % 251).toByte() }
        a.send(data, 0, data.size)
        val got = java.io.ByteArrayOutputStream()
        val buf = ByteArray(10000)
        var t = 0
        while (got.size() < data.size && t < 200_000) {
            t += 10
            a.update(t); b.update(t)
            toB.toList().also { toB.clear() }.forEach { b.input(it, it.size) }
            toA.toList().also { toA.clear() }.forEach { a.input(it, it.size) }
            while (true) { val n = b.recv(buf, 0, buf.size); if (n <= 0) break; got.write(buf, 0, n) }
        }
        assertArrayEquals(data, got.toByteArray())
    }

    @Test fun udpLinkLoopback() {
        val s1 = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val s2 = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val a1 = InetSocketAddress(InetAddress.getLoopbackAddress(), s1.localPort)
        val a2 = InetSocketAddress(InetAddress.getLoopbackAddress(), s2.localPort)
        var f2: InetSocketAddress? = null
        val t = thread { f2 = UdpLink.punch(s2, { listOf(a1) }, "ABC123", 'G', 5000) { false } }
        val f1 = UdpLink.punch(s1, { listOf(a2) }, "ABC123", 'H', 5000) { false }
        t.join()
        assertNotNull(f1); assertNotNull(f2)
        val l1 = UdpLink.open(s1, f1!!, "ABC123")
        val l2 = UdpLink.open(s2, f2!!, "ABC123")
        val data = ByteArray(2_000_000) { (it % 253).toByte() }
        thread { l1.output.write(data); l1.output.flush() }
        val got = ByteArray(data.size)
        java.io.DataInputStream(l2.input).readFully(got)
        assertArrayEquals(data, got)
        l1.close(); l2.close()
    }

    @Test fun secureChannelHandshake() {
        val key = RoomCode.roomKey("K7PQ-2XMD", "pw")
        val server = ServerSocket(0)
        var hostPeer: PeerConnection? = null
        val t = thread { hostPeer = SecureChannel.handshake(SocketLink(server.accept()), PeerRole.HOST, key) }
        val guest = SecureChannel.handshake(SocketLink(Socket("127.0.0.1", server.localPort)), PeerRole.GUEST, key)
        t.join()
        assertNotNull(hostPeer)
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        hostPeer!!.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: JSONObject) { got.add(Json.str(msg, "text")) }
        }
        hostPeer!!.start(); guest.start()
        guest.sendJson(Json.msg("chat").put("text", "γεια"))
        assertEquals("γεια", got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        guest.close("bye"); server.close()
    }

    @Test fun wrongPasswordIsCaught() {
        val server = ServerSocket(0)
        var hostErr: Exception? = null
        val t = thread {
            try { SecureChannel.handshake(SocketLink(server.accept()), PeerRole.HOST, RoomCode.roomKey("K7PQ-2XMD", "right")) } catch (e: Exception) { hostErr = e }
        }
        try {
            SecureChannel.handshake(SocketLink(Socket("127.0.0.1", server.localPort)), PeerRole.GUEST, RoomCode.roomKey("K7PQ-2XMD", "wrong"))
            fail("should fail")
        } catch (e: WrongPasswordException) {
        }
        t.join()
        assertTrue(hostErr is WrongPasswordException)
        server.close()
    }

    @Test fun ntfyPublicListParse() {
        val now = Signaling.nowSeconds()
        val msg = JSONObject().put("mr", 1).put("code", "K7PQ-2XMD").put("name", "Movie night").put("n", 3).put("ts", now).toString()
        val line = JSONObject().put("event", "message").put("message", msg).toString()
        val r = RoomDirectory.parsePublic(line + "\n" + JSONObject().put("event", "keepalive"))
        assertEquals(1, r.size)
        assertEquals("Movie night", r[0].name)
    }

    @Test fun upnpServices() {
        val xml = """<root><URLBase>http://192.168.1.1:5000/</URLBase><device><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:Layer3Forwarding:1</serviceType><controlURL>/l3f</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:WANPPPConnection:1</serviceType><controlURL>/ppp</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType><controlURL>ctl/IPConn</controlURL></service>
            </serviceList></device></root>"""
        val s = UpnpPortMapper.findServices(xml, "http://192.168.1.1:5000/desc.xml")
        assertEquals(listOf("http://192.168.1.1:5000/ppp", "http://192.168.1.1:5000/ctl/IPConn"), s.map { it.first })
    }
}

/** The servers list rules, the same cases as the Windows app's ServerTests. */
class ServerListTests {
    @Test fun normalizeCleansAddresses() {
        val cases = mapOf(
            "http://152.70.43.48:8085" to "http://152.70.43.48:8085",
            " http://152.70.43.48:8085/ " to "http://152.70.43.48:8085",
            "152.70.43.48:8085" to "http://152.70.43.48:8085",
            "ntfy.sh" to "https://ntfy.sh",
            "HTTPS://ntfy.sh/" to "https://ntfy.sh",
            "https://example.com/ntfy/" to "https://example.com/ntfy",
            "localhost:8085" to "http://localhost:8085",
        )
        for ((i, e) in cases) assertEquals(i, e, Servers.normalize(i))
        for (bad in listOf("", "   ", "ftp://ntfy.sh", "https://ntfy.sh/?a=1", "http://user:pw@host", "http://")) assertNull(bad, Servers.normalize(bad))
    }

    @Test fun ensureKeepsTheServerInUse() {
        val (fresh, cur) = Servers.ensure(emptyList(), null)
        assertEquals(1, fresh.size); assertEquals("https://ntfy.sh", cur)
        val (own, cur2) = Servers.ensure(listOf(Servers.DEFAULT), "http://10.0.0.5:8085/")
        assertEquals(2, own.size); assertEquals("http://10.0.0.5:8085", cur2)
        val (same, cur3) = Servers.ensure(listOf(Servers.DEFAULT), "HTTPS://ntfy.sh/")
        assertEquals(1, same.size); assertEquals("https://ntfy.sh", cur3)
    }

    @Test fun exportImportMerge() {
        val json = Servers.export(listOf(Servers.DEFAULT, SignalServer("Mine", "10.0.0.5:8085")))
        val back = Servers.parse(json)
        assertEquals(2, back.size); assertEquals("Mine", back[1].name); assertEquals("http://10.0.0.5:8085", back[1].url)
        val odd = Servers.parse("{\"servers\":[{\"name\":\"A\",\"url\":\"http://1.2.3.4:8085\"},{\"url\":\"ftp://x\"},{\"name\":\"B\",\"url\":\"1.2.3.4:8085/\"},5,{\"url\":\"ntfy.sh\"}]}")
        assertEquals(2, odd.size); assertEquals("ntfy.sh", odd[1].name)
        try { Servers.parse("{\"name\":\"x\"}"); fail() } catch (e: IllegalArgumentException) {}
        try { Servers.parse("not json"); fail() } catch (e: IllegalArgumentException) {}
        val (list, added) = Servers.merge(listOf(SignalServer("old", "https://ntfy.sh")), listOf(SignalServer("ntfy", "https://ntfy.sh"), SignalServer("Mine", "http://10.0.0.5:8085")))
        assertEquals(1, added); assertEquals(2, list.size); assertEquals("ntfy", list[0].name)
    }

    @Test fun testServerAgainstLocalStandIn() {
        val srv = java.net.ServerSocket(0)
        thread {
            srv.accept().use { c ->
                c.getInputStream().bufferedReader().readLine()
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 17\r\nConnection: close\r\n\r\n{\"healthy\":true}\n".toByteArray())
            }
        }
        assertNull(Servers.test("127.0.0.1:${srv.localPort}"))
        srv.close()
        assertNotNull(Servers.test("http://127.0.0.1:1"))
    }

    @Test fun windowsExportFileImports() {
        // a file written by MovieRoom for Windows 1.3.1
        val win = "{\n  \"movieroom\": \"servers\",\n  \"version\": 1,\n  \"servers\": [\n    {\n      \"name\": \"ntfy.sh (public)\",\n      \"url\": \"https://ntfy.sh\"\n    },\n    {\n      \"name\": \"My Oracle server\",\n      \"url\": \"http://203.0.113.10:8085\"\n    }\n  ]\n}"
        assertEquals(listOf(Servers.DEFAULT, SignalServer("My Oracle server", "http://203.0.113.10:8085")), Servers.parse(win))
    }
}

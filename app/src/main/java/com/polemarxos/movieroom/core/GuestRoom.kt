package com.polemarxos.movieroom.core

import org.json.JSONObject
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class JoinOptions(
    var codeOrInvite: String = "",
    var password: String = "",
    var signalServer: String = Signaling.DEFAULT_SERVER,
    /** Tests: only the UDP path through the routers. */
    var testUdpOnly: Boolean = false,
)

/** Joining fails with this; the message is shown to the user as it is. */
class JoinException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A guest's side of a room: one connection to the host, the room's clock, and the movie stream. */
class GuestRoom private constructor() : Room() {
    private var peer: PeerConnection? = null
    private val clock = ClockSync()
    private val closedFlag = AtomicBoolean(false)
    private var proxy: StreamProxy? = null
    private val welcome = CountDownLatch(1)
    @Volatile private var welcomed = false
    @Volatile private var byeReason: String? = null
    private var upnp: UpnpPortMapper? = null

    @Volatile var connectedVia = ""; private set

    override fun hostNowMs(): Long = localMs() + clock.offsetMs
    override val clockReady: Boolean get() = clock.hasSamples
    val pingMs: Long get() = clock.rttMs

    /** Stream mode: movie bytes received so far. */
    val streamBytes: Long get() = proxy?.bytesServed?.get() ?: 0

    /** Stream mode: the address the player opens for a playlist item. */
    fun streamUrl(item: PlaylistItem): String? = proxy?.urlFor(item)

    companion object {
        /** Sent to the host in "hello" (shown in its log). */
        @Volatile var clientVersion = "1.0.0"

        /** Blocking. progress gets short texts for the screen; cancelled is checked between the steps. */
        fun join(name: String, opt: JoinOptions, progress: (String) -> Unit, cancelled: () -> Boolean): GuestRoom {
            val jt = RoomCode.parseJoinText(opt.codeOrInvite)
                ?: throw JoinException("That doesn't look like a room code. It has 8 letters and numbers, like K7PQ-2XMD.")
            val code = jt.code
            val key = RoomCode.roomKey(code, opt.password)
            val room = GuestRoom()
            room.code = code
            room.myName = cleanName(name)

            val hostCandidates = ArrayList<InetSocketAddress>()
            jt.candidates.mapNotNullTo(hostCandidates) { NetUtil.parseEndpoint(it) }

            var link: Link? = null
            if (hostCandidates.isNotEmpty()) {
                progress("Connecting to the host...")
                NetUtil.connectFirst(hostCandidates, 4000)?.let { link = SocketLink(it) }
            }

            var result: RouterResult? = null
            if (link == null) {
                if (cancelled()) throw InterruptedException()
                progress("Looking for the room...")
                Signaling(opt.signalServer, code).use { signal ->
                    var offer: JSONObject? = null
                    try {
                        offer = signal.poll(1800).filter { Json.str(it, "k") == "offer" }.maxByOrNull { Json.int(it, "ts") }
                    } catch (e: Exception) {
                        Log.write("Signalling poll failed", e)
                        if (hostCandidates.isEmpty()) throw JoinException("Can't reach the signalling service (${e.message}). Ask the host for the invite link instead of the code.", e)
                    }
                    if (offer != null && Json.bool(offer, "closed")) throw JoinException("This room was closed by its host.")
                    if (offer == null && hostCandidates.isEmpty()) throw JoinException("No open room with this code was found. Check the code, and that the host's room is still open.")
                    if (offer != null) {
                        for (s in Json.strings(offer.opt("c"))) NetUtil.parseEndpoint(s)?.let { if (it !in hostCandidates) hostCandidates.add(it) }
                        if (!opt.testUdpOnly) {
                            progress("Connecting to the host...")
                            NetUtil.connectFirst(hostCandidates, 4000)?.let { link = SocketLink(it) }
                        }
                    }
                    if (link == null) {
                        if (cancelled()) throw InterruptedException()
                        val r = throughRouters(signal, hostCandidates, progress, cancelled, opt.testUdpOnly)
                        result = r
                        link = r.link
                        room.upnp = r.upnp
                    }
                }
            }

            val l = link ?: run {
                val why = if (result != null && !result!!.hostAnswered)
                    "The host's app didn't answer. Check that the host still has the room open, then try again."
                else
                    "The host was found, but both routers blocked every direct path (normal connection, the router port, and the paths through both routers over TCP and UDP).\n\n" +
                        "What usually helps: turn on UPnP in either router, or let the other person host. Mobile internet and some providers (CGNAT) are the strictest."
                throw JoinException("Couldn't connect to the host. $why")
            }

            room.connectedVia = l.description
            Log.write("Connected to the host via ${l.description}")
            progress("Checking the room password...")
            try {
                l.setReadTimeout(15000)
                room.peer = SecureChannel.handshake(l, PeerRole.GUEST, key)
            } catch (e: WrongPasswordException) {
                l.close(); room.releaseRouter()
                throw JoinException("Wrong room password.", e)
            } catch (e: Exception) {
                l.close(); room.releaseRouter()
                throw JoinException("The connection to the host failed: ${e.message}", e)
            }
            room.startSession()
            return room
        }

        private class RouterResult {
            var link: Link? = null
            var hostAnswered = false
            var upnp: UpnpPortMapper? = null
        }

        /**
         * When neither side can simply connect: asks the host (through signalling) to work with us, then tries at
         * once (the first that works wins): UDP through both routers, TCP through both routers, and the host
         * connecting back to us (we listen, and ask our own router to open the port).
         */
        private fun throughRouters(signal: Signaling, hostCandidates: List<InetSocketAddress>, progress: (String) -> Unit,
                                   outerCancelled: () -> Boolean, udpOnly: Boolean): RouterResult {
            progress("Opening a direct path through both routers...")
            val res = RouterResult()
            val deadline = System.currentTimeMillis() + 35_000
            val done = AtomicBoolean(false)
            val cancelled = { done.get() || outerCancelled() || System.currentTimeMillis() > deadline }

            var listener: ServerSocket? = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(0)) }
            } catch (e: Exception) { null }
            val localPort = listener?.localPort ?: 0

            val upnp = UpnpPortMapper()
            var upnpError = "not tried"
            val upnpThread = thread(isDaemon = true) { upnpError = if (localPort > 0) upnp.map(localPort, cancelled) else "no port" }

            val udp = DatagramSocket()
            val udpOwned = AtomicBoolean(false)
            val udpPort = udp.localPort
            val pubU = NetUtil.stun(udp, cancelled)
            var pubIp: InetAddress? = pubU?.address
            if (pubIp == null) pubIp = NetUtil.stunPublicAddress(cancelled)?.address
            upnpThread.join(7000)

            val tcpMine = ArrayList<String>()
            val ext = upnp.externalAddress
            if (upnpError == "" && ext != null) {
                tcpMine.add(NetUtil.format(InetSocketAddress(ext, upnp.mappedPort)))
                res.upnp = upnp
            }
            if (pubIp != null && localPort > 0) tcpMine.add(NetUtil.format(InetSocketAddress(pubIp, localPort)))
            val udpMine = ArrayList<String>()
            pubU?.let { udpMine.add(NetUtil.format(it)) }
            for (a in NetUtil.localAddresses()) {
                if (localPort > 0) tcpMine.add(NetUtil.format(InetSocketAddress(a, localPort)))
                if (a is Inet4Address) udpMine.add(NetUtil.format(InetSocketAddress(a, udpPort)))
            }

            // the host's answer (its UDP address for this join)
            val joinId = Crypto.hex(Crypto.randomBytes(8)).uppercase(java.util.Locale.ROOT)
            val hostUdp = java.util.concurrent.CopyOnWriteArrayList<InetSocketAddress>()
            signal.addListener { m ->
                if (Json.str(m, "k") == "punch" && Json.str(m, "j") == joinId) {
                    res.hostAnswered = true
                    for (s in Json.strings(m.opt("u"))) NetUtil.parseEndpoint(s)?.let { hostUdp.addIfAbsent(it) }
                }
            }
            signal.startListening()
            Thread.sleep(400)          // let the listening connection open before the host can answer

            if (udpOnly) {
                try { listener?.close() } catch (_: Exception) {}
                listener = null
                tcpMine.clear()
            }
            val j = JSONObject().put("k", "join").put("j", joinId).put("c", Json.array(tcpMine.distinct())).put("u", Json.array(udpMine.distinct()))
            try { signal.publish(j) } catch (e: Exception) { Log.write("Could not ask the host to connect", e) }
            Log.write("Join request sent. TCP ${tcpMine.joinToString()} | UDP ${udpMine.joinToString()} | UPnP: ${if (upnpError == "") "open" else upnpError}")

            val winner = AtomicReference<Link?>(null)
            val won = CountDownLatch(1)
            val offer: (Link) -> Unit = { l -> if (winner.compareAndSet(null, l)) won.countDown() else l.close() }

            // 3. the host connects back
            listener?.let { lst ->
                thread(isDaemon = true) {
                    try {
                        val s = lst.accept()
                        offer(SocketLink(s, s.remoteSocketAddress.toString() + " (the host connected back)"))
                    } catch (_: Exception) {}
                }
            }
            // 2. TCP through both routers
            if (!udpOnly) thread(isDaemon = true) {
                val s = NetUtil.punch(hostCandidates, localPort, 25000, cancelled)
                if (s != null) offer(SocketLink(s, s.remoteSocketAddress.toString() + " (TCP through both routers)"))
            }
            // 1. UDP through both routers
            thread(isDaemon = true) {
                try {
                    val found = UdpLink.punch(udp, { hostUdp.toList() }, joinId, 'G', 30000, cancelled)
                    if (found != null && !done.get()) {
                        udpOwned.set(true)
                        offer(UdpLink.open(udp, found, joinId))
                    }
                } catch (e: Exception) {
                    if (!cancelled()) Log.write("UDP path failed", e)
                }
            }

            while (won.count > 0 && !cancelled()) won.await(200, TimeUnit.MILLISECONDS)
            done.set(true)
            res.link = winner.get()
            try { listener?.close() } catch (_: Exception) {}
            if (!udpOwned.get()) udp.close()
            val via = res.link?.description
            Log.write(if (res.link == null) "No path to the host worked (host answered: ${res.hostAnswered})" else "Path to the host: $via")
            if (res.link == null || via?.contains("connected back") != true) {
                if (res.upnp != null) thread(isDaemon = true) { upnp.unmap() }     // the port on our router wasn't needed
                res.upnp = null
            }
            if (res.link == null && outerCancelled()) throw InterruptedException()
            return res
        }
    }

    private fun releaseRouter() {
        val u = upnp ?: return
        upnp = null
        thread(isDaemon = true) { u.unmap() }
    }

    private fun startSession() {
        val p = peer!!
        p.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: JSONObject) = onJsonMsg(peer, msg)
            override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) = onBinaryMsg(kind, data)
            override fun onClosed(peer: PeerConnection, reason: String) = onPeerClosed(reason)
        }
        p.start()
        p.sendJson(Json.msg("hello").put("name", myName).put("ver", clientVersion).put("app", "android"))
        sendPing()
        welcome.await(15, TimeUnit.SECONDS)
        if (!welcomed) {
            p.close("no welcome")
            releaseRouter()
            throw JoinException(byeReason ?: "The host did not answer.")
        }
        proxy = StreamProxy(this).also { it.start() }
        // keep the clock exact: a few quick pings first, then every 2 seconds
        thread(isDaemon = true, name = "guest-ping") {
            var n = 0
            while (!closedFlag.get()) {
                sendPing()
                if (System.currentTimeMillis() - p.lastReceivedMs > 25_000) {
                    p.close("The host stopped answering.")
                    break
                }
                n++
                Thread.sleep(if (n < 6) 300L else 2000L)
            }
        }
    }

    private fun sendPing() {
        peer?.sendJson(Json.msg("ping").put("c", localMs()))
    }

    // ---------- from the host ----------

    private fun onJsonMsg(p: PeerConnection, m: JSONObject) {
        when (Json.str(m, "t")) {
            "welcome" -> {
                synchronized(gate) {
                    myId = Json.int(m, "you").toInt()
                    (m.opt("room") as? JSONObject)?.let { state = RoomState.fromJson(it) }
                    (m.opt("pb") as? JSONObject)?.let { pb = Playback.fromJson(it) }
                    (m.opt("subs") as? JSONObject)?.let { subs = SubtitleState.fromJson(it) }
                    state.findMember(myId)?.let { myName = it.name }
                }
                welcomed = true
                welcome.countDown()
                onRoomChanged(); onPlaybackChanged(); onSubtitlesChanged()
            }
            "pong" -> clock.addSample(Json.int(m, "c"), Json.int(m, "h"), localMs())
            "room" -> { synchronized(gate) { state = RoomState.fromJson(m) }; onRoomChanged() }
            "pb" -> { synchronized(gate) { pb = Playback.fromJson(m) }; onPlaybackChanged() }
            "subs" -> { synchronized(gate) { subs = SubtitleState.fromJson(m) }; onSubtitlesChanged() }
            "chat" -> onChat(Json.str(m, "name"), Json.str(m, "text"), false)
            "react" -> onReaction(Json.str(m, "name"), Json.str(m, "e"))
            "act", "err" -> onActivity(Json.str(m, "text"))
            "rerr" -> proxy?.onRequestDone(Json.int(m, "id"), Json.str(m, "text", "error"))
            "bye" -> {
                byeReason = Json.str(m, "reason")
                p.close(byeReason ?: "")
            }
        }
    }

    private fun getLong(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    private fun onBinaryMsg(kind: Int, data: ByteArray) {
        if (kind == PeerConnection.TYPE_DATA && data.size >= 16) {
            val reqId = getLong(data, 0)
            val offset = getLong(data, 8)
            if (offset < 0) proxy?.onRequestDone(reqId, null) else proxy?.onData(reqId, data, 16)
        } else if (kind == PeerConnection.TYPE_VOICE && data.size > 4) {
            val from = ((data[0].toInt() and 0xff) shl 24) or ((data[1].toInt() and 0xff) shl 16) or ((data[2].toInt() and 0xff) shl 8) or (data[3].toInt() and 0xff)
            onVoice(from, data.copyOfRange(4, data.size))
        }
    }

    private fun onPeerClosed(reason: String) {
        welcome.countDown()
        if (!closedFlag.compareAndSet(false, true)) return
        releaseRouter()
        proxy?.close()
        if (welcomed) onDisconnected(byeReason ?: "Lost the connection to the host ($reason).")
    }

    // ---------- to the host ----------

    internal fun requestRange(reqId: Long, itemId: Int, offset: Long, length: Long) {
        peer?.sendJson(Json.msg("req").put("id", reqId).put("item", itemId).put("off", offset).put("len", length))
    }

    internal fun cancelRange(reqId: Long) {
        peer?.sendJson(Json.msg("cancel").put("id", reqId))
    }

    override fun command(action: String, pos: Double) {
        peer?.sendJson(Json.msg("cmd").put("a", action).put("pos", Json.d(pos)))
    }

    override fun sendChat(text: String) {
        val t = cleanChat(text)
        if (t == "") return
        peer?.sendJson(Json.msg("chat").put("text", t))
        onChat(myName, t, true)
    }

    override fun sendReaction(emoji: String) {
        if (emoji !in REACTIONS) return
        peer?.sendJson(Json.msg("react").put("e", emoji))
        onReaction(myName, emoji)
    }

    override fun setReady(ready: Boolean) { peer?.sendJson(Json.msg("ready").put("v", ready)) }
    override fun reportBuffering(buffering: Boolean) { peer?.sendJson(Json.msg("buf").put("v", buffering)) }
    override fun reportHasFile(hasFile: Boolean) { peer?.sendJson(Json.msg("file").put("v", hasFile)) }
    override fun sendVoice(data: ByteArray) { peer?.sendVoice(data) }

    val isConnected: Boolean get() = peer?.isClosed == false

    override fun close() {
        val p = peer ?: return
        if (!p.isClosed) {
            byeReason = "You left the room."
            p.sendJson(Json.msg("bye"))
            thread(isDaemon = true) { Thread.sleep(200); p.close("left") }
        }
    }
}

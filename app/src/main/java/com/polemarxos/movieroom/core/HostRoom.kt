package com.polemarxos.movieroom.core

import org.json.JSONObject
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class HostOptions(
    var mode: RoomMode = RoomMode.STREAM,
    var password: String = "",
    var hostOnly: Boolean = false,
    var autoPause: Boolean = true,
    var port: Int = 47800,
    var signalServer: String = Signaling.DEFAULT_SERVER,
    /** Shown in the rooms list. */
    var roomName: String = "",
    /** Announce the room to MovieRoom apps on the same local network. */
    var showOnLan: Boolean = true,
    /** List the room publicly (a password keeps strangers out). */
    var showPublic: Boolean = false,
    /** Tests: no UPnP, STUN or signalling (local connections only). */
    var localOnly: Boolean = false,
    /** Tests: signalling even with localOnly, and no published addresses (forces the paths through the routers). */
    var testRoutersOnly: Boolean = false,
)

/** The host's side: accepts guests, keeps the clock, relays chat and voice, and sends the movie in Stream mode. */
class HostRoom(name: String, val options: HostOptions, code: String? = null) : Room() {
    private val roomKey: ByteArray
    private var listener: ServerSocket? = null
    private val peers = ConcurrentHashMap<Int, PeerConnection>()
    private var nextMemberId = 1
    private var nextItemId = 1
    private val closedFlag = AtomicBoolean(false)
    private val isClosed: Boolean get() = closedFlag.get()
    private var upnp: UpnpPortMapper? = null
    private var signal: Signaling? = null
    private val candidates = ArrayList<String>()
    private val serving = ConcurrentHashMap<String, AtomicBoolean>()
    private val punchedJoins = HashSet<String>()
    @Volatile private var countdown: AtomicBoolean? = null
    private var lanUdp: DatagramSocket? = null

    @Volatile var listenPort = 0; private set
    @Volatile var upnpStatus = ""; private set
    /** The UDP port opened for the last guest that asked for help (tests). */
    @Volatile var lastJoinUdpPort = 0; private set

    init {
        this.code = code ?: RoomCode.newCode()
        myName = cleanName(name)
        myId = 0
        roomKey = RoomCode.roomKey(this.code, options.password)
        state.mode = options.mode
        state.hostOnly = options.hostOnly
        state.autoPause = options.autoPause
        state.members.add(Member(0, myName, isHost = true))
        pb.hostMs = hostNowMs()
    }

    override fun hostNowMs(): Long = localMs()

    // ---------- the rooms list ----------

    val roomName: String get() = if (options.roomName.isBlank()) "$myName's room" else options.roomName.trim()

    fun info(): RoomInfo {
        val r = RoomInfo(code, roomName, myName, locked = options.password != "")
        synchronized(gate) {
            r.mode = state.mode
            r.people = state.members.size
            r.title = state.findItem(pb.itemId)?.titleWithoutExtension() ?: ""
        }
        synchronized(candidates) {
            r.candidates = candidates.filter { c -> NetUtil.parseEndpoint(c)?.address?.let { NetUtil.isPrivateV4(it) } == true }.toMutableList()
        }
        return r
    }

    private fun addInfo(o: JSONObject) {
        val r = info()
        o.put("name", r.name).put("host", r.hostName).put("title", r.title).put("lock", r.locked).put("n", r.people)
            .put("mode", if (r.mode == RoomMode.SYNC) "sync" else "stream")
    }

    private fun startAnnouncing() {
        if (options.showOnLan) {
            val s = try { DatagramSocket().apply { broadcast = true } } catch (e: Exception) { Log.write("Local network announcements unavailable", e); null }
            lanUdp = s
            if (s != null) thread(isDaemon = true, name = "lan-announce") {
                while (!isClosed) {
                    try { RoomDirectory.announceLan(s, info()) } catch (e: Exception) { if (!isClosed) Log.write("Local announcement failed", e) }
                    sleepUnlessClosed(3000)
                }
            }
        }
        if (options.showPublic) thread(isDaemon = true, name = "public-list") {
            while (!isClosed) {
                try { RoomDirectory.publishPublic(options.signalServer, info()) } catch (e: Exception) { if (!isClosed) Log.write("Public listing failed", e) }
                sleepUnlessClosed(60_000)
            }
        }
    }

    private fun sleepUnlessClosed(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (!isClosed && System.currentTimeMillis() < until) Thread.sleep(100)
    }

    fun candidates(): List<String> = synchronized(candidates) { candidates.toList() }

    fun inviteText(): String = RoomCode.makeInvite(code, candidates())

    // ---------- starting ----------

    /** Opens the room (blocking: a few seconds for the router and STUN). */
    fun start() {
        val l = startListener(options.port)
        listener = l
        listenPort = l.localPort
        thread(isDaemon = true, name = "host-accept") { acceptLoop(l) }
        thread(isDaemon = true, name = "host-timeouts") {
            while (!isClosed) {
                sleepUnlessClosed(5000)
                checkTimeouts()
            }
        }

        for (a in if (options.localOnly) listOf(InetAddress.getLoopbackAddress()) else NetUtil.localAddresses()) {
            addCandidate(InetSocketAddress(a, listenPort))
        }
        if (options.localOnly && !options.testRoutersOnly) return
        if (options.testRoutersOnly) {
            synchronized(candidates) { candidates.clear() }
            startSignalling()
            return
        }

        onStatus("Asking your router to open a port...")
        val u = UpnpPortMapper()
        upnp = u
        var pub: InetSocketAddress? = null
        val stunThread = thread(isDaemon = true) { pub = NetUtil.stunPublicAddress { isClosed } }
        upnpStatus = u.map(listenPort) { isClosed }
        stunThread.join(10_000)
        val ext = u.externalAddress
        if (upnpStatus == "" && ext != null) addCandidate(InetSocketAddress(ext, u.mappedPort), front = true)
        else Log.write("UPnP: $upnpStatus")
        pub?.let { addCandidate(InetSocketAddress(it.address, listenPort)) }    // for hole punching (most routers keep the port)

        startSignalling()
        startAnnouncing()
        onStatus(if (upnpStatus == "") "Router port open" else "Router port closed: friends connect through the routers")
    }

    private fun startSignalling() {
        val s = Signaling(options.signalServer, code)
        signal = s
        s.addListener { m -> if (Json.str(m, "k") == "join") handleJoin(m) }
        s.startListening()
        thread(isDaemon = true, name = "host-offer") {
            while (!isClosed) {
                try {
                    val o = JSONObject().put("k", "offer").put("c", Json.array(candidates()))
                    addInfo(o)
                    s.publish(o)
                } catch (e: Exception) {
                    if (isClosed) break
                    Log.write("Publishing the room failed", e)
                    onStatus("Can't reach the signalling service. Friends can still join with the invite link.")
                }
                sleepUnlessClosed(4 * 60_000L)
            }
        }
    }

    private fun startListener(port: Int): ServerSocket {
        for (p in listOf(port, port + 1, port + 2, 0)) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(p))          // "::" when the phone has IPv6: one listener for both
                return s
            } catch (e: IOException) {
                if (p == 0) throw e
            }
        }
        throw IOException("No free port")
    }

    private fun addCandidate(ep: InetSocketAddress, front: Boolean = false) {
        val s = NetUtil.format(ep)
        synchronized(candidates) {
            if (s in candidates) return
            if (front) candidates.add(0, s) else candidates.add(s)
        }
    }

    private fun endpointsOf(a: Any?): List<InetSocketAddress> = Json.strings(a).mapNotNull { NetUtil.parseEndpoint(it) }

    /**
     * A guest that couldn't connect directly asks for help: answer with a fresh UDP address for it, then punch UDP
     * and run the reliable stream over it, and connect to it over TCP at the same time.
     */
    fun handleJoin(m: JSONObject) {
        val joinId = Json.str(m, "j")
        synchronized(punchedJoins) { if (joinId == "" || !punchedJoins.add(joinId)) return }
        val tcpTargets = endpointsOf(m.opt("c"))
        val udpTargets = endpointsOf(m.opt("u"))
        val wantsUdp = udpTargets.isNotEmpty()
        thread(isDaemon = true, name = "host-join") {
            var udp: DatagramSocket? = null
            try {
                val mine = ArrayList<String>()
                var udpPort = 0
                if (wantsUdp) {
                    udp = DatagramSocket()
                    udpPort = udp.localPort
                    val pub = if (options.localOnly) null else NetUtil.stun(udp) { isClosed }
                    if (pub != null) mine.add(NetUtil.format(pub))
                    for (a in if (options.localOnly) listOf(InetAddress.getLoopbackAddress()) else NetUtil.localAddresses()) {
                        if (a is Inet4Address) mine.add(NetUtil.format(InetSocketAddress(a, udpPort)))
                    }
                }
                lastJoinUdpPort = udpPort
                val reply = JSONObject().put("k", "punch").put("j", joinId).put("c", Json.array(candidates())).put("u", Json.array(mine))
                signal?.publish(reply)
                Log.write("Helping a guest connect. Its TCP ${tcpTargets.joinToString()} | UDP ${udpTargets.joinToString()} | ours UDP ${mine.joinToString()}")

                val tcp = thread(isDaemon = true) {
                    val s = NetUtil.punch(tcpTargets, listenPort, 25000) { isClosed }
                    if (s != null) {
                        Log.write("Reached the guest over TCP: ${s.remoteSocketAddress}")
                        acceptLink(SocketLink(s))
                    }
                }
                if (udp != null) {
                    val found = UdpLink.punch(udp, { udpTargets }, joinId, 'H', 30000) { isClosed }
                    if (found != null) {
                        Log.write("Reached the guest over UDP: $found")
                        val link = UdpLink.open(udp, found, joinId)
                        udp = null            // the link owns the socket now
                        acceptLink(link)
                    } else Log.write("UDP path to the guest: no answer")
                }
                tcp.join()
            } catch (e: Exception) {
                if (!isClosed) Log.write("Helping the guest connect failed", e)
            } finally {
                udp?.close()
            }
        }
    }

    private fun acceptLoop(l: ServerSocket) {
        while (!isClosed) {
            try {
                val s = l.accept()
                thread(isDaemon = true, name = "host-handshake") { acceptLink(SocketLink(s)) }
            } catch (e: SocketException) {
                if (isClosed) break
            } catch (e: Exception) {
                if (isClosed) break
                Log.write("Accept failed", e)
            }
        }
    }

    private fun acceptLink(link: Link) {
        val peer = try {
            link.setReadTimeout(15000)
            SecureChannel.handshake(link, PeerRole.HOST, roomKey)
        } catch (e: WrongPasswordException) {
            Log.write("Rejected ${link.description}: wrong password")
            link.close()
            return
        } catch (e: Exception) {
            Log.write("Handshake with ${link.description} failed", e)
            link.close()
            return
        }
        peer.tag = -1           // no member until "hello"
        peer.listener = object : PeerConnection.Listener {
            override fun onJson(peer: PeerConnection, msg: JSONObject) = onPeerJson(peer, msg)
            override fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) = onPeerBinary(peer, kind, data)
            override fun onClosed(peer: PeerConnection, reason: String) = onPeerClosed(peer, reason)
        }
        peer.start()
        // a connection that never says hello is dropped
        thread(isDaemon = true) {
            Thread.sleep(15000)
            if (peer.tag < 0) peer.close("no hello")
        }
    }

    // ---------- messages from guests ----------

    private fun onPeerJson(peer: PeerConnection, m: JSONObject) {
        val t = Json.str(m, "t")
        val id = peer.tag
        if (id < 0) {
            if (t == "hello") welcome(peer, m)
            return
        }
        when (t) {
            "ping" -> peer.sendJson(Json.msg("pong").put("c", Json.int(m, "c")).put("h", hostNowMs()))
            "cmd" -> handleCommand(id, Json.str(m, "a"), Json.num(m, "pos"))
            "chat" -> cleanChat(Json.str(m, "text")).let { if (it != "") relayChat(id, it) }
            "react" -> Json.str(m, "e").let { if (it in REACTIONS) relayReaction(id, it) }
            "ready" -> setMemberReady(id, Json.bool(m, "v"))
            "buf" -> setMemberBuffering(id, Json.bool(m, "v"))
            "file" -> setMemberHasFile(id, Json.bool(m, "v"))
            "req" -> startServing(peer, m)
            "cancel" -> serving.remove("$id:${Json.int(m, "id")}")?.set(true)
            "bye" -> peer.close("left")
        }
    }

    private fun welcome(peer: PeerConnection, hello: JSONObject) {
        val m: Member
        synchronized(gate) {
            m = Member(nextMemberId++, uniqueName(cleanName(Json.str(hello, "name"))))
            m.ready = !state.readyCheck
            m.hasFile = state.mode == RoomMode.STREAM
            state.members.add(m)
        }
        peer.tag = m.id
        peers[m.id] = peer
        val w = Json.msg("welcome")
        synchronized(gate) {
            w.put("you", m.id).put("code", code).put("room", state.toJson()).put("pb", pb.toJson()).put("subs", subs.toJson())
        }
        peer.sendJson(w)
        Log.write("${m.name} joined from ${peer.remoteDescription}")
        broadcastRoom()
        activity("${m.name} joined")
    }

    private fun uniqueName(name: String): String {
        var n = name
        var i = 2
        while (state.members.any { it.name.equals(n, ignoreCase = true) }) n = "$name ${i++}"
        return n
    }

    private fun onPeerClosed(peer: PeerConnection, reason: String) {
        val id = peer.tag
        if (id < 0) return
        peers.remove(id)
        for (key in serving.keys.filter { it.startsWith("$id:") }) serving.remove(key)?.set(true)
        val name: String
        synchronized(gate) {
            val m = state.findMember(id) ?: return
            name = m.name
            state.members.remove(m)
        }
        Log.write("$name left: $reason")
        if (isClosed) return
        broadcastRoom()
        activity("$name left")
        checkBuffering()
        checkReady()
    }

    private fun onPeerBinary(peer: PeerConnection, kind: Int, data: ByteArray) {
        val id = peer.tag
        if (id < 0 || kind != PeerConnection.TYPE_VOICE || data.size > 4000) return
        relayVoice(id, data)
    }

    // ---------- sending ----------

    private fun broadcast(msg: JSONObject, exceptId: Int = -1) {
        for ((k, p) in peers) if (k != exceptId) p.sendJson(msg)
    }

    private fun broadcastRoom() {
        val msg = synchronized(gate) { state.toJson() }
        broadcast(msg)
        onRoomChanged()
    }

    private fun broadcastPlayback() {
        val msg = synchronized(gate) { pb.toJson() }
        broadcast(msg)
        onPlaybackChanged()
    }

    private fun activity(text: String) {
        broadcast(Json.msg("act").put("text", text))
        onActivity(text)
    }

    private fun relayChat(fromId: Int, text: String) {
        val name = memberName(fromId)
        broadcast(Json.msg("chat").put("from", fromId).put("name", name).put("text", text), fromId)
        onChat(name, text, fromId == myId)
    }

    private fun relayReaction(fromId: Int, e: String) {
        val name = memberName(fromId)
        broadcast(Json.msg("react").put("name", name).put("e", e), fromId)
        onReaction(name, e)
    }

    private fun relayVoice(fromId: Int, data: ByteArray) {
        val framed = ByteArray(data.size + 4)
        framed[0] = (fromId ushr 24).toByte(); framed[1] = (fromId ushr 16).toByte(); framed[2] = (fromId ushr 8).toByte(); framed[3] = fromId.toByte()
        System.arraycopy(data, 0, framed, 4, data.size)
        for ((k, p) in peers) if (k != fromId) p.sendVoice(framed)
        if (fromId != myId) onVoice(fromId, data)
    }

    // ---------- playback (the room's clock) ----------

    private fun handleCommand(fromId: Int, action0: String, pos0: Double) {
        val name = memberName(fromId)
        if (state.hostOnly && fromId != myId) {
            peers[fromId]?.sendJson(Json.msg("err").put("text", "Only the host can control playback in this room."))
            return
        }
        var action = action0
        var pos = pos0
        var text: String? = null
        var readyCheckEnded = false
        synchronized(gate) {
            if (pb.itemId < 0) return
            val now = hostNowMs()
            val cur = pb.positionAt(now)
            val item = state.findItem(pb.itemId)
            if (action == "toggle") action = if (pb.playing || pb.reason == "buffering") "pause" else "play"
            when (action) {
                "play" -> {
                    if (pb.playing) return
                    cancelCountdown()
                    if (state.readyCheck) {
                        state.readyCheck = false        // pressing play skips the ready check
                        readyCheckEnded = true
                    }
                    pb.position = cur; pb.hostMs = now; pb.playing = true; pb.reason = ""
                    text = "$name pressed play at ${SyncMath.formatTime(cur)}"
                }
                "pause" -> {
                    if (!pb.playing && pb.reason == "") return
                    pb.position = cur; pb.hostMs = now; pb.playing = false; pb.reason = ""
                    text = "$name paused at ${SyncMath.formatTime(cur)}"
                }
                "seek" -> {
                    if (pos.isNaN() || pos < 0) pos = 0.0
                    if (item != null && item.duration > 0) pos = minOf(pos, maxOf(0.0, item.duration - 1))
                    pb.position = pos; pb.hostMs = now
                    text = "$name jumped to ${SyncMath.formatTime(pos)}"
                }
                else -> return
            }
        }
        if (readyCheckEnded) broadcastRoom()
        broadcastPlayback()
        text?.let { activity(it) }
        checkBuffering()
    }

    private fun setMemberReady(id: Int, ready: Boolean) {
        synchronized(gate) {
            val m = state.findMember(id) ?: return
            if (m.ready == ready) return
            m.ready = ready
        }
        broadcastRoom()
        if (ready) activity("${memberName(id)} is ready")
        checkReady()
    }

    private fun setMemberBuffering(id: Int, buffering: Boolean) {
        synchronized(gate) {
            val m = state.findMember(id) ?: return
            if (m.buffering == buffering) return
            m.buffering = buffering
        }
        broadcastRoom()
        checkBuffering()
    }

    private fun setMemberHasFile(id: Int, hasFile: Boolean) {
        synchronized(gate) {
            val m = state.findMember(id) ?: return
            if (m.hasFile == hasFile) return
            m.hasFile = hasFile
            if (!hasFile) m.buffering = false
        }
        broadcastRoom()
        checkBuffering()
    }

    /** Auto-pause: while anyone (with the file) is loading, the room waits; then it carries on by itself. */
    private fun checkBuffering() {
        var changed = false
        var text: String? = null
        synchronized(gate) {
            if (!state.autoPause || pb.itemId < 0) return
            val waitingFor = state.members.filter { it.buffering && it.hasFile }
            val now = hostNowMs()
            if (waitingFor.isNotEmpty() && pb.playing) {
                pb.position = pb.positionAt(now); pb.hostMs = now; pb.playing = false; pb.reason = "buffering"
                changed = true
                text = "Waiting for ${waitingFor.joinToString(", ") { it.name }}..."
            } else if (waitingFor.isEmpty() && !pb.playing && pb.reason == "buffering") {
                pb.hostMs = now; pb.playing = true; pb.reason = ""
                changed = true
            }
        }
        if (changed) broadcastPlayback()
        text?.let { activity(it) }
    }

    // ---------- ready check ----------

    fun startReadyCheck() {
        synchronized(gate) {
            if (pb.itemId < 0) return
            cancelCountdown()
            state.readyCheck = true
            state.members.forEach { it.ready = false }
            val now = hostNowMs()
            pb.position = pb.positionAt(now); pb.hostMs = now; pb.playing = false; pb.reason = "ready"
        }
        broadcastRoom()
        broadcastPlayback()
        activity("Ready check: press Ready when you're set")
    }

    fun cancelReadyCheck() {
        synchronized(gate) {
            if (!state.readyCheck) return
            state.readyCheck = false
            state.members.forEach { it.ready = false }
            if (pb.reason == "ready") pb.reason = ""
        }
        broadcastRoom()
        broadcastPlayback()
    }

    private fun checkReady() {
        val go: Boolean
        synchronized(gate) {
            go = state.readyCheck && state.members.isNotEmpty() && state.members.all { it.ready }
            if (go) state.readyCheck = false
        }
        if (!go) return
        broadcastRoom()
        startCountdown()
    }

    private fun startCountdown() {
        cancelCountdown()
        val cancel = AtomicBoolean(false)
        countdown = cancel
        thread(isDaemon = true, name = "countdown") {
            for (i in 3 downTo 1) {
                if (cancel.get()) return@thread
                activity("Everyone is ready. Starting in $i...")
                Thread.sleep(1000)
            }
            if (cancel.get()) return@thread
            synchronized(gate) {
                pb.hostMs = hostNowMs(); pb.playing = true; pb.reason = ""
            }
            broadcastPlayback()
        }
    }

    private fun cancelCountdown() {
        countdown?.set(true)
        countdown = null
    }

    // ---------- playlist ----------

    fun addFiles(files: List<MediaFile>): List<PlaylistItem> {
        val added = ArrayList<PlaylistItem>()
        for (f in files) {
            try {
                val item = PlaylistItem(title = f.name, size = f.size, source = f,
                    fingerprint = if (state.mode == RoomMode.SYNC) FileTools.fingerprint(f) else "")
                synchronized(gate) {
                    item.id = nextItemId++
                    state.playlist.add(item)
                }
                added.add(item)
            } catch (e: Exception) {
                Log.write("Could not add ${f.name}", e)
            }
        }
        if (added.isNotEmpty()) {
            broadcastRoom()
            val startFirst = synchronized(gate) { pb.itemId < 0 }
            if (startFirst) playItem(added[0].id, autoPlay = false)
        }
        return added
    }

    /** The file behind a playlist item (host only). */
    fun hostSource(itemId: Int): MediaFile? = synchronized(gate) { state.findItem(itemId)?.source }

    fun removeItem(id: Int) {
        val wasCurrent: Boolean
        synchronized(gate) {
            val it = state.findItem(id) ?: return
            state.playlist.remove(it)
            wasCurrent = pb.itemId == id
            if (wasCurrent) pb = Playback(hostMs = hostNowMs())
        }
        broadcastRoom()
        if (wasCurrent) broadcastPlayback()
    }

    fun moveItem(id: Int, delta: Int) {
        synchronized(gate) {
            val i = state.playlist.indexOfFirst { it.id == id }
            val j = i + delta
            if (i < 0 || j < 0 || j >= state.playlist.size) return
            val it = state.playlist.removeAt(i)
            state.playlist.add(j, it)
        }
        broadcastRoom()
    }

    /** Starts a playlist item from the beginning (paused when autoPlay is false). */
    fun playItem(id: Int, autoPlay: Boolean = true) {
        val title: String
        synchronized(gate) {
            val it = state.findItem(id) ?: return
            cancelCountdown()
            state.readyCheck = false
            for (m in state.members) {
                m.buffering = false
                if (state.mode == RoomMode.SYNC && !m.isHost) m.hasFile = false
            }
            pb = Playback(itemId = id, position = 0.0, hostMs = hostNowMs(), playing = autoPlay)
            title = it.title
            subs = SubtitleState(version = subs.version + 1)     // the subtitles belonged to the previous file
        }
        broadcastRoom()
        broadcastPlayback()
        broadcastSubs()
        activity("Now showing: $title")
    }

    /** The host's player reached the end of the file. */
    fun itemEnded(itemId: Int) {
        var nextId = -1
        synchronized(gate) {
            if (pb.itemId != itemId) return
            val i = state.playlist.indexOfFirst { it.id == itemId }
            if (i >= 0 && i + 1 < state.playlist.size) nextId = state.playlist[i + 1].id
        }
        if (nextId >= 0) playItem(nextId)
        else {
            synchronized(gate) {
                val now = hostNowMs()
                pb.position = pb.positionAt(now); pb.hostMs = now; pb.playing = false; pb.reason = ""
            }
            broadcastPlayback()
            activity("The end")
        }
    }

    /** The host's player found out how long the file is. */
    fun setDuration(itemId: Int, seconds: Double) {
        synchronized(gate) {
            val it = state.findItem(itemId) ?: return
            if (Math.abs(it.duration - seconds) < 0.5) return
            it.duration = seconds
        }
        broadcastRoom()
    }

    // ---------- room settings ----------

    fun setHostOnly(v: Boolean) {
        synchronized(gate) { state.hostOnly = v }
        broadcastRoom()
        activity(if (v) "Only the host controls playback now" else "Everyone can control playback now")
    }

    fun setAutoPause(v: Boolean) {
        synchronized(gate) { state.autoPause = v }
        broadcastRoom()
        checkBuffering()
    }

    fun kick(id: Int) {
        if (id == myId) return
        val p = peers[id] ?: return
        p.sendJson(Json.msg("bye").put("reason", "The host removed you from the room."))
        thread(isDaemon = true) { Thread.sleep(300); p.close("kicked") }
    }

    // ---------- subtitles ----------

    fun setSubtitleText(fileName: String, text: String) {
        var ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        if (ext == "" || ext.length > 4) ext = "srt"
        synchronized(gate) {
            subs = SubtitleState("file", fileName, text, ext, version = subs.version + 1)
        }
        broadcastSubs()
        activity("Subtitles: $fileName")
    }

    fun setSubtitleTrack(trackId: Int, name: String) {
        synchronized(gate) { subs = SubtitleState("track", name, trackId = trackId, version = subs.version + 1) }
        broadcastSubs()
        activity("Subtitles: $name")
    }

    fun subtitlesOff() {
        synchronized(gate) {
            if (subs.kind == "none") return
            subs = SubtitleState(version = subs.version + 1)
        }
        broadcastSubs()
        activity("Subtitles off")
    }

    private fun broadcastSubs() {
        val msg = synchronized(gate) { subs.toJson() }
        broadcast(msg)
        onSubtitlesChanged()
    }

    // ---------- Stream mode: sending the movie ----------

    companion object {
        const val MAX_REQUEST = 8L * 1024 * 1024
        const val CHUNK_SIZE = 64 * 1024
    }

    private fun startServing(peer: PeerConnection, m: JSONObject) {
        val memberId = peer.tag
        val reqId = Json.int(m, "id")
        val itemId = Json.int(m, "item").toInt()
        val offset = Json.int(m, "off")
        var length = minOf(MAX_REQUEST, Json.int(m, "len"))
        val src = synchronized(gate) {
            val it = state.findItem(itemId)
            if (it != null && state.mode == RoomMode.STREAM) it.source else null
        }
        if (src == null || offset < 0 || length <= 0) {
            peer.sendJson(Json.msg("rerr").put("id", reqId).put("text", "not available"))
            return
        }
        val cancel = AtomicBoolean(false)
        val key = "$memberId:$reqId"
        serving[key] = cancel
        thread(isDaemon = true, name = "serve") {
            try {
                val size = src.size
                if (offset >= size) length = 0
                var left = minOf(length, size - offset)
                var pos = offset
                if (left > 0) src.openAt(offset).use { input ->
                    while (left > 0 && !cancel.get()) {
                        val n = minOf(CHUNK_SIZE.toLong(), left).toInt()
                        val frame = ByteArray(16 + n)
                        var got = 0
                        while (got < n) {
                            val r = input.read(frame, 16 + got, n - got)
                            if (r <= 0) break
                            got += r
                        }
                        if (got <= 0) break
                        putLong(frame, 0, reqId)
                        putLong(frame, 8, pos)
                        peer.sendData(if (got < n) frame.copyOf(16 + got) else frame) { cancel.get() || isClosed }
                        pos += got
                        left -= got
                    }
                }
                if (!cancel.get()) {
                    // the end marker goes behind the data on the same (data) lane, so it can't overtake it
                    val end = ByteArray(16)
                    putLong(end, 0, reqId)
                    putLong(end, 8, -1L)
                    peer.sendData(end) { cancel.get() || isClosed }
                }
            } catch (e: InterruptedException) {
            } catch (e: Exception) {
                if (!peer.isClosed) {
                    Log.write("Sending the file failed", e)
                    peer.sendJson(Json.msg("rerr").put("id", reqId).put("text", e.message ?: "read error"))
                }
            } finally {
                serving.remove(key)
            }
        }
    }

    private fun putLong(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = (v ushr (56 - 8 * i)).toByte()
    }

    // ---------- the host's own actions ----------

    override fun command(action: String, pos: Double) = handleCommand(myId, action, pos)
    override fun sendChat(text: String) { cleanChat(text).let { if (it != "") relayChat(myId, it) } }
    override fun sendReaction(emoji: String) { if (emoji in REACTIONS) relayReaction(myId, emoji) }
    override fun setReady(ready: Boolean) = setMemberReady(myId, ready)
    override fun reportBuffering(buffering: Boolean) = setMemberBuffering(myId, buffering)
    override fun sendVoice(data: ByteArray) = relayVoice(myId, data)
    override fun reportHasFile(hasFile: Boolean) {}       // the host always has its own files

    /** Peers that haven't sent anything for a while are gone. */
    fun checkTimeouts() {
        val now = System.currentTimeMillis()
        for (p in peers.values) if (now - p.lastReceivedMs > 25_000) p.close("timed out")
    }

    val peerCount: Int get() = peers.size

    override fun close() {
        if (!closedFlag.compareAndSet(false, true)) return
        broadcast(Json.msg("bye").put("reason", "The host closed the room."))
        cancelCountdown()
        try { listener?.close() } catch (_: Exception) {}
        val sig = signal
        val closedInfo = info().also { it.closed = true }
        val list = peers.values.toList()
        thread(isDaemon = true, name = "host-close") {
            if (sig != null) {
                // tell the rooms list (recent and public) that the room is gone
                try { sig.publish(JSONObject().put("k", "offer").put("closed", true)) } catch (_: Exception) {}
                if (options.showPublic) try { RoomDirectory.publishPublic(options.signalServer, closedInfo) } catch (_: Exception) {}
                sig.close()
            }
            upnp?.unmap()
        }
        lanUdp?.close()
        thread(isDaemon = true) {
            Thread.sleep(300)          // let "bye" go out
            list.forEach { it.close("room closed") }
        }
    }
}

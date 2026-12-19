package com.polemarxos.movieroom.core

import org.json.JSONObject
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import kotlin.concurrent.thread

/** Finding rooms: on the local network (UDP broadcast) and in the public list (a shared ntfy topic). */
object RoomDirectory {
    const val LAN_PORT = 47799
    const val PUBLIC_TOPIC = "movieroom-public-rooms-v1"
    const val PUBLIC_TTL_SECONDS = 150

    fun broadcastAddresses(): List<InetAddress> {
        val list = arrayListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        try {
            for (nic in NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()) {
                if (!nic.isUp || nic.isLoopback) continue
                for (ia in nic.interfaceAddresses) {
                    val b = ia.broadcast ?: continue
                    if (ia.address is Inet4Address && b !in list) list.add(b)
                }
            }
        } catch (_: Exception) {}
        return list
    }

    fun announceLan(udp: DatagramSocket, info: RoomInfo) {
        val data = info.toJson().toString().toByteArray(Charsets.UTF_8)
        for (a in broadcastAddresses()) {
            try { udp.send(DatagramPacket(data, data.size, InetSocketAddress(a, LAN_PORT))) } catch (_: Exception) {}
        }
    }

    fun publishPublic(server: String?, info: RoomInfo) {
        val o = info.toJson()
        o.remove("c")            // no addresses in the public list: guests find them with the code
        Signaling.httpPost(Signaling.base(server) + "/" + PUBLIC_TOPIC, o.toString())
    }

    fun fetchPublic(server: String?): List<RoomInfo> =
        parsePublic(Signaling.httpGet(Signaling.base(server) + "/" + PUBLIC_TOPIC + "/json?poll=1&since=" + PUBLIC_TTL_SECONDS + "s"))

    fun parsePublic(ntfyLines: String): List<RoomInfo> {
        val latest = LinkedHashMap<String, RoomInfo>()
        for (line in ntfyLines.split('\n')) {
            if (line.isBlank()) continue
            try {
                val ev = JSONObject(line)
                if (Json.str(ev, "event") != "message") continue
                val r = RoomInfo.fromJson(JSONObject(Json.str(ev, "message")), RoomInfo.Source.PUBLIC) ?: continue
                r.candidates.clear()
                val old = latest[r.code]
                if (old == null || r.seenMs >= old.seenMs) latest[r.code] = r
            } catch (_: Exception) {}
        }
        val now = System.currentTimeMillis()
        return latest.values.filter { !it.closed && now - it.seenMs <= PUBLIC_TTL_SECONDS * 1000L }
            .sortedWith(compareByDescending<RoomInfo> { it.people }.thenBy { it.name })
    }

    /** Is this code's room still open? (its host publishes an offer every few minutes) */
    fun checkRecent(server: String?, code: String): RoomInfo? {
        Signaling(server, code).use { sig ->
            val last = sig.poll(600).filter { Json.str(it, "k") == "offer" }.maxByOrNull { Json.int(it, "ts") } ?: return null
            if (Json.bool(last, "closed")) return null
            return RoomInfo(
                RoomCode.normalize(code), Json.str(last, "name"), Json.str(last, "host"), Json.str(last, "title"),
                if (Json.str(last, "mode") == "sync") RoomMode.SYNC else RoomMode.STREAM, Json.bool(last, "lock"),
                Json.int(last, "n").toInt(), source = RoomInfo.Source.RECENT,
            )
        }
    }
}

/** Listens for rooms announced on the local network while the Join screen is open. */
class LanBrowser(private val onRoom: (RoomInfo) -> Unit) : Closeable {
    private var udp: DatagramSocket? = null
    @Volatile private var closed = false

    fun start(port: Int = RoomDirectory.LAN_PORT): Boolean {
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(port))
            }
        } catch (e: Exception) {
            Log.write("Local room search unavailable", e)
            return false
        }
        udp = s
        thread(isDaemon = true, name = "lan-browser") {
            val buf = ByteArray(4096)
            while (!closed) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val info = RoomInfo.fromJson(JSONObject(String(buf, 0, p.length, Charsets.UTF_8)), RoomInfo.Source.LAN) ?: continue
                    info.seenMs = System.currentTimeMillis()
                    // the sender's address is the surest way back to it
                    val roomPort = info.candidates.firstNotNullOfOrNull { NetUtil.parseEndpoint(it)?.port } ?: 0
                    if (roomPort > 0) info.candidates.add(0, NetUtil.format(InetSocketAddress(p.address, roomPort)))
                    info.candidates = info.candidates.distinct().toMutableList()
                    onRoom(info)
                } catch (e: Exception) {
                    if (closed || s.isClosed) break
                }
            }
        }
        return true
    }

    override fun close() {
        closed = true
        udp?.close()
    }
}

package com.polemarxos.movieroom.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Stream mode on a guest's phone: a tiny web server on 127.0.0.1 that the player opens like a file on the web. Each
 * part the player asks for (byte range) is fetched from the host's app over the encrypted room connection, so
 * seeking works like with a local file.
 */
class StreamProxy(private val room: GuestRoom) : Closeable {
    companion object {
        const val BLOCK_SIZE = 2L * 1024 * 1024
        const val IN_FLIGHT = 3
        private val END = ByteArray(0)

        /** "bytes=a-b" / "bytes=a-" / "bytes=-n" for a file of size; null when not satisfiable. */
        fun parseRange(header: String?, size: Long): LongRange? {
            if (header.isNullOrBlank()) return if (size > 0) 0L..(size - 1) else null
            val h = header.trim()
            if (!h.startsWith("bytes=", ignoreCase = true)) return if (size > 0) 0L..(size - 1) else null
            val spec = h.substring(6).split(',')[0].trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val a = spec.substring(0, dash).trim()
            val b = spec.substring(dash + 1).trim()
            var first: Long
            var last = size - 1
            if (a == "") {
                val n = b.toLongOrNull() ?: return null
                if (n <= 0) return null
                first = maxOf(0, size - n)
            } else {
                first = a.toLongOrNull() ?: return null
                if (b != "") last = minOf(b.toLongOrNull() ?: return null, size - 1)
            }
            return if (first >= 0 && first < size && last >= first) first..last else null
        }

        fun mimeFor(ext: String) = when (ext) {
            ".mp4", ".m4v" -> "video/mp4"
            ".mkv" -> "video/x-matroska"
            ".webm" -> "video/webm"
            ".avi" -> "video/x-msvideo"
            else -> "application/octet-stream"
        }
    }

    private class Pending {
        val data = LinkedBlockingQueue<ByteArray>()
        @Volatile var error: String? = null
    }

    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val token = Crypto.hex(Crypto.randomBytes(12))
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val nextReq = AtomicLong(0)
    @Volatile private var closed = false
    /** Movie bytes handed to the player so far (for the status line in the log). */
    val bytesServed = AtomicLong(0)

    val port: Int get() = server.localPort

    fun urlFor(item: PlaylistItem): String = "http://127.0.0.1:$port/$token/${item.id}/movie${item.extension()}"

    fun start() {
        thread(isDaemon = true, name = "proxy-accept") {
            while (!closed) {
                try {
                    val c = server.accept()
                    thread(isDaemon = true, name = "proxy-serve") { serve(c) }
                } catch (e: Exception) {
                    if (closed) break
                }
            }
        }
    }

    // ---------- data from the host ----------

    fun onData(reqId: Long, frame: ByteArray, start: Int) {
        pending[reqId]?.data?.offer(frame.copyOfRange(start, frame.size))
    }

    fun onRequestDone(reqId: Long, errorText: String?) {
        val p = pending[reqId] ?: return
        if (errorText != null) p.error = errorText
        p.data.offer(END)
    }

    // ---------- HTTP ----------

    private fun serve(client: Socket) {
        val mine = ArrayList<Long>()
        try {
            client.use { c ->
                c.tcpNoDelay = true
                c.soTimeout = 10000
                val input = c.getInputStream()
                val out = c.getOutputStream()
                val head = readHead(input) ?: return
                c.soTimeout = 0
                val lines = head.split("\r\n")
                val parts = lines[0].split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val pathParts = parts[1].split('/').filter { it.isNotEmpty() }
                var item: PlaylistItem? = null
                if (pathParts.size >= 2 && pathParts[0] == token) {
                    pathParts[1].toIntOrNull()?.let { id -> item = room.state().findItem(id) }
                }
                val it0 = item
                if (it0 == null || (method != "GET" && method != "HEAD")) {
                    ascii(out, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    return
                }
                val rangeHeader = lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substring(6)?.trim()
                val range = parseRange(rangeHeader, it0.size)
                if (range == null) {
                    ascii(out, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${it0.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    return
                }
                val length = range.last - range.first + 1
                val sb = StringBuilder()
                if (rangeHeader != null) {
                    sb.append("HTTP/1.1 206 Partial Content\r\n")
                    sb.append("Content-Range: bytes ${range.first}-${range.last}/${it0.size}\r\n")
                } else sb.append("HTTP/1.1 200 OK\r\n")
                sb.append("Content-Type: ${mimeFor(it0.extension())}\r\n")
                sb.append("Content-Length: $length\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                sb.append("Connection: close\r\n\r\n")
                ascii(out, sb.toString())
                if (method == "HEAD") return

                // keep a few blocks requested ahead of what the player has read
                val queue = ArrayDeque<Pair<Long, Pending>>()
                var nextOffset = range.first
                val endOffset = range.last + 1
                while (nextOffset < endOffset || queue.isNotEmpty()) {
                    while (queue.size < IN_FLIGHT && nextOffset < endOffset) {
                        val len = minOf(BLOCK_SIZE, endOffset - nextOffset)
                        val rid = nextReq.incrementAndGet()
                        val p = Pending()
                        pending[rid] = p
                        mine.add(rid)
                        room.requestRange(rid, it0.id, nextOffset, len)
                        queue.addLast(rid to p)
                        nextOffset += len
                    }
                    val (rid, p) = queue.removeFirst()
                    while (true) {
                        val chunk = p.data.poll(45, TimeUnit.SECONDS) ?: throw IOException("The host stopped sending.")
                        if (chunk === END) break
                        out.write(chunk)
                        bytesServed.addAndGet(chunk.size.toLong())
                    }
                    p.error?.let { throw IOException(it) }
                    pending.remove(rid)
                    mine.remove(rid)
                }
                out.flush()
            }
        } catch (e: IOException) {
            // the player closed the connection (seek or stop): normal
        } catch (e: Exception) {
            Log.write("Stream proxy request failed", e)
        } finally {
            for (rid in mine) if (pending.remove(rid) != null) try { room.cancelRange(rid) } catch (_: Exception) {}
        }
    }

    private fun readHead(s: InputStream): String? {
        val buf = ByteArray(8192)
        var got = 0
        while (got < buf.size) {
            val n = s.read(buf, got, buf.size - got)
            if (n <= 0) return null
            got += n
            val text = String(buf, 0, got, Charsets.US_ASCII)
            val i = text.indexOf("\r\n\r\n")
            if (i >= 0) return text.substring(0, i)
        }
        return null
    }

    private fun ascii(out: OutputStream, text: String) {
        out.write(text.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    override fun close() {
        closed = true
        try { server.close() } catch (_: Exception) {}
        for (p in pending.values) { p.error = "closed"; p.data.offer(END) }
    }
}

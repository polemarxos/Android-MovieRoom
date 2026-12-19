package com.polemarxos.movieroom.core

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

enum class PeerRole(val b: Int) { HOST(1), GUEST(2) }

class WrongPasswordException(msg: String) : IOException(msg)

/** A byte stream to the other app (TCP socket or the UDP link). */
interface Link : Closeable {
    val input: InputStream
    val output: OutputStream
    val description: String
    /** Sets a read timeout in ms (0 = none); links that can't do it ignore it. */
    fun setReadTimeout(ms: Int) {}
    /** False while the link still holds more than a little earlier data (the UDP link keeps its own send queue). */
    fun hasRoomForBulk(): Boolean = true
}

class SocketLink(val socket: java.net.Socket, override val description: String = socket.remoteSocketAddress.toString()) : Link {
    init {
        socket.tcpNoDelay = true
    }
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()
    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }
    override fun close() {
        try { socket.close() } catch (_: Exception) {}
    }
}

/**
 * Handshake for a room connection: a fresh ECDH P-256 key on each side, mixed with the room key (code + password).
 * Without the right room key the first encrypted frame can't be read, so a wrong password is caught at once.
 * Each direction has its own AES-256-GCM key and a frame counter as nonce. Byte for byte the same as Windows.
 */
object SecureChannel {
    private val MAGIC = "MVR1".toByteArray()
    const val MAX_FRAME = 4 * 1024 * 1024

    /** Blocking; the link's read timeout limits how long it waits. */
    fun handshake(link: Link, role: PeerRole, roomKey: ByteArray): PeerConnection {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val myPub = kp.public.encoded            // SubjectPublicKeyInfo, like .NET ExportSubjectPublicKeyInfo
        val myNonce = Crypto.randomBytes(16)

        val hello = ByteArray(4 + 1 + 16 + 2 + myPub.size)
        System.arraycopy(MAGIC, 0, hello, 0, 4)
        hello[4] = role.b.toByte()
        System.arraycopy(myNonce, 0, hello, 5, 16)
        hello[21] = (myPub.size ushr 8).toByte()
        hello[22] = myPub.size.toByte()
        System.arraycopy(myPub, 0, hello, 23, myPub.size)
        link.output.write(hello)
        link.output.flush()

        val din = DataInputStream(link.input)
        val head = ByteArray(23)
        din.readFully(head)
        for (i in 0 until 4) if (head[i] != MAGIC[i]) throw IOException("This is not a MovieRoom connection.")
        val theirRole = head[4].toInt()
        if (theirRole == role.b || (theirRole != 1 && theirRole != 2)) throw IOException("Both ends of the connection have the same role.")
        val theirNonce = head.copyOfRange(5, 21)
        val pubLen = ((head[21].toInt() and 0xff) shl 8) or (head[22].toInt() and 0xff)
        if (pubLen < 32 || pubLen > 512) throw IOException("Bad key from the other side.")
        val theirPub = ByteArray(pubLen)
        din.readFully(theirPub)

        val other = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirPub))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(kp.private)
        ka.doPhase(other, true)
        val agreed = ka.generateSecret()

        val isHost = role == PeerRole.HOST
        val info = "movieroom-session-v1".toByteArray() +
            (if (isHost) myNonce else theirNonce) + (if (isHost) theirNonce else myNonce) +
            (if (isHost) myPub else theirPub) + (if (isHost) theirPub else myPub)
        val okm = Crypto.hkdf(agreed, 64, roomKey, info)
        val h2g = okm.copyOfRange(0, 32)
        val g2h = okm.copyOfRange(32, 64)
        agreed.fill(0)

        val peer = PeerConnection(link, if (isHost) h2g else g2h, if (isHost) g2h else h2g)
        peer.writeFrameDirect(PeerConnection.TYPE_JSON, JSONObject().put("t", "auth").toString().toByteArray())
        peer.flushDirect()
        val first = try {
            peer.readFrameDirect()
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException("Wrong room password.")
        } catch (e: javax.crypto.BadPaddingException) {
            throw WrongPasswordException("Wrong room password.")
        }
        if (first.first != PeerConnection.TYPE_JSON || !String(first.second, Charsets.UTF_8).contains("\"auth\"")) {
            throw WrongPasswordException("The other side did not prove the room key.")
        }
        return peer
    }
}

/**
 * An authenticated, encrypted connection to one other app. Messages (JSON), stream data and voice share one
 * connection: control messages and voice always go before queued stream data, so chat and sync stay quick while a
 * movie is being sent.
 */
class PeerConnection internal constructor(private val link: Link, sendKey: ByteArray, recvKey: ByteArray) {
    companion object {
        const val TYPE_JSON = 1
        const val TYPE_DATA = 2
        const val TYPE_VOICE = 3
        private const val BULK_LIMIT = 48
    }

    interface Listener {
        fun onJson(peer: PeerConnection, msg: JSONObject) {}
        fun onBinary(peer: PeerConnection, kind: Int, data: ByteArray) {}
        fun onClosed(peer: PeerConnection, reason: String) {}
    }

    private val sendKey = SecretKeySpec(sendKey, "AES")
    private val recvKey = SecretKeySpec(recvKey, "AES")
    private var sendCounter = 0L
    private var recvCounter = 0L
    private val out = BufferedOutputStream(link.output, 64 * 1024)
    private val din = DataInputStream(link.input)
    private val encCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val decCipher = Cipher.getInstance("AES/GCM/NoPadding")

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val control = ArrayDeque<Pair<Int, ByteArray>>()
    private val bulk = ArrayDeque<Pair<Int, ByteArray>>()
    private val closedFlag = AtomicBoolean(false)
    private val controlBacklog = AtomicInteger(0)

    @Volatile var listener: Listener? = null
    /** Free slot for the owner (member id...). */
    @Volatile var tag: Int = -1
    @Volatile var lastReceivedMs: Long = System.currentTimeMillis()
    @Volatile var remoteDescription: String = link.description

    val isClosed: Boolean get() = closedFlag.get()

    fun start() {
        link.setReadTimeout(0)
        thread(name = "peer-read", isDaemon = true) { readLoop() }
        thread(name = "peer-write", isDaemon = true) { writeLoop() }
    }

    private fun nonce(counter: Long): ByteArray {
        val n = ByteArray(12)
        for (i in 0 until 8) n[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        return n
    }

    // frame = length(4, big endian, of the encrypted body) | AES-GCM(kind(1) | data) | tag(16); the length is AAD
    internal fun writeFrameDirect(kind: Int, data: ByteArray) {
        val plain = ByteArray(data.size + 1)
        plain[0] = kind.toByte()
        System.arraycopy(data, 0, plain, 1, data.size)
        val len = plain.size + 16
        val lenBuf = byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())
        encCipher.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(128, nonce(sendCounter)))
        sendCounter++
        encCipher.updateAAD(lenBuf)
        val body = encCipher.doFinal(plain)
        out.write(lenBuf)
        out.write(body)
    }

    internal fun flushDirect() = out.flush()

    internal fun readFrameDirect(): Pair<Int, ByteArray> {
        val lenBuf = ByteArray(4)
        try {
            din.readFully(lenBuf)
        } catch (e: EOFException) {
            throw EOFException("The connection was closed.")
        }
        val len = ((lenBuf[0].toInt() and 0xff) shl 24) or ((lenBuf[1].toInt() and 0xff) shl 16) or
            ((lenBuf[2].toInt() and 0xff) shl 8) or (lenBuf[3].toInt() and 0xff)
        if (len < 17 || len > SecureChannel.MAX_FRAME + 17) throw IOException("Bad frame size $len")
        val body = ByteArray(len)
        din.readFully(body)
        decCipher.init(Cipher.DECRYPT_MODE, recvKey, GCMParameterSpec(128, nonce(recvCounter)))
        recvCounter++
        decCipher.updateAAD(lenBuf)
        val plain = decCipher.doFinal(body)
        return (plain[0].toInt() and 0xff) to plain.copyOfRange(1, plain.size)
    }

    fun sendJson(msg: JSONObject) {
        if (isClosed) return
        val bytes = msg.toString().toByteArray()
        lock.withLock {
            control.addLast(TYPE_JSON to bytes)
            controlBacklog.incrementAndGet()
            changed.signalAll()
        }
    }

    /** Voice is dropped instead of queued when the connection is backed up (late audio is useless). */
    fun sendVoice(data: ByteArray) {
        if (isClosed || controlBacklog.get() > 50) return
        lock.withLock {
            control.addLast(TYPE_VOICE to data)
            controlBacklog.incrementAndGet()
            changed.signalAll()
        }
    }

    /** Stream data: waits while too much is already queued, so a file is never read faster than it is sent. */
    fun sendData(data: ByteArray, cancelled: () -> Boolean = { false }) {
        lock.withLock {
            while (bulk.size >= BULK_LIMIT) {
                if (isClosed) throw IOException("Connection closed")
                if (cancelled()) throw InterruptedException("cancelled")
                changed.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            if (isClosed) throw IOException("Connection closed")
            bulk.addLast(TYPE_DATA to data)
            changed.signalAll()
        }
    }

    private fun writeLoop() {
        try {
            while (!isClosed) {
                var item: Pair<Int, ByteArray>? = null
                var idle = false
                var held = false
                lock.withLock {
                    item = control.removeFirstOrNull()
                    if (item != null) controlBacklog.decrementAndGet()
                    else if (bulk.isNotEmpty() && !link.hasRoomForBulk()) {
                        // movie data waits here, not in the link's queue, so chat, sync and voice never sit behind it
                        held = true
                    } else {
                        item = bulk.removeFirstOrNull()
                        if (item != null) changed.signalAll()       // room for a waiting sender
                        else idle = true
                    }
                }
                if (held) {
                    out.flush()
                    lock.withLock { if (control.isEmpty() && !isClosed) changed.await(5, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    continue
                }
                if (idle) {
                    out.flush()
                    lock.withLock {
                        if (control.isEmpty() && bulk.isEmpty() && !isClosed) changed.await(1, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    continue
                }
                val it = item!!
                writeFrameDirect(it.first, it.second)
                // keep latency low: push the buffer out as soon as nothing else is waiting
                val more = lock.withLock { control.isNotEmpty() || bulk.isNotEmpty() }
                if (!more) out.flush()
            }
        } catch (e: Exception) {
            close("send failed: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    private fun readLoop() {
        try {
            while (!isClosed) {
                val f = readFrameDirect()
                lastReceivedMs = System.currentTimeMillis()
                if (f.first == TYPE_JSON) {
                    val o = try { JSONObject(String(f.second, Charsets.UTF_8)) } catch (e: Exception) { null }
                    if (o != null) listener?.onJson(this, o)
                } else {
                    listener?.onBinary(this, f.first, f.second)
                }
            }
        } catch (e: EOFException) {
            close("the other side left")
        } catch (e: Exception) {
            close(e.message ?: e.javaClass.simpleName)
        }
    }

    fun close(reason: String) {
        if (!closedFlag.compareAndSet(false, true)) return
        try { link.close() } catch (_: Exception) {}
        lock.withLock { changed.signalAll() }
        listener?.onClosed(this, reason)
    }
}

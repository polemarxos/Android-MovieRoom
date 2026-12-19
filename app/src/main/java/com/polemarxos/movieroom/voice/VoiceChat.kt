package com.polemarxos.movieroom.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.polemarxos.movieroom.core.Log
import com.polemarxos.movieroom.core.Room
import kotlin.concurrent.thread

/** G.711 μ-law, the same encoding the Windows app uses (NAudio's MuLawEncoder/Decoder). */
object MuLaw {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    fun encode(sample: Short): Byte {
        var s = sample.toInt()
        val sign = (s shr 8) and 0x80
        if (sign != 0) s = -s
        if (s > CLIP) s = CLIP
        s += BIAS
        var exponent = 7
        var mask = 0x4000
        while ((s and mask) == 0 && exponent > 0) { exponent--; mask = mask shr 1 }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    private val table = ShortArray(256) { i ->
        val u = i.inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        var s = ((mantissa shl 3) + BIAS) shl exponent
        s -= BIAS
        (if (sign != 0) -s else s).toShort()
    }

    fun decode(b: Byte): Short = table[b.toInt() and 0xFF]
}

/**
 * Push-to-talk voice: the microphone is only open while the talk button is held. 16 kHz mono, μ-law, 40 ms packets
 * (as on Windows). Everyone's voice is mixed and played over the movie.
 */
class VoiceChat(private val room: Room) {
    companion object {
        const val RATE = 16000
        private const val FRAME = 640           // 40 ms
        private const val MIX = 320             // 20 ms
    }

    @Volatile var talking = false; private set
    @Volatile var volume = 1f
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    private val voices = HashMap<Int, PcmQueue>()
    private val speakingUntil = HashMap<Int, Long>()
    @Volatile private var closed = false
    private var mixer: Thread? = null

    /** Members heard in the last moment (for the speaking dots). */
    fun speaking(): Set<Int> = synchronized(voices) {
        val now = System.currentTimeMillis()
        speakingUntil.filterValues { it > now }.keys.toSet()
    }

    @SuppressLint("MissingPermission")
    fun startTalking(): Boolean {
        if (talking) return true
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        var rec: AudioRecord? = null
        for (source in listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)) {
            try {
                val r = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 2 * 4))
                if (r.state == AudioRecord.STATE_INITIALIZED) { rec = r; break }
                r.release()
            } catch (e: Exception) {
                Log.write("Microphone source $source failed", e)
            }
        }
        val r = rec ?: return false
        try {
            r.startRecording()
        } catch (e: Exception) {
            Log.write("Microphone failed", e)
            r.release()
            return false
        }
        recorder = r
        talking = true
        thread(isDaemon = true, name = "voice-mic") {
            val pcm = ShortArray(FRAME)
            while (talking) {
                var got = 0
                while (got < FRAME && talking) {
                    val n = r.read(pcm, got, FRAME - got)
                    if (n <= 0) break
                    got += n
                }
                if (got <= 0) continue
                val enc = ByteArray(got) { MuLaw.encode(pcm[it]) }
                try { room.sendVoice(enc) } catch (e: Exception) { Log.write("Sending voice failed", e) }
            }
            try { r.stop() } catch (_: Exception) {}
            r.release()
        }
        return true
    }

    fun stopTalking() {
        talking = false
        recorder = null
    }

    /** Voice from another member (μ-law bytes). */
    fun receive(memberId: Int, data: ByteArray) {
        if (closed) return
        ensureOutput()
        val pcm = ShortArray(data.size) { MuLaw.decode(data[it]) }
        synchronized(voices) {
            val q = voices.getOrPut(memberId) { PcmQueue(RATE * 3 / 2) }
            if (q.size > RATE * 6 / 10) q.clear()          // more than 0.6 s behind: drop the backlog
            q.write(pcm)
            speakingUntil[memberId] = System.currentTimeMillis() + 400
        }
    }

    private fun ensureOutput() {
        if (mixer != null) return
        synchronized(this) {
            if (mixer != null) return
            val t = try {
                val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, MIX * 2 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Exception) {
                Log.write("Voice output failed", e)
                return
            }
            track = t
            t.play()
            mixer = thread(isDaemon = true, name = "voice-mix") { mixLoop(t) }
        }
    }

    private fun mixLoop(t: AudioTrack) {
        val out = ShortArray(MIX)
        val part = ShortArray(MIX)
        val acc = IntArray(MIX)
        while (!closed) {
            java.util.Arrays.fill(acc, 0)
            var any = false
            synchronized(voices) {
                for (q in voices.values) {
                    val n = q.read(part)
                    if (n > 0) any = true
                    for (i in 0 until n) acc[i] += part[i]
                }
            }
            if (!any) {
                Thread.sleep(10)
                continue
            }
            val v = volume
            for (i in 0 until MIX) out[i] = (acc[i] * v).toInt().coerceIn(-32768, 32767).toShort()
            t.write(out, 0, MIX)          // blocks for about 20 ms: paces the loop
        }
    }

    fun close() {
        closed = true
        stopTalking()
        try { track?.stop(); track?.release() } catch (_: Exception) {}
    }
}

/** A small ring buffer of samples for one speaker. */
class PcmQueue(capacity: Int) {
    private val buf = ShortArray(capacity)
    private var head = 0
    var size = 0; private set

    fun write(data: ShortArray) {
        for (s in data) {
            if (size == buf.size) { head = (head + 1) % buf.size; size-- }
            buf[(head + size) % buf.size] = s
            size++
        }
    }

    fun read(into: ShortArray): Int {
        val n = minOf(size, into.size)
        for (i in 0 until n) into[i] = buf[(head + i) % buf.size]
        head = (head + n) % buf.size
        size -= n
        return n
    }

    fun clear() { head = 0; size = 0 }
}

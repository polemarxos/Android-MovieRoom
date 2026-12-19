package com.polemarxos.movieroom.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

object FileTools {
    /**
     * Quick identity of a movie file: its size plus a hash of three 1 MB pieces (start, middle, end), the same as the
     * Windows app, so Sync mode can check that everyone picked the same file without reading gigabytes.
     */
    fun fingerprint(file: MediaFile): String {
        val piece = 1 shl 20
        val len = file.size
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(len).array())
        val buf = ByteArray(piece)
        for (start in listOf(0L, maxOf(0L, len / 2 - piece / 2), maxOf(0L, len - piece))) {
            val want = minOf(piece.toLong(), len - start).toInt()
            var got = 0
            if (want > 0) file.openAt(start).use { s -> got = readFully(s, buf, want) }
            sha.update(buf, 0, got)
        }
        return Crypto.hex(sha.digest()).substring(0, 24)
    }

    private fun readFully(s: InputStream, buf: ByteArray, want: Int): Int {
        var got = 0
        while (got < want) {
            val n = s.read(buf, got, want - got)
            if (n <= 0) break
            got += n
        }
        return got
    }

    /**
     * Reads a subtitle file into text: UTF-8 / UTF-16 when the file says so or is valid UTF-8, otherwise the given
     * code page (Greek windows-1253 by default).
     */
    fun decodeSubtitle(data: ByteArray, fallback: String = "windows-1253"): String {
        if (data.size >= 3 && data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() && data[2] == 0xBF.toByte()) return String(data, 3, data.size - 3, Charsets.UTF_8)
        if (data.size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte()) return String(data, 2, data.size - 2, Charsets.UTF_16LE)
        if (data.size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte()) return String(data, 2, data.size - 2, Charsets.UTF_16BE)
        try {
            return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data)).toString()
        } catch (_: CharacterCodingException) {
        }
        return try {
            String(data, Charset.forName(fallback))
        } catch (e: Exception) {
            String(data, Charsets.ISO_8859_1)
        }
    }

    val SUBTITLE_EXTENSIONS = listOf(".srt", ".ass", ".ssa", ".vtt", ".sub")
    val VIDEO_EXTENSIONS = listOf(".mkv", ".mp4", ".avi", ".mov", ".m4v", ".webm", ".ts", ".m2ts", ".wmv", ".flv", ".mpg", ".mpeg", ".ogv")
}

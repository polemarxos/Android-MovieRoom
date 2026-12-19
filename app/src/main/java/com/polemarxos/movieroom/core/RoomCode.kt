package com.polemarxos.movieroom.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * Room codes ("K7PQ-2XMD"), the keys made from them and invite links. Same as the Windows app, so phones and PCs
 * can share a room.
 */
object RoomCode {
    // no 0/O, 1/I/L, 5/S, 8/B: easy to read out loud and type
    const val ALPHABET = "2346789ACDEFGHJKMNPQRTUVWXYZ"
    const val INVITE_PREFIX = "MR1."

    fun newCode(): String {
        val sb = StringBuilder()
        for (i in 0 until 8) {
            if (i == 4) sb.append('-')
            sb.append(ALPHABET[Crypto.random.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalize(code: String?): String {
        if (code == null) return ""
        val sb = StringBuilder()
        for (ch in code.uppercase(java.util.Locale.ROOT)) {
            if (ch.isWhitespace() || ch == '-') continue
            sb.append(ch)
        }
        var s = sb.toString()
        if (s.length == 8) s = s.substring(0, 4) + "-" + s.substring(4)
        return s
    }

    fun isValid(code: String?): Boolean {
        val n = normalize(code)
        if (n.length != 9 || n[4] != '-') return false
        for (i in 0 until 9) {
            if (i == 4) continue
            if (ALPHABET.indexOf(n[i]) < 0) return false
        }
        return true
    }

    fun topic(code: String): String =
        "movieroom-" + Crypto.hex(Crypto.sha256(("movieroom-topic|" + normalize(code)).toByteArray())).substring(0, 32)

    fun signalKey(code: String): ByteArray =
        Crypto.hkdf(normalize(code).toByteArray(), 32, "movieroom-signal-salt".toByteArray(), "signal-v1".toByteArray())

    fun roomKey(code: String, password: String?): ByteArray =
        Crypto.pbkdf2((normalize(code) + "\n" + (password ?: "")).toByteArray(), "movieroom-room-v1".toByteArray(), 60000, 32)

    /** nonce(12) | ciphertext | tag(16), base64. */
    fun seal(key: ByteArray, plain: String): String {
        val nonce = Crypto.randomBytes(12)
        return Base64.getEncoder().encodeToString(nonce + Crypto.gcmEncrypt(key, nonce, plain.toByteArray()))
    }

    fun open(key: ByteArray, sealed: String): String? = try {
        val all = Base64.getDecoder().decode(sealed.trim())
        if (all.size < 28) null
        else String(Crypto.gcmDecrypt(key, all.copyOfRange(0, 12), all, null, 12, all.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    fun makeInvite(code: String, candidates: List<String>): String {
        val o = JSONObject().put("c", normalize(code)).put("a", JSONArray(candidates))
        return INVITE_PREFIX + base64Url(o.toString().toByteArray())
    }

    data class JoinText(val code: String, val candidates: List<String>)

    /** A code or an invite, or null when it is neither. */
    fun parseJoinText(text: String?): JoinText? {
        if (text == null) return null
        val t = text.trim()
        val at = t.indexOf(INVITE_PREFIX, ignoreCase = true)
        if (at >= 0) {
            return try {
                var raw = t.substring(at + INVITE_PREFIX.length).trim()
                val sp = raw.indexOfFirst { it == ' ' || it == '\n' || it == '\r' }
                if (sp > 0) raw = raw.substring(0, sp)
                val o = JSONObject(String(fromBase64Url(raw), Charsets.UTF_8))
                val code = normalize(Json.str(o, "c"))
                if (isValid(code)) JoinText(code, Json.strings(o.opt("a"))) else null
            } catch (e: Exception) {
                null
            }
        }
        // a code inside a longer message ("Join my room: K7PQ-2XMD")
        val code = normalize(t)
        if (isValid(code)) return JoinText(code, emptyList())
        val m = Regex("(?<![A-Z0-9])([A-Z0-9]{4})[- ]?([A-Z0-9]{4})(?![A-Z0-9])").findAll(t.uppercase(java.util.Locale.ROOT))
        for (x in m) {
            val c = x.groupValues[1] + "-" + x.groupValues[2]
            if (isValid(c)) return JoinText(c, emptyList())
        }
        return null
    }

    fun base64Url(data: ByteArray): String =
        Base64.getEncoder().encodeToString(data).trimEnd('=').replace('+', '-').replace('/', '_')

    fun fromBase64Url(s: String): ByteArray {
        var t = s.replace('-', '+').replace('_', '/')
        when (t.length % 4) {
            2 -> t += "=="
            3 -> t += "="
        }
        return Base64.getDecoder().decode(t)
    }
}

package com.polemarxos.movieroom.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL

/** One signalling (ntfy) server in the user's list. */
data class SignalServer(val name: String, val url: String)

/**
 * The signalling servers list, the same rules and file format as the Windows app (1.3): your own ntfy server next to
 * ntfy.sh, plain http:// allowed, export/import as a small JSON file.
 */
object Servers {
    const val DEFAULT_URL = "https://ntfy.sh"
    const val DEFAULT_NAME = "ntfy.sh (public)"
    val DEFAULT = SignalServer(DEFAULT_NAME, DEFAULT_URL)

    /**
     * Cleans an address the user typed ("http://1.2.3.4:8085/", "ntfy.sh", ...). Without http(s):// it gets http://
     * for an IP address or localhost and https:// otherwise. null when it isn't a usable address.
     */
    fun normalize(url: String?): String? {
        if (url.isNullOrBlank()) return null
        var t = url.trim()
        if (!t.contains("://")) {
            val hostPart = t.split('/')[0]
            val hostOnly = if (hostPart.startsWith("[")) hostPart else hostPart.split(':')[0]
            val bare = hostOnly.trim('[', ']')
            t = (if (isIpLiteral(bare) || bare.equals("localhost", ignoreCase = true)) "http://" else "https://") + t
        }
        val u = try { URI(t) } catch (e: Exception) { return null }
        val scheme = u.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = u.host?.lowercase() ?: return null
        if (host.isEmpty() || u.rawQuery != null || u.rawFragment != null || u.rawUserInfo != null) return null
        val port = u.port
        val defaultPort = if (scheme == "http") 80 else 443
        val portText = if (port == -1 || port == defaultPort) "" else ":$port"
        val path = (u.rawPath ?: "").trimEnd('/')
        return "$scheme://$host$portText$path"
    }

    private fun isIpLiteral(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.contains(':')) return s.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        val p = s.split('.')
        return p.size == 4 && p.all { x -> x.isNotEmpty() && x.length <= 3 && x.all { it.isDigit() } && x.toInt() <= 255 }
    }

    fun same(a: String?, b: String?): Boolean {
        val x = normalize(a) ?: return false
        return x.equals(normalize(b), ignoreCase = true)
    }

    /** Checks that an ntfy server answers: null when it works, otherwise a short reason. Blocking. */
    fun test(url: String): String? {
        val server = normalize(url) ?: return "This is not a valid address."
        return try {
            val c = URL("$server/v1/health").openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 8000
            try {
                val code = c.responseCode
                val body = try { (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
                when {
                    code in 200..299 && body.replace(" ", "").contains("\"healthy\":true") -> null
                    code in 200..299 -> "It answered, but it doesn't look like an ntfy server."
                    else -> "It answered with error $code; is it an ntfy server?"
                }
            } finally {
                c.disconnect()
            }
        } catch (e: SocketTimeoutException) {
            "No answer (timed out). Check the address, that the server is on and that the port is open."
        } catch (e: javax.net.ssl.SSLException) {
            "Secure connection failed; if the server has no certificate, use http:// instead of https://."
        } catch (e: Exception) {
            "Could not connect: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** The servers as a small JSON file to share or back up (no other settings). */
    fun export(servers: List<SignalServer>): String {
        val arr = JSONArray()
        for (s in servers) {
            val u = normalize(s.url) ?: continue
            arr.put(JSONObject().put("name", s.name).put("url", u))
        }
        return JSONObject().put("movieroom", "servers").put("version", 1).put("servers", arr).toString(2)
    }

    /** Reads servers from an exported file; bad entries are skipped. Throws if the file isn't a server list. */
    fun parse(json: String): List<SignalServer> {
        val root = try { JSONObject(json) } catch (e: Exception) { throw IllegalArgumentException("This is not a MovieRoom servers file.") }
        val arr = root.opt("servers") as? JSONArray ?: throw IllegalArgumentException("This is not a MovieRoom servers file.")
        val result = ArrayList<SignalServer>()
        for (i in 0 until arr.length()) {
            val o = arr.opt(i) as? JSONObject ?: continue
            val u = normalize(o.opt("url") as? String) ?: continue
            if (result.any { same(it.url, u) }) continue
            var name = ((o.opt("name") as? String) ?: "").trim()
            if (name == "") name = hostOf(u)
            if (name.length > 40) name = name.substring(0, 40)
            result.add(SignalServer(name, u))
        }
        return result
    }

    /** Adds imported servers: new addresses are added, known ones get the imported name. Returns the list and how many were new. */
    fun merge(target: List<SignalServer>, imported: List<SignalServer>): Pair<List<SignalServer>, Int> {
        val list = target.toMutableList()
        var added = 0
        for (s in imported) {
            val i = list.indexOfFirst { same(it.url, s.url) }
            if (i >= 0) list[i] = list[i].copy(name = s.name)
            else { list.add(s); added++ }
        }
        return list to added
    }

    /** Keeps the list usable: valid addresses, never empty, and the server in use is in it. Returns (list, chosen). */
    fun ensure(servers: List<SignalServer>, chosen: String?): Pair<List<SignalServer>, String> {
        val list = servers.mapNotNull { s ->
            val u = normalize(s.url) ?: return@mapNotNull null
            SignalServer(s.name.ifBlank { hostOf(u) }, u)
        }.toMutableList()
        if (list.isEmpty()) list.add(DEFAULT)
        val cur = normalize(chosen) ?: list[0].url
        var found = list.firstOrNull { same(it.url, cur) }
        if (found == null) {
            found = SignalServer("My server", cur)
            list.add(found)
        }
        return list to found.url
    }

    fun hostOf(url: String): String = try { URI(url).host ?: url } catch (e: Exception) { url }

}

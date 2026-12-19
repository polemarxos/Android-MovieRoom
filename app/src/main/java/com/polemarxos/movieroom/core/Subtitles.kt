package com.polemarxos.movieroom.core

/** One subtitle line on screen from start to end (ms). Text may hold line breaks; italics marked with <i>. */
data class Cue(val startMs: Long, val endMs: Long, val text: String)

/** Reads the subtitle files the host sends (SRT, WebVTT, ASS/SSA, MicroDVD .sub) into cues. */
object SubtitleParser {

    fun parse(text: String, format: String): List<Cue> {
        val t = text.replace("\r\n", "\n").replace('\r', '\n').removePrefix("\uFEFF")
        val cues = when (format.lowercase(java.util.Locale.ROOT).trimStart('.')) {
            "ass", "ssa" -> parseAss(t)
            "sub" -> parseMicroDvd(t).ifEmpty { parseSrt(t) }
            else -> {
                val looksAss = t.contains("[Events]") && t.contains("Dialogue:")
                if (looksAss) parseAss(t) else parseSrt(t)
            }
        }
        return cues.filter { it.endMs > it.startMs && it.text.isNotBlank() }.sortedBy { it.startMs }
    }

    private val timeRe = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})""")

    private fun timeMs(s: String): Long? {
        val m = timeRe.find(s.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0
        val mi = m.groupValues[2].toLong()
        val se = m.groupValues[3].toLong()
        val frac = m.groupValues[4]
        val ms = when (frac.length) { 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.toLong() }
        return ((h * 60 + mi) * 60 + se) * 1000 + ms
    }

    /** SRT and WebVTT: blocks with "start --> end" then the text. */
    fun parseSrt(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        val lines = t.split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val arrow = line.indexOf("-->")
            if (arrow < 0) { i++; continue }
            val start = timeMs(line.substring(0, arrow))
            val end = timeMs(line.substring(arrow + 3).trim().split(' ')[0])
            i++
            val sb = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                if (lines[i].contains("-->")) break
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(lines[i])
                i++
            }
            if (start != null && end != null) out.add(Cue(start, end, cleanTags(sb.toString())))
        }
        return out
    }

    /** Keeps <i> (shown in italics), drops other HTML-like tags and {\...} overrides. */
    fun cleanTags(s: String): String {
        var r = s.replace(Regex("""\{\\[^}]*\}"""), "")
        r = r.replace(Regex("(?i)<(?!/?i>)[^>]*>"), "")
        r = r.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        return r.trim()
    }

    /** ASS/SSA: "Dialogue: layer,start,end,style,name,ml,mr,mv,effect,text" (Format line decides the columns). */
    fun parseAss(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        var fields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var inEvents = false
        for (raw in t.split('\n')) {
            val line = raw.trim()
            if (line.startsWith("[")) { inEvents = line.equals("[Events]", ignoreCase = true); continue }
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                fields = line.substring(7).split(',').map { it.trim().lowercase(java.util.Locale.ROOT) }
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val parts = line.substring(9).split(',', limit = fields.size)
            if (parts.size < fields.size) continue
            val start = timeMs(parts[fields.indexOf("start").coerceAtLeast(0)]) ?: continue
            val end = timeMs(parts[fields.indexOf("end").coerceAtLeast(0)]) ?: continue
            val ti = fields.indexOf("text").let { if (it < 0) parts.size - 1 else it }
            var text = parts[ti]
            // italics on/off
            text = text.replace("{\\i1}", "<i>").replace("{\\i0}", "</i>")
            text = text.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
            text = cleanTags(text)
            if (text.contains("<i>") && !text.contains("</i>")) text += "</i>"
            out.add(Cue(start, end, text))
        }
        return out
    }

    /** MicroDVD: "{start frame}{end frame}text|line 2" at 23.976 fps (or the fps in "{1}{1}25"). */
    fun parseMicroDvd(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        var fps = 23.976
        val re = Regex("""^\{(\d+)\}\{(\d+)\}(.*)$""")
        for (raw in t.split('\n')) {
            val m = re.find(raw.trim()) ?: continue
            val a = m.groupValues[1].toLong()
            val b = m.groupValues[2].toLong()
            val text = m.groupValues[3]
            if (a == 1L && b == 1L && text.trim().toDoubleOrNull() != null) { fps = text.trim().toDouble(); continue }
            val clean = cleanTags(text.replace(Regex("""\{[^}]*\}"""), "").replace('|', '\n'))
            out.add(Cue((a * 1000 / fps).toLong(), (b * 1000 / fps).toLong(), clean))
        }
        return out
    }

    /** The cues showing at ms (several at once are joined). */
    fun at(cues: List<Cue>, ms: Long): String? {
        if (cues.isEmpty()) return null
        // binary search for the last cue starting at or before ms
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (cues[mid].startMs <= ms) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (idx < 0) return null
        val showing = ArrayList<String>()
        var i = idx
        // look back a little for long cues that overlap
        while (i >= 0 && i > idx - 8) {
            val c = cues[i]
            if (c.startMs <= ms && ms < c.endMs) showing.add(0, c.text)
            i--
        }
        return if (showing.isEmpty()) null else showing.joinToString("\n")
    }
}

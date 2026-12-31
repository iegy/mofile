package net.iegy.mofile.core.media

import net.iegy.mofile.core.naming.FileNames

data class Cue(val start: Long, val end: Long, val text: String)

/** SRT and WebVTT, read leniently: a broken block is skipped and the rest still shows. */
object Subtitles {
    private val time = Regex("(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})")
    private val tag = Regex("<[^>]*>|\\{\\\\[^}]*\\}")

    private fun millis(m: MatchResult): Long {
        val (h, min, s, f) = m.destructured
        return ((h.ifEmpty { "0" }.toLong() * 60 + min.toLong()) * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').toLong()
    }

    fun parse(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i++]
            if ("-->" !in line) continue
            val t = time.findAll(line).map { millis(it) }.take(2).toList()
            val body = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank() && "-->" !in lines[i]) body += lines[i++].replace(tag, "").trim()
            // The next block's number was read as text when no empty line separates the two.
            if (i < lines.size && "-->" in lines[i] && body.lastOrNull()?.toIntOrNull() != null) body.removeAt(body.lastIndex)
            val s = body.joinToString("\n").trim()
            if (t.size == 2 && t[1] > t[0] && s.isNotEmpty()) out += Cue(t[0], t[1], s)
        }
        return out.sortedBy { it.start }
    }

    fun at(cues: List<Cue>, ms: Long): String? =
        cues.filter { ms >= it.start && ms < it.end }.joinToString("\n") { it.text }.ifEmpty { null }

    /** The subtitle file that belongs to [video]: the same name, else the same name with a language (film.ar.srt), Arabic first. */
    fun fileFor(video: String, names: Collection<String>): String? {
        val base = FileNames.split(video).first.lowercase()
        val subs = names.filter { FileNames.extension(it) in setOf("srt", "vtt") }
        fun stem(n: String) = FileNames.split(n).first.lowercase()
        return subs.firstOrNull { stem(it) == base }
            ?: subs.filter { stem(it).startsWith("$base.") }.minByOrNull { if (stem(it).endsWith(".ar") || stem(it).endsWith(".ara")) 0 else 1 }
    }
}

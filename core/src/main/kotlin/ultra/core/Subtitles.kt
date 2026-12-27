package ultra.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

data class Cue(val start: Long, val end: Long, val text: String)

/** Reads the subtitle files people download: SRT, WebVTT and the text of ASS/SSA. */
object Subtitles {
    private val times = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})""")
    private val tags = Regex("""<[^>]*>|\{\\[^}]*\}""")

    fun parse(text: String): List<Cue> {
        val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val cues = if (lines.any { it.startsWith("Dialogue:") }) ass(lines) else blocks(lines)
        return cues.filter { it.end > it.start && it.text.isNotBlank() }.sortedBy { it.start }
    }

    private fun blocks(lines: List<String>): List<Cue> {
        val out = ArrayList<Cue>()
        var i = 0
        while (i < lines.size) {
            val m = times.find(lines[i++]) ?: continue
            val body = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank() && times.find(lines[i]) == null) body += lines[i++]
            // Some files leave out the empty line, so the next number ends up here.
            if (i < lines.size && lines[i].isNotBlank() && body.lastOrNull()?.trim()?.toIntOrNull() != null) body.removeAt(body.lastIndex)
            val g = m.groupValues
            out += Cue(ms(g[1], g[2], g[3], g[4]), ms(g[5], g[6], g[7], g[8]), clean(body.joinToString("\n")))
        }
        return out
    }

    private fun ass(lines: List<String>) = lines.filter { it.startsWith("Dialogue:") }.mapNotNull { l ->
        val f = l.removePrefix("Dialogue:").split(',', limit = 10)
        if (f.size < 10) null else Cue(assTime(f[1]) ?: return@mapNotNull null, assTime(f[2]) ?: return@mapNotNull null, clean(f[9].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")))
    }

    private fun assTime(s: String): Long? = Regex("""(\d+):(\d+):(\d+)[.:](\d+)""").find(s)?.groupValues?.let { ms(it[1], it[2], it[3], it[4]) }

    private fun ms(h: String, m: String, s: String, f: String) =
        ((h.toLongOrNull() ?: 0) * 3600 + m.toLong() * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').take(3).toLong()

    private fun clean(s: String) = s.replace(tags, "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").trim()

    /** Older files don't say how they are encoded. Arabic ones are mostly made of bytes above 127, western ones only have a few. */
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE)
        try { return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() } catch (e: CharacterCodingException) { /* not UTF-8 */ }
        val high = bytes.count { it < 0 }
        val latin = bytes.count { it.toInt().toChar().isLetter() && it > 0 }
        return String(bytes, Charset.forName(if (high > latin) "windows-1256" else "windows-1252"))
    }
}

fun List<Cue>.textAt(time: Long): String = filter { time >= it.start && time < it.end }.joinToString("\n") { it.text }

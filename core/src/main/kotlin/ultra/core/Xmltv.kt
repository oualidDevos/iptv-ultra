package ultra.core

import java.io.InputStream
import java.io.PushbackInputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader

/** Streams an XMLTV guide, keeping only wanted channels and a window of time, so big guides fit in memory. */
object Xmltv {
    fun parse(input: InputStream, wanted: Set<String>, from: Long, to: Long): Guide {
        val names = HashMap<String, MutableSet<String>>()
        val out = HashMap<String, MutableList<Programme>>()

        val handler = object : DefaultHandler() {
            val text = StringBuilder()
            var channel = ""
            var start = 0L
            var end = 0L
            var title = ""
            var about = ""
            var keep = false

            // Never fetch external DTDs named in the file.
            override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                text.setLength(0)
                when (q) {
                    "channel" -> channel = a.getValue("id").orEmpty()
                    "programme" -> {
                        channel = a.getValue("channel").orEmpty()
                        start = time(a.getValue("start")) ?: 0
                        end = time(a.getValue("stop")) ?: 0
                        title = ""; about = ""
                        val keys = names[channel]
                        keep = start in 1 until to && (end == 0L || end > from) &&
                            (epgKey(channel) in wanted || keys != null)
                    }
                }
            }

            override fun characters(ch: CharArray, s: Int, n: Int) { text.append(ch, s, n) }

            override fun endElement(uri: String?, local: String?, q: String) {
                when (q) {
                    "display-name" -> epgKey(text.toString()).let {
                        if (it in wanted) names.getOrPut(channel) { HashSet() } += it
                    }
                    "title" -> if (keep && title.isEmpty()) title = text.toString().trim()
                    "desc" -> if (keep && about.isEmpty()) about = text.toString().trim().take(600)
                    "programme" -> if (keep) {
                        val p = Programme(start, end, title.ifBlank { "No title" }, about)
                        val keys = LinkedHashSet(names[channel].orEmpty())
                        epgKey(channel).let { if (it in wanted) keys += it }
                        keys.forEach { out.getOrPut(it) { ArrayList() } += p }
                    }
                }
            }
        }
        val factory = SAXParserFactory.newInstance()
        factory.newSAXParser().parse(unzip(input), handler)
        return out.mapValues { (_, list) -> tidy(list) }
    }

    /** Sorts, fills in missing end times and removes duplicates and overlaps. */
    internal fun tidy(list: List<Programme>): List<Programme> {
        val sorted = list.sortedBy { it.start }.distinctBy { it.start }
        return sorted.mapIndexed { i, p ->
            val next = sorted.getOrNull(i + 1)?.start
            val end = when {
                p.end <= p.start -> next ?: (p.start + 3_600_000)
                next != null && p.end > next -> next
                else -> p.end
            }
            if (end == p.end) p else p.copy(end = end)
        }
    }

    /** Guides are often gzipped whatever their file name says, so look at the first bytes. */
    fun unzip(input: InputStream): InputStream {
        val s = PushbackInputStream(input.buffered(), 2)
        val a = s.read()
        val b = s.read()
        if (b >= 0) s.unread(b)
        if (a >= 0) s.unread(a)
        return if (a == 0x1f && b == 0x8b) GZIPInputStream(s, 1 shl 16) else s
    }

    /** "20261227203000 +0100" to epoch milliseconds. A missing offset means UTC. */
    fun time(s: String?): Long? {
        if (s == null) return null
        val d = s.trim().takeWhile { it.isDigit() }
        if (d.length < 8) return null
        fun n(a: Int, b: Int, default: Int = 0) = if (d.length >= b) d.substring(a, b).toInt() else default
        return runCatching {
            val zone = s.trim().drop(d.length).trim()
            val offset = Regex("""([+-])(\d{2}):?(\d{2})""").find(zone)?.destructured?.let { (sign, h, m) ->
                (h.toInt() * 60 + m.toInt()) * if (sign == "-") -1 else 1
            } ?: 0
            LocalDateTime.of(n(0, 4), n(4, 6, 1), n(6, 8, 1), n(8, 10), n(10, 12), n(12, 14))
                .toEpochSecond(ZoneOffset.UTC) * 1000 - offset * 60_000L
        }.getOrNull()
    }
}

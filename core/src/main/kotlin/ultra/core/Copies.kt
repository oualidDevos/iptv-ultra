package ultra.core

import java.text.Normalizer

/** A channel's name taken apart: what it is, and how good its picture is said to be. */
data class ChannelName(val base: String, val quality: Int) {
    companion object {
        const val UHD = 4
        const val FHD = 3
        const val HD = 2
        const val UNKNOWN = 1
        const val SD = 0

        private val grades = mapOf(
            "4k" to UHD, "8k" to UHD, "uhd" to UHD, "2160p" to UHD, "fhd" to FHD, "1080p" to FHD, "1080" to FHD, "1080i" to FHD,
            "hd" to HD, "hd+" to HD, "720p" to HD, "720" to HD, "sd" to SD, "576p" to SD, "480p" to SD, "360p" to SD, "lq" to SD,
        )
        /** Says how a channel is sent, not which one it is. */
        private val manner = setOf("hevc", "h265", "x265", "h264", "x264", "avc", "hq", "raw", "hdr", "vip", "backup", "bkp", "50fps", "60fps", "25fps", "30fps")
        private val codec = Regex("\\b([hx])[. ](26[45])\\b")
        private val rate = Regex("\\b(\\d\\d) ?fps\\b")
        private val junk = Regex("[^\\p{L}\\p{N}+]+")
        /** "TF1HD" */
        private val stuck = Regex("(.*\\d)(uhd|fhd|hd|sd)")

        fun of(name: String): ChannelName {
            val clean = plain(Normalizer.normalize(name, Normalizer.Form.NFKC)).lowercase().replace(codec, "$1$2").replace(rate, "$1fps").replace(junk, " ")
            val words = clean.split(' ').filter { it.isNotBlank() }.flatMap { w -> if (w in grades) listOf(w) else stuck.matchEntire(w)?.destructured?.let { (a, b) -> listOf(a, b) } ?: listOf(w) }
            var quality = -1
            val kept = words.filterIndexed { i, w ->
                val grade = grades[w]
                // "Sky UHD 1" is a channel of its own, and not another copy of "Sky 1".
                if (grade == UHD && words.getOrNull(i + 1)?.all(Char::isDigit) == true && words[i + 1] !in grades) return@filterIndexed true
                if (grade != null) quality = maxOf(quality, grade)
                grade == null && w !in manner
            }
            return ChannelName(kept.joinToString(" "), if (quality < 0) UNKNOWN else quality)
        }
    }
}

/**
 * Finds the other copies of a channel in a list, such as TF1 HD for TF1 FHD.
 * It is strict: a wrong channel would be worse than none.
 */
class Copies(live: List<Item>, check: () -> Unit = {}) {
    private class Entry(val item: Item, val name: ChannelName)
    private val byName = HashMap<String, MutableList<Entry>>().apply {
        live.forEachIndexed { i, it ->
            if (i % 256 == 0) check()
            val n = ChannelName.of(it.name)
            if (n.base.any(Char::isLetterOrDigit)) getOrPut(n.base) { ArrayList(1) } += Entry(it, n)
        }
    }

    /** The copies of [item], those closest to its quality first, and rather a lighter one than a heavier one. */
    fun of(item: Item): List<Item> {
        val n = ChannelName.of(item.name)
        return byName[n.base].orEmpty().filter { it.item.id != item.id && it.item.url != item.url && same(item, n, it) }
            .sortedBy { (n.quality - it.name.quality).let { d -> if (d >= 0) d else 10 - d } }.map { it.item }.distinctBy { it.url }
    }

    private fun same(a: Item, n: ChannelName, e: Entry): Boolean {
        val b = e.item
        val (x, y) = guideName(a.epgId) to guideName(b.epgId)
        if (x.isNotEmpty() && y.isNotEmpty()) return x == y
        // A channel that is only in 4K often shows something else than its namesake.
        if ((n.quality == ChannelName.UHD) != (e.name.quality == ChannelName.UHD)) return false
        // Without the guide to go by, the name or the category has to say that both are from the same country.
        if (country(a.name, marked) != null) return true
        val (g, h) = ChannelName.of(a.group).base to ChannelName.of(b.group).base
        return g == h || listOf(a, b).map { country(it.group, marked) ?: country(it.group, first) }.let { (i, j) -> i != null && i == j }
    }

    companion object {
        private val quality = Regex("(?<=.)(fhd|uhd|hd|sd|4k|hevc)$")
        private val marked = Regex("^\\W*([A-Z]{2,3})\\s*[:|\\-\\u2013\\]\\u2503/]")
        private val first = Regex("^\\W*([A-Z]{2,3})\\s")

        /** "TF1HD.fr" and "TF1.fr" are the same channel, "TF1.fr" and "TF1.be" are not. */
        private fun guideName(id: String): String {
            val t = id.trim().lowercase()
            if (t.isEmpty()) return ""
            val end = t.substringAfterLast('.', "")
            val name = epgKey(if (end.length in 2..3) t.dropLast(end.length + 1) else t)
            return name.replace(quality, "") + "." + if (end.length in 2..3) end else ""
        }

        private val notCountries = setOf("TV", "HD", "FHD", "UHD", "SD", "VIP", "THE", "ALL")
        /** The country a name begins with, as in "FR: TF1" or "FR | Sport". */
        private fun country(s: String, how: Regex) = how.find(s)?.groupValues?.get(1)?.takeIf { it !in notCountries }
    }
}

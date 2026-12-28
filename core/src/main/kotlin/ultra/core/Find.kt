package ultra.core

import java.text.Normalizer

private val marks = Regex("\\p{Mn}+")
internal fun plain(s: String) = if (s.all { it.code < 128 }) s else marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")

private fun words(query: String) = plain(query).lowercase().split(' ').filter { it.isNotBlank() }

/** Says whether a name has every word of [query], in any order. Capitals and accents don't matter. */
fun finder(query: String): (String) -> Boolean {
    val words = words(query)
    return { name -> val n = plain(name).lowercase(); words.all { n.contains(it) } }
}

/**
 * A long list whose names are made ready once, so that each search only has to compare them.
 * [check] is called now and then, and may throw to give up a search that is no longer wanted.
 */
class Names<T>(val all: List<T>, check: () -> Unit = {}, name: (T) -> String) {
    private val names = Array(all.size) { i -> if (i % 512 == 0) check(); plain(name(all[i])).lowercase() }

    fun find(query: String, most: Int = Int.MAX_VALUE, check: () -> Unit = {}): List<T> {
        val words = words(query)
        val out = ArrayList<T>()
        for (i in names.indices) {
            if (i % 4096 == 0) check()
            if (words.all { names[i].contains(it) }) { out += all[i]; if (out.size == most) break }
        }
        return out
    }

    /** What matches by name, then what is in a category that matches. */
    fun found(query: String, check: () -> Unit = {}, group: (T) -> String): List<T> {
        val words = words(query)
        val hit = finder(query)
        val groups = HashMap<String, Boolean>()
        val named = ArrayList<T>()
        val rest = ArrayList<T>()
        for (i in names.indices) {
            if (i % 4096 == 0) check()
            if (words.all { names[i].contains(it) }) named += all[i]
            else if (group(all[i]).let { g -> groups.getOrPut(g) { hit(g) } }) rest += all[i]
        }
        return named + rest
    }
}

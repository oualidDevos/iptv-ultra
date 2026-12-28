package ultra.core

import java.text.Normalizer

private val marks = Regex("\\p{Mn}+")
internal fun plain(s: String) = if (s.all { it.code < 128 }) s else marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")

/** Says whether a name has every word of [query], in any order. Capitals and accents don't matter. */
fun finder(query: String): (String) -> Boolean {
    val words = plain(query).split(' ').filter { it.isNotBlank() }
    return { name -> val n = plain(name); words.all { n.contains(it, true) } }
}

/** What matches by name, then what is in a category that matches. All of the list while nothing is typed. */
fun <T> List<T>.found(query: String, group: (T) -> String = { "" }, name: (T) -> String): List<T> {
    if (query.isBlank()) return this
    val hit = finder(query)
    val groups = HashMap<String, Boolean>()
    val (named, rest) = partition { hit(name(it)) }
    return named + rest.filter { t -> groups.getOrPut(group(t)) { hit(group(t)) } }
}

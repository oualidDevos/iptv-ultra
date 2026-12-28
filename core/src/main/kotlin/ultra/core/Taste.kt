package ultra.core

import kotlin.math.ln

/** What suggestions look at, the same for a film and a series. */
data class Title(val id: String, val name: String, val group: String, val genre: String, val rating: Float)

fun Item.title() = Title(id, name, group, genre, rating)
fun Series.title() = Title(id, name, group, genre, rating)

/** Suggestions, as ids. Each entry of [because] has the title that led to it first. */
data class Picks(val forYou: List<String> = emptyList(), val because: List<Pair<String, List<String>>> = emptyList())

/**
 * Suggests titles that are like others, by category, genre and words of the name, on this device only.
 * A category or genre says more the fewer titles it has. Playlists often lack genres, so each part works without the others.
 */
class Taste(all: List<Title>) {
    private class Entry(val title: Title, val genres: List<String>, val region: String)

    private val genreParts = HashMap<String, List<String>>()
    private val regions = HashMap<String, String>()
    private val entries = all.map { t ->
        Entry(t, genreParts.getOrPut(t.genre) { split(t.genre) }, regions.getOrPut(t.group) { region(t.group) }.ifEmpty { region(t.name) })
    }
    private val byId = entries.associateBy { it.title.id }
    private val groupSizes = entries.groupingBy { it.title.group }.eachCount()
    private val genreSizes = HashMap<String, Int>().also { m -> entries.forEach { e -> e.genres.forEach { g -> m.merge(g, 1, Int::plus) } } }
    private fun worth(size: Int) = ln(entries.size.toDouble() / size) / ln(entries.size + 1.0)

    /** One title that others are compared with. */
    private inner class Seed(val entry: Entry, val weight: Double) {
        val name = clean(entry.title.name)
        val group = entry.title.group.takeIf { it.isNotBlank() }
        val groupWorth = group?.let { worth(groupSizes.getValue(it)) } ?: 0.0
        val genreWorth = entry.genres.associateWith { worth(genreSizes[it] ?: 1) }
        val genreTotal = genreWorth.values.sum()
        /** Words that only a few names have, such as the name of a film with sequels. */
        val words = name.split(' ').filter { it.length >= 4 }.take(5).filter { w -> entries.count { it.title.name.contains(w, true) } <= maxOf(3, minOf(30, entries.size / 100)) }

        fun likeness(e: Entry): Double {
            var s = if (e.title.group == group) groupWorth else 0.0
            if (genreTotal > 0) s += 1.3 * e.genres.sumOf { genreWorth[it] ?: 0.0 } / genreTotal
            if (words.any { e.title.name.contains(it, true) }) s += 1.2
            return s
        }
    }

    private fun quality(t: Title) = if (t.rating in 1f..9.5f) t.rating / 10.0 else 0.5

    /** The best matches for [seeds], without other copies of one title. */
    private fun best(seeds: List<Seed>, skip: Set<String>, skipNames: Set<String>, count: Int, spread: Boolean, day: Long): List<String> {
        val total = seeds.sumOf { it.weight }
        if (total <= 0) return emptyList()
        // Someone who only watches French titles is not shown Turkish ones.
        val spoken = seeds.map { it.entry.region }.toSet()
        val ranked = entries.mapNotNull { e ->
            if (e.title.id in skip || e.region.isNotEmpty() && "" !in spoken && e.region !in spoken) return@mapNotNull null
            val like = seeds.sumOf { it.weight * it.likeness(e) } / total
            // The small part that changes daily keeps the row from being the same every evening.
            if (like < 0.03) null else e to like + 0.4 * like.coerceAtMost(1.0) * quality(e.title) + 0.1 * like.coerceAtMost(1.0) * ((e.title.id.hashCode() * 31L + day * 7919).mod(1000L) / 1000.0)
        }.sortedByDescending { it.second }
        val names = HashSet(skipNames)
        val perGroup = HashMap<String, Int>()
        val out = ArrayList<String>()
        val later = ArrayList<String>()
        for ((e, _) in ranked) {
            if (out.size == count) break
            if (!names.add(clean(e.title.name))) continue
            if (spread && perGroup.merge(e.title.group, 1, Int::plus)!! > maxOf(4, count / 3)) later += e.title.id else out += e.title.id
            if (later.size > count * 20) break
        }
        return (out + later).take(count)
    }

    /** [watched] has the newest first. What is in it, or in [skip], is not suggested. */
    fun picks(watched: List<String>, liked: Collection<String>, skip: Set<String>, day: Long): Picks {
        val seeds = watched.mapNotNull(byId::get).take(12).mapIndexed { i, e -> Seed(e, Math.pow(0.85, i.toDouble())) }
        val loved = liked.filter { it !in watched }.mapNotNull(byId::get).takeLast(5).map { Seed(it, 0.4) }
        if (seeds.isEmpty() && loved.isEmpty()) return Picks()
        val out = HashSet(skip).apply { addAll(watched); addAll(liked) }
        val names = out.mapNotNull { byId[it]?.title?.name?.let(::clean) }.toSet()
        val because = ArrayList<Pair<String, List<String>>>()
        for (s in seeds.take(6)) {
            if (because.size == 2) break
            val l = best(listOf(s), out, names, 15, false, day)
            if (l.size >= FEW) { because += s.entry.title.id to l; out += l }
        }
        return Picks(best(seeds + loved, out, names, 20, true, day).takeIf { it.size >= FEW }.orEmpty(), because)
    }

    /** Titles like one title. [genre] is what its page says, for playlists that don't list genres. */
    fun like(id: String, genre: String = ""): List<String> {
        val e = byId[id] ?: return emptyList()
        val seed = Seed(if (e.genres.isEmpty() && genre.isNotBlank()) Entry(e.title, split(genre), e.region) else e, 1.0)
        return best(listOf(seed), setOf(id), setOf(clean(e.title.name)), 15, false, 0)
    }

    /** The titles that have one of these [names], in that order, in the language of title [near] where names tell it. */
    fun named(names: List<String>, near: String): List<String> {
        val region = byId[near]?.region.orEmpty()
        val keys = names.map(::nameKey).filter { it.isNotEmpty() }.withIndex().associate { it.value to it.index }
        // Taking a name apart is slow, so first a quick look at one word of each.
        val words = names.map { n -> n.split(' ').maxBy { it.length } }.filter { it.isNotEmpty() }.distinct()
        return entries.filter { e -> (region.isEmpty() || e.region.isEmpty() || e.region == region) && words.any { e.title.name.contains(it, true) } }
            .mapNotNull { e -> keys[nameKey(clean(e.title.name))]?.let { it to e } }
            .sortedBy { it.first }.distinctBy { it.first }.map { it.second.title.id }.filter { it != near }
    }

    companion object {
        /** The newest titles, without other copies of one title. */
        fun <T> newest(all: List<T>, added: (T) -> Long, name: (T) -> String, count: Int = 20): List<T> =
            all.filter { added(it) > 0 }.sortedByDescending(added).asSequence().take(count * 5).distinctBy { clean(name(it)) }.take(count).toList()

        private const val FEW = 3
        private val between = Regex("[,/|&;]")
        private val prefix = Regex("""^\W*([A-Za-z]{2,3})\s*[|:\-•\]]""")
        private fun split(genre: String) = genre.split(between).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        /** The country or language that providers put in front, such as "FR" in "FR | Action". */
        private fun region(s: String) = prefix.find(s)?.groupValues?.get(1)?.uppercase().orEmpty()
        private fun clean(name: String) = OpenSubtitles.wanted(name).title.lowercase()
        /** The name without what providers add to it. */
        fun plainName(name: String) = OpenSubtitles.wanted(name).title
    }
}

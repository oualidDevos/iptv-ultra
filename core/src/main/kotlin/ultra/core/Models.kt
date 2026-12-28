package ultra.core

import kotlinx.serialization.Serializable

@Serializable
enum class Kind { LIVE, MOVIE, EPISODE }

/** Anything that can be played. [id] stays the same when the playlist is refreshed, so favorites survive. */
@Serializable
data class Item(
    val id: String,
    val name: String,
    val url: String,
    val kind: Kind = Kind.LIVE,
    val group: String = "",
    val logo: String = "",
    val number: Int = 0,
    val epgId: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** Alternative address to try when [url] fails. */
    val fallbackUrl: String = "",
    /** For an episode, the series it belongs to. */
    val seriesId: String = "",
    /** When the provider added it, in seconds. */
    val added: Long = 0,
    val rating: Float = 0f,
    /** Such as "Action, Drama". Many providers leave it out of their lists. */
    val genre: String = "",
    /** For a channel, how many past days can be replayed. */
    val archiveDays: Int = 0,
)

@Serializable
enum class Sort { PROVIDER, NAME, NEWEST, RATING }

/** A past programme that can be replayed. */
data class Past(val programme: Programme, val item: Item)

@Serializable
data class Episode(val season: Int, val number: Int, val item: Item, val about: String = "", val length: String = "")

/** What a provider tells about a film or series. Any part may be empty. */
data class Details(
    val about: String = "", val genre: String = "", val cast: String = "", val director: String = "",
    val released: String = "", val rating: String = "", val length: String = "", val backdrop: String = "", val poster: String = "",
    /** On YouTube. */
    val trailer: String = "",
    /** The number of the title at TMDB. */
    val tmdb: Int = 0,
    val people: List<Person> = emptyList(), val alike: List<String> = emptyList(),
)

@Serializable
data class Series(
    val id: String,
    val name: String,
    val group: String = "",
    val poster: String = "",
    val plot: String = "",
    /** Empty for Xtream series until their details are fetched. */
    val episodes: List<Episode> = emptyList(),
    val remoteId: String = "",
    val added: Long = 0,
    val rating: Float = 0f,
    val genre: String = "",
)

@Serializable
data class Library(
    val live: List<Item> = emptyList(),
    val movies: List<Item> = emptyList(),
    val series: List<Series> = emptyList(),
    val epgUrls: List<String> = emptyList(),
    val updatedAt: Long = 0,
    /** Why films or series are missing, in words for the person. Empty when all went well. */
    val moviesProblem: String = "",
    val seriesProblem: String = "",
    /** Raised when loading improves, so that copies saved by older versions are fetched again. */
    val format: Int = 0,
) {
    val isComplete get() = format == FORMAT && moviesProblem.isEmpty() && seriesProblem.isEmpty()
    val isEmpty get() = live.isEmpty() && movies.isEmpty() && series.isEmpty()

    companion object { const val FORMAT = 3 }
}

@Serializable
data class Programme(val start: Long, val end: Long, val title: String, val about: String = "")

/** Programmes per normalised channel key, each list sorted by start. */
typealias Guide = Map<String, List<Programme>>

@Serializable
enum class SourceType { M3U_URL, M3U_FILE, XTREAM, TEST }

@Serializable
data class Source(
    val id: String,
    val name: String,
    val type: SourceType,
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val epgUrl: String = "",
)

private val junk = Regex("[^\\p{L}\\p{N}]+")

/** "BBC One.uk" and "bbcone.UK" give the same key. */
fun epgKey(s: String): String = s.lowercase().replace(junk, "")

fun Guide.forItem(item: Item): List<Programme> =
    (if (item.epgId.isNotBlank()) this[epgKey(item.epgId)] else null)
        ?: this[epgKey(item.name)] ?: emptyList()

fun List<Programme>.at(time: Long): Programme? {
    val i = binarySearch { if (it.end <= time) -1 else if (it.start > time) 1 else 0 }
    return getOrNull(i)
}

fun List<Programme>.after(time: Long): Programme? = firstOrNull { it.start > time }

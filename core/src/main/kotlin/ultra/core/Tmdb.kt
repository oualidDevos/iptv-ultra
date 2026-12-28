package ultra.core

import java.net.URLEncoder
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class Person(val name: String, val role: String = "", val photo: String = "")

/** What TMDB knows about a film or series. [id] is 0 when it doesn't know it. */
@Serializable
data class Extra(
    val id: Int = 0, val about: String = "", val genre: String = "", val people: List<Person> = emptyList(), val director: String = "",
    val released: String = "", val rating: String = "", val length: String = "", val poster: String = "", val backdrop: String = "",
    /** On YouTube. */
    val trailer: String = "",
    /** Names of titles that people who liked this one also like, in the language asked for and their own. */
    val alike: List<String> = emptyList(),
    /** When it was fetched. */
    val at: Long = 0,
)

/** What TMDB says goes first, since it is in the person's language; the provider fills the gaps. */
operator fun Details.plus(e: Extra) = if (e.id == 0) this else Details(
    e.about.ifBlank { about }, e.genre.ifBlank { genre }, e.people.joinToString(", ") { it.name }.ifBlank { cast }, e.director.ifBlank { director },
    e.released.ifBlank { released }, e.rating.ifBlank { rating }, length.ifBlank { e.length }, e.backdrop.ifBlank { backdrop },
    poster.ifBlank { e.poster }, trailer.ifBlank { e.trailer }, tmdb, e.people, e.alike,
)

/** Looks titles up on themoviedb.org with the person's own key: either the short one, or the long "read access token". */
class Tmdb(private val key: String, private val language: String, private val ask: Ask) {
    /** Fails when the key is wrong. */
    fun check() { get("configuration") }

    /** [name] is the provider's, with whatever it put around the title. [known] is the number at TMDB, when the provider gives it. */
    fun find(name: String, series: Boolean, known: Int = 0): Extra {
        val id = known.takeIf { it > 0 } ?: search(name, series) ?: return Extra()
        return details(id, series)
    }

    private fun search(name: String, series: Boolean): Int? {
        val w = OpenSubtitles.wanted(name)
        val title = w.title.replace(season, "").ifBlank { w.title }
        val year = w.year.toIntOrNull()
        val results = LinkedHashMap<Int, JsonObject>()
        for (y in listOf(year, null).distinct()) {
            val more = if (y == null) emptyMap() else mapOf((if (series) "first_air_date_year" else "year") to "$y")
            get("search/${kind(series)}", mapOf("query" to title, "include_adult" to "false") + more).list("results").forEach { o -> o.number("id")?.let { results.putIfAbsent(it, o) } }
            pick(results.values.toList(), title, year)?.let { return it.number("id") }
        }
        return null
    }

    /** Wrong information is worse than none, so the name or the year has to agree. */
    private fun pick(all: List<JsonObject>, title: String, year: Int?): JsonObject? {
        val t = nameKey(title)
        fun JsonObject.same() = names().any { nameKey(it) == t }
        fun JsonObject.near() = names().any { n -> nameKey(n).let { minOf(it.length, t.length) >= 5 && (t in it || it in t) } }
        if (year == null) return all.firstOrNull { it.same() } ?: all.firstOrNull()?.takeIf { it.near() }
        fun JsonObject.then() = released().take(4).toIntOrNull()?.let { abs(it - year) <= 1 } == true
        // The search also knows titles in other languages, which the answer doesn't show.
        return all.firstOrNull { it.same() && it.then() } ?: all.firstOrNull { it.then() } ?: all.firstOrNull { it.same() }
    }

    private fun details(id: Int, series: Boolean): Extra {
        val path = "${kind(series)}/$id"
        val o = get(path, mapOf("append_to_response" to "credits,videos,recommendations", "include_video_language" to setOf(language, "en").joinToString(",")))
        val crew = (o["credits"] as? JsonObject)?.list("crew").orEmpty()
        val videos = (o["videos"] as? JsonObject)?.list("results").orEmpty().filter { it.text("site") == "YouTube" }
        val about = o.text("overview").ifBlank { if (language == "en") "" else runCatching { get(path, to = "en").text("overview") }.getOrDefault("") }
        return Extra(
            id, about, o.list("genres").map { it.text("name") }.filter { it.isNotBlank() }.joinToString(", "),
            (o["credits"] as? JsonObject)?.list("cast").orEmpty().take(12).map { Person(it.text("name"), it.text("character"), image(it.text("profile_path"), "w185")) }.filter { it.name.isNotBlank() },
            (if (series) o.list("created_by") else crew.filter { it.text("job") == "Director" }).joinToString(", ") { it.text("name") },
            o.released(), o.text("vote_average").toDoubleOrNull()?.takeIf { it > 0 }?.let { "%.1f".format(java.util.Locale.ROOT, it) }.orEmpty(),
            span(o.number("runtime") ?: 0), image(o.text("poster_path"), "w500"), image(o.text("backdrop_path"), "w1280"),
            videos.filter { it.text("type") == "Trailer" }.ifEmpty { videos.filter { it.text("type") == "Teaser" } }.minByOrNull { if (it.text("iso_639_1") == language) 0 else 1 }?.text("key").orEmpty(),
            (o["recommendations"] as? JsonObject)?.list("results").orEmpty().take(20).flatMap { it.names() }.distinct(),
        )
    }

    private fun kind(series: Boolean) = if (series) "tv" else "movie"
    private fun image(path: String, size: String) = if (path.startsWith("/")) "https://image.tmdb.org/t/p/$size$path" else ""
    private fun JsonObject.names() = listOf("title", "name", "original_title", "original_name").map { text(it) }.filter { it.isNotBlank() }.distinct()
    private fun JsonObject.released() = text("release_date").ifBlank { text("first_air_date") }

    private fun get(path: String, query: Map<String, String> = emptyMap(), to: String = language): JsonObject {
        val token = key.length > 40
        val all = query + mapOf("language" to when (to) { "fr" -> "fr-FR"; "ar" -> "ar-SA"; else -> "en-US" }) + if (token) emptyMap() else mapOf("api_key" to key)
        val a = ask.send("GET", "https://api.themoviedb.org/3/$path?" + all.entries.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") },
            mapOf("Accept" to "application/json") + if (token) mapOf("Authorization" to "Bearer $key") else emptyMap(), null)
        when (a.code) {
            in 200..299 -> Unit
            401, 403 -> throw LoginException("TMDB did not accept the key.")
            else -> throw LoginException("TMDB has a problem right now (%s).", "${a.code}")
        }
        return Json.parseToJsonElement(a.body) as JsonObject
    }

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(k: String) = text(k).toIntOrNull()
    private fun JsonObject.list(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private companion object { val season = Regex("""(?i)\s+(?:s\d{1,2}|(?:season|saison|الموسم)\s*\d*).*$""") }
}

/** The same for "L'Été" and "l ete". */
internal fun nameKey(s: String) = epgKey(plain(s))

/** Minutes as "1 h 45 min". */
internal fun span(minutes: Int) = when { minutes <= 0 -> ""; minutes < 60 -> "$minutes min"; else -> "${minutes / 60} h ${minutes % 60} min" }

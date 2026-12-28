package ultra.core

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeToSequence

/** [detail] takes the place of %s in [template]; they are apart so that the text can be translated. */
class LoginException(val template: String, val detail: String = "") : Exception(template.format(detail))

/** Opens an address and hands over its body, which is closed afterwards. */
interface Fetch { fun <T> open(url: String, use: (InputStream) -> T): T }

data class Account(val status: String, val expires: Long?, val maxConnections: String)

/**
 * Reads an Xtream Codes account. Servers disagree on types (numbers as strings, objects as arrays),
 * so every field is read leniently. Lists are read as a stream, since some hold
 * more than 100,000 films and would not fit in a phone's memory as a whole.
 */
class Xtream(server: String, private val user: String, private val pass: String, private val fetch: Fetch) {
    val base = normalise(server)
    private val auth = "username=${enc(user)}&password=${enc(pass)}"
    private val path = "${enc(user)}/${enc(pass)}"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    val epgUrl get() = "$base/xmltv.php?$auth"

    fun account(): Account {
        val root = runCatching { json.parseToJsonElement(text("$base/player_api.php?$auth")) }
            .getOrElse { if (it is IOException) throw it else throw LoginException("This server did not answer like an Xtream server.") }
        val info = (root as? JsonObject)?.get("user_info") as? JsonObject
            ?: throw LoginException("This server did not answer like an Xtream server.")
        if (info.str("auth") == "0") throw LoginException("The username or password is wrong.")
        val status = info.str("status").ifBlank { "Active" }
        if (!status.equals("Active", true) && !status.equals("Trial", true)) throw LoginException("The provider says this account is %s.", status.lowercase())
        return Account(status, info.str("exp_date").toLongOrNull()?.times(1000), info.str("max_connections"))
    }

    fun channels(): List<Item> {
        val groups = categories("get_live_categories")
        var n = 0
        return items("get_live_streams", groups.keys) { o ->
            n++
            val id = o.str("stream_id").ifBlank { return@items null }
            Item(
                "xl|$id", o.str("name"), "$base/live/$path/$id.m3u8", Kind.LIVE, groups[o.str("category_id")].orEmpty(),
                o.str("stream_icon"), o.str("num").toIntOrNull() ?: n, o.str("epg_channel_id"),
                fallbackUrl = "$base/live/$path/$id.ts",
                archiveDays = if (o.str("tv_archive") == "1") o.str("tv_archive_duration").toIntOrNull() ?: 1 else 0,
            )
        }.distinctBy { it.id }
    }

    fun movies(): List<Item> {
        val groups = categories("get_vod_categories")
        return items("get_vod_streams", groups.keys) { o ->
            val id = o.str("stream_id").ifBlank { return@items null }
            Item(
                "xm|$id", o.str("name"), "$base/movie/$path/$id.${o.str("container_extension").ifBlank { "mp4" }}",
                Kind.MOVIE, groups[o.str("category_id")].orEmpty(), o.str("stream_icon"),
                added = o.str("added").toLongOrNull() ?: 0, rating = o.str("rating").toFloatOrNull() ?: 0f, genre = o.str("genre").take(80),
            )
        }.distinctBy { it.id }
    }

    fun series(): List<Series> {
        val groups = categories("get_series_categories")
        return items("get_series", groups.keys) { o ->
            val id = o.str("series_id").ifBlank { return@items null }
            Series("xs|$id", o.str("name"), groups[o.str("category_id")].orEmpty(), o.str("cover"), o.str("plot").take(400), remoteId = id,
                added = o.str("last_modified").toLongOrNull() ?: 0, rating = o.str("rating").toFloatOrNull() ?: 0f, genre = o.str("genre").take(80))
        }.distinctBy { it.id }
    }

    /** Past programmes of a channel, the newest first. Times in the address are the server's own local times. */
    fun archive(channel: Item, now: Long): List<Past> {
        val id = channel.id.substringAfter('|')
        val root = json.parseToJsonElement(text("$base/player_api.php?$auth&action=get_simple_data_table&stream_id=${enc(id)}")) as? JsonObject
        val oldest = now - channel.archiveDays * 86_400_000L
        return (root?.get("epg_listings") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val start = o.str("start_timestamp").toLongOrNull()?.times(1000) ?: return@mapNotNull null
            val end = o.str("stop_timestamp").toLongOrNull()?.times(1000) ?: return@mapNotNull null
            val local = Regex("""(\d{4}-\d\d-\d\d) (\d\d):(\d\d)""").find(o.str("start"))?.destructured ?: return@mapNotNull null
            if (end > now || start < oldest || end <= start) return@mapNotNull null
            val (day, h, m) = local
            val minutes = (end - start) / 60_000
            val title = plain(o.str("title")).ifBlank { channel.name }
            Past(
                Programme(start, end, title, plain(o.str("description"))),
                Item(
                    "xc|$id|$start", title, "$base/timeshift/$path/$minutes/$day:$h-$m/$id.ts", Kind.MOVIE, channel.name, channel.logo,
                    fallbackUrl = "$base/streaming/timeshift.php?$auth&stream=${enc(id)}&start=$day:$h-$m&duration=$minutes",
                ),
            )
        }.distinctBy { it.item.id }.sortedByDescending { it.programme.start }
    }

    /** Titles in this list are Base64. */
    private fun plain(s: String) = runCatching { String(java.util.Base64.getMimeDecoder().decode(s), Charsets.UTF_8).trim() }.getOrDefault(s)

    fun movie(item: Item): Details {
        val root = json.parseToJsonElement(text("$base/player_api.php?$auth&action=get_vod_info&vod_id=${enc(item.id.substringAfter('|'))}"))
        return details((root as? JsonObject)?.get("info"))
    }

    fun series(series: Series): Pair<Details, List<Episode>> {
        val root = json.parseToJsonElement(text("$base/player_api.php?$auth&action=get_series_info&series_id=${enc(series.remoteId)}")) as? JsonObject
        // "episodes" is an object keyed by season, or a list of lists.
        val lists = when (val e = root?.get("episodes")) {
            is JsonObject -> e.values
            is JsonArray -> e
            else -> emptyList()
        }
        val episodes = lists.flatMap { (it as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val id = o.str("id").ifBlank { return@mapNotNull null }
            val season = o.str("season").toIntOrNull() ?: 1
            val number = o.str("episode_num").toIntOrNull() ?: 0
            val info = o["info"] as? JsonObject
            Episode(
                season, number,
                Item(
                    "xe|$id", o.str("title").ifBlank { "Episode $number" },
                    "$base/series/$path/$id.${o.str("container_extension").ifBlank { "mp4" }}",
                    Kind.EPISODE, series.group, info?.str("movie_image").orEmpty().ifBlank { series.poster }, seriesId = series.id,
                ),
                info?.first("plot", "description", "overview").orEmpty(), info?.length().orEmpty(),
            )
        }.distinctBy { it.item.id }.sortedWith(compareBy({ it.season }, { it.number }))
        return details(root?.get("info")) to episodes
    }

    /** Providers name these fields differently, and send an empty list when they know nothing. */
    private fun details(e: JsonElement?): Details {
        val o = e as? JsonObject ?: return Details()
        val backdrop = when (val b = o["backdrop_path"]) { is JsonArray -> (b.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty(); is JsonPrimitive -> b.contentOrNull.orEmpty(); else -> "" }
        return Details(
            o.first("plot", "description", "overview"), o.first("genre"), o.first("cast", "actors"), o.first("director"),
            o.first("releasedate", "releaseDate", "release_date", "year"),
            o.first("rating").takeIf { (it.toDoubleOrNull() ?: 0.0) > 0 }.orEmpty(), o.length(), backdrop.takeIf { it.startsWith("http") }.orEmpty(),
            trailer = o.str("youtube_trailer").let { t -> video.find(t)?.groupValues?.get(1) ?: t.takeIf(videoId::matches) }.orEmpty(),
            tmdb = o.first("tmdb_id", "tmdb").toIntOrNull() ?: 0,
        )
    }

    /** "01:45:10" or seconds, as "1 h 45 min". */
    private fun JsonObject.length(): String {
        val clock = str("duration").split(':').map { it.toIntOrNull() }
        val minutes = str("duration_secs").toIntOrNull()?.div(60)?.takeIf { it > 0 }
            ?: if (clock.size == 3 && null !in clock) clock[0]!! * 60 + clock[1]!! else 0
        return span(minutes)
    }

    /** Without names for the groups, the content is still worth having. */
    private fun categories(action: String): Map<String, String> =
        runCatching { list(action) { it.str("category_id") to it.str("category_name") } }.getOrDefault(emptyList()).toMap()

    /**
     * Some servers fail on the whole list, or answer it with an empty one, when it is long.
     * Then ask group by group, which they do answer.
     */
    private fun <R : Any> items(action: String, groups: Set<String>, map: (JsonObject) -> R?): List<R> {
        var failure: Exception? = null
        val all = try { list(action, map = map) } catch (e: Exception) { failure = e; emptyList() }
        if (all.isNotEmpty()) return all
        val parts = ArrayList<R>()
        var failed = 0
        for (g in groups) {
            try { parts += list(action, "&category_id=${enc(g)}", map) } catch (e: Exception) { failure = e; if (++failed >= 5 && parts.isEmpty()) break }
        }
        if (parts.isEmpty()) failure?.let { throw it }
        return parts
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun <R : Any> list(action: String, more: String = "", map: (JsonObject) -> R?): List<R> =
        fetch.open("$base/player_api.php?$auth&action=$action$more") { raw ->
            val s = BufferedInputStream(raw, 1 shl 16)
            when (skipToJson(s)) {
                '[' -> {
                    val out = ArrayList<R>()
                    try {
                        json.decodeToSequence(s, JsonElement.serializer(), DecodeSequenceMode.ARRAY_WRAPPED).forEach { e -> (e as? JsonObject)?.let(map)?.let(out::add) }
                    } catch (e: Exception) {
                        // A list that breaks off half way is better than none.
                        if (out.isEmpty()) throw e
                    }
                    out
                }
                // Numbered objects in place of a list. An object about the account means there is nothing to list.
                '{' -> (json.parseToJsonElement(s.bufferedReader().readText()) as JsonObject)
                    .takeIf { "user_info" !in it }.orEmpty().values.mapNotNull { (it as? JsonObject)?.let(map) }
                else -> throw IOException("The server did not answer with a list.")
            }
        }

    /** Steps over a byte order mark, spaces or a PHP warning printed ahead of the data. */
    private fun skipToJson(s: InputStream): Char? {
        repeat(4096) {
            s.mark(1)
            val c = s.read()
            if (c < 0) return null
            if (c == '['.code || c == '{'.code) { s.reset(); return c.toChar() }
        }
        return null
    }

    private fun text(url: String) = fetch.open(url) { it.bufferedReader().readText() }

    companion object {
        private val videoId = Regex("[\\w-]{11}")
        private val video = Regex("""(?:v=|youtu\.be/|embed/)([\w-]{11})""")
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** Accepts "host:8080", a full address, or a pasted get.php / player_api.php link. */
        fun normalise(server: String): String {
            val s = server.trim().let { if ("://" in it) it else "http://$it" }
            return s.substringBefore('?').replace(Regex("/(get|player_api|xmltv|panel_api)\\.php$"), "").trimEnd('/')
        }

        /** An Xtream link pasted as a playlist address carries the login, so it can be split into its parts. */
        fun fromLink(url: String): Triple<String, String, String>? {
            if ("/get.php" !in url || '?' !in url) return null
            val q = url.substringAfter('?').split('&').associate {
                it.substringBefore('=') to runCatching { java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
            }
            val u = q["username"].orEmpty()
            val p = q["password"].orEmpty()
            return if (u.isBlank() || p.isBlank()) null else Triple(normalise(url), u, p)
        }
    }
}

private fun JsonObject.str(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

/** The first of these fields that says something. */
private fun JsonObject.first(vararg keys: String) = keys.firstNotNullOfOrNull { k -> str(k).takeIf { it.isNotBlank() && it != "N/A" && it != "null" } }.orEmpty()

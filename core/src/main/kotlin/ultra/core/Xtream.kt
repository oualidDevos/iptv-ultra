package ultra.core

import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class LoginException(message: String) : Exception(message)

data class Account(val status: String, val expires: Long?, val maxConnections: String)

/**
 * Reads an Xtream Codes account. Servers disagree on types (numbers as strings, objects as arrays),
 * so every field is read leniently. [fetch] returns the body of a URL.
 */
class Xtream(server: String, private val user: String, private val pass: String, private val fetch: (String) -> String) {
    val base = normalise(server)
    private val auth = "username=${enc(user)}&password=${enc(pass)}"
    private val path = "${enc(user)}/${enc(pass)}"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    val epgUrl get() = "$base/xmltv.php?$auth"

    fun account(): Account {
        val root = runCatching { json.parseToJsonElement(fetch("$base/player_api.php?$auth")) }
            .getOrElse { if (it is java.io.IOException) throw it else throw LoginException("This server did not answer like an Xtream server.") }
        val info = (root as? JsonObject)?.get("user_info") as? JsonObject
            ?: throw LoginException("This server did not answer like an Xtream server.")
        if (info.str("auth") == "0") throw LoginException("The username or password is wrong.")
        val status = info.str("status").ifBlank { "Active" }
        if (!status.equals("Active", true) && !status.equals("Trial", true)) throw LoginException("The provider says this account is ${status.lowercase()}.")
        return Account(status, info.str("exp_date").toLongOrNull()?.times(1000), info.str("max_connections"))
    }

    fun library(now: Long): Library {
        val live = categories("get_live_categories")
        val vod = categories("get_vod_categories")
        val shows = categories("get_series_categories")
        return Library(
            live = list("get_live_streams").mapIndexedNotNull { i, o ->
                val id = o.str("stream_id").ifBlank { return@mapIndexedNotNull null }
                Item(
                    "xl|$id", o.str("name"), "$base/live/$path/$id.m3u8", Kind.LIVE,
                    live[o.str("category_id")].orEmpty(), o.str("stream_icon"),
                    o.str("num").toIntOrNull() ?: (i + 1), o.str("epg_channel_id"),
                    fallbackUrl = "$base/live/$path/$id.ts",
                )
            },
            movies = optional("get_vod_streams").mapNotNull { o ->
                val id = o.str("stream_id").ifBlank { return@mapNotNull null }
                Item(
                    "xm|$id", o.str("name"), "$base/movie/$path/$id.${o.str("container_extension").ifBlank { "mp4" }}",
                    Kind.MOVIE, vod[o.str("category_id")].orEmpty(), o.str("stream_icon"),
                )
            },
            series = optional("get_series").mapNotNull { o ->
                val id = o.str("series_id").ifBlank { return@mapNotNull null }
                Series("xs|$id", o.str("name"), shows[o.str("category_id")].orEmpty(), o.str("cover"), o.str("plot"), remoteId = id)
            },
            epgUrls = listOf(epgUrl),
            updatedAt = now,
        )
    }

    fun episodes(series: Series): List<Episode> {
        val root = json.parseToJsonElement(fetch("$base/player_api.php?$auth&action=get_series_info&series_id=${enc(series.remoteId)}"))
        // "episodes" is an object keyed by season, or a list of lists.
        val lists = when (val e = (root as? JsonObject)?.get("episodes")) {
            is JsonObject -> e.values
            is JsonArray -> e
            else -> emptyList()
        }
        return lists.flatMap { (it as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val id = o.str("id").ifBlank { return@mapNotNull null }
            val season = o.str("season").toIntOrNull() ?: 1
            val number = o.str("episode_num").toIntOrNull() ?: 0
            val art = (o["info"] as? JsonObject)?.str("movie_image").orEmpty()
            Episode(
                season, number,
                Item(
                    "xe|$id", o.str("title").ifBlank { "Episode $number" },
                    "$base/series/$path/$id.${o.str("container_extension").ifBlank { "mp4" }}",
                    Kind.EPISODE, series.group, art.ifBlank { series.poster },
                ),
            )
        }.sortedWith(compareBy({ it.season }, { it.number }))
    }

    private fun categories(action: String) = optional(action).associate { it.str("category_id") to it.str("category_name") }

    /** Accounts without films or series often answer these calls with an error. */
    private fun optional(action: String) = runCatching { list(action) }.getOrDefault(emptyList())

    private fun list(action: String): List<JsonObject> =
        (json.parseToJsonElement(fetch("$base/player_api.php?$auth&action=$action")) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    companion object {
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

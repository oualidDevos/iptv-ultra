package ultra.core

import java.io.IOException
import java.net.URLEncoder
import kotlinx.serialization.json.*

/** A subtitle that was found, before it is downloaded. */
data class Found(val fileId: Long, val language: String, val release: String, val downloads: Long, val forDeaf: Boolean)

/** What to look for. [season] and [episode] are 0 for a film. */
data class Wanted(val title: String, val year: String = "", val season: Int = 0, val episode: Int = 0)

class Answer(val code: Int, val body: String)

fun interface Ask { fun send(method: String, url: String, headers: Map<String, String>, body: String?): Answer }

/** Signed in, as long as [token] works. [host] is the server that OpenSubtitles gives to this account. */
data class Session(val token: String, val host: String)

/** Searches opensubtitles.com with the person's own key. */
class OpenSubtitles(private val key: String, private val agent: String, private val session: Session? = null, private val ask: Ask) {
    private val base = "https://${session?.host ?: HOST}/api/v1"

    fun login(user: String, password: String): Session {
        val a = send("POST", "https://$HOST/api/v1/login", buildJsonObject { put("username", user); put("password", password) }.toString())
        if (a.code == 400 || a.code == 401) throw LoginException("OpenSubtitles did not accept the username or password.")
        val o = json(a)
        val token = o.text("token").ifBlank { throw LoginException("OpenSubtitles did not accept the username or password.") }
        // The token goes to this address, so it has to be one of theirs.
        val host = o.text("base_url").takeIf { it == "opensubtitles.com" || it.endsWith(".opensubtitles.com") && it.none { c -> c == '/' || c == '@' || c == ':' } }
        return Session(token, host ?: HOST)
    }

    /** [language] is a code such as "fr". The ones downloaded most come first. */
    fun search(w: Wanted, language: String): List<Found> {
        fun find(year: String) = json(send("GET", "$base/subtitles?" + buildMap {
            put("languages", language.lowercase()); put("query", w.title.lowercase())
            if (year.isNotBlank()) put("year", year)
            if (w.season > 0) put("season_number", "${w.season}")
            if (w.episode > 0) put("episode_number", "${w.episode}")
        // Anything but this order is answered with a redirect.
        }.toSortedMap().entries.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }))
        fun list(o: JsonObject) = (o["data"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("attributes") as? JsonObject }.mapNotNull { a ->
            val file = (a["files"] as? JsonArray)?.firstOrNull() as? JsonObject
            val id = file?.text("file_id")?.toLongOrNull() ?: return@mapNotNull null
            Found(id, a.text("language"), a.text("release").ifBlank { file.text("file_name") }.trim(), a.text("download_count").toLongOrNull() ?: 0, a.text("hearing_impaired") == "true")
        }.distinctBy { it.fileId }.sortedByDescending { it.downloads }
        // Providers often have the year wrong, or that of another film with the same name.
        return list(find(w.year)).ifEmpty { if (w.year.isBlank()) emptyList() else list(find("")) }
    }

    /** The address of the file, and how many downloads are left today, or null when it doesn't say. */
    fun download(f: Found): Pair<String, Int?> {
        val a = send("POST", "$base/download", buildJsonObject { put("file_id", f.fileId); put("sub_format", "srt") }.toString())
        if (a.code == 401) throw if (session != null) SessionOver() else LoginException("Turn on anonymous downloads for your key, or add your OpenSubtitles login in Settings.")
        val o = json(a)
        val link = o.text("link").takeIf { it.startsWith("http") } ?: throw IOException("OpenSubtitles did not send the file.")
        return link to o.text("remaining").toIntOrNull()
    }

    class SessionOver : IOException("OpenSubtitles did not send the file.")

    private fun send(method: String, url: String, body: String? = null) = ask.send(method, url, buildMap {
        put("Api-Key", key); put("User-Agent", agent); put("Accept", "application/json")
        if (session != null) put("Authorization", "Bearer ${session.token}")
    }, body)

    private fun json(a: Answer): JsonObject {
        when (a.code) {
            in 200..299 -> Unit
            401, 403 -> throw LoginException("OpenSubtitles did not accept the key.")
            406 -> throw LoginException("You have used today's downloads on OpenSubtitles. Try again tomorrow.")
            429 -> throw LoginException("OpenSubtitles is busy. Try again in a moment.")
            else -> throw LoginException("OpenSubtitles has a problem right now (%s).", "${a.code}")
        }
        return runCatching { Json.parseToJsonElement(a.body) as JsonObject }.getOrElse { throw IOException("OpenSubtitles did not send the file.") }
    }

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

    companion object {
        const val HOST = "api.opensubtitles.com"
        private val year = Regex("""[(\[ ]((?:19|20)\d\d)[)\] ]?""")
        private val brackets = Regex("""\[[^\]]*]|\([^)]*\)|\{[^}]*\}""")
        private val prefix = Regex("""^\s*(?:[|\[(][^|\])]{1,12}[|\])]|(?:[A-Z]{2,3}|4K|VOD|VOSTFR|MULTI)(?:[-_ ]?(?:4K|FHD|HD|UHD))?\s*(?:[-:|]+\s))\s*""")
        private val quality = Regex("""(?i)\b(?:4k|uhd|fhd|hd|hdr|hevc|x26[45]|2160p|1080p|720p|multi|vostfr|vost|vf|vff|vo|web-?dl|web-?rip|blu-?ray|bdrip|dvdrip|cam)\b.*$""")
        private val episode = Regex("""(?i)\bs(\d{1,2})\s*e(\d{1,3})\b.*$""")

        /** Takes the title out of a provider's name for a film, such as "FR - The Matrix (1999) [4K]". */
        fun wanted(name: String): Wanted {
            var s = name
            while (true) { val next = s.replaceFirst(prefix, ""); if (next == s || next.isBlank()) break; s = next }
            val y = year.findAll(s).lastOrNull { it.range.first > 0 }?.groupValues?.get(1).orEmpty()
            val e = episode.find(s)?.groupValues
            var t = s.replace(brackets, " ").replace(episode, " ")
            if (y.isNotEmpty()) t = t.replace(Regex("""\s$y\s*.*$"""), " ")
            t = t.replace(quality, " ").replace(Regex("""[._]+"""), " ").replace(Regex("""\s+"""), " ").trim(' ', '-', '|', ':')
            return Wanted(t.ifBlank { name.trim() }, y, e?.get(1)?.toInt() ?: 0, e?.get(2)?.toInt() ?: 0)
        }
    }
}

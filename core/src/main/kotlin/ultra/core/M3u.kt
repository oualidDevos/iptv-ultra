package ultra.core

import java.io.BufferedReader
import java.net.URI

/** Reads M3U and M3U8 playlists, including the common IPTV extensions. */
object M3u {
    private val attr = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")
    private val vodExt = Regex("""\.(mp4|mkv|avi|mov|m4v|wmv|flv|webm|mpg|mpeg)(\?.*)?$""", RegexOption.IGNORE_CASE)
    private val episode = Regex("""^(.*?)[\s._-]*[Ss](\d{1,2})\s*[\s._-]?[EeXx](\d{1,4})\b""")

    fun parse(reader: BufferedReader, baseUrl: String = "", now: Long = 0): Library {
        val live = ArrayList<Item>()
        val movies = ArrayList<Item>()
        val shows = LinkedHashMap<String, MutableList<Episode>>()
        val showInfo = HashMap<String, Pair<String, Item>>()
        val epg = LinkedHashSet<String>()
        val seen = HashMap<String, Int>()

        var attrs = emptyMap<String, String>()
        var title = ""
        var group = ""
        var headers = LinkedHashMap<String, String>()
        var pending = false

        reader.lineSequence().forEach { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTM3U", true) -> attributes(line).let { a ->
                    listOf("url-tvg", "x-tvg-url", "tvg-url").mapNotNull { a[it] }
                        .flatMap { it.split(',') }.map { it.trim() }
                        .filterTo(epg) { it.startsWith("http", true) }
                }
                line.startsWith("#EXTINF", true) -> {
                    attrs = attributes(line)
                    title = titleOf(line)
                    group = ""
                    headers = LinkedHashMap()
                    pending = true
                }
                line.startsWith("#EXTGRP:", true) -> group = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val (k, v) = line.substring(11).split('=', limit = 2).let { it[0].trim().lowercase() to it.getOrElse(1) { "" }.trim() }
                    when (k) {
                        "http-user-agent" -> headers["User-Agent"] = v
                        "http-referrer", "http-referer" -> headers["Referer"] = v
                        "http-origin" -> headers["Origin"] = v
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    // "url|User-Agent=x&Referer=y" is a common way to attach headers.
                    val bar = line.indexOf('|')
                    val address = resolve(baseUrl, if (bar > 0) line.substring(0, bar) else line)
                    if (bar > 0) line.substring(bar + 1).split('&').forEach {
                        val eq = it.indexOf('=')
                        if (eq > 0) headers[headerName(it.substring(0, eq))] = decode(it.substring(eq + 1))
                    }
                    val name = title.ifBlank { attrs["tvg-name"].orEmpty() }
                        .ifBlank { address.substringAfterLast('/').substringBefore('?') }
                    val g = attrs["group-title"].orEmpty().ifBlank { group }.trim()
                    val path = address.substringBefore('?').lowercase()
                    val isEpisode = episode.find(name)
                    val vod = vodExt.containsMatchIn(address) || "/movie/" in path || "/series/" in path
                    val kind = when {
                        !pending || !vod -> Kind.LIVE
                        isEpisode != null -> Kind.EPISODE
                        else -> Kind.MOVIE
                    }
                    val base = attrs["tvg-id"].orEmpty() + "|" + name + "|" + g
                    val copy = seen.merge(base, 1, Int::plus)!!
                    val item = Item(
                        id = if (copy == 1) base else "$base|$copy",
                        name = name, url = address, kind = kind, group = g,
                        logo = attrs["tvg-logo"].orEmpty().ifBlank { attrs["logo"].orEmpty() },
                        number = attrs["tvg-chno"]?.toIntOrNull() ?: (live.size + 1),
                        epgId = attrs["tvg-id"].orEmpty().ifBlank { attrs["tvg-name"].orEmpty() },
                        headers = headers.toMap(),
                    )
                    when (kind) {
                        Kind.LIVE -> live += item
                        Kind.MOVIE -> movies += item
                        Kind.EPISODE -> {
                            val (show, s, e) = isEpisode!!.destructured
                            val showName = show.trim(' ', '-', '.', '_').ifBlank { name }
                            val key = showName.lowercase() + "|" + g
                            showInfo.putIfAbsent(key, showName to item)
                            shows.getOrPut(key) { ArrayList() } += Episode(s.toInt(), e.toInt(), item.copy(seriesId = "m3u|$key"))
                        }
                    }
                    pending = false; title = ""; attrs = emptyMap(); group = ""; headers = LinkedHashMap()
                }
            }
        }
        val series = shows.map { (key, eps) ->
            val (name, first) = showInfo.getValue(key)
            Series("m3u|$key", name, first.group, first.logo, episodes = eps.sortedWith(compareBy({ it.season }, { it.number })))
        }
        return Library(live, movies, series, epg.toList(), now, format = Library.FORMAT)
    }

    private fun attributes(line: String) = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }

    /** The title follows the first comma outside quotes; titles may contain commas themselves. */
    private fun titleOf(line: String): String {
        var quoted = false
        line.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            if (c == ',' && !quoted) return line.substring(i + 1).trim()
        }
        return line.substringAfterLast(',', "").trim()
    }

    private fun headerName(s: String) = when (s.trim().lowercase()) {
        "user-agent" -> "User-Agent"
        "referer", "referrer" -> "Referer"
        "origin" -> "Origin"
        else -> s.trim()
    }

    private fun decode(s: String) = runCatching { java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun resolve(base: String, url: String): String {
        if (base.isBlank() || "://" in url) return url
        return runCatching { URI(base).resolve(url).toString() }.getOrDefault(url)
    }
}

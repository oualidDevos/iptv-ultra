package ultra.desktop

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import okhttp3.OkHttpClient
import okhttp3.Request
import ultra.core.*

val VERSION: String by lazy { resource("version.txt")?.use { it.reader().readText().trim() } ?: "0" }
val USER_AGENT by lazy { "IptvUltra/$VERSION (${if (isMac) "Macintosh" else if (isWindows) "Windows" else "Linux"})" }

internal fun resource(name: String): InputStream? = Store::class.java.getResourceAsStream("/$name")

class HttpException(val code: Int) : IOException("HTTP $code")

/** What only concerns this computer. The rest is in [UserState], which has the same form as on Android. */
@Serializable
data class Local(val volume: Int = 100, val width: Int = 1280, val height: Int = 800, val fit: Int = 0)

/** Reads playlists and guides from the network, and keeps an offline copy of each. */
@OptIn(ExperimentalSerializationApi::class)
class Store(val dir: File = home()) {
    private val json = Json { ignoreUnknownKeys = true }
    val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).build()
    private val guideType = MapSerializer(String.serializer(), ListSerializer(Programme.serializer()))

    init { dir.mkdirs() }

    fun user(): UserState = read("user.json", UserState.serializer()) ?: UserState()
    fun save(s: UserState) = write("user.json", UserState.serializer(), s)
    fun local(): Local = read("local.json", Local.serializer()) ?: Local()
    fun save(l: Local) = write("local.json", Local.serializer(), l)

    fun library(id: String): Library? = read("$id.library.json", Library.serializer())
    fun guide(id: String): Guide? = read("$id.guide.json", guideType)
    fun guideAge(id: String): Long = System.currentTimeMillis() - File(dir, "$id.guide.json").lastModified()
    fun delete(id: String) { listOf("library.json", "guide.json", "m3u").forEach { File(dir, "$id.$it").delete() }; File(dir, "subtitles/$id").deleteRecursively() }

    fun importFile(id: String, from: File) { if (!from.isFile) throw IOException(t("The file could not be opened.")); from.copyTo(File(dir, "$id.m3u"), overwrite = true) }

    // Subtitle files. libVLC tells their kind by the end of their name, so that is kept.

    private fun subtitleName(source: String, item: String) = "subtitles/$source/${Integer.toHexString(item.hashCode())}"
    fun subtitles(source: String, item: String): File? = subtitleName(source, item).let { n -> listOf("srt", "vtt", "ass", "ssa").map { File(dir, "$n.$it") }.firstOrNull { it.isFile } }
    fun removeSubtitles(source: String, item: String) { subtitles(source, item)?.delete() }
    fun keepSubtitles(source: String, item: String, from: File): File {
        if (!from.isFile) throw IOException(t("The file could not be opened."))
        if (from.length() > 5_000_000) throw IOException(t("That file is too large."))
        val text = Subtitles.decode(from.readBytes())
        val kind = from.extension.lowercase()
        if (kind !in listOf("srt", "vtt", "ass", "ssa") || Subtitles.parse(text).isEmpty()) throw IOException(t("There are no subtitles in that file. Choose an SRT, VTT or ASS file."))
        removeSubtitles(source, item)
        // As UTF-8, since libVLC would have to guess, and older Arabic files are then unreadable.
        return File(dir, "${subtitleName(source, item)}.$kind").apply { parentFile.mkdirs(); writeText(text) }
    }

    /** Everything to keep or to open on another device. File playlists that would make it too large are left out. */
    fun backup(u: UserState): Backup {
        var room = MAX_BACKUP / 2L
        val files = u.sources.filter { it.type == SourceType.M3U_FILE }.map { it to File(dir, "${it.id}.m3u") }.filter { (_, f) -> f.isFile && f.length() < room.also { _ -> room -= f.length() } }
        return Backup(u, files.associate { (s, f) -> s.id to f.readText(Charsets.ISO_8859_1) })
    }
    fun keepFile(id: String, text: String) = File(dir, "$id.m3u").writeText(text, Charsets.ISO_8859_1)
    fun readBackup(f: File): Backup {
        if (f.length() > MAX_BACKUP) throw IOException(t("That file is too large."))
        return Backup.read(f.readText()) ?: throw IOException(t("That is not a backup of Iptv Ultra."))
    }

    /** For an Xtream account this is the channels only; [fetchVod] adds the rest, which can take long. */
    fun fetchLibrary(s: Source): Library {
        val now = System.currentTimeMillis()
        val lib = when (s.type) {
            SourceType.XTREAM -> xtream(s).run { account(); Library(channels(), epgUrls = listOf(epgUrl), updatedAt = now) }
            SourceType.M3U_URL -> open(s.url) { M3u.parse(Xmltv.unzip(it).bufferedReader(), s.url, now) }
            SourceType.M3U_FILE -> File(dir, "${s.id}.m3u").inputStream().use { M3u.parse(Xmltv.unzip(it).bufferedReader(), "", now) }
            SourceType.TEST -> resource("test.m3u")!!.use { M3u.parse(it.bufferedReader(), "", now) }
        }
        if (lib.isEmpty && s.type != SourceType.XTREAM) throw IOException(t("No channels were found there. Check that the address leads to an M3U playlist."))
        if (s.type != SourceType.XTREAM) keep(s, lib)
        return lib
    }

    /** Adds films and series. When one can't be loaded, keeps what [lib] had of it and says why. */
    fun fetchVod(s: Source, lib: Library): Library {
        val x = xtream(s)
        var out = lib.copy(moviesProblem = "", seriesProblem = "", format = Library.FORMAT)
        out = try { out.copy(movies = x.movies()) } catch (e: Throwable) { out.copy(moviesProblem = explain(e)) }
        out = try { out.copy(series = x.series()) } catch (e: Throwable) { out.copy(seriesProblem = explain(e)) }
        keep(s, out)
        return out
    }

    private fun keep(s: Source, lib: Library) = write("${s.id}.library.json", Library.serializer(), lib)

    fun fetchGuide(s: Source, lib: Library): Guide {
        val now = System.currentTimeMillis()
        val urls = if (s.epgUrl.isNotBlank()) listOf(s.epgUrl) else lib.epgUrls
        if (urls.isEmpty()) return emptyMap()
        val wanted = HashSet<String>()
        lib.live.forEach { wanted += epgKey(it.epgId); wanted += epgKey(it.name) }
        wanted -= ""
        val out = HashMap<String, List<Programme>>()
        var failure: Exception? = null
        urls.forEach { url ->
            try { open(url) { Xmltv.parse(it, wanted, now - 3 * HOUR, now + 48 * HOUR) }.forEach { (k, v) -> out.putIfAbsent(k, v) } } catch (e: Exception) { failure = e }
        }
        if (out.isEmpty()) failure?.let { throw it }
        write("${s.id}.guide.json", guideType, out)
        return out
    }

    fun account(s: Source) = xtream(s).account()
    fun series(s: Source, series: Series) = xtream(s).series(series)
    fun movie(s: Source, item: Item) = xtream(s).movie(item)

    private fun xtream(s: Source) = Xtream(s.url, s.username, s.password, object : Fetch {
        override fun <T> open(url: String, use: (InputStream) -> T) = this@Store.open(url, use)
    })

    private fun <T> open(url: String, use: (InputStream) -> T): T {
        val request = try { Request.Builder().url(url.trim()).header("User-Agent", USER_AGENT).build() }
        catch (e: IllegalArgumentException) { throw IOException(t("That address is not valid. It should start with http:// or https://")) }
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw HttpException(r.code)
            return use(r.body!!.byteStream())
        }
    }

    /** libVLC doesn't say why a stream fails, so this asks the server. */
    fun whyNot(item: Item): String {
        val quick = http.newBuilder().readTimeout(8, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).build()
        return try {
            val r = Request.Builder().url(addresses(item).first()).header("User-Agent", USER_AGENT)
            item.headers.forEach { (k, v) -> r.header(k, v) }
            quick.newCall(r.build()).execute().use {
                when (it.code) {
                    in 200..299 -> t("This stream could not be played.")
                    401, 403, 458 -> t("The provider refused this stream (%s). It may be in use on too many devices.", it.code)
                    else -> t("The provider has no stream here right now (%s).", it.code)
                }
            }
        } catch (e: IllegalArgumentException) { t("This stream could not be played.") }
        catch (e: IOException) { t("No connection to this stream. Check your internet, or try again.") }
    }

    private fun <T> read(name: String, type: KSerializer<T>): T? = runCatching { File(dir, name).inputStream().buffered(1 shl 16).use { json.decodeFromStream(type, it) } }.getOrNull()

    /** Written beside the old file first, so that a crash never leaves half a file. */
    @Synchronized
    private fun <T> write(name: String, type: KSerializer<T>, value: T) {
        val part = File(dir, "$name.part")
        part.outputStream().buffered(1 shl 16).use { json.encodeToStream(type, value, it) }
        Files.move(part.toPath(), File(dir, name).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val HOUR = 3_600_000L
        private const val MAX_BACKUP = 12_000_000 // what the Android app accepts

        fun home(): File {
            System.getenv("ULTRA_HOME")?.let { return File(it) }
            val user = System.getProperty("user.home")
            return when {
                isMac -> File(user, "Library/Application Support/Iptv Ultra")
                isWindows -> File(System.getenv("LOCALAPPDATA") ?: "$user/AppData/Local", "Iptv Ultra Data")
                else -> File(System.getenv("XDG_DATA_HOME") ?: "$user/.local/share", "iptv-ultra")
            }
        }
    }
}

fun explain(e: Throwable): String = when (e) {
    is LoginException -> t(e.template, t(e.detail))
    is HttpException -> when (e.code) {
        401, 403 -> t("The server refused access (%s). Check the login, or whether the subscription is still active.", e.code)
        404 -> t("Nothing was found at that address (404).")
        in 500..599 -> t("The server has a problem right now (%s). Try again later.", e.code)
        else -> t("The server answered with an error (%s).", e.code)
    }
    is java.net.UnknownHostException -> t("The server was not found. Check the address and your internet connection.")
    is java.net.SocketTimeoutException -> t("The server took too long to answer.")
    is java.net.ConnectException -> t("Could not connect to the server. Check the address and port.")
    is OutOfMemoryError -> t("This playlist is too large for this device.")
    is org.xml.sax.SAXException -> t("The TV guide could not be read.")
    is kotlinx.serialization.SerializationException -> t("The server sent something unexpected.")
    else -> e.message?.let { t(it) } ?: t("Something went wrong.")
}

package ultra.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ultra.core.*

const val VERSION = "0.19"
/** Where new versions can be published: as a release on GitHub, or as files on the branch "app" with a description of the same form. */
private val RELEASES = listOf("https://api.github.com/repos/oualidDevos/iptv-ultra/releases/latest", "https://raw.githubusercontent.com/oualidDevos/iptv-ultra/app/latest.json")
const val USER_AGENT = "IptvUltra/$VERSION (Android) ExoPlayer"

class HttpException(val code: Int) : IOException("HTTP $code")

@OptIn(ExperimentalSerializationApi::class)
/** Reads playlists and guides from the network, and keeps an offline copy of each in the app's private files. */
class Store(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).build()
    private val guideType = MapSerializer(String.serializer(), ListSerializer(Programme.serializer()))
    private val dir: File = context.filesDir

    fun user(): UserState = read("user.json", UserState.serializer()) ?: UserState()
    fun save(s: UserState) = write("user.json", UserState.serializer(), s)

    fun library(id: String): Library? = read("$id.library.json", Library.serializer())
    fun guide(id: String): Guide? = read("$id.guide.json", guideType)
    fun guideAge(id: String): Long = System.currentTimeMillis() - File(dir, "$id.guide.json").lastModified()

    fun delete(id: String) = listOf("library.json", "guide.json", "m3u").forEach { File(dir, "$id.$it").delete() }.also { File(dir, "subtitles/$id").deleteRecursively() }

    private fun subtitleFile(source: String, item: String) = File(dir, "subtitles/$source/${item.hashCode()}")

    /** Reads a subtitle file of the person, and keeps it for the next time this film is watched. */
    fun importSubtitles(source: String, item: String, uri: Uri): List<Cue> {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_SUBTITLES) } ?: throw IOException(tr("The file could not be opened."))
        return keepSubtitles(source, item, bytes)
    }

    private fun keepSubtitles(source: String, item: String, bytes: ByteArray): List<Cue> {
        val cues = Subtitles.parse(Subtitles.decode(bytes))
        if (cues.isEmpty()) throw IOException(tr("There are no subtitles in that file. Choose an SRT, VTT or ASS file."))
        subtitleFile(source, item).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        return cues
    }

    // Movie information. TMDB lets apps keep it for up to six months.

    private var extras: MutableMap<String, Extra>? = null
    private val extrasType = MapSerializer(String.serializer(), Extra.serializer())

    private fun <T> extras(use: (MutableMap<String, Extra>) -> T): T = synchronized(extrasType) { use(extras ?: (read("tmdb.json", extrasType).orEmpty().toMutableMap()).also { extras = it }) }

    fun extra(key: String, language: String, name: String, series: Boolean, known: Int): Extra {
        val k = "$series/$language/${if (known > 0) "$known" else name}"
        val now = System.currentTimeMillis()
        extras { it[k] }?.takeIf { now - it.at < (if (it.id == 0) 7 else 60) * 24 * HOUR }?.let { return it }
        val e = Tmdb(key, language, ask).find(name, series, known).copy(at = now)
        extras { all ->
            all[k] = e
            if (all.size > 400) all.entries.sortedBy { it.value.at }.take(100).forEach { all.remove(it.key) }
            runCatching { write("tmdb.json", extrasType, all) }
        }
        return e
    }

    fun checkTmdbKey(key: String) = Tmdb(key, "en", ask).check()

    /** Lasts as long as the app runs; OpenSubtitles asks apps not to sign in for every download. */
    private var session: Pair<String, Session>? = null

    /** How OpenSubtitles is reached. Tests put their own answers here. */
    internal var ask = Ask { method, url, headers, body ->
        val r = Request.Builder().url(url).method(method, body?.toRequestBody("application/json".toMediaType()))
        headers.forEach { (k, v) -> r.header(k, v) }
        http.newCall(r.build()).execute().use { Answer(it.code, it.body.string()) }
    }

    private fun openSubtitles(u: UserState, signedIn: Boolean): OpenSubtitles {
        fun client(s: Session?) = OpenSubtitles(u.subtitleKey, "IptvUltra v$VERSION", s, ask)
        if (!signedIn || u.subtitleUser.isBlank()) return client(null)
        val who = "${u.subtitleKey}/${u.subtitleUser}/${u.subtitlePassword}"
        val s = session?.takeIf { it.first == who }?.second ?: client(null).login(u.subtitleUser, u.subtitlePassword).also { session = who to it }
        return client(s)
    }

    /** Fails when the key or the login is wrong. */
    fun checkSubtitleKey(u: UserState) { openSubtitles(u, false).search(Wanted("casablanca"), "en"); openSubtitles(u, true) }

    fun findSubtitles(u: UserState, w: Wanted, language: String) = openSubtitles(u, false).search(w, language)

    /** Downloads a subtitle and keeps it like a file the person opened. Also gives how many downloads are left today. */
    fun fetchSubtitles(u: UserState, f: Found, source: String, item: String): Pair<List<Cue>, Int?> {
        val (link, left) = try { openSubtitles(u, true).download(f) } catch (e: OpenSubtitles.SessionOver) { session = null; openSubtitles(u, true).download(f) }
        return keepSubtitles(source, item, open(link) { it.readNBytesCompat(MAX_SUBTITLES) }) to left
    }

    fun subtitles(source: String, item: String): List<Cue> = subtitleFile(source, item).takeIf { it.exists() }?.let { Subtitles.parse(Subtitles.decode(it.readBytes())) }.orEmpty()
    fun removeSubtitles(source: String, item: String) { subtitleFile(source, item).delete() }

    private fun InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val part = ByteArray(8192)
        while (true) { val n = read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > max) throw IOException(tr("That file is too large.")) }
        return out.toByteArray()
    }

    fun importFile(id: String, uri: Uri) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException(tr("The file could not be opened."))
        input.use { i -> File(dir, "$id.m3u").outputStream().use { i.copyTo(it) } }
    }

    /** Everything to keep or to send to another device, except which devices were paired with this one. File playlists that would make it too large are left out. */
    fun backup(u: UserState): Backup {
        var room = MAX_BACKUP / 2L
        val files = u.sources.filter { it.type == SourceType.M3U_FILE }.map { it to File(dir, "${it.id}.m3u") }.filter { (_, f) -> f.isFile && f.length() < room.also { _ -> room -= f.length() } }
        return Backup(u.copy(phones = emptyList(), tvs = emptyList(), device = "", rev = 0).forEveryone { it.copy(marks = emptyMap()) }, files.associate { (s, f) -> s.id to f.readText(Charsets.ISO_8859_1) })
    }
    fun keepFile(id: String, text: String) = File(dir, "$id.m3u").writeText(text, Charsets.ISO_8859_1)

    fun writeTo(uri: Uri, text: String) { (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException(tr("The file could not be opened."))).use { it.write(text.toByteArray()) } }
    fun readFrom(uri: Uri): String {
        val bytes = (context.contentResolver.openInputStream(uri) ?: throw IOException(tr("The file could not be opened."))).use { it.readNBytesCompat(MAX_BACKUP) }
        return bytes.decodeToString()
    }

    /** Sends a backup to the app on a TV, at an address that TV showed. */
    fun send(to: String, text: String) {
        http.newCall(Request.Builder().url("http://$to/copy").post(text.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            if (r.code == 400) throw IOException(r.body.string())
            if (r.code == 404) throw IOException(tr("The TV shows another code now. Scan it again."))
            if (!r.isSuccessful) throw HttpException(r.code)
        }
    }

    // New versions of the app

    private val updates = File(context.cacheDir, "update")

    /** The newest version, or null when none is published. */
    fun release(): Release? {
        val answers = RELEASES.map { url ->
            runCatching {
                val a = ask.send("GET", url, mapOf("User-Agent" to "IptvUltra"), null)
                when (a.code) { 200 -> Release.read(a.body); 404 -> null; else -> throw HttpException(a.code) }
            }
        }
        val found = answers.mapNotNull { it.getOrNull() }
        if (found.isEmpty()) answers.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        return found.reduceOrNull { a, b -> if (b.isNewerThan(a.version)) b else a }
    }

    /** Downloads a version, unless that was done before. [progress] gets the part that is there, and may throw to stop it. */
    fun fetch(r: Release, progress: (Float) -> Unit): File {
        val done = File(updates, "iptv-ultra-${r.sha256}.apk")
        if (done.isFile && sha256(done) == r.sha256) return done
        clearUpdates()
        updates.mkdirs()
        if (updates.usableSpace < r.size * 2) throw IOException(tr("The device is full."))
        val part = File(updates, "part")
        open(r.url) { i ->
            part.outputStream().use { o ->
                val b = ByteArray(1 shl 16)
                var all = 0L
                while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); all += n; progress(if (r.size > 0) (all.toFloat() / r.size).coerceAtMost(1f) else 0f) }
            }
        }
        if (sha256(part) != r.sha256 || !part.renameTo(done)) { part.delete(); throw IOException(tr("The new version did not arrive in one piece. Try again.")) }
        return done
    }
    fun clearUpdates() { updates.deleteRecursively() }

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Hands a new version to Android, which asks the person, checks that it comes from the same maker, and installs it. */
    fun install(apk: File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: android.content.ActivityNotFoundException) { throw IOException(tr("This device does not let apps install a new version.")) }
    }

    /** For an Xtream account this is the channels only; [fetchVod] adds the rest, which can take long. */
    fun fetchLibrary(s: Source): Library {
        val now = System.currentTimeMillis()
        val lib = when (s.type) {
            SourceType.XTREAM -> xtream(s).run { account(); Library(channels(), epgUrls = listOf(epgUrl), updatedAt = now) }
            SourceType.M3U_URL -> open(s.url) { M3u.parse(Xmltv.unzip(it).bufferedReader(), s.url, now) }
            SourceType.M3U_FILE -> File(dir, "${s.id}.m3u").inputStream().use { M3u.parse(Xmltv.unzip(it).bufferedReader(), "", now) }
            SourceType.TEST -> context.assets.open("test.m3u").use { M3u.parse(it.bufferedReader(), "", now) }
        }
        if (lib.isEmpty && s.type != SourceType.XTREAM) throw IOException(tr("No channels were found there. Check that the address leads to an M3U playlist."))
        if (s.type != SourceType.XTREAM) save(s, lib)
        return lib
    }

    /** Adds films and series. When one can't be loaded, keeps what [lib] had of it and says why. */
    fun fetchVod(s: Source, lib: Library): Library {
        val x = xtream(s)
        var out = lib.copy(moviesProblem = "", seriesProblem = "", format = Library.FORMAT)
        out = try { out.copy(movies = x.movies()) } catch (e: Throwable) { out.copy(moviesProblem = explain(e)) }
        out = try { out.copy(series = x.series()) } catch (e: Throwable) { out.copy(seriesProblem = explain(e)) }
        save(s, out)
        return out
    }

    private fun save(s: Source, lib: Library) = write("${s.id}.library.json", Library.serializer(), lib)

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
            try {
                open(url) { Xmltv.parse(it, wanted, now - 3 * HOUR, now + 48 * HOUR) }.forEach { (k, v) -> out.putIfAbsent(k, v) }
            } catch (e: Exception) { failure = e }
        }
        if (out.isEmpty()) failure?.let { throw it }
        write("${s.id}.guide.json", guideType, out)
        return out
    }

    fun series(s: Source, series: Series) = xtream(s).series(series)
    fun account(s: Source) = xtream(s).account()
    fun archive(s: Source, channel: Item) = xtream(s).archive(channel, System.currentTimeMillis())
    fun movie(s: Source, item: Item) = xtream(s).movie(item)

    private fun xtream(s: Source) = Xtream(s.url, s.username, s.password, object : Fetch {
        override fun <T> open(url: String, use: (InputStream) -> T) = this@Store.open(url, use)
    })

    private fun <T> open(url: String, use: (InputStream) -> T): T {
        val request = try {
            Request.Builder().url(url.trim()).header("User-Agent", USER_AGENT).build()
        } catch (e: IllegalArgumentException) { throw IOException(tr("That address is not valid. It should start with http:// or https://")) }
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw HttpException(r.code)
            return use(r.body.byteStream())
        }
    }

    private fun <T> read(name: String, type: KSerializer<T>): T? = runCatching {
        AtomicFile(File(dir, name)).openRead().buffered().use { json.decodeFromStream(type, it) }
    }.getOrNull()

    private fun <T> write(name: String, type: KSerializer<T>, value: T) {
        val f = AtomicFile(File(dir, name))
        val out = f.startWrite()
        try { out.buffered(1 shl 16).let { json.encodeToStream(type, value, it); it.flush() }; f.finishWrite(out) }
        catch (e: Throwable) { f.failWrite(out); throw e }
    }

    companion object { const val HOUR = 3_600_000L; private const val MAX_SUBTITLES = 5_000_000 }
}

fun explain(e: Throwable): String = when (e) {
    is LoginException -> tr(e.template, tr(e.detail))
    is HttpException -> when (e.code) {
        401, 403 -> tr("The server refused access (%s). Check the login, or whether the subscription is still active.", e.code)
        404 -> tr("Nothing was found at that address (404).")
        in 500..599 -> tr("The server has a problem right now (%s). Try again later.", e.code)
        else -> tr("The server answered with an error (%s).", e.code)
    }
    is java.net.UnknownHostException -> tr("The server was not found. Check the address and your internet connection.")
    is java.net.SocketTimeoutException -> tr("The server took too long to answer.")
    is java.net.ConnectException -> tr("Could not connect to the server. Check the address and port.")
    is OutOfMemoryError -> tr("This playlist is too large for this device.")
    is org.xml.sax.SAXException -> tr("The TV guide could not be read.")
    is kotlinx.serialization.SerializationException -> tr("The server sent something unexpected.")
    else -> e.message?.let { tr(it) } ?: tr("Something went wrong.")
}

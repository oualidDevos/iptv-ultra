package ultra.app

import android.content.Context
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
import okhttp3.OkHttpClient
import okhttp3.Request
import ultra.core.*

const val USER_AGENT = "IptvUltra/0.5 (Android) ExoPlayer"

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

    fun delete(id: String) = listOf("library.json", "guide.json", "m3u").forEach { File(dir, "$id.$it").delete() }

    fun importFile(id: String, uri: Uri) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The file could not be opened.")
        input.use { i -> File(dir, "$id.m3u").outputStream().use { i.copyTo(it) } }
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
        if (lib.isEmpty && s.type != SourceType.XTREAM) throw IOException("No channels were found there. Check that the address leads to an M3U playlist.")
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
        } catch (e: IllegalArgumentException) { throw IOException("That address is not valid. It should start with http:// or https://") }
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

    companion object { const val HOUR = 3_600_000L }
}

fun explain(e: Throwable): String = when (e) {
    is LoginException -> e.message!!
    is HttpException -> when (e.code) {
        401, 403 -> "The server refused access (${e.code}). Check the login, or whether the subscription is still active."
        404 -> "Nothing was found at that address (404)."
        in 500..599 -> "The server has a problem right now (${e.code}). Try again later."
        else -> "The server answered with an error (${e.code})."
    }
    is java.net.UnknownHostException -> "The server was not found. Check the address and your internet connection."
    is java.net.SocketTimeoutException -> "The server took too long to answer."
    is java.net.ConnectException -> "Could not connect to the server. Check the address and port."
    is OutOfMemoryError -> "This playlist is too large for this device."
    is org.xml.sax.SAXException -> "The TV guide could not be read."
    is kotlinx.serialization.SerializationException -> "The server sent something unexpected."
    else -> e.message ?: "Something went wrong."
}

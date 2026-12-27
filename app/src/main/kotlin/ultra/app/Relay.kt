package ultra.app

import java.util.UUID
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * Passes a stream on to a Chromecast. A Chromecast only accepts HLS from servers that allow it by a header,
 * which IPTV servers rarely send, and it can't send the headers that some playlists ask for.
 */
class Relay(private val http: OkHttpClient = OkHttpClient()) {
    private val key = UUID.randomUUID().toString()
    private var server: LocalServer? = null
    @Volatile private var headers = emptyMap<String, String>()
    val port get() = server?.port ?: 0

    /** The address on the home network that stands for [url], or null when there is no network to share it on. */
    fun address(url: String, headers: Map<String, String>, host: String? = lanAddress()): String? {
        if (host == null || !url.startsWith("http")) return null
        this.headers = headers
        val s = server ?: LocalServer(handle = ::answer).also { server = it }
        return "http://$host:${s.port}" + local(url)
    }

    fun stop() { server?.stop(); server = null }

    private fun local(url: String) = "/$key?u=" + encode(url)

    private fun answer(r: Request, reply: Reply) {
        val open = mapOf("Access-Control-Allow-Origin" to "*", "Access-Control-Allow-Headers" to "*", "Access-Control-Expose-Headers" to "*")
        if (r.path != "/$key") return reply.send(404, ByteArray(0), emptyMap())
        if (r.method == "OPTIONS") return reply.send(200, ByteArray(0), open)
        val url = parseForm(r.query)["u"]?.toHttpUrlOrNull() ?: return reply.send(400, ByteArray(0), open)
        val request = okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).apply {
            headers.forEach { (k, v) -> header(k, v) }
            r.headers["range"]?.let { header("Range", it) }
            if (r.method == "HEAD") head()
        }.build()
        http.newCall(request).execute().use { a ->
            val type = a.header("Content-Type").orEmpty()
            if (a.isSuccessful && r.method == "GET" && (type.contains("mpegurl", true) || a.request.url.encodedPath.endsWith(".m3u8", true))) {
                val text = rewrite(a.body.string(), a.request.url)
                return reply.send(200, text.toByteArray(), open + ("Content-Type" to "application/x-mpegURL"))
            }
            val kept = listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges").mapNotNull { k -> a.header(k)?.let { k to it } }
            val out = reply.start(a.code, open + kept)
            if (r.method != "HEAD") a.body.byteStream().copyTo(out, 64 * 1024)
        }
    }

    /** Points every address in an HLS playlist back at this relay. */
    internal fun rewrite(text: String, base: HttpUrl): String = text.lineSequence().joinToString("\n") { line ->
        when {
            line.isBlank() -> line
            line.startsWith("#") -> uri.replace(line) { m -> base.resolve(m.groupValues[1])?.let { "URI=\"${local(it.toString())}\"" } ?: m.value }
            else -> base.resolve(line.trim())?.let { local(it.toString()) } ?: line
        }
    }

    private companion object { val uri = Regex("URI=\"([^\"]+)\"") }
}

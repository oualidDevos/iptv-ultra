package ultra.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import ultra.core.Source
import ultra.core.isHomeAddress
import ultra.core.SourceType

/**
 * Shows a web page on the home network where something can be typed on a phone, for a TV that only has a remote.
 * The address ends in a random code, so that only someone who sees the TV can use it.
 */
abstract class PhonePage(maxBody: Int = 64 * 1024) {
    private val code = List(5) { "abcdefghjkmnpqrstuvwxyz23456789".random(random) }.joinToString("")
    private val server = LocalServer(8899, maxBody, ::answer)
    val port get() = server.port
    val path get() = "/$code"

    fun stop() = server.stop()

    private fun answer(r: Request, reply: Reply) {
        val html = when {
            r.path == "$path/copy" && r.method == "POST" -> {
                val problem = receive(r.body)
                return reply.send(if (problem == null) 200 else 400, problem.orEmpty().toByteArray(), mapOf("Content-Type" to "text/plain; charset=utf-8"))
            }
            r.path != path -> return reply.send(404, ByteArray(0), emptyMap())
            r.method == "POST" -> {
                val f = parseForm(r.body)
                val problem = submit(f)
                if (problem == null) phoneHtml("<h1>${esc(done)}</h1><p>${esc(tr("You can close this page."))}</p>") else form(f, problem, r)
            }
            else -> form(emptyMap(), "", r)
        }
        reply.send(200, html.toByteArray(), mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store"))
    }

    /** Takes a whole backup from the app on another device. Says what went wrong, or null. */
    protected open fun receive(body: String): String? = tr("This page can't take a copy.")
    internal open fun above(r: Request) = ""
    /** Says what went wrong, or null. */
    protected abstract fun submit(f: Map<String, String>): String?
    protected abstract fun fields(f: Map<String, String>): String
    protected abstract val title: String
    protected abstract val done: String
    protected abstract val button: String
    protected abstract val wait: String

    protected fun field(f: Map<String, String>, name: String, label: String) =
        """<label>${esc(label)}<input name="$name" type="text" value="${esc(f[name].orEmpty())}" dir="ltr" autocapitalize="none" autocorrect="off" autocomplete="off" spellcheck="false"></label>"""

    private fun form(f: Map<String, String>, problem: String, r: Request) = phoneHtml(
        """${above(r)}<h1>${esc(title)}</h1>
${if (problem.isBlank()) "" else """<p class="problem" role="alert">${esc(problem)}</p>"""}
<form method="post" onsubmit="var b=document.getElementById('go');b.disabled=true;b.textContent=b.dataset.wait">
${fields(f)}
<button id="go" data-wait="${esc(wait)}">${esc(button)}</button></form>""",
    )


    private companion object { val random = java.security.SecureRandom().let { s -> kotlin.random.Random(s.nextLong()) } }
}

/** A page for the browser of a phone. */
internal fun phoneHtml(body: String) = """<!DOCTYPE html><html lang="${Words.code}" dir="${if (Words.rtl) "rtl" else "ltr"}"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Iptv Ultra</title><style>
body{margin:0;background:#17181a;color:#f4f4f0;font:17px/1.4 system-ui,sans-serif}main{max-width:480px;margin:auto;padding:24px 20px 60px}
.bars{height:10px;background:linear-gradient(90deg,#e3c62b 0 16.6%,#27b9c2 0 33.3%,#3dae55 0 50%,#c646be 0 66.6%,#e0453a 0 83.3%,#4467db 0)}
h1{font-size:28px;margin:0 0 18px}label{display:block;color:#a9aba8;font-size:15px;margin:14px 0}
input:not([type=radio]){box-sizing:border-box;width:100%;margin-top:6px;padding:14px;font-size:17px;color:#f4f4f0;background:#232527;border:2px solid #323538;border-radius:6px}
input:focus-visible,button:focus-visible{outline:2px solid #f4f4f0}.kinds{display:flex;gap:18px}.kind{color:#f4f4f0;font-size:17px;padding:8px 0}
.problem{color:#e3c62b}a{color:#f4f4f0}p{color:#a9aba8}button{width:100%;padding:15px;font-size:17px;font-weight:700;border:0;border-radius:6px;background:#f4f4f0;color:#111213;margin-top:10px}button:disabled{opacity:.5}
.copy{display:block;text-align:center;padding:15px;font-weight:700;border-radius:6px;background:#f4f4f0;color:#111213;text-decoration:none}hr{border:0;border-top:2px solid #323538;margin:30px 0}
form:has([value=m3u]:checked) .xtream,form:has([value=xtream]:checked) .m3u{display:none}
</style></head><body><div class="bars"></div><main>$body</main></body></html>"""

/** Shown when the phone has no app that knows the link. Without it, the phone would look in the Play Store. */
internal fun needsApp(version: String) = """<p class="problem">${esc(tr("This phone has no Iptv Ultra, or an old one. Install version %s or newer, then come back to this page.", version))}</p>
<p><a href="https://raw.githubusercontent.com/oualidDevos/iptv-ultra/app/iptv-ultra.apk">${esc(tr("Download Iptv Ultra"))}</a></p>"""

/** Takes a playlist, or everything from the app on the phone. [add] and [copy] say what went wrong, or null. */
class PhoneEntry(private val copy: (String) -> String? = { null }, private val add: (Source) -> String?) : PhonePage(MAX_BACKUP) {
    override fun receive(body: String) = copy(body)

    /** Opens the app on the phone, which asks first and then sends everything to [receive]. */
    override fun above(r: Request): String {
        val to = r.headers["host"].orEmpty() + path
        if (!isHomeAddress(to)) return ""
        return """<h1>${esc(tr("Copy from this phone"))}</h1><p>${esc(tr("If Iptv Ultra is on this phone, send its playlists, favorites and settings to the TV."))}</p>${if (r.query == "old") needsApp("0.9") else ""}
<a class="copy" href="intent://copy?to=$to#Intent;scheme=iptvultra;package=io.github.oualiddevos.iptvultra;S.browser_fallback_url=${java.net.URLEncoder.encode("http://$to?old", "UTF-8")};end">${esc(tr("Copy everything"))}</a><hr>"""
    }

    override val title get() = tr("Add a playlist")
    override val done get() = tr("Playlist added")
    override val button get() = tr("Add playlist")
    override val wait get() = tr("Reading the playlist")

    override fun submit(f: Map<String, String>): String? {
        fun v(k: String) = f[k].orEmpty().trim()
        val xtream = v("type") != "m3u"
        val url = if (xtream) v("server") else v("link")
        if (url.isBlank()) return if (xtream) tr("Enter the server URL.") else tr("Enter the playlist address.")
        if (xtream && (v("user").isBlank() || v("pass").isBlank())) return tr("Enter the username and password from your provider.")
        val name = v("name").ifBlank { hostOf(url) }
        return add(if (xtream) Source("", name, SourceType.XTREAM, url, v("user"), v("pass")) else Source("", name, SourceType.M3U_URL, url, epgUrl = v("epg")))
    }

    override fun fields(f: Map<String, String>): String {
        val m3u = f["type"] == "m3u"
        fun kind(value: String, label: String, on: Boolean) = """<label class="kind"><input type="radio" name="type" value="$value" ${if (on) "checked" else ""}>${esc(label)}</label>"""
        return """<div class="kinds">${kind("xtream", "Xtream Codes", !m3u)}${kind("m3u", tr("M3U link"), m3u)}</div>
<div class="xtream">${field(f, "server", tr("Server URL, such as http://example.com:8080"))}${field(f, "user", tr("Username"))}${field(f, "pass", tr("Password"))}</div>
<div class="m3u">${field(f, "link", tr("Playlist address"))}${field(f, "epg", tr("TV guide address, XMLTV (optional)"))}</div>
${field(f, "name", tr("Name (optional)"))}"""
    }
}

const val MAX_BACKUP = 12_000_000
const val SUBTITLE_KEY_PAGE = "https://www.opensubtitles.com/en/consumers"

/** Takes the key for searching subtitles, with a login that is optional. */
class PhoneKey(private val save: (key: String, user: String, password: String) -> String?) : PhonePage() {
    override val title get() = tr("Subtitle search")
    override val done get() = tr("Subtitle search is ready")
    override val button get() = tr("Save")
    override val wait get() = tr("Checking the key")

    override fun submit(f: Map<String, String>) =
        if (f["key"].isNullOrBlank()) tr("Enter the key first.") else save(f["key"].orEmpty(), f["user"].orEmpty(), f["pass"].orEmpty())

    override fun fields(f: Map<String, String>) =
        """<p><a href="$SUBTITLE_KEY_PAGE" target="_blank" rel="noreferrer">${esc(tr("Get your key on opensubtitles.com"))}</a></p>
${field(f, "key", tr("OpenSubtitles API key"))}
<p>${esc(tr("Optional: your OpenSubtitles login, for more downloads per day."))}</p>
${field(f, "user", tr("Username"))}${field(f, "pass", tr("Password"))}"""
}

const val TMDB_KEY_PAGE = "https://www.themoviedb.org/settings/api"

/** Takes the key for movie information. */
class PhoneInfoKey(private val save: (String) -> String?) : PhonePage() {
    override val title get() = tr("Movie information")
    override val done get() = tr("Movie information is ready")
    override val button get() = tr("Save")
    override val wait get() = tr("Checking the key")

    override fun submit(f: Map<String, String>) = if (f["key"].isNullOrBlank()) tr("Enter the key first.") else save(f["key"].orEmpty())

    override fun fields(f: Map<String, String>) =
        """<p><a href="$TMDB_KEY_PAGE" target="_blank" rel="noreferrer">${esc(tr("Get your key on themoviedb.org"))}</a></p>${field(f, "key", tr("TMDB API key"))}"""
}

internal fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')

/** The dark squares of a QR code, by row. */
fun qr(text: String): List<BooleanArray> {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
    return List(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) } }
}

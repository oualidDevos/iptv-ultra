package ultra.app

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.*
import ultra.core.Source
import ultra.core.SourceType

/** The parts that talk to other devices at home, over real connections to this machine. */
class NetworkTest {
    private fun get(url: String, headers: Map<String, String> = emptyMap(), post: String? = null): Triple<Int, String, HttpURLConnection> {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        headers.forEach(c::setRequestProperty)
        if (post != null) { c.doOutput = true; c.outputStream.use { it.write(post.toByteArray()) } }
        return Triple(c.responseCode, (if (c.responseCode < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty(), c)
    }

    @Test fun takesAPlaylistFromAPhone() {
        val got = ArrayList<Source>()
        val entry = PhoneEntry { got += it; if (it.password == "bad") "Wrong <b>password</b>" else null }
        val base = "http://localhost:${entry.port}"
        assertEquals(404, get("$base/").first)
        assertContains(get(base + entry.path).second, "Xtream Codes")
        assertContains(get(base + entry.path, post = "type=xtream&server=&user=u&pass=p").second, "Enter the server URL.")
        val wrong = get(base + entry.path, post = "type=xtream&server=http%3A%2F%2Ftv.example%3A80&user=me%22&pass=bad").second
        assertContains(wrong, "Wrong &lt;b&gt;password"); assertContains(wrong, "me&quot;")
        assertContains(get(base + entry.path, post = "type=xtream&server=http%3A%2F%2Ftv.example%3A80&user=me&pass=a%2Bb+c%26").second, "Playlist added")
        assertEquals(Source("", "tv.example", SourceType.XTREAM, "http://tv.example:80", "me", "a+b c&"), got.last())
        entry.stop()
        assertFails { get(base + entry.path) }
    }

    @Test fun tellsFreezingFromWaiting() {
        val s = Stalls()
        // One wait of a few seconds is nothing, a long one is.
        assertFalse(s.see(true, 1_000)); assertFalse(s.see(true, 9_000)); assertFalse(s.see(false, 9_500))
        assertFalse(s.see(true, 20_000)); assertTrue(s.see(true, 32_500)); s.clear()
        // Many short ones are too, unless they are far apart or were asked for.
        fun waits(vararg at: Long) = at.map { val r = s.see(true, it); s.see(false, it + 500); r }.any { it }
        assertTrue(waits(100_000, 110_000, 130_000, 150_000)); s.clear()
        assertFalse(waits(200_000, 260_000, 310_000, 370_000, 430_000)); s.clear()
        listOf(500_000L, 510_000L, 520_000L, 530_000L, 540_000L).forEach { s.pardon(it); assertFalse(waits(it + 100)) }
    }

    @Test fun takesACopyFromAnotherDevice() {
        var got = ""
        val entry = PhoneEntry({ got = it; if (it == "bad") "Not a backup" else null }) { null }
        val at = "http://localhost:${entry.port}${entry.path}"
        val long = "x".repeat(200_000)
        assertEquals(200, get("$at/copy", post = long).first); assertEquals(long, got)
        assertEquals(400 to "Not a backup", get("$at/copy", post = "bad").let { it.first to it.second })
        assertEquals(404, get("http://localhost:${entry.port}/wrong/copy", post = "x").first)
        assertFalse("intent://" in get(at).second)
        assertContains(entry.above(Request("GET", "", "", mapOf("host" to "192.168.1.5:8899"), "")), "intent://copy?to=192.168.1.5:8899${entry.path}#Intent;scheme=iptvultra;")
        entry.stop()
    }

    @Test fun takesTheSubtitleKeyFromAPhone() {
        var got = ""
        val page = PhoneKey { k, u, p -> got = "$k,$u,$p"; if (k == "bad") "No" else null }
        val at = "http://localhost:${page.port}${page.path}"
        assertContains(get(at).second, SUBTITLE_KEY_PAGE)
        assertContains(get(at, post = "key=&user=&pass=").second, "Enter the key first."); assertEquals("", got)
        assertContains(get(at, post = "key=bad&user=&pass=").second, "role=\"alert\">No<")
        assertContains(get(at, post = "key=abc&user=me&pass=x").second, "Subtitle search is ready"); assertEquals("abc,me,x", got)
        page.stop()
    }

    @Test fun passesStreamsOnToAChromecast() {
        val origin = LocalServer { r, reply ->
            when {
                r.path == "/a/live.m3u8" -> reply.send(200, "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5,\nseg 1.ts?t=1&u=2\n".toByteArray(), mapOf("Content-Type" to "application/octet-stream"))
                r.path.startsWith("/a/seg") -> reply.send(206, "${r.headers["range"]} ${r.headers["referer"]} ${r.query}".toByteArray(), mapOf("Content-Range" to "bytes 1-2/9", "Content-Type" to "video/mp2t"))
                else -> reply.send(403, ByteArray(0), emptyMap())
            }
        }
        val relay = Relay()
        val list = get(relay.address("http://localhost:${origin.port}/a/live.m3u8", mapOf("Referer" to "http://r/"), "localhost")!!)
        assertEquals("*", list.third.getHeaderField("Access-Control-Allow-Origin"))
        assertEquals("application/x-mpegURL", list.third.contentType)
        val lines = list.second.lines()
        assertContains(lines[1], Regex("URI=\"/[^\"]+key.bin\""))
        val part = get("http://localhost:${relay.port}${lines[3]}", mapOf("Range" to "bytes=1-2"))
        assertEquals(206, part.first); assertEquals("bytes=1-2 http://r/ t=1&u=2", part.second); assertEquals("bytes 1-2/9", part.third.getHeaderField("Content-Range"))
        assertEquals(403, get(relay.address("http://localhost:${origin.port}/x", emptyMap(), "localhost")!!).first)
        assertEquals(404, get("http://localhost:${relay.port}/other?u=http://localhost").first)
        relay.stop(); origin.stop()
    }

    @Test fun everyTextIsTranslated() {
        val used = (File("src/main/kotlin/ultra/app").listFiles()!!.filter { it.name != "Words.kt" }.flatMap { f -> Regex("""tr\((?:if \([^)]*\) )?"((?:[^"\\]|\\.)*)"(?: else "((?:[^"\\]|\\.)*)")?""").findAll(f.readText()).flatMap { it.groupValues.drop(1) } } +
            listOf("Xtream", "OpenSubtitles", "Tmdb").joinToString("") { File("../core/src/main/kotlin/ultra/core/$it.kt").readText() }.let { t -> Regex("""Exception\("([^"]+)"""").findAll(t).map { it.groupValues[1] } } +
            Tab.entries.map { it.label } + listOf(ALL, FAVORITES, RECENT)).filter { it.isNotEmpty() }.map { it.replace("\\$", "$").replace("\\\"", "\"") }.toSet()
        assertTrue(used.size > 200)
        assertEquals(emptySet(), used - Words.all.keys)
        assertEquals(emptySet(), Words.all.keys - used - "expired")
        fun parts(s: String) = Regex("""%(\d\$)?(\.\d)?[sf%]""").findAll(s).map { it.value }.sorted().toList()
        Words.all.forEach { (en, t) -> assertEquals(parts(en), parts(t.first), en); assertEquals(parts(en), parts(t.second), en) }
    }
}

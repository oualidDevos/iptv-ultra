package ultra.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import ultra.app.Words
import ultra.core.*

class DesktopTest {
    @Test fun `every text has a translation`() {
        val used = File("src/main/kotlin").walk().filter { it.extension == "kt" && it.name != "Texts.kt" }.flatMap { f ->
            // The texts inside t(...), also where one of two is chosen.
            val s = f.readText()
            Regex("""\bt\((?:if \([^"]*?\) )?"((?:[^"\\]|\\.)*)"(?: else(?: if \([^"]*?\))? "((?:[^"\\]|\\.)*)")?(?: else "((?:[^"\\]|\\.)*)")?""").findAll(s).flatMap { it.groupValues.drop(1) }
        }.filter { it.isNotEmpty() }.map { it.replace("\\\$", "$").replace("\\\"", "\"") }.toSet()
        assertTrue(used.size > 100, "found only ${used.size}")
        val before = Words.code
        Words.use("fr")
        val missing = used.filter { it !in more && ultra.app.tr(it) == it && it !in setOf("Guide", "Description", "Volume", "Pause", "Playlists") }
        Words.use(before)
        assertEquals(emptyList(), missing)
    }

    @Test fun `languages are compared by what they mean`() {
        assertTrue(sameLanguage("fre", "fr")); assertTrue(sameLanguage("fra", "fr")); assertTrue(sameLanguage("ara", "ar"))
        assertTrue(!sameLanguage("", "")); assertTrue(!sameLanguage("eng", "fr"))
    }

    @Test fun `a plain stream goes first for channels of an account`() {
        val c = Item("xl|1", "A", "http://h/live/u/p/1.m3u8", fallbackUrl = "http://h/live/u/p/1.ts")
        assertEquals(listOf(c.fallbackUrl, c.url), addresses(c))
        assertEquals(listOf("http://h/a.m3u8"), addresses(Item("x", "A", "http://h/a.m3u8")))
    }

    @Test fun `the store keeps what it is given`() {
        val dir = Files.createTempDirectory("ultra").toFile()
        try {
            val s = Store(dir)
            s.save(UserState(language = "ar")); assertEquals("ar", Store(dir).user().language)
            val m3u = File(dir, "list.m3u").apply { writeText("#EXTM3U\n#EXTINF:-1 group-title=\"G\",One\nhttp://h/1.ts\n") }
            s.importFile("a", m3u)
            assertEquals("One", s.fetchLibrary(Source("a", "A", SourceType.M3U_FILE)).live.single().name)
            assertEquals("One", s.library("a")!!.live.single().name)
            val sub = File(dir, "x.srt").apply { writeBytes("1\r\n00:00:01,000 --> 00:00:02,000\r\nUn été chaud\r\n".toByteArray(Charsets.ISO_8859_1)) }
            assertTrue("été" in s.keepSubtitles("a", "f", sub).readText()); assertTrue(s.subtitles("a", "f") != null)
            assertFailsWith<java.io.IOException> { s.keepSubtitles("a", "f", m3u) }
            s.delete("a"); assertEquals(null, s.library("a"))
        } finally { dir.deleteRecursively() }
    }
}

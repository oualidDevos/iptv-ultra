package ultra.core

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.*

class CoreTest {
    private fun m3u(s: String, base: String = "") = M3u.parse(s.trimIndent().reader().buffered(), base)

    @Test fun readsAttributesCommasAndHeaders() {
        val lib = m3u("""
            #EXTM3U url-tvg="http://a/g.xml.gz,http://b/h.xml"
            #EXTINF:-1 tvg-id="one.uk" tvg-logo="http://l/1.png" group-title="News, UK",News One, HD
            #EXTVLCOPT:http-user-agent=Agent 1
            http://h/one
            #EXTINF:-1,Two
            #EXTGRP:Sport
            http://h/two.m3u8|Referer=http%3A%2F%2Fx%2F&User-Agent=Z
            relative/three.ts
        """, "http://base/list/p.m3u")
        assertEquals(listOf("http://a/g.xml.gz", "http://b/h.xml"), lib.epgUrls)
        val (a, b, c) = lib.live
        assertEquals("News One, HD", a.name); assertEquals("News, UK", a.group); assertEquals("Agent 1", a.headers["User-Agent"])
        assertEquals("Sport", b.group); assertEquals("http://h/two.m3u8", b.url)
        assertEquals(mapOf("Referer" to "http://x/", "User-Agent" to "Z"), b.headers)
        assertEquals("http://base/list/relative/three.ts", c.url); assertEquals("three.ts", c.name); assertTrue(c.headers.isEmpty())
        assertEquals(listOf(1, 2, 3), lib.live.map { it.number })
    }

    @Test fun sortsFilmsAndEpisodes() {
        val lib = m3u("""
            #EXTM3U
            #EXTINF:-1 group-title="Films",A Film (2020)
            http://h/movie/u/p/1.mkv
            #EXTINF:-1 group-title="Shows",My Show S01 E02
            http://h/series/u/p/3.mp4
            #EXTINF:-1 group-title="Shows",My Show S01E01
            http://h/series/u/p/2.mp4
        """)
        assertEquals(1, lib.movies.size); assertEquals(0, lib.live.size)
        assertEquals("My Show", lib.series.single().name)
        assertEquals(listOf(1, 2), lib.series.single().episodes.map { it.number })
    }

    @Test fun duplicateChannelsGetDifferentIds() {
        val lib = m3u("#EXTM3U\n#EXTINF:-1,A\nhttp://h/1\n#EXTINF:-1,A\nhttp://h/2")
        assertEquals(2, lib.live.map { it.id }.toSet().size)
    }

    @Test fun readsGuideTimes() {
        assertEquals(1798398000000 - 3_600_000, Xmltv.time("20261227190000 +0100"))
        assertEquals(1798398000000, Xmltv.time("20261227190000"))
        assertNull(Xmltv.time("soon"))
    }

    @Test fun readsZippedGuideForWantedChannelsOnly() {
        val xml = """<?xml version="1.0"?><!DOCTYPE tv SYSTEM "xmltv.dtd"><tv>
            <channel id="c1"><display-name>News One</display-name></channel><channel id="c2"><display-name>Other</display-name></channel>
            <programme start="20261227190000 +0000" channel="c1"><title>A &amp; B</title><desc>x</desc></programme>
            <programme start="20261227200000 +0000" stop="20261227210000 +0000" channel="c1"><title>C</title></programme>
            <programme start="20261227200000 +0000" stop="20261227210000 +0000" channel="c2"><title>D</title></programme></tv>"""
        val zip = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(xml.toByteArray()) } }.toByteArray()
        val t = Xmltv.time("20261227190000")!!
        val g = Xmltv.parse(zip.inputStream(), setOf("newsone"), t - 1, t + 86_400_000)
        assertEquals(setOf("newsone"), g.keys)
        val list = g.forItem(Item("x", "News One", ""))
        assertEquals("A & B", list.at(t + 60_000)?.title)
        assertEquals("C", list.at(t + 3_600_000)?.title)
        assertEquals("C", list.after(t)?.title)
        assertNull(list.at(t + 7_200_000))
    }

    private val answers = mapOf(
        "" to """{"user_info":{"auth":1,"status":"Active","exp_date":"1800000000"}}""",
        "get_live_categories" to """[{"category_id":"5","category_name":"News"}]""",
        "get_live_streams" to """[{"num":7,"name":"N","stream_id":12,"stream_icon":null,"category_id":5,"epg_channel_id":"n.uk"}]""",
        "get_vod_streams" to """[{"name":"F","stream_id":"3","container_extension":"mkv"}]""",
        "get_series" to """[{"series_id":9,"name":"S","cover":"c"}]""",
        "get_vod_info&vod_id=3" to """{"info":{"plot":"","description":"About F","genre":"Drama","cast":"X, Y","rating":"7.4","releasedate":"2020-02-01","duration":"01:45:10","backdrop_path":["http://b/1.jpg"]}}""",
        "get_series_info" to """{"info":[],"episodes":{"1":[{"id":"88","episode_num":"2","title":"B","season":1,"info":[]},{"id":"87","episode_num":1,"title":"A","season":1,"info":{"plot":"First","duration_secs":2400}}]}}""",
    )
    private fun xtream(a: Map<String, String> = answers) = Xtream("h:80/", "me", "p w", object : Fetch {
        override fun <T> open(url: String, use: (java.io.InputStream) -> T): T {
            val action = Regex("action=(.+)").find(url)?.groupValues?.get(1).orEmpty().substringBefore("&series_id")
            return use((a[action] ?: throw java.io.IOException("404")).byteInputStream())
        }
    })

    @Test fun readsXtreamAccount() {
        val x = xtream()
        assertEquals(1800000000000, x.account().expires)
        val lib = Library(x.channels(), x.movies(), x.series())
        assertEquals("http://h:80/live/me/p%20w/12.m3u8", lib.live.single().url)
        assertEquals("News", lib.live.single().group); assertEquals("", lib.live.single().logo)
        assertEquals("http://h:80/movie/me/p%20w/3.mkv", lib.movies.single().url)
        val (about, episodes) = x.series(lib.series.single())
        assertEquals(Details(), about)
        assertEquals(listOf("A", "B"), episodes.map { it.item.name })
        assertEquals("First" to "40 min", episodes[0].about to episodes[0].length)
        assertEquals("xs|9", episodes[0].item.seriesId)
        assertEquals(Details("About F", "Drama", "X, Y", "", "2020-02-01", "7.4", "1 h 45 min", "http://b/1.jpg"), x.movie(lib.movies.single()))
    }

    @Test fun readsSubtitleFiles() {
        val srt = Subtitles.parse("\uFEFF1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n00:01:00,000 --> 00:01:02,000\r\nBye")
        assertEquals(listOf(Cue(1500, 3000, "Hello\nthere"), Cue(60_000, 62_000, "Bye")), srt)
        assertEquals("Hello\nthere", srt.textAt(1500)); assertEquals("", srt.textAt(3000))
        assertEquals(listOf(Cue(61_000, 62_500, "Hi")), Subtitles.parse("WEBVTT\n\n01:01.000 --> 01:02.500 align:start\nHi\n"))
        assertEquals(listOf(Cue(1200, 3000, "One, two\nthree")), Subtitles.parse("[Events]\nDialogue: 0,0:00:01.20,0:00:03.00,Main,,0,0,0,,{\\i1}One, two\\Nthree"))
        val arabic = "مرحبا بك في البيت"
        assertEquals(arabic, Subtitles.decode(arabic.toByteArray(charset("windows-1256"))))
        assertEquals(arabic, Subtitles.decode(arabic.toByteArray()))
        assertEquals("Ça a été", Subtitles.decode("Ça a été".toByteArray(charset("windows-1252"))))
    }

    @Test fun readsTitlesFromProviderNames() {
        fun w(s: String) = OpenSubtitles.wanted(s)
        assertEquals(Wanted("The Matrix", "1999"), w("FR - The Matrix (1999) [4K]"))
        assertEquals(Wanted("Blade Runner 2049", "2017"), w("|EN| Blade Runner 2049 (2017)"))
        assertEquals(Wanted("1917", ""), w("1917")); assertEquals(Wanted("1917", "2019"), w("4K - 1917 2019 MULTI HDR"))
        assertEquals(Wanted("Amélie"), w("[VOSTFR] Amélie 1080p")); assertEquals(Wanted("UP"), w("UP")); assertEquals(Wanted("X-Men"), w("X-Men"))
        assertEquals(Wanted("Dark", "", 1, 3), w("DE: Dark S01 E03 Gestern")); assertEquals(Wanted("الرسالة", "1976"), w("AR - الرسالة (1976)"))
    }

    @Test fun searchesOpenSubtitles() {
        val sent = ArrayList<String>()
        var code = 200
        fun client(s: Session? = null) = OpenSubtitles("k", "A v1", s) { method, url, h, body ->
            sent += "$method $url ${h["Api-Key"]} ${h["Authorization"]} $body"
            Answer(code, when {
                "/login" in url -> """{"token":"T","base_url":"vip-api.opensubtitles.com","status":200}"""
                "/download" in url -> """{"link":"https://x/f.srt","remaining":4}"""
                "year=" in url -> """{"data":[]}"""
                else -> """{"data":[{"attributes":{"language":"fr","release":"A","download_count":3,"hearing_impaired":true,"files":[{"file_id":7}]}},{"attributes":{"language":"fr","release":null,"download_count":9,"files":[{"file_id":8,"file_name":"b.srt"}]}},{"attributes":{"files":[]}}]}"""
            })
        }
        val list = client().search(Wanted("Harbour Lights", "2020", 1, 2), "fr")
        assertEquals(listOf(Found(8, "fr", "b.srt", 9, false), Found(7, "fr", "A", 3, true)), list)
        assertEquals("GET https://api.opensubtitles.com/api/v1/subtitles?episode_number=2&languages=fr&query=harbour+lights&season_number=1&year=2020 k null null", sent[0])
        val s = client().login("u", "p")
        assertEquals(Session("T", "vip-api.opensubtitles.com"), s)
        assertEquals("https://x/f.srt" to 4, client(s).download(list[0]))
        assertEquals("""POST https://vip-api.opensubtitles.com/api/v1/download k Bearer T {"file_id":8,"sub_format":"srt"}""", sent.last())
        fun problem(c: Int, f: () -> Unit): String { code = c; return assertFailsWith<LoginException> { f() }.message!! }
        assertContains(problem(403) { client().search(Wanted("a"), "fr") }, "key")
        assertContains(problem(406) { client().download(list[0]) }, "today"); assertContains(problem(401) { client().download(list[0]) }, "anonymous")
        code = 401; assertFailsWith<OpenSubtitles.SessionOver> { client(s).download(list[0]) }
    }

    @Test fun findsPastProgrammes() {
        fun b(s: String) = java.util.Base64.getEncoder().encodeToString(s.toByteArray())
        fun row(t: String, start: Long, at: String) = """{"title":"${b(t)}","description":"${b("About $t")}","start":"$at","end":"x","start_timestamp":"$start","stop_timestamp":"${start + 1800}"}"""
        val now = 1_798_398_000L
        val x = xtream(mapOf("get_simple_data_table&stream_id=12" to """{"epg_listings":[${row("Old", now - 200_000, "2026-12-25 12:26:40")},${row("Été", now - 7200, "2026-12-27 18:00:00")},${row("Later", now - 3600, "2026-12-27 19:00:00")},${row("On now", now - 60, "2026-12-27 19:59:00")}]}"""))
        val list = x.archive(Item("xl|12", "N", "u", archiveDays = 1), now * 1000)
        assertEquals(listOf("Later", "Été"), list.map { it.programme.title })
        assertEquals("http://h:80/timeshift/me/p%20w/30/2026-12-27:18-00/12.ts", list[1].item.url)
        assertEquals("About Été", list[1].programme.about)
    }

    @Test fun copesWithOddServers() {
        val groups = "get_vod_categories" to """[{"category_id":"1","category_name":"A"},{"category_id":2,"category_name":"B"}]"""
        fun film(id: Int, g: Int = 1) = """{"stream_id":$id,"name":"F$id","category_id":"$g"}"""
        fun ids(vararg p: Pair<String, String>) = xtream(mapOf(*p)).movies().map { it.id to it.group }
        val both = listOf("xm|1" to "A", "xm|2" to "B")
        // Whole list empty, or refused: asked for by group, and a film in two groups is kept once.
        val parts = arrayOf("get_vod_streams&category_id=1" to "[${film(1)}]", "get_vod_streams&category_id=2" to "[${film(2, 2)},${film(1)}]")
        assertEquals(both, ids(groups, "get_vod_streams" to "[]", *parts))
        assertEquals(both, ids(groups, *parts))
        assertEquals(both, ids(groups, "get_vod_streams" to """{"0":${film(1)},"1":${film(2, 2)}}"""))
        assertEquals(both, ids(groups, "get_vod_streams" to "\uFEFF<br />Warning: x\n[${film(1)},${film(2, 2)}]"))
        assertEquals(both, ids(groups, "get_vod_streams" to "[${film(1)},${film(2, 2)},{\"stream_id\":3,"))
        // Nothing there is not a failure, but a refusal is.
        assertEquals(emptyList(), ids("get_vod_streams" to "[]"))
        assertFailsWith<java.io.IOException> { ids(groups) }
    }

    @Test fun explainsBadLogins() {
        assertFailsWith<LoginException> { xtream(mapOf("" to """{"user_info":{"auth":0}}""")).account() }
        assertFailsWith<LoginException> { xtream(mapOf("" to "<html>")).account() }
        assertFailsWith<LoginException> { xtream(mapOf("" to """{"user_info":{"auth":1,"status":"Expired"}}""")).account() }
        assertFailsWith<java.io.IOException> { xtream(emptyMap()).account() }
    }

    @Test fun splitsPastedLinks() {
        assertEquals(Triple("http://h:80", "a", "b"), Xtream.fromLink("http://h:80/get.php?username=a&password=b&type=m3u_plus"))
        assertNull(Xtream.fromLink("http://h/list.m3u"))
    }

    @Test fun findsNamesAndWhatToContinue() {
        assertEquals(listOf("A Winter in Fès", "أفلام"), listOf("A Winter in Fès", "أفلام", "Low Tide").let { l -> Names(l) { it }.run { find("FES winter") + find("افلام") } })
        val names = Names(listOf("News One", "Sport", "Kids")) { it }
        assertEquals(listOf("Sport", "News One"), names.found("sport") { if (it == "News One") "Sports" else "Other" }) // by name first, then by category
        assertEquals(listOf("News One"), names.find("n", 1)); assertFailsWith<IllegalStateException> { names.find("x", check = { error("enough") }) }
        fun ep(n: Int) = Item("e$n", "E$n", "u", Kind.EPISODE, seriesId = "s1")
        val s = UserState(listOf(Source("s", "S", SourceType.TEST))).remember(Item("f", "F", "u", Kind.MOVIE), 50_000, 100_000, 1).remember(ep(2), 50_000, 100_000, 3).remember(ep(1), 50_000, 100_000, 2)
        assertEquals(listOf("f"), s.filmsToContinue().map { it.item.id })
        assertEquals(listOf("e2"), s.episodesToContinue().map { it.item.id })
    }

    @Test fun marksWatchedAndFindsTheNextEpisode() {
        val all = List(4) { Episode(1, it + 1, Item("e$it", "E$it", "u", Kind.EPISODE)) }
        var s = UserState(listOf(Source("s", "S", SourceType.TEST)))
        assertEquals("e0", s.nextEpisode(all)?.item?.id)
        s = s.remember(all[0].item, 50, 100, 1).watched("e1").remember(all[1].item, 97, 100, 2)
        assertTrue(s.isFinished("e1")); assertEquals("e2", s.nextEpisode(all)?.item?.id)
        s = s.watched("e0"); assertEquals("e0", s.nextEpisode(all)?.item?.id)
        s = s.finish(all.map { it.item.id }, true); assertNull(s.position("e0")); assertEquals("e0", s.nextEpisode(all)?.item?.id)
        s = s.finish(listOf("e3"), false); assertEquals("e3", s.nextEpisode(all)?.item?.id)
        s = s.remember(all[2].item, 50, 100, 3); assertFalse(s.isFinished("e2")) // started again
    }

    @Test fun suggestsFromWhatWasWatched() {
        fun t(id: String, name: String, group: String, genre: String = "", rating: Float = 6f) = Title(id, name, group, genre, rating)
        val all = List(20) { t("a$it", "FR - Action film ${'A' + it}", "FR | ACTION") } + List(20) { t("c$it", "FR - Comedie ${'A' + it}", "FR | COMEDIE") } + List(60) { t("x$it", "TR - Dizi ${'A' + it % 26} ${it / 26}", "TR | AKSIYON") } +
            listOf(t("m1", "FR - Matrix (1999)", "FR | ACTION"), t("m2", "FR - Matrix Reloaded (2003)", "FR | 2003"), t("m1b", "FR - Matrix (1999) [4K]", "FR | 4K"), t("top", "FR - Le meilleur", "FR | ACTION", rating = 9f))
        val p = Taste(all).picks(listOf("m1"), emptyList(), emptySet(), 1)
        val (why, like) = p.because.single()
        assertEquals("m1", why); assertEquals("m2", like[0]); assertEquals("top", like[1])
        assertTrue("m1b" !in like + p.forYou && "m1" !in like + p.forYou); assertTrue((like + p.forYou).none { it.startsWith("x") || it.startsWith("c") })
        // Genres work across categories, and nothing is made up when there is nothing to go by.
        val flat = List(30) { t("g$it", "Film ${'A' + it % 26}${it / 26}", "Movies", if (it % 3 == 0) "Horror, Drama" else "Comedy") }
        val l = Taste(flat).like("g0"); assertEquals(9, l.size); assertTrue(l.all { it.drop(1).toInt() % 3 == 0 })
        assertEquals(Picks(), Taste(flat.map { it.copy(genre = "") }).picks(listOf("g0"), emptyList(), emptySet(), 1))
        assertEquals(l, Taste(flat).like("g0", "Comedy")) // the list already says what it is
        // Large playlists have to stay quick, also on a slow TV box.
        val big = List(60_000) { t("b$it", "FR - Titre numero $it (20${10 + it % 15})", "FR | Groupe ${it % 200}", "Genre ${it % 17}, Genre ${it % 11}") }
        val began = System.nanoTime(); assertTrue(Taste(big).picks(List(12) { "b${it * 37}" }, emptyList(), emptySet(), 1).forYou.size == 20)
        println("60000 titles: ${(System.nanoTime() - began) / 1_000_000} ms")
    }

    @Test fun keepsWhatWasReallyWatched() {
        val e = Item("e1", "E", "u", Kind.EPISODE, seriesId = "s1"); val f = Item("f1", "F", "u", Kind.MOVIE)
        var s = UserState(listOf(Source("s", "S", SourceType.TEST))).remember(f, 1_000, 100_000, 1)
        assertTrue(s.watchedTitles().isEmpty()) // opened by mistake
        s = s.remember(f, 50_000, 100_000, 2).remember(e, 99_000, 100_000, 3)
        assertEquals(listOf("s1", "f1"), s.history.map { it.removePrefix("s/") }); assertEquals("s1", s.watchedTitles().first())
        assertTrue(s.without("s").history.isEmpty())
    }

    @Test fun addsABackupToWhatIsThere() {
        val phone = UserState(listOf(Source("a", "A", SourceType.XTREAM, "http://h", "u", "p"), Source("f", "F", SourceType.M3U_FILE), Source("g", "G", SourceType.M3U_FILE)), "f", language = "fr", subtitleKey = "k")
            .copy(currentSource = "a").toggleFavorite("c1").finish(listOf("m1"), true).withPin("1234", "x").let { it.copy(lockedGroups = setOf("a/Kids"), currentSource = "f") }
        val b = Backup.read(Backup(phone, mapOf("f" to "é")).write())!!
        assertEquals("é", b.files["f"]); assertNull(Backup.read("{}")); assertNull(Backup.read("#EXTM3U"))
        val empty = UserState().plus(b) { "new" }
        assertEquals(listOf("a", "f"), empty.state.sources.map { it.id }); assertEquals("fr", empty.state.language); assertEquals("f", empty.state.source?.id)
        val tv = UserState(listOf(Source("t", "Mine", SourceType.XTREAM, "http://h", "u", "p"), Source("f", "Other", SourceType.M3U_URL, "http://o"))).toggleFavorite("c2")
        val m = tv.plus(b) { "new" }
        assertEquals(listOf("t", "f", "new"), m.state.sources.map { it.id }); assertEquals(mapOf("f" to "new"), m.added)
        assertEquals(setOf("t/c1", "t/c2"), m.state.favorites); assertEquals(setOf("t/m1"), m.state.finished); assertEquals(setOf("t/Kids"), m.state.lockedGroups)
        assertTrue(m.state.checkPin("1234")); assertEquals("", m.state.language); assertEquals("k", m.state.subtitleKey)
    }

    @Test fun keepsPeopleApart() {
        val films = (1..2).map { Item("m$it", "M$it", "u", Kind.MOVIE) }
        var s = UserState(listOf(Source("a", "A", SourceType.XTREAM, "http://h", "u", "p"))).toggleFavorite("c1").watched("c1").remember(films[0], 50_000, 100_000, 1).finish(listOf("m9"), true)
        val before = s.personal
        s = s.add(Profile("2", "Sara", 1), Profile("1", "Me"))
        assertEquals("Me", s.person?.name); assertEquals(before, s.personal) // what was there stays with the first person
        s = s.switchTo("2"); assertEquals(Personal(), s.personal)
        s = s.toggleFavorite("c2").remember(films[1], 50_000, 100_000, 2)
        s = Backup.read(Backup(s).write())!!.state
        assertEquals(before, s.switchTo("1").personal); assertEquals(setOf("a/c2"), s.switchTo("1").switchTo("2").favorites)
        assertEquals(s, s.switchTo("2")); assertEquals(s, s.switchTo("nobody"))
        assertEquals(Personal(), s.without("a").switchTo("1").personal)
        // Removing the one who is using it goes to the other, and one person needs no profiles.
        s.removeProfile("2").let { assertEquals(before, it.personal); assertTrue(it.profiles.isEmpty() && it.person == null) }
        s.removeProfile("1").let { assertEquals(setOf("a/c2"), it.favorites); assertTrue(it.profiles.isEmpty()) }

        // To another device: with nothing on it, without profiles, and with some.
        fun ids() = { "new" }
        UserState().plus(Backup(s), ids()).state.let { assertEquals("Sara", it.person?.name); assertEquals(setOf("a/c2"), it.favorites); assertEquals(before, it.switchTo("1").personal) }
        val tv = UserState(listOf(Source("t", "T", SourceType.XTREAM, "http://h", "u", "p"))).toggleFavorite("c3")
        tv.plus(Backup(s), ids()).state.let { assertEquals(setOf("t/c2", "t/c3"), it.favorites); assertEquals(setOf("t/c1"), it.switchTo("1").favorites) }
        tv.add(Profile("2", "Omar"), Profile("1", "sara")).plus(Backup(s), ids()).state.let {
            assertEquals(listOf("sara", "Omar", "Me"), it.profiles.map { p -> p.name }); assertEquals(setOf("t/c2", "t/c3"), it.favorites)
            assertEquals("new", it.profiles.last().id); assertEquals(setOf("t/c1"), it.switchTo("new").favorites); assertEquals(emptySet(), it.switchTo("2").favorites)
        }
        // From a device without profiles, it goes to whoever is using this one.
        s.plus(Backup(tv), ids()).state.let { assertEquals(setOf("a/c2", "a/c3"), it.favorites); assertEquals(setOf("a/c1"), it.switchTo("1").favorites) }
    }

    @Test fun sendsCopiesOnlyToTheHomeNetwork() {
        listOf("192.168.1.5:8899/abcd2", "10.0.0.2:41000/abcde", "172.20.1.1:80/zzzzz").forEach { assertTrue(isHomeAddress(it), it) }
        listOf("8.8.8.8:8899/abcde", "172.32.0.1:80/abcde", "192.168.1.5:8899/", "evil.example:80/abcde", "192.168.1.5:80@evil.example/abcde", "192.168.1.5.evil.example:80/abcde").forEach { assertFalse(isHomeAddress(it), it) }
    }

    @Test fun remembersPlaybackAndPin() {
        val film = Item("f", "F", "u", Kind.MOVIE)
        var s = UserState(sources = listOf(Source("s", "S", SourceType.TEST)))
        s = s.remember(film, 50_000, 100_000, 1)
        assertEquals(50_000, s.position("f")?.at)
        assertNull(s.remember(film, 97_000, 100_000, 2).position("f"))
        s = s.withPin("1234", "salt").toggleFavorite("f")
        assertTrue(s.checkPin("1234")); assertFalse(s.checkPin("1235")); assertTrue(s.isFavorite("f"))
        s = s.copy(lockedGroups = setOf(s.key("Kids")))
        assertTrue(s.isLocked("Kids")); assertFalse(s.withoutPin().isLocked("Kids"))
        assertTrue(s.without("s").favorites.isEmpty())
    }
}

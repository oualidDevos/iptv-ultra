package ultra.app

import kotlinx.coroutines.launch
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import kotlin.test.*
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ultra.core.*

/** Drives the real screens, and saves what they look like to build/screens. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val time = 1798398000000L
    private val names = listOf("Atlas News", "Sport Un", "Canal Cuisine", "Kids Planet", "Ciné Nuit", "Radio Vue", "Docu Terre", "Musique 24", "Plein Air", "Retro TV")
    private val live = names.mapIndexed { i, n -> Item("c$i", n, "http://localhost:1/$i.m3u8", Kind.LIVE, listOf("News", "Sport", "Family")[i % 3], number = i + 1, epgId = "e$i") }
    private val titles = listOf("Evening headlines", "Match of the week", "The bread workshop", "Rockets and robots", "Night train", "Morning show", "Under the ice", "Live session")
    private val guide = live.mapIndexed { i, c ->
        var t = time - 3_600_000 - i * 420_000L
        epgKey(c.epgId) to List(20) { k -> val len = (30 + (i * 7 + k * 13) % 5 * 15) * 60_000L; Programme(t, t + len, titles[(i + k) % titles.size], "A sample description.").also { t += len } }
    }.toMap()
    private val films = listOf("The Long Harbour", "Paper Moons", "Signal Lost", "A Winter in Fès", "Two Bridges", "Low Tide").mapIndexed { i, n -> Item("m$i", n, "http://localhost:1/$i.mp4", Kind.MOVIE, "Drama") }
    private val series = listOf(Series("s1", "Harbour Lights", "Drama", episodes = List(4) { Episode(1, it + 1, Item("e$it", "Episode ${it + 1}", "http://localhost:1/e$it.mp4", Kind.EPISODE, seriesId = "s1"), "A sample description of this episode.", "42 min") }, plot = "A sample description of the series."))

    private fun start(tv: Boolean, empty: Boolean = false): Model {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(!tv)
        val app = RuntimeEnvironment.getApplication() as UltraApp
        val m = app.model
        rule.setContent { CompositionLocalProvider(LocalTv provides tv) { Root(m, null) } }
        rule.waitUntil(5000) { m.ready }
        if (!empty) rule.runOnIdle {
            m.show(UserState(listOf(Source("s", "My TV", SourceType.TEST))).toggleFavorite("c2").remember(films[1], 40_000, 100_000, 1), Library(live, films, series, updatedAt = 1), guide, time); m.tab = Tab.LIVE
        }
        return m
    }
    /** Also lets work that was handed back to the main thread run. */
    private fun wait(until: () -> Boolean) = rule.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); until() }

    /** With a dialog, there are two windows. */
    private fun shot0(name: String) = shot(name, rule.onNode(isDialog()))
    private fun shot(name: String, of: SemanticsNodeInteraction? = null) {
        rule.waitForIdle()
        val b = (of ?: rule.onRoot()).captureToImage().asAndroidBitmap()
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun phone() {
        val m = start(false)
        shot("phone-live")
        rule.onNodeWithText("Canal Cuisine").performClick()
        rule.runOnIdle { assertEquals("c2", m.playback.item?.id) }
        shot("phone-playing")
        rule.onNodeWithText("Guide").performClick(); shot("phone-guide")
        rule.onNodeWithText("Movies").performClick(); shot("phone-movies")
        rule.onAllNodesWithContentDescription("Paper Moons").onFirst().performClick()
        rule.runOnIdle { assertTrue(m.full); assertEquals("m1", m.playback.item?.id); assertTrue(m.canStep(1) && m.canStep(-1)) }
        shot("phone-player")
        rule.onNodeWithContentDescription("Next").performClick()
        rule.runOnIdle { assertEquals("m2", m.playback.item?.id); m.full = false }
        rule.onNodeWithContentDescription("The Long Harbour").performClick(); shot("phone-film")
        rule.runOnIdle { assertEquals("m0", m.openFilm?.id) }
        rule.onNodeWithContentDescription("Back to the list").performClick()
        rule.onNodeWithText("Series").performClick(); rule.onNodeWithContentDescription("Harbour Lights").performClick(); shot("phone-series")
        rule.onNodeWithText("Search").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("night"); rule.mainClock.advanceTimeBy(500); shot("phone-search")
        rule.runOnIdle { m.go(Tab.SETTINGS) }; shot("phone-settings")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun organise() {
        val m = start(false)
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Choose groups").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("spo")
        rule.onNodeWithText("Hide these 1").performClick()
        rule.runOnIdle { assertEquals(listOf("News", "Family"), m.groups); assertTrue(m.live.none { it.group == "Sport" }) }
        rule.onNode(hasSetTextAction()).performTextReplacement(""); shot("phone-groups")
        rule.onNodeWithText("Movies").performClick()
        rule.onNodeWithContentDescription("Sort").performClick(); shot("phone-sort")
        rule.onNodeWithText("A to Z").performClick()
        rule.runOnIdle { assertEquals("A Winter in Fès", m.films.first().name) }
        rule.onNodeWithContentDescription("Low Tide").performTouchInput { longClick() }
        rule.onNodeWithText("Favorites").performClick()
        rule.onNodeWithContentDescription("Low Tide").performClick()
        rule.onNodeWithText("Play").performClick()
        rule.onNodeWithContentDescription("More").performClick(); shot("phone-more")
        rule.onNodeWithText("Speed").performClick(); rule.onNodeWithText("1.5x").performClick()
        rule.runOnIdle { assertEquals(1.5f, m.playback.player.playbackParameters.speed) }
        rule.onNodeWithContentDescription("More").performClick(); rule.onNodeWithText("Sleep timer").performClick(); rule.onNodeWithText("Stop in 30 minutes").performClick()
        rule.runOnIdle { assertNotNull(m.sleepAt); m.sleepIn(0); m.full = false }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun arabicAndFrench() {
        val m = start(false)
        rule.runOnIdle { m.setLanguage("ar") }; shot("ar-live")
        rule.onNodeWithText("الدليل").performClick(); shot("ar-guide")
        rule.runOnIdle { m.openFilm = films[0] }; shot("ar-film")
        rule.runOnIdle { m.watch(films[0], films) }; shot("ar-player")
        rule.runOnIdle { m.full = false; m.go(Tab.SETTINGS) }; shot("ar-settings")
        rule.runOnIdle { m.setLanguage("fr") }; shot("fr-settings")
        rule.runOnIdle { m.openDownloads = true }; shot("fr-downloads")
        rule.runOnIdle { m.setLanguage(""); m.go(Tab.LIVE) }
        rule.onNodeWithText("Live").assertExists()
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun reminderAndSubtitles() {
        val m = start(false)
        rule.runOnIdle { m.tab = Tab.GUIDE }
        val next = guide.getValue("e0").first { it.start > time + 120_000 }
        rule.onAllNodesWithContentDescription(next.title).onFirst().performScrollTo().performClick(); shot("phone-remind")
        rule.onNodeWithText("Remind me").performClick()
        rule.runOnIdle { if (m.user.reminders.isEmpty()) m.toggleReminder(live[0], next); m.due = m.user.reminders.single() }
        val alarms = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.app.AlarmManager::class.java))
        assertEquals(1, alarms.scheduledAlarms.size)
        shot("phone-due")
        rule.onNodeWithText("Watch now").performClick()
        wait { m.playback.item?.id == "c0" }
        rule.runOnIdle { assertNull(m.due); m.toggleReminder(live[0], next); assertTrue(m.user.reminders.isEmpty()); assertEquals(0, alarms.scheduledAlarms.size) }
        // A subtitle file, opened while a film plays, moved, and found again the next time.
        val file = File.createTempFile("sub", ".srt").apply { writeText("1\n00:00:00,000 --> 00:01:00,000\nBonjour à tous") }
        rule.runOnIdle { m.watch(films[0], films) }; rule.waitForIdle()
        rule.runOnIdle { m.openSubtitles(android.net.Uri.fromFile(file)) }
        wait { m.cues.size == 1 || m.notice.isNotEmpty() }; assertEquals("", m.notice)
        wait { rule.onAllNodesWithText("Bonjour à tous").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Subtitles").performClick(); shot("phone-subtitles")
        rule.onNodeWithText("Timing of the subtitle file").performClick()
        rule.onNodeWithText("Later").performClick(); rule.onNodeWithText("0.5 seconds later").assertExists(); shot("phone-timing")
        rule.runOnIdle { m.play(films[1]) }; wait { m.cues.isEmpty() }
        rule.runOnIdle { m.play(films[0]) }; wait { m.cues.size == 1 }
        rule.runOnIdle { assertEquals(500, m.subtitleDelay); m.full = false }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun searchesForSubtitles() {
        val m = start(false)
        val files = LocalServer { _, reply -> reply.send(200, "1\n00:00:00,000 --> 00:01:00,000\nBonsoir".toByteArray(), emptyMap()) }
        val sent = java.util.Collections.synchronizedList(ArrayList<String>())
        (RuntimeEnvironment.getApplication() as UltraApp).store.ask = Ask { _, url, h, _ ->
            sent += url
            if (h["Api-Key"] != "good") Answer(403, "{}")
            else if ("/download" in url) Answer(200, """{"link":"http://localhost:${files.port}/f.srt","remaining":4}""")
            else Answer(200, """{"data":[{"attributes":{"language":"fr","release":"Harbour.Lights.S01E02.1080p.WEB","download_count":12345,"hearing_impaired":true,"files":[{"file_id":7}]}},{"attributes":{"language":"fr","release":"Harbour.Lights.S01E02.HDTV","download_count":310,"files":[{"file_id":8}]}}]}""")
        }
        rule.runOnIdle { m.openSeries = series[0]; m.watch(series[0].episodes[1].item) }
        rule.onNodeWithContentDescription("Subtitles").performClick(); rule.onNodeWithText("Search for subtitles").performClick(); shot("phone-nokey")
        rule.onNodeWithText("Set it up").performClick(); shot("phone-key")
        rule.onNodeWithContentDescription("OpenSubtitles API key").performTextInput("bad")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        wait { rule.onAllNodesWithText("OpenSubtitles did not accept the key.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("OpenSubtitles API key").performTextReplacement(" good ")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        wait { m.user.subtitleKey == "good" && !m.settingUpSubtitles }
        rule.runOnIdle { m.full = true }
        rule.onNodeWithContentDescription("Subtitles").performClick(); rule.onNodeWithText("Search for subtitles").performClick()
        wait { rule.onAllNodesWithText("Harbour.Lights.S01E02.HDTV").fetchSemanticsNodes().isNotEmpty() }
        assertContains(sent.last(), "episode_number=2&languages=en&query=harbour+lights&season_number=1")
        rule.onNodeWithText("Français").performClick()
        wait { "languages=fr" in sent.last() && rule.onAllNodesWithText("Harbour.Lights.S01E02.HDTV").fetchSemanticsNodes().isNotEmpty() }
        shot("phone-search-subtitles")
        rule.onNodeWithText("Harbour.Lights.S01E02.HDTV").performClick()
        wait { m.cues.singleOrNull()?.text == "Bonsoir" }
        rule.runOnIdle { assertEquals("fr", m.user.searchLanguage); m.full = false }
        files.stop()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvSubtitleKey() {
        val m = start(true)
        rule.runOnIdle { m.go(Tab.SETTINGS); m.settingUpSubtitles = true }; shot("tv-key")
        rule.runOnIdle { m.settingUpSubtitles = false; m.change { it.copy(subtitleKey = "good") }; m.watch(films[0], films) }
        (RuntimeEnvironment.getApplication() as UltraApp).store.ask = Ask { _, _, _, _ -> Answer(200, """{"data":[]}""") }
        rule.onNodeWithContentDescription("Subtitles").performClick(); rule.onNodeWithText("Search for subtitles").performClick()
        rule.mainClock.advanceTimeBy(500); shot("tv-search-subtitles");
        wait { rule.onAllNodes(hasText("Nothing found", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasText("English")).fetchSemanticsNodes().isNotEmpty() }
        shot("tv-search-subtitles")
        rule.runOnIdle { m.full = false }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun searchesInCategories() {
        val m = start(false)
        rule.runOnIdle { m.show(m.user.remember(series[0].episodes[1].item, 40_000, 100_000, 2), m.library, guide, time) }
        rule.onNodeWithText("Movies").performClick(); rule.onNodeWithContentDescription("Episode 2").assertDoesNotExist()
        rule.onNodeWithText("Series").performClick(); rule.onNodeWithText("Continue watching").assertExists(); shot("phone-series-list")
        rule.onAllNodesWithContentDescription("Harbour Lights").onFirst().performClick()
        rule.runOnIdle { assertEquals("e1", m.playback.item?.id); m.full = false; m.go(Tab.FILMS) }
        rule.onNodeWithContentDescription("Search in categories").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("fes"); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithContentDescription("A Winter in Fès").assertExists(); rule.onNodeWithContentDescription("Low Tide").assertDoesNotExist(); shot("phone-filter")
        rule.runOnIdle { m.go(Tab.LIVE) }
        rule.onNodeWithContentDescription("Search in categories").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("fam"); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("News").assertDoesNotExist(); rule.onNodeWithText("Canal Cuisine").assertExists(); shot("phone-filter-category")
        rule.onNodeWithText("Family").performClick()
        rule.runOnIdle { assertEquals("Family", m.group); assertEquals("", m.filter) }
        rule.onNodeWithText("Canal Cuisine").assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("docu"); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Nothing found").assertExists()
        rule.onNodeWithContentDescription("Close the search").performClick(); rule.onNodeWithText("Canal Cuisine").assertExists()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvSearchesInCategories() {
        val m = start(true)
        rule.onNodeWithText("Search in categories").performClick(); rule.mainClock.advanceTimeBy(300)
        rule.onNode(hasSetTextAction()).assertIsFocused().performTextInput("zzz"); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Nothing found").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("s"); rule.mainClock.advanceTimeBy(500)
        rule.onNode(hasSetTextAction()).assertIsFocused(); shot("tv-filter")
        rule.runOnIdle { m.go(Tab.SERIES) }; shot("tv-series-list")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun changesChannelOverThePicture() {
        val m = start(false)
        rule.runOnIdle { m.watch(live[0], live) }; shot("phone-live-full")
        rule.onNodeWithContentDescription("Channels").performClick(); shot("phone-channels")
        rule.onNodeWithText("Sport Un").performClick(); rule.runOnIdle { assertEquals("c1", m.playback.item?.id); assertTrue(m.full) }
        rule.onNodeWithText("All").performClick(); rule.onNodeWithText("Family").performClick(); rule.onNodeWithText("Canal Cuisine").assertExists()
        rule.runOnIdle { m.lastChannel(); assertEquals("c0", m.playback.item?.id); m.lastChannel(); assertEquals("c1", m.playback.item?.id); m.full = false }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvChannelsOverThePicture() {
        val m = start(true)
        rule.runOnIdle { m.watch(live[1], live) }; shot("tv-live-full"); rule.mainClock.advanceTimeBy(300)
        fun press(k: Key) { rule.onAllNodes(isFocused()).onFirst().performKeyInput { pressKey(k) }; repeat(4) { rule.mainClock.advanceTimeBy(200); rule.waitForIdle() } }
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.Enter); shot("tv-channels") // a click would leave the remote's focus behind
        rule.onNode(isFocused()).assert(hasText("Sport Un"))
        press(Key.DirectionDown); press(Key.Enter); rule.runOnIdle { assertEquals("c2", m.playback.item?.id) }
        press(Key.DirectionLeft); rule.onNode(isFocused()).assert(hasText("All")); shot("tv-channel-groups")
        press(Key.DirectionRight); press(Key.DirectionRight); rule.onNodeWithText("Atlas News").assertDoesNotExist()
        press(Key.DirectionRight); rule.runOnIdle { assertEquals("c1", m.playback.item?.id); m.full = false }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun watchedAndCopy() {
        val m = start(false)
        rule.runOnIdle { m.showSeries(series[0]) }
        rule.onAllNodesWithContentDescription("Mark as watched").onFirst().performClick(); shot("phone-watched")
        rule.onNodeWithText("Continue season 1, episode 2").assertExists()
        rule.onNodeWithText("Mark the season as watched").performClick(); rule.runOnIdle { assertTrue(m.user.isFinished("e3")) }
        rule.runOnIdle { m.go(Tab.FILMS); m.openFilm = films[0] }; rule.onNodeWithText("Mark as watched").performClick(); shot("phone-film-watched")
        rule.runOnIdle { m.openFilm = null }; rule.onNodeWithText("Watched").assertExists()
        // A copy goes to a page like the one a TV shows, and is taken back in there.
        var got = ""
        val tv = PhoneEntry({ got = it; null }) { null }
        val link = tv.above(Request("GET", "", "", mapOf("host" to "192.168.1.5:8899"), "")).substringAfter("href=\"").substringBefore('"')
        val open = android.content.Intent.parseUri(link, android.content.Intent.URI_INTENT_SCHEME)
        assertEquals("192.168.1.5:8899${tv.path}", open.data?.getQueryParameter("to")); assertEquals("iptvultra://copy", "${open.data?.scheme}://${open.data?.host}")
        assertNotNull(RuntimeEnvironment.getApplication().packageManager.resolveActivity(open.addCategory(android.content.Intent.CATEGORY_BROWSABLE), 0))
        rule.runOnIdle { m.offerCopy("8.8.8.8:80/abcde"); assertNull(m.copyTo); m.offerCopy("192.168.1.5:8899/abcde"); assertNotNull(m.copyTo) }; shot("phone-copy")
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { m.copyTo = "localhost:${tv.port}${tv.path}" }; rule.onNodeWithText("Copy").performClick()
        wait { m.copyTo == null }; assertEquals("Copied. Look at the TV.", m.notice); tv.stop()
        rule.runOnIdle { m.change { UserState() } }
        rule.runOnIdle { (RuntimeEnvironment.getApplication() as UltraApp).scope.launch { assertNull(m.takeBackup(got)) } }
        wait { m.user.sources.isNotEmpty() }
        rule.runOnIdle { assertTrue(m.user.isFavorite("c2") && m.user.isFinished("m0")); m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Save a backup").performScrollTo(); shot("phone-backup")
    }

    private fun suggestions(tv: Boolean): Model {
        val m = start(tv)
        val more = listOf("Storm Coast", "Night Ferry", "The Long Harbour 2", "Glass Desert", "Red Valley", "Quiet Hours", "Last Signal", "Iron Coast").mapIndexed { i, n -> Item("n$i", n, "http://localhost:1/n$i.mp4", Kind.MOVIE, if (i < 6) "Thriller" else "Comedy", genre = if (i < 5) "Thriller, Crime" else "Comedy", rating = 5f + i / 2) } + Item("n9", "Deep Water", "http://localhost:1/n9.mp4", Kind.MOVIE, "Thriller", genre = "Crime")
        rule.runOnIdle { m.show(m.user.remember(more.last(), 60_000, 100_000, 5), m.library.copy(movies = films + more), guide, time); m.go(Tab.FILMS) }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400)) // the pause before working them out
        wait { m.filmPicks.because.isNotEmpty() }
        return m
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun suggestsFilms() {
        val m = suggestions(false); shot("phone-suggestions")
        rule.onNodeWithText("Because you watched Deep Water").assertExists()
        rule.onAllNodesWithContentDescription("Night Ferry").onFirst().performClick(); rule.runOnIdle { assertEquals("n1", m.openFilm?.id) }
        wait { rule.onAllNodesWithText("More like this").fetchSemanticsNodes().isNotEmpty() }; shot("phone-more-like-this")
        rule.runOnIdle { m.openFilm = null; m.change { it.copy(suggestions = false) } }
        wait { m.filmPicks == Picks() }; rule.onNodeWithText("Because you watched Deep Water").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvSuggestsFilms() { suggestions(true); shot("tv-suggestions") }

    /** Stands in for the pictures and for TMDB. */
    private fun tmdb() {
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(RuntimeEnvironment.getApplication()).components {
            add(coil3.intercept.Interceptor { c -> coil3.request.SuccessResult(coil3.ColorImage(if ("w1280" in "${c.request.data}") 0xFF55708A.toInt() else 0xFF8A6A55.toInt(), 160, 90), c.request, coil3.decode.DataSource.MEMORY) })
        }.build())
        (RuntimeEnvironment.getApplication() as UltraApp).store.ask = Ask { _, url, _, _ ->
            if ("api_key=good" !in url) Answer(401, "{}")
            else if ("/search/" in url) Answer(200, """{"results":[{"id":5,"title":"${java.net.URLDecoder.decode(url.substringAfter("query=").substringBefore('&'), "UTF-8")}"}]}""")
            else Answer(200, """{"id":5,"overview":"A keeper returns to a harbour that has changed, and finds a letter nobody was meant to read.","genres":[{"name":"Drama"},{"name":"Mystery"}],"release_date":"2021-03-04","runtime":104,"vote_average":7.36,"poster_path":"/p.jpg","backdrop_path":"/b.jpg",
"credits":{"cast":[{"name":"Amal Idrissi","character":"Nora","profile_path":"/a.jpg"},{"name":"Jean Marchal","character":"The keeper"}],"crew":[{"job":"Director","name":"Lina Farouk"}]},"videos":{"results":[{"site":"YouTube","type":"Trailer","key":"abcdefghijk","iso_639_1":"en"}]},"recommendations":{"results":[{"title":"Red Valley"}]}}""")
        }
    }
    private fun home(tv: Boolean): Model {
        tmdb()
        val m = suggestions(tv)
        rule.runOnIdle {
            m.show(m.user.remember(series[0].episodes[1].item, 40_000, 100_000, 9).toggleFavorite("s1"), m.library.copy(movies = m.library.movies.mapIndexed { i, f -> f.copy(added = i + 1L) }), guide, time)
            m.go(Tab.HOME)
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        wait { m.feature != null && m.newFilms.size > 3 }
        return m
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun homeAndMovieInformation() {
        val m = home(false); shot("phone-home")
        rule.onNodeWithText("Continue watching").assertExists(); rule.onNodeWithText("On now").assertExists()
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.runOnIdle { m.settingUpInfo = true }; shot("phone-info-key")
        rule.onNodeWithContentDescription("TMDB API key").performTextInput("bad"); rule.onNodeWithText("Save").performScrollTo().performClick()
        wait { rule.onAllNodesWithText("TMDB did not accept the key.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("TMDB API key").performTextReplacement(" good "); rule.onNodeWithText("Save").performScrollTo().performClick()
        wait { m.user.tmdbKey == "good" && !m.settingUpInfo }
        rule.runOnIdle { m.go(Tab.HOME) }
        wait { rule.onAllNodes(hasText("A keeper", substring = true)).fetchSemanticsNodes().isNotEmpty() }; shot("phone-home-info")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        wait { m.filmPicks.because.firstOrNull()?.second?.first() == "n4" }
        rule.runOnIdle { m.open(films[0], films) }
        wait { rule.onAllNodesWithText("Trailer").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Rated 7.4", substring = true).assertExists(); shot("phone-film-info")
        rule.onNodeWithText("Trailer").performClick()
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity?.dataString)
        rule.runOnIdle { m.showSeries(series[0]); m.openFilm = null }; shot("phone-series-info")
        rule.runOnIdle { m.setLanguage("ar"); m.go(Tab.HOME) }; shot("ar-home"); rule.runOnIdle { m.setLanguage(""); m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Movie information").performScrollTo(); shot("phone-settings-info")
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvHome() {
        val m = home(true); rule.runOnIdle { m.change { it.copy(tmdbKey = "good") } }
        wait { rule.onAllNodes(hasText("A keeper", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }; shot("tv-home")
        fun press(k: Key) { rule.onAllNodes(isFocused()).onFirst().performKeyInput { pressKey(k) }; repeat(3) { rule.mainClock.advanceTimeBy(200); rule.waitForIdle() } }
        press(Key.DirectionDown); press(Key.DirectionDown); shot("tv-home-down")
        press(Key.Enter); rule.runOnIdle { assertEquals(Kind.LIVE, m.playback.item?.kind); assertTrue(m.full); m.full = false }
        rule.runOnIdle { m.open(films[0], films) }; wait { rule.onAllNodesWithText("Trailer").fetchSemanticsNodes().isNotEmpty() }; shot("tv-film-info")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun recordsAChannel() {
        // Packets of a stream whose clock runs a second in every ten.
        fun ts(k: Int) = ByteArray(188) { 0xff.toByte() }.also { p -> val c = k * 9000L; p[0] = 0x47; p[1] = 1; p[2] = 1; p[3] = 0x30; p[4] = 7; p[5] = 0x10; p[6] = (c shr 25).toByte(); p[7] = (c shr 17).toByte(); p[8] = (c shr 9).toByte(); p[9] = (c shr 1).toByte(); p[10] = 0; p[11] = 0 }
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val server = LocalServer { r, reply -> if (r.path.endsWith(".m3u8")) reply.send(404, ByteArray(0), emptyMap()) else { asked.incrementAndGet(); reply.send(200, (0 until 1300).fold(ByteArray(0)) { a, k -> a + ts(k) }, mapOf("Content-Type" to "video/mp2t")) } }
        val m = start(false)
        val c = live[0].copy(url = "http://localhost:${server.port}/a.m3u8", fallbackUrl = "http://localhost:${server.port}/a.ts")
        rule.runOnIdle { m.show(m.user, m.library.copy(live = listOf(c) + live.drop(1)), guide, time); m.record(c, Recorder.FOREVER) }
        rule.waitUntil(8000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(20); (m.recorder.busy.firstOrNull()?.size ?: 0) > 100_000 }; assertTrue(m.notice.startsWith("Recording "))
        rule.runOnIdle { m.watch(live[1], live) } // nothing says that the account allows one device only
        rule.runOnIdle { m.full = false; m.openDownloads = true }; shot("phone-recording")
        rule.onNodeWithContentDescription("Stop recording").performClick()
        rule.runOnIdle { val r = m.recorder.all.single(); assertTrue(r.end > 0 && r.size > 100_000); assertEquals(r.size, m.recorder.file(r).length()); m.watch(m.recorder.item(r)); assertEquals("rec|${r.id}", m.playback.item?.id); m.full = false }
        shot("phone-recorded")
        rule.onNodeWithContentDescription("Delete ", substring = true).performClick(); rule.runOnIdle { assertTrue(m.recorder.all.isEmpty()) }
        // Planned from the guide, and begun by the alarm.
        val next = guide.getValue("e0").first { it.start > time + 120_000 }
        val r = Reminder("s", c, next.copy(start = System.currentTimeMillis() + 600_000, end = System.currentTimeMillis() + 900_000))
        rule.runOnIdle { m.togglePlan(r); assertEquals(1, org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.size) }; shot("phone-planned")
        rule.runOnIdle { m.record(r) }; wait { m.recording(c) != null }
        rule.runOnIdle { assertTrue(m.user.plans.isEmpty()); m.recorder.delete(m.recorder.all.single().id); m.go(Tab.GUIDE) }
        rule.onAllNodesWithContentDescription(next.title).onFirst().performScrollTo().performClick(); shot("phone-guide-record")
        rule.onNodeWithText("Record").performClick(); rule.runOnIdle { assertEquals(next, m.user.plans.single().programme); m.togglePlan(m.user.plans.single()) }
        rule.runOnIdle { m.watch(c, listOf(c)) }; rule.onNodeWithContentDescription("Record").performClick(); shot("phone-record-choices")
        rule.onNodeWithText("Until I stop it").performClick(); wait { m.recording(c) != null }; shot("phone-player-recording")
        rule.runOnIdle { m.recorder.delete(m.recorder.all.single().id); m.playback.stop(); m.full = false }
        server.stop()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvWelcome() { start(true, empty = true); shot("tv-welcome") }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun phoneWelcome() { start(false, empty = true); shot("phone-welcome") }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun pinHidesGroups() {
        val m = start(false)
        rule.runOnIdle { m.setPin("1234"); m.toggleLock("Sport"); m.lock() }
        rule.onNodeWithText("Sport Un").assertDoesNotExist()
        rule.onNodeWithText("Sport").performClick()
        "1111".forEach { rule.onNode(hasText("$it") and hasAnyAncestor(isDialog())).performClick() }
        rule.runOnIdle { assertFalse(m.unlocked) }
        shot("phone-pin")
        "1234".forEach { rule.onNode(hasText("$it") and hasAnyAncestor(isDialog())).performClick() }
        rule.runOnIdle { assertTrue(m.unlocked); assertEquals("Sport", m.group) }
        rule.onNodeWithText("Sport Un").assertExists()
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun peopleHaveTheirOwnThings() {
        val m = suggestions(false)
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Add a person").performScrollTo().performClick(); rule.waitForIdle(); shot("phone-person")
        rule.onNodeWithContentDescription("Name").performTextInput("Sara"); rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals(listOf("Me", "Sara"), m.user.profiles.map { it.name }); assertTrue(m.user.isFavorite("c2")) }
        rule.onNodeWithText("Ask who is watching").performScrollTo(); shot("phone-people-settings")
        rule.runOnIdle { m.go(Tab.HOME) }; shot("phone-home-person")
        rule.onNodeWithContentDescription("Me, switch person").performClick(); shot("phone-who")
        rule.onNodeWithText("Sara").performClick()
        rule.runOnIdle { assertFalse(m.choosing || m.user.isFavorite("c2")); assertTrue(m.user.continueWatching().isEmpty()) }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        wait { m.filmPicks == Picks() }; rule.onNodeWithText("Continue watching").assertDoesNotExist(); shot("phone-home-sara")
        rule.runOnIdle { m.change { it.toggleFavorite("c5") }; m.askWho() }
        rule.onNodeWithText("Me").performClick()
        rule.runOnIdle { assertTrue(m.user.isFavorite("c2") && !m.user.isFavorite("c5")) }; rule.onNodeWithText("Continue watching").assertExists()
        // Another name, then only one person again.
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Me").performScrollTo().performClick(); rule.onNodeWithContentDescription("Name").performTextReplacement("Nadia"); rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals("Nadia", m.user.person?.name) }
        rule.onNodeWithContentDescription("Remove Sara").performScrollTo().performClick(); rule.onNodeWithText("Remove").performClick()
        rule.runOnIdle { assertTrue(m.user.profiles.isEmpty() && m.user.isFavorite("c2")) }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvAsksWhoIsWatching() {
        val m = start(true)
        rule.runOnIdle { m.addProfile("Sara", 3); m.addProfile("Youssef", 5); m.go(Tab.HOME); m.askWho() }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasText("Me")).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(isFocused()).onFirst().performKeyInput { pressKey(Key.DirectionRight) }; rule.waitForIdle(); shot("tv-who")
        rule.onAllNodes(isFocused()).onFirst().performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle { assertEquals("Sara", m.user.person?.name) }; shot("tv-home-sara")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun backStopsTheSound() {
        val m = start(false)
        fun back() { rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
        // A film ends, whichever way back is pressed.
        rule.runOnIdle { m.go(Tab.FILMS); m.watch(films[0], films) }; back()
        rule.runOnIdle { assertFalse(m.full); assertNull(m.playback.item); assertEquals(Tab.FILMS, m.tab); m.watch(films[0], films) }
        rule.onNodeWithContentDescription("Back").performClick(); rule.runOnIdle { assertNull(m.playback.item) }
        // A channel goes on in the Live page, where it can be seen, and ends when that is left.
        rule.runOnIdle { m.go(Tab.LIVE); m.watch(live[0], live) }; back()
        rule.runOnIdle { assertEquals("c0", m.playback.item?.id); assertFalse(m.full) }; back()
        rule.runOnIdle { assertNull(m.playback.item); assertEquals(Tab.HOME, m.tab) }
        // From anywhere else it opens full screen, and back ends it.
        rule.runOnIdle { m.go(Tab.SEARCH); m.open(live[1], live); assertTrue(m.full) }; back(); rule.runOnIdle { assertNull(m.playback.item) }
        // What was left playing by going to another page ends too.
        rule.runOnIdle { m.go(Tab.LIVE); m.play(live[0], live); m.go(Tab.HOME); assertNotNull(m.playback.item) }; back(); rule.runOnIdle { assertNull(m.playback.item) }
    }

    /** The TV and the phone are the same app here, connected over the real protocol. */
    private fun soon(until: () -> Boolean) = rule.waitUntil(10_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); until() }
    private fun paired(m: Model): Pair<RemoteControl, kotlinx.coroutines.Job> {
        val app = RuntimeEnvironment.getApplication() as UltraApp
        var said: String? = "nothing"
        rule.runOnIdle {
            app.host.show(true)
            val (to, key) = assertNotNull(app.host.offer()).substringAfter("://").split('#')
            app.scope.launch { said = app.control.pair("127.0.0.1:" + to.substringAfter(':'), key) }
        }
        soon { said != "nothing" }; assertNull(said)
        assertEquals(m.user.phones.single().key, m.user.tvs.single().key)
        val job = app.scope.launch { app.control.run(m.user.tvs.single()) }
        soon { app.control.view != null }
        return app.control to job
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvIsControlledByAPhone() {
        val m = start(true)
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Connect a phone").performScrollTo().performClick(); shot("tv-phones")
        val (c, job) = paired(m)
        rule.onNodeWithText("Phones that can control this TV").assertExists()
        rule.runOnIdle { c.type("nig") }
        soon { m.tab == Tab.SEARCH && c.view?.field?.text == "nig" }
        rule.runOnIdle { c.type("night") }
        soon { c.view?.field?.text == "night" }; rule.mainClock.advanceTimeBy(500); shot("tv-typed-by-phone")
        rule.onNode(hasSetTextAction()).assertTextContains("night")
        rule.runOnIdle { m.watch(live[0], live); c.send("channel", "up") }
        soon { c.view?.title == live[1].name && c.view?.live == true }
        rule.runOnIdle { c.send("home") }
        soon { m.tab == Tab.HOME && !m.full && m.playback.item == null }
        // A phone that was removed can't do anything.
        rule.runOnIdle { m.change { it.copy(phones = emptyList()) } }
        soon { c.view == null }
        rule.runOnIdle { job.cancel(); (RuntimeEnvironment.getApplication() as UltraApp).host.show(false) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun remoteOnThePhone() {
        val m = start(false)
        val (c, job) = paired(m)
        rule.runOnIdle { job.cancel(); m.go(Tab.HOME) }
        rule.onNodeWithContentDescription("Open the remote").performClick()
        soon { c.view != null }; shot("phone-remote")
        rule.runOnIdle { m.setLanguage("ar") }; shot("ar-remote"); rule.runOnIdle { m.setLanguage("") }
        rule.onNodeWithContentDescription("Close").assertExists()
        rule.runOnIdle { m.openRemote = false; m.offerRemote("8.8.8.8:80/abcde", Seal.newKey()) }; rule.waitForIdle()
        rule.runOnIdle { assertNull(m.pairWith); m.offerRemote("192.168.1.5:8898/abcde", Seal.newKey()) }; rule.waitForIdle()
        rule.onNodeWithText("Control the TV with this phone?").assertExists(); shot("phone-pair")
        rule.runOnIdle { m.pairWith = null; (RuntimeEnvironment.getApplication() as UltraApp).host.show(false) }
    }

    /** The phone's own state, apart from the app of the test, which is the TV. */
    private class Pocket(override var user: UserState) : PhoneSync.Kept {
        override fun take(from: UserState, next: UserState): Boolean { if (user !== from) return false; user = next; return true }
        fun change(f: (UserState) -> UserState) { user = f(user).stamped(user, System.currentTimeMillis()) }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun phoneAndTvInSync() {
        val m = start(true)
        val app = RuntimeEnvironment.getApplication() as UltraApp
        val (_, job) = paired(m)
        val phone = Pocket(m.user.copy(phones = emptyList(), favorites = emptySet()))
        fun tv() = phone.user.tvs.single()
        fun round(): PhoneSync.State? {
            var over = false
            rule.runOnIdle { job.cancel(); app.scope.launch { app.sync.round(tv(), phone); over = true } }
            soon { over }; return app.sync.state[tv().id]
        }
        // A phone that is only a remote gets nothing.
        phone.user = phone.user.copy(tvs = listOf(tv().copy(sync = SyncLink(on = true))))
        assertEquals(PhoneSync.State.REFUSED, round()); assertFalse(tv().sync.on)
        phone.user = phone.user.copy(tvs = listOf(tv().copy(sync = SyncLink(on = true, waiting = true))))
        assertEquals(PhoneSync.State.WAITING, round()); shot0("tv-share")
        rule.onNodeWithText("Yes, share").performClick(); rule.waitForIdle()
        rule.runOnIdle { m.change { it.toggleFavorite("c5") } }
        phone.change { it.toggleFavorite("c4").remember(films[0], 600_000, 6_000_000, System.currentTimeMillis()) }
        assertEquals(PhoneSync.State.DONE, round())
        rule.runOnIdle { assertTrue(m.user.isFavorite("c4")); assertEquals(600_000, m.user.positions[m.user.key(films[0].id)]?.at) }
        assertTrue(phone.user.isFavorite("c5")); assertTrue(tv().sync.last > 0)
        // What is taken away goes over as well.
        rule.runOnIdle { m.change { it.toggleFavorite("c4").finish(listOf(films[0].id), true) } }
        assertEquals(PhoneSync.State.DONE, round())
        assertFalse(phone.user.isFavorite("c4")); assertTrue(phone.user.isFinished(films[0].id)); assertNull(phone.user.positions[phone.user.key(films[0].id)])
        // Stopped on the TV.
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Phones").performScrollTo().performClick()
        rule.onNodeWithText("In sync with this TV").assertExists(); shot("tv-phones-shared")
        rule.onNodeWithText("Stop sharing").performClick()
        assertEquals(PhoneSync.State.REFUSED, round()); assertFalse(tv().sync.on)
        rule.runOnIdle { app.host.show(false) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun typedCodeAndOldApps() {
        val m = start(false)
        val app = RuntimeEnvironment.getApplication() as UltraApp
        var page = ""
        rule.runOnIdle { app.host.show(true); page = assertNotNull(app.host.offer()).substringBefore('#') }
        fun get(u: String) = java.net.URL(u).readText()
        assertTrue("browser_fallback_url" in get(page)); assertFalse("iptv-ultra.apk" in get(page)); assertTrue("iptv-ultra.apk" in get("$page?old"))
        var code: String? = null
        rule.runOnIdle { app.scope.launch { code = app.host.typedOffer() } }
        soon { code != null }
        rule.runOnIdle { m.go(Tab.SETTINGS) }
        rule.onNodeWithText("Type the code instead").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("abc"); rule.onNodeWithText("Connect").performClick(); rule.waitForIdle()
        rule.onNodeWithText("The code has 12 letters and numbers.").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement(code!!.lowercase()); shot("phone-type-code")
        rule.onNodeWithText("Connect").performClick()
        soon { m.openRemote }; assertEquals(m.user.phones.single().key, m.user.tvs.single().key)
        rule.runOnIdle { m.openRemote = false; app.host.show(false) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun syncOnThePhone() {
        val m = start(false)
        val app = RuntimeEnvironment.getApplication() as UltraApp
        val (_, job) = paired(m)
        rule.runOnIdle { job.cancel(); m.openRemote = true }
        rule.onNodeWithText("Set up").performClick(); rule.waitForIdle(); shot("phone-sync-off")
        rule.onNodeWithText("Off").performClick()
        soon { app.sync.state[m.user.tvs.single().id] == PhoneSync.State.WAITING }; shot("phone-sync-waiting")
        rule.runOnIdle { app.host.sync.reply(true); app.sync.show(true, app.scope) }
        soon { !m.user.tvs.single().sync.waiting && app.sync.state[m.user.tvs.single().id] == PhoneSync.State.DONE }; shot("phone-sync-on")
        rule.runOnIdle { m.setLanguage("ar") }; shot("ar-sync"); rule.runOnIdle { m.setLanguage("") }
        val tv = m.user.tvs.single()
        rule.runOnIdle { app.sync.people[tv.id] = listOf(SyncPerson("x", "Sara"), SyncPerson("y", "Omar")) }
        rule.onNodeWithText("Who are you on the TV?").assertExists(); shot("phone-sync-who")
        rule.runOnIdle { app.sync.turn(tv, false); app.sync.show(false, app.scope) }
        soon { !m.user.phones.single().sync.on }
        rule.runOnIdle { app.host.show(false) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun changesToACopy() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val server = LocalServer { r, reply ->
            asked += r.path
            if (r.path.startsWith("/sd")) { reply.start(200, mapOf("Content-Type" to "video/mp2t")); Thread.sleep(3000) } else reply.send(404, ByteArray(0), emptyMap())
        }
        val all = listOf("FHD", "HD", "SD").mapIndexed { i, q -> Item("t$i", "FR: TF1 $q", "http://localhost:${server.port}/${q.lowercase()}.ts", Kind.LIVE, "France", number = i + 1) } + live
        val m = start(false)
        rule.runOnIdle { m.show(m.user, Library(all, updatedAt = 1), guide, time); m.watch(all[0], all) }
        rule.waitUntil(20_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); m.playback.copy?.id == "t2" && asked.any { it.startsWith("/sd") } }
        rule.runOnIdle {
            // It is still the channel that was chosen, so the guide and the next channel stay right.
            assertEquals("t0", m.playback.item?.id); assertEquals("FR: TF1 FHD", m.playback.item?.name); assertEquals("t0", m.user.recent.first().substringAfter('/'))
            assertEquals(listOf("/fhd.ts", "/hd.ts", "/sd.ts"), asked.distinct())
        }
        rule.onNodeWithText("Playing FR: TF1 SD").assertExists(); shot("phone-copy")
        rule.onNodeWithContentDescription("More").performClick(); rule.onNodeWithText("Other copies of this channel").performClick(); shot("phone-copies")
        rule.onNodeWithText("FR: TF1 HD").performClick()
        rule.runOnIdle { assertEquals("t1", m.playback.copy?.id); m.zap(1); assertEquals("t1", m.playback.item?.id); assertNull(m.playback.copy); m.playback.stop() }
        server.stop()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvPlaysNothingOutOfSight() {
        val m = start(true)
        rule.runOnIdle { m.play(live[0], live) }; rule.runOnIdle { assertNotNull(m.playback.item); m.go(Tab.FILMS) }; rule.waitForIdle()
        rule.runOnIdle { assertNull(m.playback.item) }
    }

    private fun updating(tv: Boolean): Model {
        val apk = ByteArray(300_000) { it.toByte() }
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        val app = RuntimeEnvironment.getApplication() as UltraApp
        val m = start(tv)
        app.store.ask = Ask { _, url, _, _ ->
            // GitHub refuses for a while when it is asked too often; the other place still answers.
            if (url.startsWith("https://api.github.com/")) Answer(403, "{}") else Answer(200, """{"tag_name":"v99.1","body":"Profiles: everyone gets their own favorites.\r\nFixes for the guide.","assets":[{"name":"a.apk","size":${apk.size},"digest":"sha256:$sum","browser_download_url":"https://localhost:1/a.apk"}]}""")
        }
        rule.runOnIdle { m.go(Tab.HOME); m.lookForUpdate() }
        wait { m.update != null }
        return m
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun offersANewVersion() {
        val m = updating(false); shot("phone-update-home")
        rule.onNodeWithText("Version 99.1 is ready").performClick(); shot("phone-update")
        // Nothing answers at that address.
        rule.onNodeWithText("Update").performClick(); wait { m.updateProblem.isNotEmpty() && m.updatePart == null }; assertNull(m.updateFile)
        rule.onNodeWithText("Not now").performClick(); rule.onNodeWithText("Version 99.1 is ready").assertDoesNotExist()
        rule.runOnIdle { m.go(Tab.SETTINGS) }; rule.onNodeWithText("Update to 99.1").performScrollTo(); shot("phone-update-settings")
        rule.onNodeWithText("Update to 99.1").performClick(); rule.onNodeWithText("Version 99.1 is ready").assertExists()
        // The download itself, and what is done with a damaged one.
        val apk = ByteArray(300_000) { it.toByte() }
        val server = LocalServer { r, reply -> reply.send(200, if (r.path == "/bad") apk.copyOf(1000) else apk, emptyMap()) }
        val store = (RuntimeEnvironment.getApplication() as UltraApp).store
        val r = m.update!!.copy(url = "http://localhost:${server.port}/bad")
        assertFailsWith<java.io.IOException> { store.fetch(r) {} }
        val file = store.fetch(r.copy(url = "http://localhost:${server.port}/good")) {}
        assertContentEquals(apk, file.readBytes())
        assertEquals(file, store.fetch(r) {}) // is not fetched again
        store.install(file)
        val i = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals("application/vnd.android.package-archive", i.type); assertEquals("content", i.data?.scheme)
        server.stop()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvOffersANewVersion() {
        val m = updating(true); shot("tv-update-home")
        rule.runOnIdle { m.openUpdate = true }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasText("Update")).fetchSemanticsNodes().isNotEmpty() }; shot("tv-update")
    }

    /** Uses nothing but the remote's keys. */
    @Test @Config(qualifiers = "w960dp-h540dp-television-xhdpi") fun tvRemote() {
        val m = start(true)
        fun press(k: Key, times: Int = 1) = repeat(times) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }
        fun waitForFocus() = rule.waitUntil(5000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        waitForFocus()
        shot("tv-live")
        press(Key.DirectionDown, 2); press(Key.DirectionCenter)
        rule.runOnIdle { assertEquals("c2", m.playback.item?.id) }
        shot("tv-playing")
        press(Key.DirectionCenter)
        rule.runOnIdle { assertTrue(m.full) }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasContentDescription("Try again") or (isFocused() and hasContentDescription("Play"))).fetchSemanticsNodes().isNotEmpty() }
        shot("tv-full")
        press(Key.ChannelUp)
        rule.runOnIdle { assertEquals("c3", m.playback.item?.id); m.full = false }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasText("Kids Planet")).fetchSemanticsNodes().isNotEmpty() }
        press(Key.DirectionLeft, 2)
        press(Key.DirectionUp, 6); shot("tv-rail")
        rule.runOnIdle { m.tab = Tab.GUIDE }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasContentDescription("Match of the week")).fetchSemanticsNodes().isNotEmpty() }
        press(Key.DirectionDown); press(Key.DirectionRight); shot("tv-guide")
        rule.runOnIdle { m.tab = Tab.FILMS }; shot("tv-movies")
        rule.runOnIdle { m.open(films[2], films) }
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasText("Play")).fetchSemanticsNodes().isNotEmpty() }
        shot("tv-film")
        press(Key.DirectionCenter)
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasContentDescription("Pause")).fetchSemanticsNodes().isNotEmpty() }
        shot("tv-player")
        press(Key.DirectionRight, 2); press(Key.DirectionCenter)
        rule.runOnIdle { assertEquals("m3", m.playback.item?.id); m.full = false }
        rule.waitForIdle()
        rule.runOnIdle { m.openFilm = null }
        // Closing the page puts the focus back on the film it belonged to.
        rule.waitUntil(5000) { rule.onAllNodes(isFocused() and hasContentDescription("Signal Lost")).fetchSemanticsNodes().isNotEmpty() }
    }
}

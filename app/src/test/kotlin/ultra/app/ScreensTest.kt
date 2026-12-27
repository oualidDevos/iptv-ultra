package ultra.app

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
    @get:Rule val rule = createComposeRule()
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
            m.show(UserState(listOf(Source("s", "My TV", SourceType.TEST))).toggleFavorite("c2").remember(films[1], 40_000, 100_000, 1), Library(live, films, series, updatedAt = 1), guide, time)
        }
        return m
    }
    private fun shot(name: String) {
        rule.waitForIdle()
        val b = rule.onRoot().captureToImage().asAndroidBitmap()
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
        rule.onNodeWithText("Settings").performClick(); shot("phone-settings")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi") fun organise() {
        val m = start(false)
        rule.onNodeWithText("Settings").performClick()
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

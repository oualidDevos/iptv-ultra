package ultra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath
import ultra.app.Words
import ultra.core.Kind

fun main(args: Array<String>) {
    if ("--check" in args) { check(args); return }
    // Follow the look of the app in the title bar on macOS.
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    System.setProperty("apple.awt.application.name", "Iptv Ultra")
    application {
        val scope = rememberCoroutineScope()
        val m = remember { Model(Store(), scope).also(::pictures) }
        val state = rememberWindowState(size = remember { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.let { DpSize(minOf(m.local.width, it.width).dp, minOf(m.local.height, it.height).dp) } })
        val icon = remember { resource("icon.png")?.use { BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap()) } }
        LaunchedEffect(m.full) {
            if (m.full) state.placement = WindowPlacement.Fullscreen else if (state.placement == WindowPlacement.Fullscreen) state.placement = WindowPlacement.Floating
        }
        // The green button of macOS and the keys of Windows change it from outside.
        LaunchedEffect(state.placement) { if (m.full != (state.placement == WindowPlacement.Fullscreen)) m.full = !m.full }
        LaunchedEffect(state.size, state.placement) {
            if (state.placement == WindowPlacement.Floating && state.size.width.value > 0) m.changeLocal(m.local.copy(width = state.size.width.value.toInt(), height = state.size.height.value.toInt()))
        }
        Window({ m.quit(); exitApplication() }, state, title = listOfNotNull(m.playing?.name, "Iptv Ultra").joinToString(" - "), icon = icon, onKeyEvent = { key(m, it) }) {
            LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(860, 560) }
            App(m)
        }
        val awake = m.player.phase == Phase.PLAYING || m.player.phase == Phase.LOADING
        LaunchedEffect(awake) { Awake.keep(awake) }
    }
}

private fun pictures(m: Model) = SingletonImageLoader.setSafe { context ->
    ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { m.store.http })) }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(160L shl 20).build() }
        .diskCache { DiskCache.Builder().directory(m.store.dir.resolve("pictures").toOkioPath()).maxSizeBytes(400L shl 20).build() }
        .crossfade(false).build()
}

private fun key(m: Model, e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown || typing) return false
    if (e.key == Key.Escape) { m.back(); return true }
    // Shortcuts of the system, such as Cmd+Q and Alt+F4, are not ours.
    if (e.isMetaPressed || e.isCtrlPressed || e.isAltPressed) return false
    val i = m.playing ?: return false
    val live = i.kind == Kind.LIVE
    when (e.key) {
        Key.Spacebar, Key.K, Key.MediaPlayPause -> m.player.toggle()
        Key.F -> { m.full = !m.full; m.big = m.full || m.big }
        Key.M -> m.player.choose(muted = !m.player.muted)
        Key.DirectionLeft -> if (m.big && !live) m.player.seek(m.player.time - 10_000) else return false
        Key.DirectionRight -> if (m.big && !live) m.player.seek(m.player.time + 10_000) else return false
        Key.DirectionUp -> if (!m.big) return false else if (live) m.step(-1) else m.player.choose(m.player.volume + 5)
        Key.DirectionDown -> if (!m.big) return false else if (live) m.step(1) else m.player.choose(m.player.volume - 5)
        Key.PageUp, Key.MediaPrevious, Key.P -> m.step(-1)
        Key.PageDown, Key.MediaNext, Key.N -> m.step(1)
        else -> {
            val d = e.utf16CodePoint.toChar().digitToIntOrNull()
            if (live && d != null) m.digit(d) else return false
        }
    }
    return true
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun App(m: Model) = CompositionLocalProvider(LocalLayoutDirection provides if (Words.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
    Box(Modifier.fillMaxSize().background(Ground).onPointerEvent(PointerEventType.Press) { if (it.button == PointerButton.Back) m.back() }) {
        when {
            m.big && m.playing != null -> PlayerScreen(m)
            m.user.sources.isEmpty() || m.adding -> AddScreen(m)
            else -> Row(Modifier.fillMaxSize()) {
                Side(m)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val film = m.film; val show = m.show
                    // The page stays below, so that its lists are where they were.
                    Page(m)
                    if (film != null) Box(Modifier.fillMaxSize().background(Ground)) { FilmPage(m, film) }
                    else if (show != null) Box(Modifier.fillMaxSize().background(Ground)) { SeriesPage(m, show) }
                }
            }
        }
        if (m.digits.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).padding(28.dp).background(Dark, Round).padding(18.dp, 8.dp)) { T(m.digits, size = 34.sp, bold = true) }
        if (m.note.isNotEmpty()) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 90.dp).widthIn(max = 520.dp).background(Color(0xF0111213), Round).padding(18.dp, 11.dp)) { T(m.note) }
    }
}

@Composable
private fun Page(m: Model) = when (m.page) {
    Page.LIVE -> LiveScreen(m)
    Page.MOVIES -> MoviesScreen(m)
    Page.SERIES -> SeriesScreen(m)
    Page.SEARCH -> SearchScreen(m)
    Page.SETTINGS -> SettingsScreen(m)
}

@Composable
private fun Side(m: Model) = Column(Modifier.width(176.dp).fillMaxHeight().background(Panel).padding(10.dp, 18.dp), Arrangement.spacedBy(3.dp)) {
    T("Iptv Ultra", Modifier.padding(horizontal = 10.dp), 19.sp, bold = true)
    ColourBars(Modifier.padding(horizontal = 10.dp).padding(top = 6.dp, bottom = 14.dp).height(4.dp).fillMaxWidth())
    listOf(Triple(Page.LIVE, Icons.Tv, "Live"), Triple(Page.MOVIES, Icons.Film, "Movies"), Triple(Page.SERIES, Icons.Series, "Series"), Triple(Page.SEARCH, Icons.Search, "Search"), Triple(Page.SETTINGS, Icons.Settings, "Settings")).forEach { (p, icon, name) ->
        Press({ m.go(p) }, Modifier.fillMaxWidth(), active = m.page == p, pad = PaddingValues(10.dp, 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph(icon); T(t(name), size = 15.sp, bold = m.page == p) }
        }
    }
    Spacer(Modifier.weight(1f))
    if (m.busy.isNotEmpty()) T(m.busy, Modifier.padding(horizontal = 10.dp), 13.sp, color = Mute)
    else if (m.problem.isNotEmpty() && m.catalog != null) Column(Modifier.padding(horizontal = 10.dp), Arrangement.spacedBy(6.dp)) { T(m.problem, size = 13.sp, color = Mute, lines = 6); Action(t("Try again"), Icons.Refresh) { m.load() } }
}

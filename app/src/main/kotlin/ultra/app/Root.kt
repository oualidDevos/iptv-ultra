package ultra.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Release
import ultra.core.Reminder
import ultra.core.person

private val icons = mapOf(
    Tab.HOME to Icons.Home, Tab.LIVE to Icons.Tv, Tab.GUIDE to Icons.Guide, Tab.FILMS to Icons.Film,
    Tab.SERIES to Icons.Series, Tab.SEARCH to Icons.Search, Tab.SETTINGS to Icons.Settings,
)

@Composable
fun Root(m: Model, pip: (() -> Unit)?) = CompositionLocalProvider(LocalLayoutDirection provides if (Words.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) { BoxWithConstraints(Modifier.fillMaxSize().background(Ground)) {
    val wide = maxWidth >= 720.dp
    val playing = m.playback.item != null
    val input = LocalInputModeManager.current
    // A TV has no touch screen, so something must always hold the focus.
    if (LocalTv.current) LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
    val kept = rememberSaveableStateHolder()
    when {
        !m.ready -> Unit
        m.typingCode -> TypeCodePage(m)
        m.openSync -> SyncPage(m)
        m.openRemote -> RemotePage(m)
        m.full && playing -> PlayerScreen(m, pip)
        m.user.sources.isEmpty() || m.addingSource -> AddSource(m)
        m.choosing -> PeopleScreen(m)
        else -> {
            BackHandler(m.openDownloads || m.openArchive != null || m.openFilm != null || m.openSeries != null || m.tab != Tab.HOME || playing && !m.playback.remote) {
                if (m.openDownloads) m.openDownloads = false else if (m.openArchive != null) m.openArchive = null else if (m.openFilm != null) m.openFilm = null else if (m.openSeries != null) m.openSeries = null else { m.stopHere(); m.tab = Tab.HOME }
            }
            // A TV has no bar with what is playing, so nothing goes on out of sight.
            if (LocalTv.current && playing && !m.playback.remote && !m.pictureInPage) LaunchedEffect(Unit) { m.stopHere() }
            if (wide) Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                Rail(m)
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Column(Modifier.weight(1f)) { Screen(m, true, kept) }
                    if (!LocalTv.current && playing && !m.pictureInPage) MiniPlayer(m)
                }
            } else Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Column(Modifier.weight(1f)) { Screen(m, false, kept) }
                if ((m.tab != Tab.LIVE || m.openArchive != null || m.openDownloads) && playing) MiniPlayer(m)
                BottomBar(m)
            }
        }
    }
    if (m.pinAsk != null) PinDialog(tr("Enter your PIN"), tr("This is locked."), { m.pinAsk = null }, m::answerPin)
    m.leaving?.let { LeaveDialog(m, it) }
    if (!m.full) Notice(m, Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 24.dp else 84.dp))
    m.copyTo?.let { CopyDialog(m, it) }
    m.pairWith?.let { (to, key) -> PairDialog(m, to, key) }
    if (LocalTv.current && !m.pip) (LocalContext.current.applicationContext as UltraApp).host.sync.let { d -> d.asking?.let { ShareDialog(d, it) } }
    m.due?.let { if (!m.pip) DueDialog(m, it) }
    if (m.openUpdate) m.update?.let { UpdateDialog(m, it) }
} }

@Composable
private fun CopyDialog(m: Model, to: String) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Dialog({ if (!busy) m.copyTo = null }) {
        Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
            T(tr("Copy everything to the TV?"), size = 22.sp, bold = true)
            T(tr("Your playlists with their logins, favorites, what you are watching and your settings go to the TV at %s. Only do this if you just scanned the code on your own TV.", to.substringBefore(':')), color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(if (busy) tr("Copying") else tr("Copy"), main = true, enabled = !busy) { busy = true; scope.launch { m.sendCopy(to); m.copyTo = null } }
                Action(tr("Cancel"), enabled = !busy) { m.copyTo = null }
            }
        }
    }
}

@Composable
private fun LeaveDialog(m: Model, go: () -> Unit) = Dialog({ m.leaving = null }) {
    val stay = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { stay.requestFocus() } }
    Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(tr("Stop the recording?"), size = 22.sp, bold = true)
        T(tr("Your account allows one device at a time, so you can't watch something else while recording."), color = Mute)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Keep recording"), modifier = Modifier.focusRequester(stay), main = true) { m.leaving = null }
            Action(tr("Stop and watch")) { m.leaving = null; go() }
        }
    }
}

@Composable
private fun UpdateDialog(m: Model, r: Release) = Dialog({ m.openUpdate = false }) {
    val first = remember { FocusRequester() }
    val part = m.updatePart
    val recording = m.recorder.busy.isNotEmpty()
    LaunchedEffect(part == null, recording) { runCatching { first.requestFocus() } }
    Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(tr("Version %s is ready", r.version), size = 22.sp, bold = true)
        if (r.notes.isNotBlank()) T(r.notes, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
        when {
            recording -> T(tr("A recording is running, and updating would stop it. Come back when it has ended."), color = Mute)
            part != null -> { T(tr("Downloading, %s%%", (part * 100).toInt()), color = Mute); Progress(part) }
            m.updateProblem.isNotBlank() -> T(m.updateProblem, color = Bars[0])
            else -> T(tr("Your playlists, favorites and settings stay. Android asks you to confirm, and the first time also to allow installing from Iptv Ultra."), color = Mute)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (part != null) Action(tr("Cancel"), modifier = Modifier.focusRequester(first)) { m.stopUpdate() }
            else if (recording) Action(tr("Close"), modifier = Modifier.focusRequester(first)) { m.openUpdate = false }
            else {
                Action(if (m.updateFile == null) tr("Update") else tr("Install"), Icons.Download, Modifier.focusRequester(first), main = true) { if (m.updateFile == null) m.fetchUpdate() else m.installUpdate() }
                Action(tr("Not now")) { m.openUpdate = false; m.change { it.copy(skippedUpdate = r.version) } }
            }
        }
    }
}

/** Shown instead of a notification while the app is on screen, which on a TV is the only way to be seen. */
@Composable
private fun DueDialog(m: Model, r: Reminder) = Dialog({ m.due = null }) {
    val watch = remember { FocusRequester() }
    LaunchedEffect(r.id) { runCatching { watch.requestFocus() } }
    Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(r.programme.title, size = 22.sp, bold = true)
        T(tr("%1\$s, %2\$s", r.item.name, clock(r.programme.start)), color = Mute)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Watch now"), Icons.Play, Modifier.focusRequester(watch), main = true) { m.watchReminder(r.id) }
            Action(tr("Close")) { m.due = null }
        }
    }
}

@Composable
private fun Screen(m: Model, wide: Boolean, kept: SaveableStateHolder) {
    val film = m.openFilm
    val series = m.openSeries
    // Lists keep their place and group while a page or the player is open.
    val archive = m.openArchive
    if (m.openDownloads) DownloadsPage(m)
    else if (archive != null) ArchivePage(m, archive)
    else if (film != null) key(film.id) { FilmPage(m, film) }
    else if (series != null) key(series.id) { SeriesPage(m, series) }
    else kept.SaveableStateProvider("${m.user.profile}/${m.user.source?.id}/${m.tab}") { TabScreen(m, wide) }
}

@Composable
private fun TabScreen(m: Model, wide: Boolean) = when (m.tab) {
    Tab.HOME -> HomeScreen(m, wide)
    Tab.LIVE -> LiveScreen(m, wide)
    Tab.GUIDE -> GuideScreen(m, wide)
    Tab.FILMS -> FilmsScreen(m)
    Tab.SERIES -> SeriesScreen(m)
    Tab.SEARCH -> SearchScreen(m)
    Tab.SETTINGS -> SettingsScreen(m)
}

@Composable
private fun Rail(m: Model) = Column(Modifier.width(148.dp).fillMaxHeight().background(Panel).padding(10.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
    T("Iptv Ultra", Modifier.padding(start = 12.dp, top = 10.dp), 21.sp, bold = true)
    ColourBars(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 14.dp).fillMaxWidth(), 5.dp)
    m.user.person?.let { p ->
        Press({ m.askWho() }, Modifier.fillMaxWidth().height(48.dp), label = tr("%s, switch person", p.name)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Face(p, 24.dp); T(p.name, lines = 1) }
        }
    }
    Tab.entries.forEach { t ->
        Press({ m.go(t) }, Modifier.fillMaxWidth().height(48.dp), base = if (m.tab == t) Raised else Color.Transparent, active = m.tab == t) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph(icons.getValue(t), 22.dp); T(tr(t.label), bold = m.tab == t, lines = 1) }
        }
    }
}

@Composable
private fun BottomBar(m: Model) = Column(Modifier.background(Panel)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp)) {
        // Settings opens from the Home screen, to leave room for the rest.
        (Tab.entries - Tab.SETTINGS).forEach { t ->
            Press({ m.go(t) }, Modifier.weight(1f).height(54.dp), active = m.tab == t, pad = PaddingValues(0.dp), align = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val c = if (m.tab == t) LocalInk.current else Mute
                    Glyph(icons.getValue(t), 22.dp, c)
                    T(tr(t.label), size = 13.sp, color = c, bold = m.tab == t, lines = 1)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(m: Model) = Press({ m.full = true }, Modifier.fillMaxWidth(), base = Raised, pad = PaddingValues(start = 16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val i = m.playback.item
        Column(Modifier.weight(1f)) {
            T(i?.name.orEmpty(), bold = true, lines = 1)
            i?.let { m.programme(it) }?.let { T(it.title, size = 14.sp, dim = true, lines = 1) }
        }
        val on = m.playback.status == Status.PLAYING
        IconPress(if (on) Icons.Pause else Icons.Play, if (on) tr("Pause") else tr("Play")) { m.playback.toggle() }
        IconPress(Icons.Close, tr("Stop")) { m.playback.stop() }
    }
}

@Composable
private fun Notice(m: Model, modifier: Modifier) {
    val text = m.notice.ifBlank { m.busy }
    if (text.isBlank()) return
    LaunchedEffect(m.notice) { if (m.notice.isNotBlank()) { delay(9000); m.notice = "" } }
    Box(modifier.padding(horizontal = 16.dp).background(Raised, Round).padding(16.dp, 12.dp)) { T(text) }
}

@Composable
fun PinDialog(title: String, text: String, onClose: () -> Unit, onPin: (String) -> Boolean) = Dialog(onClose) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    fun press(d: Int) {
        if (pin.length >= 4) return
        pin += d; wrong = false
        if (pin.length == 4) { if (!onPin(pin)) { wrong = true; pin = "" } }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.background(Panel, Round).padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        T(title, size = 21.sp, bold = true)
        T(if (wrong) tr("That is not the right PIN. Try again.") else text, color = if (wrong) Bars[0] else Mute)
        Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(14.dp)) {
            repeat(4) { Box(Modifier.size(16.dp).background(if (it < pin.length) Ink else Raised, RoundDot)) }
        }
        listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(-1, 0, -2)).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { d ->
                    Press(
                        { when (d) { -1 -> onClose(); -2 -> pin = pin.dropLast(1); else -> press(d) } },
                        Modifier.size(76.dp, 52.dp).then(if (d == 1) Modifier.focusRequester(first) else Modifier),
                        base = Raised, pad = PaddingValues(0.dp), align = Alignment.Center,
                    ) { T(when (d) { -1 -> tr("Cancel"); -2 -> tr("Clear"); else -> "$d" }, size = if (d < 0) 15.sp else 20.sp, bold = true) }
                }
            }
        }
    }
}

private val RoundDot = androidx.compose.foundation.shape.CircleShape

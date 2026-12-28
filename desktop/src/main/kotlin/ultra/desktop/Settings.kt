package ultra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ultra.app.Words
import ultra.core.*

private enum class Way { XTREAM, LINK, FILE, BACKUP }

@Composable
fun AddScreen(m: Model) {
    var way by remember { mutableStateOf(Way.XTREAM) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val welcome = m.user.sources.isEmpty()

    fun attempt(what: suspend () -> Unit) {
        if (busy) return
        busy = true; problem = ""
        scope.launch { try { what() } catch (e: CancellationException) { throw e } catch (e: Throwable) { problem = explain(e) } finally { busy = false } }
    }
    fun submit() {
        val type = if (way == Way.XTREAM) SourceType.XTREAM else SourceType.M3U_URL
        val host = url.trim().substringAfter("://").substringBefore('/').substringBefore(':')
        when {
            url.isBlank() -> problem = t(if (way == Way.XTREAM) "Enter the server URL." else "Enter the playlist address.")
            way == Way.XTREAM && (user.isBlank() || pass.isBlank()) -> problem = t("Enter the username and password from your provider.")
            else -> attempt { m.add(Source("", name.trim().ifBlank { host }, type, url.trim(), user.trim(), pass.trim(), epg.trim()), null) }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        ColourBars(Modifier.fillMaxWidth())
        Column(Modifier.widthIn(max = 560.dp).padding(24.dp, 44.dp), Arrangement.spacedBy(15.dp)) {
            T(if (welcome) "Iptv Ultra" else t("Add a playlist"), size = 30.sp, bold = true)
            if (welcome) T(t("Add the playlist from your TV provider to start watching."), size = 16.sp, color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Way.XTREAM to "Xtream Codes", Way.LINK to t("M3U link"), Way.FILE to t("File"), Way.BACKUP to t("Backup file")).forEach { (w, label) ->
                    Press({ way = w; problem = "" }, Modifier.weight(1f).height(42.dp), base = Panel, active = way == w, align = Alignment.Center) { T(label, bold = way == w, lines = 1) }
                }
            }
            when (way) {
                Way.XTREAM -> {
                    Field(url, { url = it }, t("Server URL, such as http://example.com:8080"), onDone = ::submit)
                    Field(user, { user = it }, t("Username"), onDone = ::submit)
                    Field(pass, { pass = it }, t("Password"), secret = true, onDone = ::submit)
                }
                Way.LINK -> Field(url, { url = it }, t("Playlist address"), onDone = ::submit)
                Way.FILE -> T(t("Choose an M3U or M3U8 file from this device."), color = Mute)
                Way.BACKUP -> T(t("Bring everything from the app on your phone: there, open Settings, then Save a backup, and send the file to this computer."), color = Mute)
            }
            if (way != Way.BACKUP) Field(name, { name = it }, t("Name (optional)"), onDone = { if (way != Way.FILE) submit() })
            if (way == Way.LINK || way == Way.FILE) Field(epg, { epg = it }, t("TV guide address, XMLTV (optional)"), onDone = { if (way != Way.FILE) submit() })
            if (problem.isNotBlank()) T(problem, color = Bars[0])
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                when (way) {
                    Way.FILE -> Action(t(if (busy) "Reading the playlist" else "Choose a file"), main = true, enabled = !busy) { pickFile("m3u", "m3u8", "txt")?.let { f -> attempt { m.add(Source("", name.trim().ifBlank { f.nameWithoutExtension }, SourceType.M3U_FILE, epgUrl = epg.trim()), f) } } }
                    Way.BACKUP -> Action(t("Choose a file"), main = true, enabled = !busy) { pickFile("json", "txt")?.let { f -> attempt { m.openBackup(f) } } }
                    else -> Action(t(if (!busy) "Add playlist" else if (way == Way.XTREAM) "Checking the login" else "Reading the playlist"), main = true, enabled = !busy) { submit() }
                }
                if (!welcome) Action(t("Cancel")) { m.adding = false }
                else if (way != Way.BACKUP) Action(t("Try test streams"), enabled = !busy) { attempt { m.add(Source("", t("Test streams"), SourceType.TEST), null) } }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { T(title, size = 18.sp, bold = true); content() }

@Composable
fun SettingsScreen(m: Model) {
    var hiding by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Source?>(null) }
    if (hiding) return HideScreen(m) { hiding = false }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp, 20.dp).widthIn(max = 720.dp), Arrangement.spacedBy(28.dp)) {
        Section(t("Playlists")) {
            m.user.sources.forEach { s ->
                val on = s.id == m.user.source?.id
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Press({ m.use(s); forgetLooks() }, Modifier.weight(1f), base = Panel, active = on, pad = PaddingValues(13.dp, 10.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            T(s.name, bold = true, lines = 1)
                            val l = m.catalog?.lib
                            T(if (on && l != null) t("%1\$s channels, %2\$s movies, %3\$s series", l.live.size, l.movies.size, l.series.size) else if (on) m.busy else t("Tap to use").let { if (Words.code == "en") "Click to use" else it }, size = 13.sp, color = Mute)
                        }
                    }
                    if (on) IconPress(Icons.Refresh, t("Update %s", s.name)) { m.load(force = true) }
                    IconPress(Icons.Close, t("Remove %s", s.name)) { removing = s }
                }
            }
            if (m.problem.isNotBlank()) T(m.problem, color = Bars[0])
            Action(t("Add a playlist"), Icons.Plus) { m.adding = true }
        }
        if (m.user.profiles.size > 1) Section(t("Profiles")) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                m.user.profiles.forEach { p -> Press({ m.change { it.switchTo(p.id) } }, base = Panel, active = p.id == m.user.profile, pad = PaddingValues(14.dp, 9.dp)) { T(p.name, bold = p.id == m.user.profile) } }
            }
        }
        Section(t("Groups")) {
            T(t("Hide the countries and categories you never watch, or lock them with your PIN.").let { if (Words.code == "en") "Hide the countries and categories you never watch." else it }, color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(t("Choose groups"), Icons.Eye) { if (m.catalog != null) hiding = true }
                if (m.user.hasPin && !m.unlocked) Action(t("Unlock"), Icons.Lock) { pin = true }
            }
        }
        Section(t("Copy and backup")) {
            T(t("A backup file holds your logins, so keep it private. Downloads and reminders are not in it."), color = Mute)
            T(t("Opening a backup adds to what is here. Nothing is lost."), color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(t("Open a backup")) { pickFile("json", "txt")?.let { f -> m.launch { m.openBackup(f) } } }
                Action(t("Save a backup")) { saveFile("iptv-ultra-backup.json")?.let { f -> m.launch { m.saveBackup(f) } } }
            }
        }
        Section(t("Playback")) {
            val on = m.user.startWithLastChannel
            Press({ m.change { it.copy(startWithLastChannel = !on) } }, Modifier.fillMaxWidth(), base = Panel, active = on, pad = PaddingValues(13.dp, 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { T(t("Start with the last channel"), bold = true); T(t("Plays it as soon as the app opens"), size = 13.sp, color = Mute) }
                    T(t(if (on) "On" else "Off"), color = Mute)
                }
            }
        }
        Section(t("Language")) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (mapOf("" to t("Same as this device")) + Words.names).forEach { (code, name) -> Press({ m.change { it.copy(language = code) } }, base = Panel, active = m.user.language == code, pad = PaddingValues(14.dp, 9.dp)) { T(name, bold = m.user.language == code) } }
            }
        }
        Section(t("Keyboard")) {
            T(t("Space: pause.  F: full screen.  Esc: back.  M: mute."), color = Mute)
            T(t("Left and right: 10 seconds.  Up and down: change channel, or volume in a movie.  Numbers: go to a channel."), color = Mute)
        }
        T(t("Iptv Ultra %s. A player only: it comes with no channels.", VERSION), size = 13.sp, color = Mute)
    }
    if (pin) PinDialog(m, { pin = false }) { }
    removing?.let { s -> ChoiceDialog(t("Remove %s", s.name), listOf(Choice(t("Remove")) { m.remove(s); forgetLooks() }, Choice(t("Cancel")) { })) { removing = null } }
}

@Composable
private fun HideScreen(m: Model, onClose: () -> Unit) {
    val c = m.catalog ?: return onClose()
    var page by remember { mutableStateOf(0) }
    var find by remember { mutableStateOf("") }
    val all = listOf(c.liveGroups, c.movieGroups, c.seriesGroups)[page]
    val shown = remember(all, find) { finder(find).let { f -> all.filter { f(it.first) } } }
    val id = m.user.source?.id
    val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    Column(Modifier.fillMaxSize().padding(18.dp, 12.dp), Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, t("Back to settings"), onClick = onClose)
            listOf("Channels", "Movies", "Series").forEachIndexed { i, s -> Press({ page = i }, active = i == page, pad = PaddingValues(14.dp, 9.dp)) { T(t(s), bold = i == page) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Field(find, { find = it }, t("Find a group, such as FR or Sport"), Modifier.width(300.dp), inside = true, icon = Icons.Search)
            val keys = shown.map { "$id/${it.first}" }.toSet()
            Action(t("Hide these %s", keys.size)) { m.change { it.copy(hiddenGroups = it.hiddenGroups + keys) } }
            Action(t("Show these %s", keys.size)) { m.change { it.copy(hiddenGroups = it.hiddenGroups - keys) } }
        }
        Box(Modifier.weight(1f)) {
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(270.dp), Modifier.fillMaxSize().padding(end = 12.dp), state, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(shown.size, key = { shown[it].first }) { i ->
                    val (name, n) = shown[i]; val k = "$id/$name"; val off = k in m.user.hiddenGroups
                    Press({ m.change { it.copy(hiddenGroups = if (off) it.hiddenGroups - k else it.hiddenGroups + k) } }, Modifier.fillMaxWidth(), base = Panel) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { T(name, Modifier.weight(1f), dim = off, lines = 1); T(if (off) t("Hidden") else "$n", size = 13.sp, color = if (off) Bars[0] else Mute) }
                    }
                }
            }
            Bar(state)
        }
    }
}

@Composable
fun PinDialog(m: Model, onClose: () -> Unit, onOpen: () -> Unit) = Dialog(onClose, DialogProperties()) {
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun done() { if (m.unlock(text)) { onClose(); onOpen() } else { wrong = true; text = "" } }
    Column(Modifier.width(300.dp).background(Panel, Round).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Field(text, { v -> text = v.filter(Char::isDigit).take(8) }, t("Enter your PIN"), secret = true, focus = focus, onDone = ::done)
        if (wrong) T(t("That is not the right PIN. Try again."), color = Bars[0])
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Action(t("Unlock"), main = true) { done() }; Action(t("Cancel"), onClick = onClose) }
    }
}

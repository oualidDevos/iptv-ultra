package ultra.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import ultra.core.*

@Composable
fun AddSource(m: Model) {
    var type by remember { mutableStateOf(SourceType.XTREAM) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val welcome = m.user.sources.isEmpty()
    BackHandler(!welcome) { m.addingSource = false }

    fun add(s: Source, file: android.net.Uri? = null) {
        if (busy) return
        busy = true; problem = ""
        scope.launch {
            problem = m.addSource(s, file).orEmpty()
            busy = false
            if (problem.isEmpty()) m.addingSource = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { f ->
        if (f != null) add(Source("", name.ifBlank { tr("My playlist") }, SourceType.M3U_FILE, epgUrl = epg.trim()), f)
    }
    fun submit() {
        val s = Source("", name.trim().ifBlank { hostOf(url) }, type, url.trim(), user.trim(), pass.trim(), epg.trim())
        when {
            url.isBlank() -> problem = if (type == SourceType.XTREAM) tr("Enter the server URL.") else tr("Enter the playlist address.")
            type == SourceType.XTREAM && (user.isBlank() || pass.isBlank()) -> problem = tr("Enter the username and password from your provider.")
            else -> add(s)
        }
    }

    val address = phonePage { PhoneEntry({ text -> runBlocking(Dispatchers.Main) { m.takeBackup(text) } }) { s -> runBlocking(Dispatchers.Main) { m.addSource(s) }.also { if (it == null) m.addingSource = false } } }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        ColourBars(Modifier.fillMaxWidth(), if (welcome && address == null) 88.dp else 10.dp)
        Row {
        Column(Modifier.widthIn(max = 620.dp).weight(1f).padding(20.dp, 24.dp), Arrangement.spacedBy(16.dp)) {
            T(if (welcome) "Iptv Ultra" else tr("Add a playlist"), size = 34.sp, bold = true)
            if (welcome) T(tr("Add the playlist from your TV provider to start watching."), size = 17.sp, color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(SourceType.XTREAM to "Xtream Codes", SourceType.M3U_URL to tr("M3U link"), SourceType.M3U_FILE to tr("File")).forEachIndexed { i, (t, label) ->
                    Press({ type = t; problem = "" }, Modifier.weight(if (i == 0) 1.5f else 1f).heightIn(min = 48.dp).then(if (i == 0) Modifier.focusRequester(first) else Modifier), base = if (type == t) Raised else Panel, active = type == t, align = Alignment.Center) {
                        T(label, bold = type == t, lines = 1)
                    }
                }
            }
            when (type) {
                SourceType.XTREAM -> {
                    Field(url, { url = it }, tr("Server URL, such as http://example.com:8080"), type = KeyboardType.Uri)
                    Field(user, { user = it }, tr("Username"))
                    Field(pass, { pass = it }, tr("Password"), secret = true, type = KeyboardType.Password)
                }
                SourceType.M3U_URL -> Field(url, { url = it }, tr("Playlist address"), type = KeyboardType.Uri)
                else -> T(tr("Choose an M3U or M3U8 file from this device."), color = Mute)
            }
            Field(name, { name = it }, tr("Name (optional)"))
            if (type != SourceType.XTREAM) Field(epg, { epg = it }, tr("TV guide address, XMLTV (optional)"), type = KeyboardType.Uri, ime = ImeAction.Done)
            if (problem.isNotBlank()) T(problem, color = Bars[0])
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (type == SourceType.M3U_FILE) Action(if (busy) tr("Reading the playlist") else tr("Choose a file"), main = true, enabled = !busy) {
                    try { pick.launch(arrayOf("*/*")) } catch (e: android.content.ActivityNotFoundException) { problem = tr("This device has no file picker. Use a link instead.") }
                }
                else Action(if (busy) tr("Reading the playlist") else tr("Add playlist"), main = true, enabled = !busy) { submit() }
                if (welcome) Action(tr("Try test streams"), enabled = !busy) { add(Source("", tr("Test streams"), SourceType.TEST)) }
                else Action(tr("Cancel")) { m.addingSource = false }
            }
        }
        address?.let { PhonePanel(it, tr("Is Iptv Ultra on your phone too? The same code copies everything from it.")) }
        }
    }
}

/** A remote is slow to type with, so a TV also takes things from a phone. Gives the address of the page, on a TV with a network. */
@Composable
private fun phonePage(make: () -> PhonePage): String? {
    var address by remember { mutableStateOf<String?>(null) }
    if (LocalTv.current) DisposableEffect(Unit) {
        val page = runCatching(make).getOrNull()
        address = page?.let { e -> lanAddress()?.let { "http://$it:${e.port}${e.path}" } }
        onDispose { page?.stop() }
    }
    return address
}

/** The key for OpenSubtitles, with the way to get one. */
@Composable
private fun SubtitleSetup(m: Model) {
    val close = { m.settingUpSubtitles = false }
    BackHandler(onBack = close)
    val tv = LocalTv.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(m.user.subtitleKey) }
    var user by remember { mutableStateOf(m.user.subtitleUser) }
    var pass by remember { mutableStateOf(m.user.subtitlePassword) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val back = remember { FocusRequester() }
    if (tv) LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    fun saved(result: String?) { if (result == null) { m.notice = tr("Subtitle search is ready"); close() } }
    val address = phonePage { PhoneKey { k, u, p -> runBlocking(Dispatchers.Main) { m.setSubtitleKey(k, u, p).also(::saved) } } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row {
            Column(Modifier.widthIn(max = 620.dp).weight(1f).padding(16.dp), Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconPress(Icons.Back, tr("Back to settings"), Modifier.focusRequester(back), onClick = close)
                    T(tr("Subtitle search"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
                }
                T(tr("Subtitles come from opensubtitles.com, which gives each person a free key. Create an account there, open the API consumers page, add a consumer with any name, turn on anonymous downloads, and copy its key."), color = Mute)
                if (!tv) Action(tr("Get your key on opensubtitles.com")) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SUBTITLE_KEY_PAGE))) } catch (e: android.content.ActivityNotFoundException) { problem = SUBTITLE_KEY_PAGE }
                }
                Field(key, { key = it }, tr("OpenSubtitles API key"))
                T(tr("Optional: your OpenSubtitles login, for more downloads per day."), Modifier.padding(top = 8.dp), color = Mute)
                Field(user, { user = it }, tr("Username"))
                Field(pass, { pass = it }, tr("Password"), secret = true, type = KeyboardType.Password, ime = ImeAction.Done)
                if (problem.isNotBlank()) T(problem, color = Bars[0])
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(if (busy) tr("Checking the key") else tr("Save"), main = true, enabled = !busy) {
                        if (key.isBlank()) problem = tr("Enter the key first.")
                        else { busy = true; problem = ""; scope.launch { val r = m.setSubtitleKey(key, user, pass); busy = false; problem = r.orEmpty(); saved(r) } }
                    }
                    if (m.user.subtitleKey.isNotBlank()) Action(tr("Remove the key")) { m.change { it.copy(subtitleKey = "", subtitleUser = "", subtitlePassword = "") }; close() }
                }
            }
            address?.let { PhonePanel(it) }
        }
    }
}

/** The key for TMDB, with the way to get one. */
@Composable
private fun InfoSetup(m: Model) {
    val close = { m.settingUpInfo = false }
    BackHandler(onBack = close)
    val tv = LocalTv.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(m.user.tmdbKey) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val back = remember { FocusRequester() }
    if (tv) LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    fun saved(result: String?) { if (result == null) { m.notice = tr("Movie information is ready"); close() } }
    val address = phonePage { PhoneInfoKey { k -> runBlocking(Dispatchers.Main) { m.setTmdbKey(k).also(::saved) } } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row {
            Column(Modifier.widthIn(max = 620.dp).weight(1f).padding(16.dp), Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconPress(Icons.Back, tr("Back to settings"), Modifier.focusRequester(back), onClick = close)
                    T(tr("Movie information"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
                }
                T(tr("Descriptions, posters, cast and trailers come from themoviedb.org, which gives each person a free key for personal use. Create an account there, open Settings, then API, ask for a key, and copy it."), color = Mute)
                if (!tv) Action(tr("Get your key on themoviedb.org")) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TMDB_KEY_PAGE))) } catch (e: android.content.ActivityNotFoundException) { problem = TMDB_KEY_PAGE }
                }
                Field(key, { key = it }, tr("TMDB API key"), ime = ImeAction.Done)
                T(tr("The names of movies and series are sent to themoviedb.org to look them up."), size = 14.sp, color = Mute)
                if (problem.isNotBlank()) T(problem, color = Bars[0])
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(if (busy) tr("Checking the key") else tr("Save"), main = true, enabled = !busy) {
                        if (key.isBlank()) problem = tr("Enter the key first.")
                        else { busy = true; problem = ""; scope.launch { val r = m.setTmdbKey(key); busy = false; problem = r.orEmpty(); saved(r) } }
                    }
                    if (m.user.tmdbKey.isNotBlank()) Action(tr("Remove the key")) { m.change { it.copy(tmdbKey = "") }; close() }
                }
            }
            address?.let { PhonePanel(it) }
        }
    }
}

@Composable
private fun PhonePanel(address: String, more: String = "") = Column(Modifier.width(300.dp).padding(top = 28.dp, end = 28.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
    T(tr("Easier with your phone"), size = 20.sp, bold = true)
    QrCode(address)
    T(tr("Point its camera at the code, or open this address in its browser. The phone has to be on the same Wi-Fi."), size = 15.sp, color = Mute)
    LeftToRight { T(address, size = 15.sp, bold = true) }
    if (more.isNotEmpty()) T(more, size = 15.sp)
}

@Composable
internal fun QrCode(address: String) {
    val code = remember(address) { qr(address) }
    Canvas(Modifier.size(170.dp).background(Color.White).padding(12.dp)) {
        val side = size.width / code.size
        // A little overlap, so that no lines show between the squares.
        code.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) drawRect(Color.Black, Offset(x * side, y * side), Size(side + 0.6f, side + 0.6f)) } }
    }
}

@Composable
fun SettingsScreen(m: Model) {
    var newPin by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf(false) }
    var phones by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    var person by remember { mutableStateOf<Profile?>(null) }
    var editing by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<Account?>(null) }
    LaunchedEffect(m.user.source?.id) { account = null; account = runCatching { m.account() }.getOrNull() }
    var removing by remember { mutableStateOf<Source?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { f -> if (f != null) m.saveBackup(f) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { f -> if (f != null) m.openBackup(f) }
    /** With a PIN set, changing the locks needs it. */
    fun guarded(then: () -> Unit) { if (m.user.hasPin && !m.unlocked) m.pinAsk = then else then() }

    if (m.settingUpSubtitles) return SubtitleSetup(m)
    if (m.settingUpInfo) return InfoSetup(m)
    if (managing) return ManageGroups(m) { managing = false }
    if (phones) return PhonesPage(m) { phones = false }
    if (editing) return PersonPage(m, person) { editing = false }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.widthIn(max = 720.dp).padding(16.dp, 18.dp, 16.dp, 32.dp), Arrangement.spacedBy(10.dp)) {
            T(tr("Playlists"), size = 22.sp, bold = true)
            m.user.sources.forEach { s ->
                val on = m.user.source?.id == s.id
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Press({ guarded { m.useSource(s.id) } }, Modifier.weight(1f).heightIn(min = 60.dp), base = if (on) Raised else Panel, active = on) {
                        Column {
                            T(s.name, bold = true, lines = 1)
                            T(if (on) tr("%1\$s channels, %2\$s movies, %3\$s series", m.library.live.size, m.library.movies.size, m.library.series.size) else tr("Tap to use"), size = 14.sp, dim = true, lines = 2)
                            if (on) account?.let { a ->
                                val until = a.expires?.let { tr("Active until %s", java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", Words.locale))) } ?: tr("Active, no end date")
                                T(listOfNotNull(until, when (a.maxConnections) { "", "0" -> null; "1" -> tr("1 device at a time"); else -> tr("%s devices at a time", a.maxConnections) }).joinToString("\n"), size = 14.sp, dim = true)
                            }
                        }
                    }
                    if (on) IconPress(Icons.Refresh, tr("Update %s", s.name), base = Panel, size = 60.dp) { m.refresh() }
                    IconPress(Icons.Close, tr("Remove %s", s.name), base = Panel, size = 60.dp) { guarded { removing = s } }
                }
                if (removing?.id == s.id) Row(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    T(tr("Remove it, with its favorites and downloads?"), Modifier.weight(1f))
                    Action(tr("Remove"), main = true) { removing = null; m.removeSource(s.id) }
                    Action(tr("Keep")) { removing = null }
                }
            }
            Action(tr("Add a playlist"), Icons.Plus) { guarded { m.addingSource = true } }

            PeopleSettings(m, { person = it; editing = true }, ::guarded)

            T(tr("Groups"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            T(tr("Hide the countries and categories you never watch, or lock them with your PIN."), color = Mute)
            Action(tr("Choose groups")) { guarded { managing = true } }

            T(tr("PIN lock"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            if (!m.user.hasPin) {
                T(tr("Set a PIN to lock groups of channels, movies or series."), color = Mute)
                Action(tr("Set a PIN"), Icons.Lock) { newPin = true }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (m.unlocked) Action(tr("Lock now"), Icons.Lock) { m.lock() }
                    Action(tr("Remove PIN")) { guarded { m.change { it.withoutPin() } } }
                }
                T(tr("Locked groups stay hidden until the PIN is entered. Pick them under Choose groups."), color = Mute)
            }

            T(tr("Phone as remote"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            if (LocalTv.current) {
                T(tr("Move around and type on this TV with Iptv Ultra on your phone."), color = Mute)
                Action(if (m.user.phones.isEmpty()) tr("Connect a phone") else tr("Phones"), Icons.Remote) { guarded { phones = true } }
            } else if (m.user.tvs.isEmpty()) {
                T(tr("Control your TV and type on it with this phone. On the TV, open Iptv Ultra, then Settings, then Phone as remote, and scan the code with this phone's camera."), color = Mute)
                Action(tr("Type the code instead"), Icons.Remote) { m.typingCode = true }
            } else {
                Action(tr("Open the remote"), Icons.Remote) { m.openRemote = true }
                Action(tr("Phone and TV in sync"), Icons.Refresh) { m.openSync = true }
            }

            T(tr("Copy and backup"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            if (LocalTv.current) {
                T(tr("Bring your playlists, favorites and settings over from the app on your phone."), color = Mute)
                Action(tr("Copy from your phone")) { guarded { m.addingSource = true } }
            } else T(tr("To copy everything to a TV: open Add a playlist there, scan its code with this phone's camera, and press Copy everything."), color = Mute)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m.user.sources.isNotEmpty()) Action(tr("Save a backup")) { guarded { try { save.launch("iptv-ultra-backup.json") } catch (e: android.content.ActivityNotFoundException) { m.notice = tr("This device has no file picker.") } } }
                Action(tr("Open a backup")) { guarded { try { open.launch(arrayOf("*/*")) } catch (e: android.content.ActivityNotFoundException) { m.notice = tr("This device has no file picker.") } } }
            }
            T(tr("A backup file holds your logins, so keep it private. Downloads and reminders are not in it."), size = 14.sp, color = Mute)

            T(tr("Downloads and recordings"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            Action(tr("What is on this device"), Icons.Download) { m.openDownloads = true }

            T(tr("Subtitle search"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            T(if (m.user.subtitleKey.isBlank()) tr("Find subtitles while you watch, with a free OpenSubtitles key.") else tr("Ready. Press the subtitles button while a movie or episode plays."), color = Mute)
            Action(if (m.user.subtitleKey.isBlank()) tr("Set it up") else tr("Change the key"), Icons.Subtitles) { m.settingUpSubtitles = true }

            T(tr("Movie information"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            T(if (m.user.tmdbKey.isBlank()) tr("Better descriptions, posters, cast, trailers and suggestions, with a free TMDB key.") else tr("Ready. Open a movie or a series to see it."), color = Mute)
            Action(if (m.user.tmdbKey.isBlank()) tr("Set it up") else tr("Change the key"), Icons.Info) { m.settingUpInfo = true }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Glyph(Icons.Tmdb, 34.dp, Color(0xFF01B4E4))
                T("This product uses the TMDB API but is not endorsed or certified by TMDB.", Modifier.weight(1f), 13.sp, color = Mute)
            }

            T(tr("Language"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            Action(Words.names[m.user.language] ?: tr("Same as this device")) { language = true }

            T(tr("Playback"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            Switch(tr("Start with the last channel"), tr("Plays it as soon as the app opens"), m.user.startWithLastChannel) { on -> m.change { it.copy(startWithLastChannel = on) } }
            Switch(tr("Pause and rewind live TV"), tr("Keeps the channel you watch on this device for a while. Turn it off if channels start slowly."), m.user.rewindLive) { on -> m.change { it.copy(rewindLive = on) } }
            Switch(tr("Backup channels"), tr("When a channel fails or keeps freezing, plays another copy of it from your list"), m.user.backupChannels) { on -> m.change { it.copy(backupChannels = on) } }
            Switch(tr("Same volume on every channel"), tr("Makes quiet channels louder and loud ones quieter"), m.user.sameVolume) { on -> m.change { it.copy(sameVolume = on) } }
            if (LocalTv.current) Switch(tr("Match the screen to the video"), tr("Smoother movement. The screen may go black for a moment when it switches."), m.user.matchRate) { on -> m.change { it.copy(matchRate = on) } }
            Switch(tr("Suggestions"), tr("Movies and series picked from what you watch, worked out on this device"), m.user.suggestions) { on -> m.change { it.copy(suggestions = on) } }
            if (!LocalTv.current) Switch(tr("Keep playing in the background"), tr("Sound goes on when the screen is off"), m.user.keepPlayingInBackground) { on -> m.change { it.copy(keepPlayingInBackground = on) } }
            T(tr("New versions"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
            UpdateSettings(m)
            T(tr("Iptv Ultra %s. A player only: it comes with no channels.", VERSION), Modifier.padding(top = 18.dp), 14.sp, color = Mute)
        }
    }
    if (language) ChoiceDialog(tr("Language"), listOf(Choice(tr("Same as this device"), m.user.language.isEmpty()) { m.setLanguage("") }) + Words.names.map { (code, name) -> Choice(name, m.user.language == code) { m.setLanguage(code) } }) { language = false }
    if (newPin) PinDialog(tr("Choose a PIN"), tr("Four digits. If you forget it, you have to clear the app's data."), { newPin = false }) { m.setPin(it); newPin = false; true }
}

@Composable
private fun UpdateSettings(m: Model) {
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Switch(tr("Look for new versions"), tr("Shows one on the Home screen when it is out"), m.user.updates) { on -> m.change { it.copy(updates = on) } }
    if (said.isNotBlank()) T(said, color = Mute)
    val r = m.update
    if (r != null) Action(tr("Update to %s", r.version), Icons.Download, main = true) { m.openUpdate = true }
    else Action(if (busy) tr("Looking") else tr("Look now"), Icons.Refresh, enabled = !busy) {
        busy = true; said = ""
        scope.launch {
            try { if (m.findUpdate()) m.openUpdate = true else said = tr("You have the newest version.") }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { said = explain(e) }
            finally { busy = false }
        }
    }
}

@Composable
internal fun Switch(title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Press({ onChange(!on) }, Modifier.fillMaxWidth().heightIn(min = 60.dp), base = Panel, active = on) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { T(title, bold = true); T(text, size = 14.sp, dim = true) }
            T(if (on) tr("On") else tr("Off"), bold = true)
        }
    }

/** Shows, hides and locks groups. Playlists can have hundreds, so they can be filtered and changed together. */
@Composable
private fun ManageGroups(m: Model, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var filter by remember { mutableStateOf("") }
    val all = remember(m.library) { (m.library.live.map { it.group } + m.library.movies.map { it.group } + m.library.series.map { it.group }).filter { it.isNotBlank() }.distinct() }
    val shown = remember(all, filter) { all.filter { it.contains(filter.trim(), true) } }
    Column(Modifier.fillMaxSize().widthIn(max = 720.dp).padding(horizontal = 12.dp)) {
        Row(Modifier.padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, tr("Back to settings"), onClick = onClose)
            T(tr("Groups"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
        }
        Field(filter, { filter = it }, tr("Find a group, such as FR or Sport"), ime = ImeAction.Done)
        Row(Modifier.padding(vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
            Action(if (filter.isBlank()) tr("Show all") else tr("Show these %s", shown.size)) { m.toggleHidden(shown, false) }
            Action(if (filter.isBlank()) tr("Hide all") else tr("Hide these %s", shown.size)) { m.toggleHidden(shown, true) }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown, key = { it }) { g ->
                val hidden = m.user.isHidden(g)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Press({ m.toggleHidden(listOf(g), !hidden) }, Modifier.weight(1f).heightIn(min = 50.dp), base = Panel, active = !hidden) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(g, Modifier.weight(1f), dim = hidden, lines = 2); T(if (hidden) tr("Hidden") else tr("Shown"), size = 15.sp, bold = !hidden, dim = hidden)
                        }
                    }
                    if (m.user.hasPin) {
                        val locked = m.user.isLocked(g)
                        IconPress(Icons.Lock, if (locked) tr("Unlock %s", g) else tr("Lock %s", g), base = if (locked) OnAir else Panel, size = 50.dp) { m.toggleLock(g) }
                    }
                }
            }
        }
    }
}

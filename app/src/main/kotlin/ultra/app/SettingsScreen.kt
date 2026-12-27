package ultra.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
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
        if (f != null) add(Source("", name.ifBlank { "My playlist" }, SourceType.M3U_FILE, epgUrl = epg.trim()), f)
    }
    fun submit() {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
        val s = Source("", name.trim().ifBlank { host }, type, url.trim(), user.trim(), pass.trim(), epg.trim())
        when {
            url.isBlank() -> problem = if (type == SourceType.XTREAM) "Enter the server URL." else "Enter the playlist address."
            type == SourceType.XTREAM && (user.isBlank() || pass.isBlank()) -> problem = "Enter the username and password from your provider."
            else -> add(s)
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        ColourBars(Modifier.fillMaxWidth(), if (welcome) 88.dp else 10.dp)
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(20.dp, 24.dp), Arrangement.spacedBy(16.dp)) {
            T(if (welcome) "Iptv Ultra" else "Add a playlist", size = 34.sp, bold = true)
            if (welcome) T("Add the playlist from your TV provider to start watching.", size = 17.sp, color = Mute)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(SourceType.XTREAM to "Xtream Codes", SourceType.M3U_URL to "M3U link", SourceType.M3U_FILE to "File").forEachIndexed { i, (t, label) ->
                    Press({ type = t; problem = "" }, Modifier.weight(if (i == 0) 1.5f else 1f).heightIn(min = 48.dp).then(if (i == 0) Modifier.focusRequester(first) else Modifier), base = if (type == t) Raised else Panel, active = type == t, align = Alignment.Center) {
                        T(label, bold = type == t, lines = 1)
                    }
                }
            }
            when (type) {
                SourceType.XTREAM -> {
                    Field(url, { url = it }, "Server URL, such as http://example.com:8080", type = KeyboardType.Uri)
                    Field(user, { user = it }, "Username")
                    Field(pass, { pass = it }, "Password", secret = true, type = KeyboardType.Password)
                }
                SourceType.M3U_URL -> Field(url, { url = it }, "Playlist address", type = KeyboardType.Uri)
                else -> T("Choose an M3U or M3U8 file from this device.", color = Mute)
            }
            Field(name, { name = it }, "Name (optional)")
            if (type != SourceType.XTREAM) Field(epg, { epg = it }, "TV guide address, XMLTV (optional)", type = KeyboardType.Uri, ime = ImeAction.Done)
            if (problem.isNotBlank()) T(problem, color = Bars[0])
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (type == SourceType.M3U_FILE) Action(if (busy) "Reading the playlist" else "Choose a file", main = true, enabled = !busy) {
                    try { pick.launch(arrayOf("*/*")) } catch (e: android.content.ActivityNotFoundException) { problem = "This device has no file picker. Use a link instead." }
                }
                else Action(if (busy) "Reading the playlist" else "Add playlist", main = true, enabled = !busy) { submit() }
                if (welcome) Action("Try test streams", enabled = !busy) { add(Source("", "Test streams", SourceType.TEST)) }
                else Action("Cancel") { m.addingSource = false }
            }
        }
    }
}

@Composable
fun SettingsScreen(m: Model) {
    var newPin by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Source?>(null) }
    /** With a PIN set, changing the locks needs it. */
    fun guarded(then: () -> Unit) { if (m.user.hasPin && !m.unlocked) m.pinAsk = then else then() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.widthIn(max = 720.dp).padding(16.dp, 18.dp, 16.dp, 32.dp), Arrangement.spacedBy(10.dp)) {
            T("Playlists", size = 22.sp, bold = true)
            m.user.sources.forEach { s ->
                val on = m.user.source?.id == s.id
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Press({ guarded { m.useSource(s.id) } }, Modifier.weight(1f).heightIn(min = 60.dp), base = if (on) Raised else Panel, active = on) {
                        Column {
                            T(s.name, bold = true, lines = 1)
                            T(if (on) "${m.library.live.size} channels, ${m.library.movies.size} movies, ${m.library.series.size} series" else "Tap to use", size = 14.sp, dim = true, lines = 1)
                        }
                    }
                    if (on) IconPress(Icons.Refresh, "Update ${s.name}", base = Panel, size = 60.dp) { m.refresh() }
                    IconPress(Icons.Close, "Remove ${s.name}", base = Panel, size = 60.dp) { guarded { removing = s } }
                }
                if (removing?.id == s.id) Row(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    T("Remove it, with its favorites?", Modifier.weight(1f))
                    Action("Remove", main = true) { removing = null; m.removeSource(s.id) }
                    Action("Keep") { removing = null }
                }
            }
            Action("Add a playlist", Icons.Plus) { guarded { m.addingSource = true } }

            T("PIN lock", Modifier.padding(top = 18.dp), 22.sp, bold = true)
            if (!m.user.hasPin) {
                T("Set a PIN to hide groups of channels, movies or series.", color = Mute)
                Action("Set a PIN", Icons.Lock) { newPin = true }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (m.unlocked) Action("Lock now", Icons.Lock) { m.lock() }
                    Action("Remove PIN") { guarded { m.change { it.withoutPin() } } }
                }
                if (!m.unlocked) Action("Choose locked groups") { guarded { } }
                else {
                    T("Locked groups stay hidden until the PIN is entered.", color = Mute)
                    val groups = remember(m.library) { (m.library.live + m.library.movies).map { it.group }.plus(m.library.series.map { it.group }).filter { it.isNotBlank() }.distinct() }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        groups.take(300).forEach { g ->
                            val on = m.user.isLocked(g)
                            Press({ m.toggleLock(g) }, Modifier.heightIn(min = 46.dp), base = if (on) Raised else Panel, active = on) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (on) Glyph(Icons.Lock, 17.dp); T(g, bold = on, lines = 1) }
                            }
                        }
                    }
                }
            }

            if (!LocalTv.current) {
                T("Playback", Modifier.padding(top = 18.dp), 22.sp, bold = true)
                val on = m.user.keepPlayingInBackground
                Press({ m.change { it.copy(keepPlayingInBackground = !on) } }, Modifier.fillMaxWidth().heightIn(min = 60.dp), base = Panel, active = on) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { T("Keep playing in the background", bold = true); T("Sound goes on when the screen is off", size = 14.sp, dim = true) }
                        T(if (on) "On" else "Off", bold = true)
                    }
                }
            }
            T("Iptv Ultra 0.2. A player only: it comes with no channels.", Modifier.padding(top = 18.dp), 14.sp, color = Mute)
        }
    }
    if (newPin) PinDialog("Choose a PIN", "Four digits. If you forget it, you have to clear the app's data.", { newPin = false }) { m.setPin(it); newPin = false; true }
}

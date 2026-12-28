package ultra.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ultra.core.*

/** The first letter of a person's name on their colour. */
@Composable
fun Face(p: Profile, size: Dp, modifier: Modifier = Modifier) {
    val color = Bars[p.color.mod(Bars.size)]
    Box(modifier.size(size).background(color, Round), Alignment.Center) {
        T(p.name.trim().take(1).uppercase(), size = (size.value * 0.46f).sp, bold = true, color = if (color.luminance() > 0.3f) Dark else Ink, lines = 1)
    }
}

/** "Who is watching?", when the app opens and from the Home screen. */
@Composable
fun PeopleScreen(m: Model) {
    BackHandler(m.chosen) { m.choosing = false }
    val now = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(Unit) { runCatching { now.requestFocus() } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp, 48.dp), Arrangement.spacedBy(28.dp), Alignment.CenterHorizontally) {
        T(tr("Who is watching?"), size = 30.sp, bold = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            m.user.profiles.forEach { p ->
                Press({ m.choose(p.id) }, Modifier.width(148.dp).then(if (p.id == m.user.profile) Modifier.focusRequester(now) else Modifier), pad = PaddingValues(12.dp), align = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Face(p, 116.dp)
                        T(p.name, size = 18.sp, bold = true, lines = 1)
                    }
                }
            }
        }
    }
}

/** Who uses the app, in the settings. [onEdit] opens the page of a person, or of a new one. [guarded] asks for the PIN first, when there is one. */
@Composable
fun PeopleSettings(m: Model, onEdit: (Profile?) -> Unit, guarded: (() -> Unit) -> Unit) {
    var removing by remember { mutableStateOf<String?>(null) }
    val people = m.user.profiles
    T(tr("Profiles"), Modifier.padding(top = 18.dp), 22.sp, bold = true)
    T(if (people.isEmpty()) tr("Give each person their own favorites, history and suggestions. What you have now stays with you.") else tr("Playlists, downloads, the PIN and other settings are the same for everyone."), color = Mute)
    people.forEach { p ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Press({ onEdit(p) }, Modifier.weight(1f).heightIn(min = 60.dp), base = if (p.id == m.user.profile) Raised else Panel, active = p.id == m.user.profile) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Face(p, 40.dp)
                    Column { T(p.name, bold = true, lines = 1); T(if (p.id == m.user.profile) tr("Watching now") else tr("Change the name or color"), size = 14.sp, dim = true) }
                }
            }
            IconPress(Icons.Close, tr("Remove %s", p.name), base = Panel, size = 60.dp) { guarded { removing = p.id } }
        }
        if (removing == p.id) Row(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            T(tr("Remove this person, with their favorites and history?"), Modifier.weight(1f))
            Action(tr("Remove"), main = true) { removing = null; m.removeProfile(p.id) }
            Action(tr("Keep")) { removing = null }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Action(tr("Add a person"), Icons.Plus) { onEdit(null) }
        if (people.isNotEmpty()) Action(tr("Switch person")) { m.askWho() }
    }
    if (people.isNotEmpty()) Switch(tr("Ask who is watching"), tr("When the app opens"), m.user.askWho) { on -> m.change { it.copy(askWho = on) } }
}

@Composable
fun PersonPage(m: Model, p: Profile?, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var name by remember { mutableStateOf(p?.name.orEmpty()) }
    var color by remember { mutableIntStateOf((p?.color ?: (m.user.profiles.size + 1)).mod(Bars.size)) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun save() {
        if (name.isBlank()) return
        if (p == null) m.addProfile(name.take(30), color) else m.editProfile(p.id, name.take(30), color)
        onClose()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 460.dp), Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, tr("Back to settings"), onClick = onClose)
            T(if (p == null) tr("Add a person") else p.name, Modifier.padding(start = 8.dp), 22.sp, bold = true)
        }
        Field(name, { name = it }, tr("Name"), Modifier.focusRequester(first), ime = ImeAction.Done, onDone = ::save)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            Bars.indices.forEach { i ->
                Press({ color = i }, Modifier.weight(1f).aspectRatio(1f), active = i == color, label = tr("Color %s", i + 1), pad = PaddingValues(4.dp), align = Alignment.Center) {
                    Box(Modifier.fillMaxSize().background(Bars[i], Round), Alignment.Center) { if (i == color) Glyph(Icons.Check, color = if (Bars[i].luminance() > 0.3f) Dark else Ink) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Save"), main = true, enabled = name.isNotBlank(), onClick = ::save)
            Action(tr("Cancel"), onClick = onClose)
        }
    }
}

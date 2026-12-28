package ultra.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Paired

/** On the TV: shows the code that pairs a phone, and the phones that are paired. */
@Composable
fun PhonesPage(m: Model, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val host = (LocalContext.current.applicationContext as UltraApp).host
    val back = remember { FocusRequester() }
    var address by remember { mutableStateOf<String?>(null) }
    // Each code pairs one phone.
    var short by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(m.user.phones.size) { short = null; address = host.offer(); short = host.typedOffer() }
    DisposableEffect(Unit) { onDispose { host.endOffer() } }
    LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconPress(Icons.Back, tr("Back to settings"), Modifier.focusRequester(back), onClick = onClose)
                T(tr("Phone as remote"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
            }
            T(tr("Iptv Ultra on your phone can move around on this TV, and what you type on the phone appears here."), color = Mute)
            T(tr("1. Install Iptv Ultra on the phone, version %s or newer.", "0.19"))
            T(tr("2. Point the phone's camera at the code and open the page."))
            T(tr("3. Press Use this phone, then Connect."))
            if (m.user.phones.isNotEmpty()) T(tr("Phones that can control this TV"), Modifier.padding(top = 12.dp), 18.sp, bold = true)
            m.user.phones.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) { T(p.name, lines = 1); if (p.sync.on) T(tr("In sync with this TV"), size = 14.sp, color = Mute) }
                    if (p.sync.on) Action(tr("Stop sharing")) { host.sync.share(p.id, false) }
                    Action(tr("Remove")) { m.change { u -> u.copy(phones = u.phones.filter { it.id != p.id }) } }
                }
            }
        }
        Column(Modifier.width(300.dp).padding(top = 28.dp, end = 28.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
            val a = address
            if (a == null) T(tr("This TV is not on a network."))
            else {
                QrCode(a); T(tr("The phone has to be on the same Wi-Fi."), size = 15.sp, color = Mute)
                short?.let { T(tr("Or type this code on the phone, in Iptv Ultra under Settings, Phone as remote:"), size = 15.sp, color = Mute); LeftToRight { T(it, size = 22.sp, bold = true) } }
            }
        }
    }
}

/** On the phone: asked after the code was scanned. */
@Composable
fun PairDialog(m: Model, to: String, key: String) {
    val control = (LocalContext.current.applicationContext as UltraApp).control
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    Dialog({ if (!busy) m.pairWith = null }) {
        Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
            T(tr("Control the TV with this phone?"), size = 22.sp, bold = true)
            if (problem.isEmpty()) T(tr("Only do this if you just scanned the code on your own TV."), color = Mute) else T(problem, color = Bars[0])
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(if (busy) tr("Connecting") else tr("Connect"), main = true, enabled = !busy) {
                    busy = true
                    scope.launch { problem = control.pair(to, key).orEmpty(); busy = false; if (problem.isEmpty()) { m.pairWith = null; if (m.full) m.closePlayer(); m.openRemote = true } }
                }
                Action(tr("Cancel"), enabled = !busy) { m.pairWith = null }
            }
        }
    }
}

/** On the phone: pairs without the camera and the browser. */
@Composable
fun TypeCodePage(m: Model) {
    val close = { m.typingCode = false }
    BackHandler(onBack = close)
    val control = (LocalContext.current.applicationContext as UltraApp).control
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    fun connect() {
        if (busy) return
        busy = true
        scope.launch { problem = control.pair(text).orEmpty(); busy = false; if (problem.isEmpty()) { close(); if (m.full) m.closePlayer(); m.openRemote = true } }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, tr("Close"), onClick = close)
            T(tr("Connect to a TV"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
        }
        T(tr("On the TV, open Iptv Ultra, then Settings, then Phone as remote. The code is under the picture. The TV needs version %s or newer.", "0.19"), color = Mute)
        Field(text, { text = it; problem = "" }, tr("Code on the TV"), ime = ImeAction.Done, onDone = ::connect)
        if (problem.isNotEmpty()) T(problem, color = Bars[0])
        Action(if (busy) tr("Connecting") else tr("Connect"), main = true, enabled = !busy) { connect() }
    }
}

/** On the phone: the remote itself. */
@Composable
fun RemotePage(m: Model) {
    val close = { m.openRemote = false }
    BackHandler(onBack = close)
    val c = (LocalContext.current.applicationContext as UltraApp).control
    val tv = m.user.tvs.firstOrNull() ?: return LaunchedEffect(Unit) { close() }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(tv.id) { c.run(tv) }
    val v = c.view
    val on = v != null
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, tr("Close"), onClick = close)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                T(tv.name, size = 22.sp, bold = true, lines = 1)
                T(if (v == null) tr("Connecting") else listOf(v.title, v.under).filter { it.isNotBlank() }.joinToString(", "), size = 14.sp, color = Mute, lines = 1)
            }
            IconPress(Icons.More, tr("More")) { menu = true }
        }
        if (c.problem.isNotEmpty()) T(c.problem, Modifier.fillMaxWidth().background(Panel, Round).padding(14.dp))
        SyncOffer(m, tv)
        TypeOnTv(c)
        LeftToRight {
            Column(Modifier.background(Panel, RoundedPad).padding(10.dp)) {
                val side = 92.dp
                Row { Spacer(Modifier.size(side)); Hold(Icons.Back, tr("Up"), side, on, 90f) { c.send("key", "up") }; Spacer(Modifier.size(side)) }
                Row {
                    Hold(Icons.Back, tr("Left"), side, on) { c.send("key", "left") }
                    Hold(null, "OK", side, on, repeats = false) { c.send("key", "ok") }
                    Hold(Icons.Back, tr("Right"), side, on, 180f) { c.send("key", "right") }
                }
                Row { Spacer(Modifier.size(side)); Hold(Icons.Back, tr("Down"), side, on, 270f) { c.send("key", "down") }; Spacer(Modifier.size(side)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Labelled(Icons.Undo, tr("Back"), on) { c.send("key", "back") }
                Labelled(Icons.Home, tr("Home"), on) { c.send("home") }
                Labelled(if (v?.playing == true) Icons.Pause else Icons.Play, if (v?.playing == true) tr("Pause") else tr("Play"), v?.plays == true) { c.send("play") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val plays = v?.plays == true
                Labelled(Icons.Previous, if (v?.live == false && plays) tr("Previous") else tr("Channel down"), plays) { c.send("channel", "down") }
                Labelled(Icons.Next, if (v?.live == false && plays) tr("Next") else tr("Channel up"), plays) { c.send("channel", "up") }
            }
            if (v?.volume == true) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Labelled(Icons.Minus, tr("Volume down"), true) { c.send("volume", "down") }
                Labelled(Icons.Audio, tr("Mute"), true) { c.send("volume", "mute") }
                Labelled(Icons.Plus, tr("Volume up"), true) { c.send("volume", "up") }
            }
        }
    }
    if (menu) ChoiceDialog(tr("TVs"), m.user.tvs.mapIndexed { i, t -> Choice(t.name, i == 0) { m.change { u -> u.copy(tvs = listOf(t) + (u.tvs - t)) } } } +
        Choice(tr("Phone and TV in sync")) { m.openSync = true } + Choice(tr("Connect to a TV")) { m.typingCode = true } +
        Choice(tr("Forget %s", tv.name)) { m.change { u -> u.copy(tvs = u.tvs.filter { it.id != tv.id }) } }) { menu = false }
}

/** What is typed here appears in the field that is chosen on the TV, or else in its search. */
@Composable
private fun TypeOnTv(c: RemoteControl) {
    val field = c.view?.field
    var text by remember { mutableStateOf("") }
    var typedAt by remember { mutableLongStateOf(0L) }
    // Another field was chosen on the TV. While somebody types here, the TV follows, and not the other way round.
    LaunchedEffect(field?.id) { if (System.currentTimeMillis() - typedAt > 2000) text = field?.text.orEmpty() }
    Field(text, { text = it; typedAt = System.currentTimeMillis(); c.type(it) }, field?.label ?: tr("Type here to search on the TV"), secret = field?.secret == true, ime = ImeAction.Search, onDone = { c.send("done") })
}

private val RoundedPad = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)

/** A button that goes on while it is held down. */
@Composable
private fun Hold(icon: androidx.compose.ui.graphics.vector.ImageVector?, label: String, size: Dp, enabled: Boolean, turn: Float = 0f, repeats: Boolean = true, press: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var down by remember { mutableStateOf(false) }
    val act by rememberUpdatedState(press)
    Box(
        Modifier.size(size).padding(3.dp).background(if (down) Ink else if (icon == null) Raised else Color.Transparent, if (icon == null) CircleShape else RoundedPad)
            .semantics { role = Role.Button; contentDescription = label; onClick { act(); true } }
            .pointerInput(enabled) {
                if (enabled) awaitEachGesture {
                    awaitFirstDown().consume(); down = true
                    haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    act()
                    val more = if (repeats) scope.launch { delay(420); while (true) { act(); delay(110) } } else null
                    waitForUpOrCancellation(); more?.cancel(); down = false
                }
            },
        Alignment.Center,
    ) {
        val ink = (if (down) Dark else Ink).copy(alpha = if (enabled) 1f else 0.35f)
        if (icon == null) T(label, size = 21.sp, bold = true, color = ink) else Box(Modifier.rotate(turn)) { Glyph(icon, 34.dp, ink) }
    }
}

@Composable
private fun RowScope.Labelled(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) =
    Press({ if (enabled) onClick() }, Modifier.weight(1f).height(66.dp), base = Panel, label = label, align = Alignment.Center, ink = Ink.copy(alpha = if (enabled) 1f else 0.35f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) { Glyph(icon); T(label, size = 13.sp, lines = 1, align = TextAlign.Center) }
    }

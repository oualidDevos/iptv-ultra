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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import ultra.core.*

/** On the TV: a phone wants to share. Nothing is sent before somebody says yes here. */
@Composable
fun ShareDialog(desk: SyncDesk, phone: Paired) = Dialog({ desk.reply(false) }) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.widthIn(max = 520.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(tr("Keep this TV and %s the same?", phone.name), size = 22.sp, bold = true)
        T(tr("Favorites, watched marks, what you watched last and where you stopped will be the same on both. You can stop this at any time under Settings, Phone as remote."), color = Mute)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Yes, share"), modifier = Modifier.focusRequester(first), main = true) { desk.reply(true) }
            Action(tr("No")) { desk.reply(false) }
        }
    }
}

/** On the phone: turns sharing with a TV on or off, and tells how it goes. */
@Composable
fun SyncPage(m: Model) {
    val close = { m.openSync = false }
    BackHandler(onBack = close)
    val sync = (LocalContext.current.applicationContext as UltraApp).sync
    val tv = m.user.tvs.firstOrNull() ?: return LaunchedEffect(Unit) { close() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconPress(Icons.Back, tr("Close"), onClick = close)
            T(tr("Phone and TV in sync"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
        }
        T(tr("Start a film on one and continue on the other. Favorites, watched marks and what you watched last are the same on both, also what you remove."), color = Mute)
        Switch(tv.name, tr("Playlists, logins, the PIN and settings are never sent."), tv.sync.on) { sync.turn(tv, it) }
        val people = sync.people[tv.id]
        if (tv.sync.on && !tv.sync.waiting && people != null && m.user.mustChoose(tv.sync, people)) WhoIsIt(m, sync, tv, people)
        else SyncState(sync.state[tv.id], tv)
        if (tv.sync.on) T(tr("Both exchange what is new while Iptv Ultra is open on the TV and on this phone, on the same Wi-Fi. While it is closed here, the phone looks about every 15 minutes, when Android allows it."), size = 14.sp, color = Mute)
        if (m.user.tvs.size > 1) T(tr("To choose another TV, open the remote and press More."), size = 14.sp, color = Mute)
    }
}

@Composable
private fun SyncState(state: PhoneSync.State?, tv: Paired) {
    val text = when {
        state == PhoneSync.State.REFUSED && !tv.sync.on -> tr("Sharing was turned off on the TV.")
        !tv.sync.on -> return
        state == PhoneSync.State.WAITING -> tr("Now say yes on the TV.")
        state == PhoneSync.State.AWAY -> tr("The TV can't be reached now. It goes on by itself when Iptv Ultra is open there.")
        state == PhoneSync.State.UNPAIRED -> tr("This phone is no longer paired with the TV. Scan the code on the TV again.")
        state == PhoneSync.State.OLD -> tr("Update Iptv Ultra on the TV first.")
        state == PhoneSync.State.NOTHING -> tr("No playlist is on both. Add the same one on the phone and the TV, with the same address and username.")
        state == PhoneSync.State.DONE && tv.sync.last > 0 -> tr("In sync. Last change: %s", clock(tv.sync.last))
        else -> tr("Connecting")
    }
    T(text, Modifier.fillMaxWidth().background(Panel, Round).padding(14.dp))
}

/** Names that differ don't tell who is who, and nothing of this person is sent until that is clear. */
@Composable
private fun WhoIsIt(m: Model, sync: PhoneSync, tv: Paired, people: List<SyncPerson>) {
    T(m.user.person?.let { tr("Who is %s on the TV?", it.name) } ?: tr("Who are you on the TV?"), size = 18.sp, bold = true)
    T(tr("Nothing of yours is shared until you choose."), color = Mute)
    if (people.isEmpty()) Action(tr("The TV has no profiles: share with everyone there")) { sync.pick(tv, "") }
    people.forEach { p -> Action(p.name) { sync.pick(tv, p.id) } }
}

/** Shown on the remote until the person has decided once. */
@Composable
fun SyncOffer(m: Model, tv: Paired) {
    if (tv.sync.asked) return
    Column(Modifier.fillMaxWidth().background(Panel, Round).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        T(tr("Continue on this phone what you started on the TV?"), bold = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Set up")) { m.openSync = true }
            Action(tr("Not now")) { m.change { u -> u.copy(tvs = u.tvs.map { if (it.id == tv.id) it.copy(sync = it.sync.copy(asked = true)) else it }) } }
        }
    }
}

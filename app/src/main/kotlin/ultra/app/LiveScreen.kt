package ultra.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import ultra.core.*

/** The channels of the chosen group, looked up again only when they can have changed. */
@Composable
private fun channels(m: Model) = remember(m.live, m.group, m.user.source?.id, if (m.group == FAVORITES) m.user.favorites else null, if (m.group == RECENT) m.user.recent else null) { m.channels(m.group) }

@Composable
fun LiveScreen(m: Model, wide: Boolean) {
    val list = channels(m)
    val query = typed(m)
    if (wide) Row(Modifier.fillMaxSize()) {
        GroupList(m, query, Modifier.width(176.dp).fillMaxHeight())
        Column(Modifier.weight(1f).fillMaxHeight()) {
            FilterField(m, m.group, tr("Search categories and channels"))
            ChannelList(m, list, query, Modifier.weight(1f))
        }
        Column(Modifier.weight(1.15f).fillMaxHeight().padding(end = 20.dp, top = 16.dp), Arrangement.spacedBy(14.dp)) {
            Stage(m, list); StageInfo(m)
        }
    } else Column(Modifier.fillMaxSize()) {
        Stage(m, list)
        StageInfo(m, Modifier.padding(16.dp, 12.dp, 16.dp, 2.dp))
        GroupChips(m, listOf(ALL, FAVORITES, RECENT) + m.groups, m.group, m.user.sortLive, { by -> m.change { it.copy(sortLive = by) } }) { m.group = it }
        ChannelList(m, list, query, Modifier.weight(1f))
    }
}

@Composable
private fun Stage(m: Model, list: List<Item>) = Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
    val p = m.playback
    if (p.item == null) {
        // A test card, until something plays.
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f)) { (listOf(Ink) + Bars).forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) } }
            Box(Modifier.fillMaxWidth().weight(0.42f).background(Dark), Alignment.CenterStart) {
                T(if (list.isEmpty()) tr("No channels here yet") else tr("Pick a channel to start"), Modifier.padding(horizontal = 18.dp), 20.sp, bold = true)
            }
        }
    } else {
        Video(p, Modifier.fillMaxSize(), subtitles = m.user.subtitleSize, box = m.user.subtitleBox)
        p.casting.device?.let { T(tr("Playing on %s", it), Modifier.align(Alignment.Center).padding(20.dp), 18.sp, bold = true) }
        Box(Modifier.fillMaxSize().then(if (LocalTv.current) Modifier else Modifier.clickable { m.full = true })) {
            if (p.status == Status.LOADING) T(tr("Loading"), Modifier.align(Alignment.Center).background(Ground.copy(alpha = 0.8f), Round).padding(16.dp, 8.dp), bold = true)
            if (p.status == Status.ERROR) T(p.message, Modifier.align(Alignment.Center).padding(20.dp))
        }
    }
}

@Composable
private fun StageInfo(m: Model, modifier: Modifier = Modifier) {
    val item = m.playback.item ?: return
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(item.name, size = 20.sp, bold = true, lines = 1)
                val copy = m.playback.copy
                if (copy != null) T(tr("Playing %s", copy.name), size = 14.sp, color = Mute, lines = 1)
                else if (item.group.isNotBlank()) T(item.group, size = 14.sp, color = Mute, lines = 1)
            }
            if (item.kind == Kind.LIVE) {
                val fav = m.user.isFavorite(item.id)
                IconPress(if (fav) Icons.StarOn else Icons.Star, if (fav) tr("Remove from favorites") else tr("Add to favorites")) { m.change { it.toggleFavorite(item.id) } }
            }
            if (item.archiveDays > 0) IconPress(Icons.Replay, tr("Past programmes")) { m.openArchive = item }
            CastButton(p = m.playback)
            if (m.playback.status == Status.ERROR) IconPress(Icons.Refresh, tr("Try again")) { m.playback.tryAgain() }
            else IconPress(Icons.Full, tr("Full screen")) { m.full = true }
        }
        NowNext(m, item)
        m.programme(item)?.about?.takeIf { it.isNotBlank() }?.let { T(it, size = if (LocalTv.current) 16.sp else 15.sp, color = Mute, lines = if (LocalTv.current) 5 else 2) }
    }
}

@Composable
private fun GroupList(m: Model, query: String, modifier: Modifier) = LazyColumn(modifier.focusRestorer(), contentPadding = PaddingValues(8.dp, 16.dp)) {
    item {
        Press({ m.openFilter() }, Modifier.fillMaxWidth().heightIn(min = 46.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Glyph(Icons.Search, 18.dp); T(tr("Search in categories"), lines = 2) }
        }
    }
    items(narrowed(listOf(ALL, FAVORITES, RECENT) + m.groups, m.group, query)) { g -> GroupItem(m, g, m.group == g, Modifier.fillMaxWidth()) { m.group = g; m.pickedGroup(g) } }
}

private fun built(g: String) = g == ALL || g == FAVORITES || g == RECENT

/** The categories to offer while [query] is typed. The chosen one and the app's own ones always stay. */
private fun narrowed(groups: List<String>, selected: String, query: String): List<String> {
    if (query.isBlank()) return groups
    val hit = finder(query)
    return groups.filter { built(it) || it == selected || hit(it) }
}

/** A category that was found by its name is then shown whole, ready to be searched itself. */
private fun Model.pickedGroup(g: String) { if (!built(g) && filter != null) filter = "" }

/** What is typed in the filter, a moment later, so that long lists aren't searched for every letter. */
@Composable
fun typed(m: Model): String {
    val now = m.filter.orEmpty().trim()
    var settled by remember { mutableStateOf(now) }
    LaunchedEffect(now) { if (now.isNotEmpty()) delay(150); settled = now }
    return if (now.isEmpty()) "" else settled
}

@Composable
private fun FilterField(m: Model, group: String, label: String) {
    val text = m.filter ?: return
    val focus = remember { FocusRequester() }
    BackHandler { m.filter = null }
    LaunchedEffect(Unit) { if (m.filterOpened) { m.filterOpened = false; delay(80); runCatching { focus.requestFocus() } } }
    DisposableEffect(Unit) { onDispose { m.typingFilter = false } }
    Row(Modifier.padding(12.dp, 10.dp, 6.dp, 4.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
        Field(text, { m.filter = it }, if (built(group)) label else tr("Search in %s", group), Modifier.weight(1f).focusRequester(focus).onFocusChanged { m.typingFilter = it.hasFocus }, ime = ImeAction.Search)
        IconPress(Icons.Close, tr("Close the search"), size = 50.dp) { m.filter = null }
    }
}

/** The channels over the picture, to change without leaving it. Left goes to the categories, right closes. */
@Composable
fun ChannelPanel(m: Model, onClose: () -> Unit) {
    var groups by remember { mutableStateOf(false) }
    val list = channels(m)
    val focus = remember { FocusRequester() }
    BackHandler { if (groups) groups = false else onClose() }
    if (LocalTv.current) LaunchedEffect(groups, m.group) { if (groups || list.isEmpty()) { delay(80); runCatching { focus.requestFocus() } } }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onClose() } }) {
        Column(
            Modifier.widthIn(max = 360.dp).fillMaxWidth().fillMaxHeight().background(Ground.copy(alpha = 0.94f)).pointerInput(Unit) { detectTapGestures { } }.safeDrawingPadding()
                .onPreviewKeyEvent { e ->
                    val left = e.key == Key.DirectionLeft
                    if (!left && e.key != Key.DirectionRight) false
                    else { if (e.type == KeyEventType.KeyDown) { if (left) groups = true else if (groups) groups = false else onClose() }; true }
                },
        ) {
            Press({ groups = !groups }, Modifier.fillMaxWidth().padding(8.dp, 8.dp, 8.dp, 0.dp).heightIn(min = 48.dp).then(if (!groups) Modifier.focusRequester(focus) else Modifier), base = Raised) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!groups) Glyph(Icons.Back, 18.dp)
                    T(if (groups) tr("Categories") else if (built(m.group)) tr(m.group) else m.group, bold = true, lines = 1)
                }
            }
            if (groups) {
                val all = listOf(ALL, FAVORITES, RECENT) + m.groups
                LazyColumn(Modifier.weight(1f), remember { androidx.compose.foundation.lazy.LazyListState((all.indexOf(m.group) - 2).coerceAtLeast(0)) }, contentPadding = PaddingValues(8.dp)) {
                    items(all) { g -> GroupItem(m, g, g == m.group, Modifier.fillMaxWidth().then(if (g == m.group) Modifier.focusRequester(focus) else Modifier)) { m.group = g; groups = false } }
                }
            } else ChannelList(m, list, "", Modifier.weight(1f)) { c -> if (c.id == m.playback.item?.id) onClose() else m.play(c, list) }
        }
    }
}

@Composable
fun NothingFound(query: String, modifier: Modifier = Modifier) =
    Empty(tr("Nothing found"), tr("Nothing here matches %s.", query), modifier)

@Composable
private fun GroupItem(m: Model, g: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val locked = !m.unlocked && m.user.isLocked(g)
    Press({ if (locked) m.pinAsk = onClick else onClick() }, modifier.heightIn(min = 46.dp), base = if (active) Raised else Color.Transparent, active = active) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (locked) Glyph(Icons.Lock, 17.dp)
            T(if (built(g)) tr(g) else g, bold = active, lines = 2, color = if (active) LocalInk.current else LocalInk.current.copy(alpha = 0.8f))
        }
    }
}

@Composable
fun GroupChips(m: Model, groups: List<String>, selected: String, sort: Sort, onSort: (Sort) -> Unit, onPick: (String) -> Unit) = Column {
    val live = RECENT in groups
    val query = typed(m)
    FilterField(m, selected, if (live) tr("Search categories and channels") else tr("Search categories and titles"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (m.filter == null) IconPress(Icons.Search, tr("Search in categories"), Modifier.padding(start = 6.dp)) { m.openFilter() }
        LazyRow(Modifier.weight(1f).focusRestorer(), contentPadding = PaddingValues(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(narrowed(groups, selected, query)) { g -> GroupItem(m, g, g == selected) { onPick(g); m.pickedGroup(g) } }
        }
        if (!live) IconPress(Icons.Download, tr("Downloads")) { m.openDownloads = true }
        SortButton(sort, onSort, live)
    }
}

@Composable
private fun SortButton(sort: Sort, onSort: (Sort) -> Unit, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    IconPress(Icons.Sort, tr("Sort"), Modifier.padding(end = 6.dp)) { open = true }
    val names = mapOf(Sort.PROVIDER to tr("Provider's order"), Sort.NAME to tr("A to Z"), Sort.NEWEST to tr("Newest first"), Sort.RATING to tr("Best rated first"))
    if (open) ChoiceDialog(tr("Sort"), names.filterKeys { !live || it == Sort.PROVIDER || it == Sort.NAME }.map { (k, v) -> Choice(v, k == sort) { onSort(k) } }) { open = false }
}

@Composable
private fun ChannelList(m: Model, all: List<Item>, query: String, modifier: Modifier, onPick: (Item) -> Unit = { m.open(it, all) }) {
    val list = found(m, all, query, m.group == ALL, { it.group }) { it.name }
    if (list.isEmpty() && all.isNotEmpty()) return NothingFound(query, modifier)
    if (list.isEmpty()) {
        when (m.group) {
            FAVORITES -> Empty(tr("No favorites yet"), tr("Hold a channel, or press the star while it plays, to keep it here."), modifier)
            RECENT -> Empty(tr("Nothing watched yet"), tr("Channels you watch show up here."), modifier)
            else -> Empty(if (m.busy.isBlank()) tr("No live channels") else tr("One moment"), if (m.busy.isBlank()) tr("This playlist has no live channels to show.") else m.busy, modifier)
        }
        return
    }
    val state = remember(m.group, query) { androidx.compose.foundation.lazy.LazyListState((list.indexOfFirst { it.id == m.playback.item?.id } - 2).coerceAtLeast(0)) }
    val first = remember { FocusRequester() }
    val target = remember(list, m.playback.item?.id) { m.playback.item?.id?.takeIf { id -> list.any { it.id == id } } ?: list.first().id }
    if (LocalTv.current) LaunchedEffect(Unit) { delay(120); if (!m.typingFilter && !m.filterOpened) runCatching { first.requestFocus() } }
    LazyColumn(modifier.focusRestorer(), state, contentPadding = PaddingValues(8.dp, 8.dp, 8.dp, 24.dp)) {
        items(list, key = { it.id }) { c -> ChannelRow(m, c, if (c.id == target) Modifier.focusRequester(first) else Modifier) { onPick(c) } }
    }
}

@Composable
fun ChannelRow(m: Model, c: Item, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val playing = m.playback.item?.id == c.id
    val on = m.programme(c)
    Press(
        onClick, modifier.fillMaxWidth(), base = if (playing) Raised else Color.Transparent, active = playing,
        onLong = { m.change { it.toggleFavorite(c.id) } }, pad = PaddingValues(8.dp, 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Logo(c.name, c.logo, Modifier.size(58.dp, 44.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                T(c.name, size = 17.sp, bold = true, lines = 1)
                if (on != null) { T(on.title, size = 15.sp, dim = true, lines = 1); Progress((m.now - on.start).toFloat() / (on.end - on.start)) }
            }
            if (m.user.isFavorite(c.id)) Glyph(Icons.StarOn, 16.dp)
            T("${c.number}", size = 14.sp, dim = true)
        }
    }
}

// The guide: channels down, time across.

private const val MINUTE = 60_000L
private const val SPAN = 24 * 60 // minutes shown
private val PerMinute = 4.dp

@Composable
fun GuideScreen(m: Model, wide: Boolean) {
    val start = remember(m.now / (30 * MINUTE)) { m.now / (30 * MINUTE) * (30 * MINUTE) - 30 * MINUTE }
    val all = channels(m)
    val query = typed(m)
    val list = found(m, all, query, m.group == ALL, { it.group }) { it.name }
    val scroll = rememberScrollState()
    var detail by remember { mutableStateOf<Pair<Item, Programme>?>(null) }
    val name = if (wide) 176.dp else 92.dp
    val first = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(Unit) { delay(150); runCatching { first.requestFocus() } }

    LeftToRight { Column(Modifier.fillMaxSize()) {
        GroupChips(m, listOf(ALL, FAVORITES, RECENT) + m.groups, m.group, m.user.sortLive, { by -> m.change { it.copy(sortLive = by) } }) { m.group = it }
        if (m.guide.isEmpty()) {
            Empty(
                if (m.busy.isBlank()) tr("No TV guide") else tr("One moment"),
                if (m.busy.isBlank()) tr("This playlist did not come with a guide. You can give the address of an XMLTV guide when you add a playlist.") else m.busy,
            )
        } else if (list.isEmpty() && all.isNotEmpty()) NothingFound(query)
        else {
        val nowX = with(LocalDensity.current) { (PerMinute * ((m.now - start) / MINUTE).toInt()).toPx() }
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            T(clock(m.now), Modifier.width(name).padding(start = 14.dp), bold = true)
            Row(Modifier.horizontalScroll(scroll)) { repeat(SPAN / 30) { i -> T(clock(start + i * 30 * MINUTE), Modifier.width(PerMinute * 30), 14.sp, color = Mute) } }
        }
        // A whole day in each row is far too much to draw at once: about a screen on both sides of what is seen.
        val perMinute = with(LocalDensity.current) { PerMinute.toPx() }
        val near by remember(perMinute) { derivedStateOf { val at = (scroll.value / perMinute).toInt() / 120 * 120; at - 240..at + 600 } }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(list, key = { it.id }) { c ->
                Row(Modifier.fillMaxWidth().height(62.dp).padding(vertical = 2.dp)) {
                    Press({ m.open(c, list) }, Modifier.width(name).fillMaxHeight().padding(start = 8.dp, end = 4.dp), base = Panel, pad = PaddingValues(10.dp, 4.dp)) {
                        T(c.name, size = 15.sp, bold = true, lines = 2)
                    }
                    Row(
                        Modifier.weight(1f).horizontalScroll(scroll).drawWithContent {
                            drawContent(); drawRect(OnAir, Offset(nowX, 0f), Size(2.dp.toPx(), size.height))
                        },
                    ) { Slots(m, c, start, near, if (c.id == list.first().id) first else null) { detail = c to it } }
                }
            }
        }
        }
    } }
    detail?.let { (c, p) ->
        Dialog({ detail = null }) {
            Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(10.dp)) {
                T(p.title, size = 22.sp, bold = true)
                T(tr("%1\$s, %2\$s to %3\$s", c.name, clock(p.start), clock(p.end)), color = Mute)
                if (p.about.isNotBlank()) T(p.about, lines = 9)
                val ok = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { ok.requestFocus() } }
                val on = m.now in p.start until p.end
                Action(if (on) tr("Watch now") else tr("Go to channel"), Icons.Play, Modifier.focusRequester(ok), main = true) { detail = null; m.play(c, list); m.full = m.playback.item?.id == c.id }
                if (p.start > m.now + MINUTE) RemindButton(m, c, p) { detail = null }
                if (p.end > m.now) RecordButton(m, c, p) { detail = null }
                if (c.archiveDays > 0) Action(tr("Past programmes"), Icons.Replay) { detail = null; m.openArchive = c }
            }
        }
    }
}

/** Records a programme that is on, or sets one that is still to come. */
@Composable
private fun RecordButton(m: Model, c: Item, p: Programme, onDone: () -> Unit) {
    if (p.start <= m.now) {
        val r = m.recording(c)
        return Action(if (r != null) tr("Stop recording") else tr("Record"), Icons.Record) { if (r != null) m.recorder.stop(r.id) else m.record(c, p.end + LATE, p); onDone() }
    }
    val set = m.user.plan(c, p) != null
    Action(if (set) tr("Cancel the recording") else tr("Record"), Icons.Record) {
        m.togglePlan(c, p)
        if (!set) m.notice = tr("It will be recorded. Keep this device on and connected.")
        onDone()
    }
}

@Composable
private fun RemindButton(m: Model, c: Item, p: Programme, onDone: () -> Unit) {
    val context = LocalContext.current
    val tv = LocalTv.current
    val set = m.user.reminder(c, p) != null
    fun toggle() {
        m.toggleReminder(c, p)
        if (!set) m.notice = when {
            tv -> tr("The reminder shows just before the start, if the app is open then.")
            canNotify(context) -> tr("You will be reminded just before the start.")
            else -> tr("Notifications are off for this app, so the reminder only shows while it is open.")
        }
        onDone()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { toggle() }
    Action(if (set) tr("Cancel the reminder") else tr("Remind me"), Icons.Bell) {
        if (!set && !tv && !canNotify(context)) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS) else toggle()
    }
}

@Composable
private fun Slots(m: Model, c: Item, start: Long, near: IntRange, first: FocusRequester?, onPick: (Programme) -> Unit) {
    val end = start + SPAN * MINUTE
    // Gaps between programmes become empty slots, so that every row keeps the same time scale.
    val slots = remember(m.guide, c.id, start) {
        val out = ArrayList<Pair<Programme?, Int>>()
        var at = start
        for (p in m.programmes(c)) {
            if (p.end <= at || p.start >= end) continue
            val a = maxOf(p.start, at)
            val gap = ((a - at) / MINUTE).toInt()
            if (gap > 0) out += null to gap
            val b = minOf(p.end, end)
            val minutes = ((b - start) / MINUTE - (a - start) / MINUTE).toInt()
            if (minutes > 0) out += p to minutes
            at = b
        }
        if (at < end) out += null to ((end - at) / MINUTE).toInt()
        out
    }
    val current = slots.indexOfFirst { (p, _) -> p != null && m.now in p.start until p.end }
    var at = 0
    var skipped = 0
    slots.forEachIndexed { i, (p, minutes) ->
        val from = at
        at += minutes
        if (at <= near.first || from >= near.last) { skipped += minutes; if (i == slots.lastIndex || at <= near.first && at + slots[i + 1].second > near.first) { Spacer(Modifier.width(PerMinute * skipped)); skipped = 0 }; return@forEachIndexed }
        val w = Modifier.width(PerMinute * minutes).fillMaxHeight().padding(end = 3.dp)
        if (p == null) Box(w) else Press(
            { onPick(p) }, if (i == current && first != null) w.focusRequester(first) else w, base = if (i == current) Raised else Panel,
            pad = PaddingValues(if (minutes < 12) 4.dp else 10.dp, 4.dp), label = p.title,
        ) { if (minutes >= 8) Column { T(p.title, size = 15.sp, bold = i == current, lines = 1); val bell = m.user.reminder(c, p) != null; Row(verticalAlignment = Alignment.CenterVertically) { if (bell) Glyph(Icons.Bell, 15.dp); T(clock(p.start), size = 13.sp, dim = true, lines = 1) } } }
    }
}

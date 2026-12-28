package ultra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ultra.core.*

/** What a page shows. It is kept while other pages are open. */
class Look { var group by mutableStateOf<Group>(Group.All); var query by mutableStateOf(""); var pin by mutableStateOf<String?>(null) }
private val looks = Page.entries.associateWith { Look() }
fun forgetLooks() = looks.values.forEach { it.group = Group.All; it.query = ""; it.pin = null }

private fun Group.words() = when (this) { Group.All -> t("All"); Group.Favorites -> t("Favorites"); Group.Recent -> t("Recent"); is Group.Named -> name }

/** Null while the list is being made for the first time. Typing waits a moment, so that each letter doesn't start a search. */
@Composable
private fun <T> found(m: Model, look: Look, sort: Sort, find: suspend () -> List<T>): List<T>? {
    var list by remember { mutableStateOf<List<T>?>(null) }
    var last by remember { mutableStateOf(look.query) }
    // Favorites and recent ones change the list only where they are what it shows.
    val marks = when (look.group) { Group.Favorites -> m.user.favorites; Group.Recent -> m.user.recent; else -> null }
    LaunchedEffect(m.catalog, look.group, look.query, sort, m.rules, marks) {
        if (look.query != last) { last = look.query; delay(120) }
        list = find()
    }
    return list
}

@Composable
private fun Groups(m: Model, look: Look, all: List<Pair<String, Int>>, extra: List<Group>) {
    var find by rememberSaveable { mutableStateOf("") }
    val state = rememberLazyListState()
    val shown = remember(all, find, m.rules.third) {
        val fits = finder(find); val id = m.user.source?.id
        all.filter { (g, _) -> "$id/$g" !in m.user.hiddenGroups && (find.isBlank() || fits(g)) }
    }
    Column(Modifier.width(212.dp).fillMaxHeight().padding(start = 12.dp, top = 14.dp), Arrangement.spacedBy(8.dp)) {
        Field(find, { find = it }, t("Find a category"), inside = true, icon = Icons.Search)
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state) {
                if (find.isBlank()) items(extra) { g -> Press({ look.group = g }, Modifier.fillMaxWidth(), active = look.group == g) { T(g.words(), bold = look.group == g, lines = 1) } }
                items(shown, key = { it.first }) { (name, n) ->
                    val g = Group.Named(name); val on = look.group == g
                    val locked = !m.mayShow(name)
                    Press({ if (locked) look.pin = name else look.group = g }, Modifier.fillMaxWidth(), active = on) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            T(name, Modifier.weight(1f), bold = on, lines = 1, dim = !on)
                            if (locked) Glyph(Icons.Lock, 14.dp, Mute) else T("$n", size = 12.sp, color = Mute)
                        }
                    }
                }
            }
            Bar(state)
        }
    }
    look.pin?.let { g -> PinDialog(m, { look.pin = null }) { look.group = Group.Named(g) } }
}

@Composable
private fun Sorter(sort: Sort, kinds: List<Sort>, choose: (Sort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun name(s: Sort) = when (s) { Sort.PROVIDER -> t("Provider's order"); Sort.NAME -> t("A to Z"); Sort.NEWEST -> t("Newest first"); Sort.RATING -> t("Best rated first") }
    IconPress(Icons.Sort, t("Sort"), base = if (sort == Sort.PROVIDER) Color.Transparent else Raised) { open = true }
    if (open) ChoiceDialog(t("Sort"), kinds.map { Choice(name(it), it == sort) { choose(it) } }) { open = false }
}

/** What a page says when it has nothing to list. */
@Composable
private fun Nothing(m: Model, look: Look, what: String, none: String, problem: String, hint: String) = when {
    look.query.isNotBlank() -> Empty(t("Nothing found"), t("Nothing here matches %s.", look.query))
    m.catalog == null && m.problem.isNotBlank() -> Empty(what, m.problem) { Action(t("Try again"), Icons.Refresh) { m.load() } }
    m.catalog == null || m.busy.isNotEmpty() -> Empty(m.busy.ifBlank { t("Loading") }, "")
    look.group == Group.Favorites -> Empty(t("No favorites yet"), hint)
    look.group == Group.Recent -> Empty(t("Nothing watched yet"), t("Channels you watch show up here."))
    problem.isNotBlank() -> Empty(what, problem) { Action(t("Try again"), Icons.Refresh) { m.load(force = true) } }
    else -> Empty(none, "")
}

// Live

@Composable
fun LiveScreen(m: Model) {
    val look = looks.getValue(Page.LIVE)
    val list = found(m, look, m.user.sortLive) { m.items(Kind.LIVE, look.group, look.query) }
    Row(Modifier.fillMaxSize()) {
        Groups(m, look, m.catalog?.liveGroups.orEmpty(), listOf(Group.All, Group.Favorites, Group.Recent))
        Column(Modifier.weight(0.42f).widthIn(min = 260.dp).fillMaxHeight().padding(top = 14.dp), Arrangement.spacedBy(8.dp)) {
            Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Field(look.query, { look.query = it }, t("Search in this list"), Modifier.weight(1f), inside = true, icon = Icons.Search)
                Sorter(m.user.sortLive, listOf(Sort.PROVIDER, Sort.NAME)) { s -> m.change { it.copy(sortLive = s) } }
            }
            if (list != null && list.isEmpty()) Nothing(m, look, t("No live channels"), t("No live channels"), "", t("Press the star of a channel to keep it here."))
            else key(look.group, look.query) {
                val state = rememberLazyListState(list.orEmpty().indexOfFirst { it.id == m.playing?.id }.coerceAtLeast(0))
                Box(Modifier.weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state) { items(list.orEmpty(), key = { it.id }) { c -> ChannelRow(m, c, list.orEmpty()) } }
                    Bar(state)
                }
            }
        }
        Preview(m, Modifier.weight(0.58f).fillMaxHeight().padding(14.dp))
    }
}

@Composable
fun ChannelRow(m: Model, c: Item, among: List<Item>) {
    val on = m.playing?.id == c.id
    val p = m.programme(c)
    Press({ if (!on || m.player.phase == Phase.FAILED) m.watch(c, among) }, Modifier.fillMaxWidth(), active = on, onDouble = { if (!on) m.watch(c, among); m.big = true }, keys = false, pad = PaddingValues(8.dp, 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Logo(c.name, c.logo, Modifier.size(50.dp, 38.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                T(c.name, bold = true, lines = 1)
                if (p != null) { T(p.title, size = 13.sp, dim = true, lines = 1); Progress((m.now - p.start).toFloat() / (p.end - p.start)) }
            }
            if (m.user.isFavorite(c.id)) Glyph(Icons.StarOn, 14.dp)
            T("${c.number}", size = 12.sp, color = Mute)
        }
    }
}

@Composable
private fun Preview(m: Model, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(12.dp)) {
    val c = m.playing
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), Alignment.Center) {
        if (c == null) T(t("Pick a channel to start"), color = Mute)
        else {
            Press({}, Modifier.fillMaxSize(), over = Color.Transparent, onDouble = { m.big = true; m.full = true }, keys = false, pad = PaddingValues(0.dp), label = t("Full screen")) { Video(m.player.frames, Fit.entries[m.local.fit], Modifier.fillMaxSize()) }
            Status(m)
        }
    }
    if (c == null) return@Column
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(c.name, size = 19.sp, bold = true, lines = 1); T(c.group, size = 13.sp, color = Mute, lines = 1) }
        val on = m.user.isFavorite(c.id)
        IconPress(if (on) Icons.StarOn else Icons.Star, t(if (on) "Remove from favorites" else "Add to favorites"), keys = false) { m.change { it.toggleFavorite(c.id) } }
        IconPress(if (m.player.muted) Icons.Muted else Icons.Audio, t(if (m.player.muted) "Unmute" else "Mute"), keys = false) { m.player.choose(muted = !m.player.muted) }
        IconPress(Icons.Close, t("Stop"), keys = false) { m.stop() }
        IconPress(Icons.Full, t("Full screen"), keys = false) { m.big = true; m.full = true }
    }
    val all = remember(c.id, m.guide) { m.guide.forItem(c) }
    val p = all.at(m.now)
    if (p != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { T(p.title, Modifier.weight(1f), 16.sp, bold = true, lines = 2); T(t("%1\$s to %2\$s", clock(p.start), clock(p.end)), color = Mute) }
    if (p != null) Progress((m.now - p.start).toFloat() / (p.end - p.start))
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (p != null && p.about.isNotBlank()) item { T(p.about, Modifier.padding(bottom = 6.dp), dim = true) }
        items(all.filter { it.start > m.now }.take(20)) { n -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { T(clock(n.start), Modifier.width(44.dp), color = Mute); T(n.title, lines = 1) } }
        if (all.isEmpty()) item { T(if (m.guideProblem.isNotBlank()) t("Channels are ready, but not the TV guide.") + " " + m.guideProblem else t("Double-click the picture for full screen."), color = Mute) }
    }
}

/** What lies over the picture while it isn't there. */
@Composable
fun Status(m: Model) = when (m.player.phase) {
    Phase.LOADING -> Box(Modifier.background(Color(0xCC111213), Round).padding(14.dp, 9.dp)) { T(t("Loading"), bold = true) }
    Phase.FAILED -> Column(Modifier.widthIn(max = 420.dp).background(Color(0xE6111213), Round).padding(18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        T(m.whyNot.ifBlank { t("This stream could not be played.") }, center = true)
        Action(t("Try again"), Icons.Refresh) { m.player.again() }
    }
    else -> Unit
}

// Movies and series

@Composable
fun Poster(name: String, art: String, part: Float? = null, favorite: Boolean = false, finished: Boolean = false, under: String = "", modifier: Modifier = Modifier, onClick: () -> Unit) =
    Press(onClick, modifier, pad = PaddingValues(5.dp), label = name) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box {
                Logo(name, art, Modifier.fillMaxWidth().aspectRatio(2f / 3f), poster = true, textSize = 16.sp)
                if (favorite) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).background(Dark, Round).padding(4.dp)) { Glyph(Icons.StarOn, 13.dp, Ink) }
                if (finished) Box(Modifier.align(Alignment.TopStart).padding(5.dp).background(Dark, Round).padding(4.dp)) { Glyph(Icons.Check, 13.dp, Ink) }
                if (part != null) Progress(part, Modifier.align(Alignment.BottomCenter))
            }
            T(name, size = 13.sp, lines = 1)
            if (under.isNotBlank()) T(under, size = 12.sp, color = Mute, lines = 1)
        }
    }

private val poster = 132.dp

@Composable
private fun <T : Any> Titles(
    m: Model, look: Look, list: List<T>?, groups: List<Pair<String, Int>>, sort: Sort, choose: (Sort) -> Unit, id: (T) -> String,
    empty: @Composable () -> Unit, more: LazyGridScope.() -> Unit, cell: @Composable (T) -> Unit,
) = Row(Modifier.fillMaxSize()) {
    Groups(m, look, groups, listOf(Group.All, Group.Favorites))
    Column(Modifier.weight(1f).fillMaxHeight().padding(top = 14.dp, start = 2.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Field(look.query, { look.query = it }, t("Search in this list"), Modifier.width(320.dp), inside = true, icon = Icons.Search)
            Spacer(Modifier.weight(1f))
            if (list != null) T("%,d".format(ultra.app.Words.locale, list.size), color = Mute)
            Sorter(sort, Sort.entries, choose)
        }
        if (list != null && list.isEmpty()) empty()
        else key(look.group, look.query, sort) {
            val state = rememberLazyGridState()
            Box(Modifier.weight(1f)) {
                LazyVerticalGrid(GridCells.Adaptive(poster), Modifier.fillMaxSize().padding(end = 12.dp), state, PaddingValues(bottom = 24.dp)) {
                    if (look.group == Group.All && look.query.isBlank()) more()
                    items(list.orEmpty(), key = id) { cell(it) }
                }
                Bar(state)
            }
        }
    }
}

private fun LazyGridScope.shelf(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) {
    Column(Modifier.padding(bottom = 10.dp), Arrangement.spacedBy(6.dp)) { T(title, Modifier.padding(start = 6.dp), 17.sp, bold = true); LazyRow(content = content) }
}

@Composable
fun MoviesScreen(m: Model) {
    val look = looks.getValue(Page.MOVIES)
    val list = found(m, look, m.user.sortMovies) { m.items(Kind.MOVIE, look.group, look.query) }
    val going = m.user.filmsToContinue().filter { it.item.id.startsWith("xc|") || m.mayShow(it.item.group) }
    Titles(m, look, list, m.catalog?.movieGroups.orEmpty(), m.user.sortMovies, { s -> m.change { it.copy(sortMovies = s) } }, { it.id },
        { Nothing(m, look, t("Could not load the movies"), t("Your provider's list has no movies."), m.catalog?.lib?.moviesProblem.orEmpty(), t("Press the star on its page to keep it here.")) },
        { if (going.isNotEmpty()) { shelf(t("Continue watching")) { items(going, key = { it.item.id }) { p -> Poster(p.item.name, p.item.logo, p.at.toFloat() / p.length, modifier = Modifier.width(poster)) { m.watch(p.item) } } }; item(span = { GridItemSpan(maxLineSpan) }) { T(t("All movies"), Modifier.padding(6.dp), 17.sp, bold = true) } } },
    ) { f -> Poster(f.name, f.logo, m.user.position(f.id)?.let { it.at.toFloat() / it.length }, m.user.isFavorite(f.id), m.user.isFinished(f.id)) { m.film = f } }
}

@Composable
fun SeriesScreen(m: Model) {
    val look = looks.getValue(Page.SERIES)
    val list = found(m, look, m.user.sortSeries) { m.series(look.group, look.query) }
    val going = m.user.episodesToContinue().filter { m.mayShow(it.item.group) }
    Titles(m, look, list, m.catalog?.seriesGroups.orEmpty(), m.user.sortSeries, { s -> m.change { it.copy(sortSeries = s) } }, { it.id },
        { Nothing(m, look, t("Could not load the series"), t("Your provider's list has no series."), m.catalog?.lib?.seriesProblem.orEmpty(), t("Press the star on its page to keep it here.")) },
        { if (going.isNotEmpty()) { shelf(t("Continue watching")) { items(going, key = { it.item.id }) { p ->
            val s = m.seriesOf(p.item)
            Poster(s?.name ?: p.item.name, s?.poster ?: p.item.logo, p.at.toFloat() / p.length, under = if (s != null) p.item.name else "", modifier = Modifier.width(poster)) { if (s != null) m.show = s else m.watch(p.item) }
        } }; item(span = { GridItemSpan(maxLineSpan) }) { T(t("All series"), Modifier.padding(6.dp), 17.sp, bold = true) } } },
    ) { s -> Poster(s.name, s.poster, favorite = m.user.isFavorite(s.id)) { m.show = s } }
}

// Search

@Composable
fun SearchScreen(m: Model) {
    val look = looks.getValue(Page.SEARCH)
    val focus = remember { FocusRequester() }
    var found by remember { mutableStateOf<Triple<List<Item>, List<Item>, List<Series>>?>(null) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(look.query, m.catalog, m.rules) {
        if (look.query.isBlank()) { found = null; return@LaunchedEffect }
        delay(150)
        found = Triple(m.items(Kind.LIVE, Group.All, look.query), m.items(Kind.MOVIE, Group.All, look.query), m.series(Group.All, look.query))
    }
    Column(Modifier.fillMaxSize().padding(14.dp), Arrangement.spacedBy(12.dp)) {
        Field(look.query, { look.query = it }, t("Search channels, programmes, movies and series").let { if (ultra.app.Words.code == "en") "Search channels, movies and series" else it }, Modifier.widthIn(max = 560.dp).fillMaxWidth(), inside = true, icon = Icons.Search, focus = focus)
        val (channels, movies, series) = found ?: return@Column
        if (channels.isEmpty() && movies.isEmpty() && series.isEmpty()) { Empty(t("Nothing found"), t("Nothing here matches %s.", look.query)); return@Column }
        val state = rememberLazyGridState()
        LaunchedEffect(look.query) { state.scrollToItem(0) }
        Box(Modifier.weight(1f)) {
            LazyVerticalGrid(GridCells.Adaptive(poster), Modifier.fillMaxSize().padding(end = 12.dp), state) {
                fun title(s: String, n: Int) = item(span = { GridItemSpan(maxLineSpan) }) { Row(Modifier.padding(6.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.Bottom) { T(s, size = 17.sp, bold = true); T("$n", color = Mute) } }
                if (channels.isNotEmpty()) {
                    title(t("Channels"), channels.size)
                    items(channels.take(60), key = { "c" + it.id }, span = { GridItemSpan(minOf(2, maxLineSpan)) }) { c -> Press({ m.go(Page.LIVE); m.watch(c, channels) }, Modifier.fillMaxWidth()) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { Logo(c.name, c.logo, Modifier.size(46.dp, 34.dp)); Column(Modifier.weight(1f)) { T(c.name, bold = true, lines = 1); T(m.programme(c)?.title ?: c.group, size = 12.sp, color = Mute, lines = 1) } } } }
                }
                if (movies.isNotEmpty()) { title(t("Movies"), movies.size); items(movies.take(300), key = { "m" + it.id }) { f -> Poster(f.name, f.logo, favorite = m.user.isFavorite(f.id)) { m.film = f } } }
                if (series.isNotEmpty()) { title(t("Series"), series.size); items(series.take(300), key = { "s" + it.id }) { s -> Poster(s.name, s.poster, favorite = m.user.isFavorite(s.id)) { m.show = s } } }
            }
            Bar(state)
        }
    }
}

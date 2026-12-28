package ultra.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import ultra.core.*

/** A bit of everything: what to go on with, what is on, what may please and what is new. */
@Composable
fun HomeScreen(m: Model, wide: Boolean) {
    val first = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(m.library.isEmpty) { if (m.lastOpened.isBlank()) runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize()) {
        if (!wide) Row(Modifier.padding(16.dp, 8.dp, 8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Column(Modifier.width(IntrinsicSize.Max), Arrangement.spacedBy(5.dp)) { T("Iptv Ultra", size = 24.sp, bold = true); ColourBars(Modifier.fillMaxWidth(), 4.dp) } }
            m.user.person?.let { p -> Press({ m.askWho() }, Modifier.size(48.dp), label = tr("%s, switch person", p.name), pad = PaddingValues(0.dp), align = Alignment.Center) { Face(p, 32.dp) } }
            if (m.user.tvs.isNotEmpty()) IconPress(Icons.Remote, tr("Open the remote")) { m.openRemote = true }
            IconPress(Icons.Settings, tr("Settings")) { m.go(Tab.SETTINGS) }
        }
        if (m.library.isEmpty) return Empty(if (m.busy.isNotBlank()) tr("One moment") else tr("Nothing here yet"), m.busy.ifBlank { tr("Your provider's list is empty.") }) {
            Action(tr("Check again"), Icons.Refresh, Modifier.focusRequester(first)) { m.refresh() }
        }
        val films = m.films
        val series = m.series
        val favorites = m.user.favorites
        val going = remember(m.user.positions, m.user.source?.id, m.unlocked) { (m.user.filmsToContinue() + m.user.episodesToContinue()).filter { m.allowed(it.item) }.sortedByDescending { it.seen } }
        val channels = remember(m.live, favorites, m.user.recent) { (m.channels(FAVORITES) + m.channels(RECENT)).distinctBy { it.id }.take(20).let { mine -> if (mine.size >= 8) mine else (mine + m.live.take(20)).distinctBy { it.id }.take(12) } }
        val likedFilms = remember(films, favorites) { m.user.favoriteIds().let { mine -> if (mine.isEmpty()) emptyList() else films.filter { it.id in mine } } }
        val likedSeries = remember(series, favorites) { m.user.favoriteIds().let { mine -> if (mine.isEmpty()) emptyList() else series.filter { it.id in mine } } }
        val filmPicks = chosen(m.filmPicks, films) { it.id }
        val seriesPicks = chosen(m.seriesPicks, series) { it.id }

        val fresh = m.update?.takeIf { it.version != m.user.skippedUpdate }
        val list = rememberLazyListState()
        // It appears above what is on screen, where a list would not show it.
        LaunchedEffect(fresh) { if (fresh != null && list.firstVisibleItemIndex <= 1) list.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(10.dp, if (wide) 14.dp else 4.dp, 10.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fun films(key: String, title: String, l: List<Item>) = row(key, title, l) { f -> Film(m, f, l) }
            fun series(key: String, title: String, l: List<Series>) = row(key, title, l) { s -> Show(m, s) }
            fresh?.let { r -> item("update") {
                Press({ m.openUpdate = true }, Modifier.padding(horizontal = 4.dp).fillMaxWidth().heightIn(min = 56.dp), base = Raised) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Glyph(Icons.Download)
                        Column(Modifier.weight(1f)) { T(tr("Version %s is ready", r.version), bold = true); T(tr("See what is new and install it"), size = 14.sp, dim = true) }
                    }
                }
            } }
            if (films.isNotEmpty()) item("feature") { Feature(m, Modifier.focusRequester(first)) }
            row("going", tr("Continue watching"), going) { p ->
                val s = m.seriesOf(p.item)
                Poster(s?.name ?: p.item.name, s?.poster.orEmpty().ifBlank { p.item.logo }, Modifier.width(120.dp), p.at.toFloat() / p.length, under = if (s != null) p.item.name else "") { m.watch(p.item) }
            }
            row("now", tr("On now"), channels) { c -> OnNow(m, c, if (films.isEmpty() && c === channels.first()) Modifier.focusRequester(first) else Modifier) { m.watch(c, channels) } }
            row("recorded", tr("Recordings"), m.recorder.all.take(15)) { r ->
                val i = m.recorder.item(r)
                Poster(r.title, "", Modifier.width(120.dp), m.user.position(i.id)?.let { it.at.toFloat() / it.length }, under = r.channel.name) { m.watch(i, listOf(i)) }
            }
            films("films", tr("Picked for you"), m.filmPicks.forYou.mapNotNull(filmPicks::get))
            series("series", tr("Series for you"), m.seriesPicks.forYou.mapNotNull(seriesPicks::get))
            films("newFilms", tr("New movies"), m.newFilms)
            series("newSeries", tr("New series and episodes"), m.newSeries)
            m.filmPicks.because.forEach { (id, l) -> filmPicks[id]?.let { films("f$id", tr("Because you watched %s", Taste.plainName(it.name)), l.mapNotNull(filmPicks::get)) } }
            m.seriesPicks.because.forEach { (id, l) -> seriesPicks[id]?.let { series("s$id", tr("Because you watched %s", Taste.plainName(it.name)), l.mapNotNull(seriesPicks::get)) } }
            if (likedFilms.isNotEmpty() || likedSeries.isNotEmpty()) item("liked") {
                Shelf(tr("My list")) { items(likedFilms) { Film(m, it, likedFilms) }; items(likedSeries) { Show(m, it) } }
            }
        }
    }
}

private fun <T> LazyListScope.row(key: String, title: String, list: List<T>, one: @Composable (T) -> Unit) {
    if (list.isNotEmpty()) item(key) { Shelf(title) { items(list) { one(it) } } }
}

@Composable
private fun Film(m: Model, f: Item, from: List<Item>) =
    Poster(f.name, f.logo, returning(m, f.id).width(120.dp), favorite = m.user.isFavorite(f.id), onLong = { m.change { it.toggleFavorite(f.id) } }, finished = m.user.isFinished(f.id)) { m.open(f, from) }

@Composable
private fun Show(m: Model, s: Series) =
    Poster(s.name, s.poster, returning(m, s.id).width(120.dp), favorite = m.user.isFavorite(s.id), onLong = { m.change { it.toggleFavorite(s.id) } }) { m.showSeries(s) }

/** One film across the whole width. It keeps its place while the film is being chosen, so that nothing jumps. */
@Composable
private fun Feature(m: Model, modifier: Modifier) {
    val film = m.feature
    var d by remember(film?.id) { mutableStateOf<Details?>(null) }
    LaunchedEffect(film?.id, m.user.tmdbKey, Words.code) { if (film != null) d = m.facts(film) }
    // White shows around it when the remote is on it.
    Press({ film?.let { m.open(it) } }, modifier.fillMaxWidth().height(if (LocalTv.current) 250.dp else 220.dp), base = Panel, pad = PaddingValues(3.dp), label = film?.name) {
        Box(Modifier.fillMaxSize().clip(Round).background(Panel)) {
            if (film == null) return@Box
            val wide = d?.backdrop.orEmpty()
            if (wide.isNotBlank()) {
                AsyncImage(wide, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.15f to Color.Transparent, 1f to Dark.copy(alpha = 0.95f))))
            } else Logo(film.name, film.logo.ifBlank { d?.poster.orEmpty() }, Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(2f / 3f), 18.sp, poster = true)
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(if (wide.isNotBlank()) 1f else 0.58f).padding(14.dp), Arrangement.spacedBy(4.dp)) {
                T(if (film.id in m.filmPicks.forYou) tr("Picked for you") else tr("Just added"), size = 14.sp, color = Ink, bold = true, lines = 1)
                T(Taste.plainName(film.name), size = 26.sp, color = Ink, bold = true, lines = 2)
                val facts = listOfNotNull(d?.released?.take(4), d?.length, d?.genre).filter { it.isNotBlank() }
                if (facts.isNotEmpty()) T(facts.joinToString("   "), size = 14.sp, color = Ink, dim = true, lines = 1)
                d?.about?.takeIf { it.isNotBlank() }?.let { T(it, size = 15.sp, color = Ink, lines = 2) }
            }
        }
    }
}

/** A channel with what is on it. */
@Composable
private fun OnNow(m: Model, c: Item, modifier: Modifier, onClick: () -> Unit) =
    Press(onClick, Modifier.padding(horizontal = 4.dp).then(modifier).width(210.dp), base = Panel, label = c.name, onLong = { m.change { it.toggleFavorite(c.id) } }, pad = PaddingValues(10.dp)) {
        val on = m.programme(c)
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Logo(c.name, c.logo, Modifier.size(58.dp, 44.dp))
                T(c.name, Modifier.weight(1f), bold = true, lines = 2)
            }
            if (m.guide.isNotEmpty()) {
                T(on?.title.orEmpty(), size = 15.sp, dim = true, lines = 1)
                Progress(if (on == null) 0f else (m.now - on.start).toFloat() / (on.end - on.start))
            }
        }
    }

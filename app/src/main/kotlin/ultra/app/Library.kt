package ultra.app

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ultra.core.*

@Composable
fun Poster(name: String, art: String, modifier: Modifier = Modifier, part: Float? = null, favorite: Boolean = false, onLong: (() -> Unit)? = null, under: String = "", finished: Boolean = false, onClick: () -> Unit) =
    Press(onClick, modifier, onLong = onLong, pad = PaddingValues(5.dp), label = name) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box {
                Logo(name, art, Modifier.fillMaxWidth().aspectRatio(2f / 3f), 18.sp, poster = true)
                if (favorite) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).background(Dark, Round).padding(5.dp)) { Glyph(Icons.StarOn, 16.dp, Ink) }
                if (finished) Row(Modifier.align(Alignment.TopStart).padding(6.dp).background(Dark, Round).padding(7.dp, 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) { Glyph(Icons.Check, 14.dp, Ink); T(tr("Watched"), size = 13.sp, color = Ink) }
            }
            if (part != null) Progress(part)
            T(name, size = 15.sp, lines = if (under.isEmpty()) 2 else 1, modifier = if (under.isEmpty()) Modifier.heightIn(min = 38.dp) else Modifier)
            if (under.isNotEmpty()) T(under, size = 13.sp, dim = true, lines = 2)
        }
    }

/** A row of posters with a title, above the whole list. */
fun LazyGridScope.shelf(title: String, posters: LazyListScope.() -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { Shelf(title, posters) }

@Composable
fun Shelf(title: String, posters: LazyListScope.() -> Unit) = Column(Modifier.padding(bottom = 6.dp)) {
    T(title, Modifier.padding(6.dp, 8.dp), 19.sp, bold = true, lines = 2)
    LazyRow(content = posters)
}

private fun LazyGridScope.heading(title: String) = item(span = { GridItemSpan(maxLineSpan) }) { T(title, Modifier.padding(6.dp, 8.dp), 19.sp, bold = true) }

/** The suggestions as rows. [of] finds what an id stands for. */
private fun <T> LazyGridScope.suggested(picks: Picks, of: Map<String, T>, name: (T) -> String, poster: @Composable (T, List<T>) -> Unit) {
    fun row(title: String, ids: List<String>) { val l = ids.mapNotNull(of::get); if (l.isNotEmpty()) shelf(title) { items(l) { poster(it, l) } } }
    row(tr("Picked for you"), picks.forYou)
    picks.because.forEach { (id, l) -> of[id]?.let { row(tr("Because you watched %s", Taste.plainName(name(it))), l) } }
}

/** The titles that suggestions are about, by id. */
@Composable
internal fun <T> chosen(picks: Picks, all: List<T>, id: (T) -> String): Map<String, T> =
    remember(picks, all) { (picks.forYou + picks.because.flatMap { it.second + it.first }).pick(all, id).associateBy(id) }

/** Gives the remote's focus back to the poster whose page was just closed. */
@Composable
internal fun returning(m: Model, id: String): Modifier {
    if (!LocalTv.current || m.lastOpened != id) return Modifier
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focus.requestFocus() }; m.lastOpened = "" }
    return Modifier.focusRequester(focus)
}

/** Tells apart still loading, a failure and a playlist that has none. */
@Composable
private fun NoContent(m: Model, movies: Boolean, problem: String) = when {
    m.busy.isNotBlank() -> Empty(tr("One moment"), m.busy)
    problem.isNotBlank() -> Empty(if (movies) tr("Could not load the movies") else tr("Could not load the series"), problem) { Action(tr("Try again"), Icons.Refresh) { m.refresh() } }
    else -> Empty(if (movies) tr("No movies") else tr("No series"), if (movies) tr("Your provider's list has no movies.") else tr("Your provider's list has no series.")) { Action(tr("Check again"), Icons.Refresh) { m.refresh() } }
}

@Composable
fun FilmsScreen(m: Model) {
    var group by rememberSaveable { mutableStateOf(ALL) }
    val all = m.films
    if (m.library.movies.isEmpty()) return NoContent(m, true, m.library.moviesProblem)
    val groups = m.filmGroups
    val query = typed(m)
    val inGroup = remember(all, group, if (group == FAVORITES) m.user.favorites else null) { when (group) { ALL -> all; FAVORITES -> m.user.favoriteIds().let { mine -> all.filter { it.id in mine } }; else -> all.filter { it.group == group } } }
    val list = found(m, inGroup, query, group == ALL, { it.group }) { it.name }
    val picked = chosen(m.filmPicks, all) { it.id }
    Column(Modifier.fillMaxSize()) {
        GroupChips(m, listOf(ALL, FAVORITES) + groups, group, m.user.sortMovies, { by -> m.change { it.copy(sortMovies = by) } }) { group = it }
        if (inGroup.isNotEmpty() && list.isEmpty()) return NothingFound(query)
        if (group == FAVORITES && list.isEmpty()) Empty(tr("No favorites yet"), tr("Hold a movie, or press the star on its page, to keep it here."))
        LazyVerticalGrid(GridCells.Adaptive(116.dp), Modifier.weight(1f), rememberLazyGridState(), contentPadding = PaddingValues(10.dp, 0.dp, 10.dp, 24.dp)) {
            val going = m.user.filmsToContinue().filter { m.allowed(it.item) }
            if (group == ALL && query.isEmpty()) {
                if (going.isNotEmpty()) shelf(tr("Continue watching")) { items(going) { p -> Poster(p.item.name, p.item.logo, Modifier.width(120.dp), p.at.toFloat() / p.length) { m.watch(p.item) } } }
                suggested(m.filmPicks, picked, { it.name }) { f, l -> Poster(f.name, f.logo, returning(m, f.id).width(120.dp), favorite = m.user.isFavorite(f.id), onLong = { m.change { it.toggleFavorite(f.id) } }) { m.open(f, l) } }
                if (going.isNotEmpty() || picked.isNotEmpty()) heading(tr("All movies"))
            }
            items(list, key = { it.id }) { f -> Poster(f.name, f.logo, returning(m, f.id), m.user.position(f.id)?.let { it.at.toFloat() / it.length }, m.user.isFavorite(f.id), { m.change { it.toggleFavorite(f.id) } }, finished = m.user.isFinished(f.id)) { m.open(f, inGroup) } }
        }
    }
}

@Composable
fun SeriesScreen(m: Model) {
    var group by rememberSaveable { mutableStateOf(ALL) }
    val all = m.series
    if (m.library.series.isEmpty()) return NoContent(m, false, m.library.seriesProblem)
    val groups = m.seriesGroups
    val query = typed(m)
    val inGroup = remember(all, group, if (group == FAVORITES) m.user.favorites else null) { when (group) { ALL -> all; FAVORITES -> m.user.favoriteIds().let { mine -> all.filter { it.id in mine } }; else -> all.filter { it.group == group } } }
    val list = found(m, inGroup, query, group == ALL, { it.group }) { it.name }
    val picked = chosen(m.seriesPicks, all) { it.id }
    Column(Modifier.fillMaxSize()) {
        GroupChips(m, listOf(ALL, FAVORITES) + groups, group, m.user.sortSeries, { by -> m.change { it.copy(sortSeries = by) } }) { group = it }
        if (inGroup.isNotEmpty() && list.isEmpty()) return NothingFound(query)
        if (group == FAVORITES && list.isEmpty()) Empty(tr("No favorites yet"), tr("Hold a series, or press the star on its page, to keep it here."))
        LazyVerticalGrid(GridCells.Adaptive(116.dp), Modifier.weight(1f), rememberLazyGridState(), contentPadding = PaddingValues(10.dp, 0.dp, 10.dp, 24.dp)) {
            val going = m.user.episodesToContinue().filter { m.allowed(it.item) }
            if (group == ALL && query.isEmpty()) {
                if (going.isNotEmpty()) shelf(tr("Continue watching")) {
                    items(going) { p ->
                        val s = m.seriesOf(p.item)
                        Poster(s?.name ?: p.item.name, s?.poster.orEmpty().ifBlank { p.item.logo }, Modifier.width(120.dp), p.at.toFloat() / p.length, under = if (s != null) p.item.name else "") { m.watch(p.item) }
                    }
                }
                suggested(m.seriesPicks, picked, { it.name }) { s, _ -> Poster(s.name, s.poster, returning(m, s.id).width(120.dp), favorite = m.user.isFavorite(s.id), onLong = { m.change { it.toggleFavorite(s.id) } }) { m.showSeries(s) } }
                if (going.isNotEmpty() || picked.isNotEmpty()) heading(tr("All series"))
            }
            items(list, key = { it.id }) { s -> Poster(s.name, s.poster, returning(m, s.id), null, m.user.isFavorite(s.id), { m.change { it.toggleFavorite(s.id) } }) { m.showSeries(s) } }
        }
    }
}

@Composable
fun SearchScreen(m: Model) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Typed on a paired phone. From here on the field has the focus, and takes the rest itself.
    LaunchedEffect(m.phoneSearch) { m.phoneSearch?.let { text = it; m.phoneSearch = null; runCatching { field.requestFocus() }; keyboard?.hide() } }
    LaunchedEffect(text) { delay(250); query = text.trim() }
    val speak = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }
    val canSpeak = remember { speak.resolveActivity(context.packageManager) != null }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.padding(4.dp, 14.dp, 4.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            Field(text, { text = it }, tr("Search channels, programmes, movies and series"), Modifier.weight(1f).focusRequester(field), ime = ImeAction.Search)
            if (canSpeak) IconPress(Icons.Mic, tr("Search by voice"), base = Raised, size = 50.dp) { runCatching { listen.launch(speak) } }
        }
        SearchResults(m, query)
    }
}

/** Apart from the field, so that a letter that is typed doesn't draw these again. The last results stay until the next are there. */
@Composable
private fun SearchResults(m: Model, query: String) {
    var r by remember { mutableStateOf<Model.Results?>(null) }
    LaunchedEffect(m.live, m.films, m.series) { m.prepareSearch() }
    LaunchedEffect(query, m.live, m.films, m.series, m.guide) { if (query.length < 2) r = null else m.find(query) { r = it } }
    val now = r ?: return
    if (now.live.isEmpty() && now.shows.isEmpty() && now.films.isEmpty() && now.series.isEmpty()) {
        if (now.done) Empty(tr("Nothing found"), tr("No channel, programme, movie or series matches %s.", now.query))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (now.live.isNotEmpty()) { head(tr("Channels")); items(now.live) { c -> ChannelRow(m, c) { m.open(c, now.live) } } }
        if (now.shows.isNotEmpty()) {
            head(tr("On TV"))
            items(now.shows) { (c, p) ->
                Press({ m.watch(c, m.live) }, Modifier.fillMaxWidth()) {
                    Column { T(p.title, bold = true, lines = 1); T(tr("%1\$s, %2\$s", c.name, if (p.start <= m.now) tr("on now") else clock(p.start)), size = 14.sp, dim = true, lines = 1) }
                }
            }
        }
        if (now.films.isNotEmpty()) { head(tr("Movies")); item { LazyRow { items(now.films) { f -> Poster(f.name, f.logo, Modifier.width(120.dp)) { m.open(f, now.films) } } } } }
        if (now.series.isNotEmpty()) { head(tr("Series")); item { LazyRow { items(now.series) { s -> Poster(s.name, s.poster, Modifier.width(120.dp)) { m.showSeries(s) } } } } }
    }
}

/** What matches [query] in [list]. While that is being looked up, what was there before stays. */
@Composable
internal fun <T> found(m: Model, list: List<T>, query: String, groups: Boolean, group: (T) -> String, name: (T) -> String): List<T> {
    var last by remember(list) { mutableStateOf(list) }
    LaunchedEffect(list, query, groups) { last = if (query.isBlank()) list else m.find(list, query, { if (groups) group(it) else "" }, name) }
    return if (query.isBlank()) list else last
}

private fun androidx.compose.foundation.lazy.LazyListScope.head(text: String) = item { T(text, Modifier.padding(8.dp, 16.dp, 8.dp, 8.dp), 19.sp, bold = true) }

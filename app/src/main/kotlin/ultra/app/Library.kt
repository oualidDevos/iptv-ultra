package ultra.app

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ultra.core.*

@Composable
private fun Poster(name: String, art: String, modifier: Modifier = Modifier, part: Float? = null, onClick: () -> Unit) =
    Press(onClick, modifier, pad = PaddingValues(5.dp), label = name) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Logo(name, art, Modifier.fillMaxWidth().aspectRatio(2f / 3f), 18.sp, poster = true)
            if (part != null) Progress(part)
            T(name, size = 15.sp, lines = 2, modifier = Modifier.heightIn(min = 38.dp))
        }
    }

/** Tells apart still loading, a failure and a playlist that has none. */
@Composable
private fun NoContent(m: Model, what: String, problem: String) = when {
    m.busy.isNotBlank() -> Empty("One moment", m.busy)
    problem.isNotBlank() -> Empty("Could not load the $what", problem) { Action("Try again", Icons.Refresh) { m.refresh() } }
    else -> Empty("No $what", "Your provider's list has no $what.") { Action("Check again", Icons.Refresh) { m.refresh() } }
}

@Composable
fun FilmsScreen(m: Model) {
    var group by remember { mutableStateOf(ALL) }
    val all = m.films
    if (m.library.movies.isEmpty()) return NoContent(m, "movies", m.library.moviesProblem)
    val groups = remember(m.library) { m.library.movies.map { it.group }.filter { it.isNotBlank() }.distinct() }
    val list = remember(all, group) { if (group == ALL) all else all.filter { it.group == group } }
    Column(Modifier.fillMaxSize()) {
        GroupChips(m, groups, group, false) { group = it }
        LazyVerticalGrid(GridCells.Adaptive(116.dp), Modifier.weight(1f), contentPadding = PaddingValues(10.dp, 0.dp, 10.dp, 24.dp)) {
            val going = m.user.continueWatching().filter { m.allowed(it.item) }
            if (group == ALL && going.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    T("Continue watching", Modifier.padding(6.dp, 8.dp), 19.sp, bold = true)
                    LazyRow { items(going) { p -> Poster(p.item.name, p.item.logo, Modifier.width(120.dp), p.at.toFloat() / p.length) { m.open(p.item) } } }
                    T("All movies", Modifier.padding(6.dp, 14.dp, 6.dp, 8.dp), 19.sp, bold = true)
                }
            }
            items(list, key = { it.id }) { f -> Poster(f.name, f.logo, part = m.user.position(f.id)?.let { it.at.toFloat() / it.length }) { m.open(f, list) } }
        }
    }
}

@Composable
fun SeriesScreen(m: Model) {
    m.openSeries?.let { return SeriesDetail(m, it) }
    var group by remember { mutableStateOf(ALL) }
    val all = m.series
    if (m.library.series.isEmpty()) return NoContent(m, "series", m.library.seriesProblem)
    val groups = remember(m.library) { m.library.series.map { it.group }.filter { it.isNotBlank() }.distinct() }
    val list = remember(all, group) { if (group == ALL) all else all.filter { it.group == group } }
    Column(Modifier.fillMaxSize()) {
        GroupChips(m, groups, group, false) { group = it }
        LazyVerticalGrid(GridCells.Adaptive(116.dp), Modifier.weight(1f), contentPadding = PaddingValues(10.dp, 0.dp, 10.dp, 24.dp)) {
            items(list, key = { it.id }) { s -> Poster(s.name, s.poster) { m.openSeries = s } }
        }
    }
}

@Composable
private fun SeriesDetail(m: Model, s: Series) {
    var episodes by remember(s.id) { mutableStateOf(s.episodes) }
    var problem by remember(s.id) { mutableStateOf("") }
    var tries by remember(s.id) { mutableIntStateOf(0) }
    LaunchedEffect(s.id, tries) {
        if (episodes.isEmpty()) try {
            problem = ""
            episodes = m.episodes(s)
            if (episodes.isEmpty()) problem = "The provider lists no episodes for this series."
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }
    val seasons = episodes.map { it.season }.distinct()
    var season by remember(s.id, seasons) { mutableStateOf(seasons.firstOrNull() ?: 1) }
    val shown = episodes.filter { it.season == season }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Logo(s.name, s.poster, Modifier.width(116.dp).aspectRatio(2f / 3f), poster = true)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconPress(Icons.Back, "Back to all series") { m.openSeries = null }
                    T(s.name, size = 26.sp, bold = true)
                    if (s.plot.isNotBlank()) T(s.plot, color = Mute, lines = 6)
                }
            }
        }
        if (seasons.size > 1) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(seasons) { n -> Press({ season = n }, Modifier.heightIn(min = 46.dp), base = if (n == season) Raised else androidx.compose.ui.graphics.Color.Transparent, active = n == season) { T("Season $n", bold = n == season) } }
            }
        }
        if (episodes.isEmpty()) item {
            if (problem.isBlank()) T("Loading episodes", color = Mute, modifier = Modifier.padding(8.dp))
            else Empty("No episodes", problem) { Action("Try again", Icons.Refresh) { tries++ } }
        }
        items(shown, key = { it.item.id }) { e ->
            Press({ m.open(e.item) }, Modifier.fillMaxWidth(), base = Panel, pad = PaddingValues(12.dp, 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    T("${e.number}", Modifier.widthIn(min = 28.dp), 20.sp, bold = true)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        T(e.item.name, lines = 2)
                        m.user.position(e.item.id)?.let { Progress(it.at.toFloat() / it.length) }
                    }
                    Glyph(Icons.Play, 18.dp)
                }
            }
        }
    }
}

@Composable
fun SearchScreen(m: Model) {
    var text by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    val context = LocalContext.current
    LaunchedEffect(text) { delay(200); query = text.trim() }
    val speak = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }
    val canSpeak = remember { speak.resolveActivity(context.packageManager) != null }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.padding(4.dp, 14.dp, 4.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            Field(text, { text = it }, "Search channels, programmes, movies and series", Modifier.weight(1f), ime = ImeAction.Search)
            if (canSpeak) IconPress(Icons.Mic, "Search by voice", base = Raised, size = 50.dp) { runCatching { listen.launch(speak) } }
        }
        if (query.length < 2) return
        val words = query.split(' ').filter { it.isNotBlank() }
        fun hit(s: String) = words.all { s.contains(it, true) }
        val live = remember(query, m.live) { m.live.filter { hit(it.name) }.take(40) }
        val shows = remember(query, m.guide, m.now) { m.live.asSequence().mapNotNull { c -> m.guide.forItem(c).firstOrNull { it.end > m.now && hit(it.title) }?.let { c to it } }.take(20).toList() }
        val films = remember(query, m.films) { m.films.filter { hit(it.name) }.take(30) }
        val series = remember(query, m.series) { m.series.filter { hit(it.name) }.take(30) }
        if (live.isEmpty() && shows.isEmpty() && films.isEmpty() && series.isEmpty()) return Empty("Nothing found", "No channel, programme, movie or series matches \"$query\".")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (live.isNotEmpty()) { head("Channels"); items(live) { c -> ChannelRow(m, c) { m.open(c, live); if (m.playback.item?.id == c.id) m.full = true } } }
            if (shows.isNotEmpty()) {
                head("On TV")
                items(shows) { (c, p) ->
                    Press({ m.play(c, m.live); if (m.playback.item?.id == c.id) m.full = true }, Modifier.fillMaxWidth()) {
                        Column { T(p.title, bold = true, lines = 1); T("${c.name}, ${if (p.start <= m.now) "on now" else "at " + clock(p.start)}", size = 14.sp, dim = true, lines = 1) }
                    }
                }
            }
            if (films.isNotEmpty()) { head("Movies"); item { LazyRow { items(films) { f -> Poster(f.name, f.logo, Modifier.width(120.dp)) { m.open(f) } } } } }
            if (series.isNotEmpty()) { head("Series"); item { LazyRow { items(series) { s -> Poster(s.name, s.poster, Modifier.width(120.dp)) { m.tab = Tab.SERIES; m.openSeries = s } } } } }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.head(text: String) = item { T(text, Modifier.padding(8.dp, 16.dp, 8.dp, 8.dp), 19.sp, bold = true) }

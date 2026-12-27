package ultra.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import ultra.core.*

/** Poster, name and facts, the same for a film and a series. */
@Composable
private fun Head(name: String, group: String, poster: String, d: Details?, back: String, onBack: () -> Unit) = Column {
    if (d != null && d.backdrop.isNotBlank() && !LocalTv.current)
        AsyncImage(d.backdrop, null, Modifier.fillMaxWidth().padding(bottom = 14.dp).aspectRatio(16f / 9f).background(Panel, Round), contentScale = ContentScale.Crop)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Logo(name, poster, Modifier.width(if (LocalTv.current) 150.dp else 120.dp).aspectRatio(2f / 3f), 18.sp, poster = true)
        Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) {
            IconPress(Icons.Back, back, onClick = onBack)
            T(name, size = 26.sp, bold = true, lines = 4)
            val facts = listOfNotNull(d?.released?.take(4), d?.length, d?.rating?.takeIf { it.isNotBlank() }?.let { "Rated $it" }).filter { it.isNotBlank() }
            if (facts.isNotEmpty()) T(facts.joinToString("   "))
            T(d?.genre.orEmpty().ifBlank { group }, color = Mute, lines = 3)
        }
    }
}

@Composable
private fun About(d: Details) = Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(10.dp)) {
    if (d.about.isNotBlank()) T(d.about, size = 17.sp)
    if (d.director.isNotBlank()) Fact("Director", d.director)
    if (d.cast.isNotBlank()) Fact("Cast", d.cast)
}

@Composable
private fun Fact(name: String, value: String) = Column { T(name, size = 14.sp, color = Mute); T(value, lines = 4) }

@Composable
fun FilmPage(m: Model, film: Item) {
    var details by remember(film.id) { mutableStateOf<Details?>(null) }
    var problem by remember(film.id) { mutableStateOf("") }
    var loading by remember(film.id) { mutableStateOf(true) }
    LaunchedEffect(film.id) {
        try { details = m.details(film) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
        loading = false
    }
    val play = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(film.id) { runCatching { play.requestFocus() } }
    val at = m.user.position(film.id)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 14.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Head(film.name, film.group, film.logo, details, "Back to the list") { m.openFilm = null } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(if (at != null) "Continue from ${duration(at.at)}" else "Play", Icons.Play, Modifier.focusRequester(play), main = true) { m.watch(film) }
                    if (at != null) Action("Start over") { m.watch(film, startOver = true) }
                }
                if (at != null) Progress(at.at.toFloat() / at.length)
            }
        }
        item {
            val d = details
            when {
                loading -> T("Loading the description", color = Mute)
                d != null && (d.about + d.cast + d.director).isNotBlank() -> About(d)
                problem.isNotBlank() -> T("The description could not be loaded. $problem", color = Mute)
                else -> T("Your provider has no description for this movie.", color = Mute)
            }
        }
    }
}

@Composable
fun SeriesPage(m: Model, s: Series) {
    var loaded by remember(s.id) { mutableStateOf<Pair<Details, List<Episode>>?>(null) }
    var problem by remember(s.id) { mutableStateOf("") }
    var tries by remember(s.id) { mutableIntStateOf(0) }
    LaunchedEffect(s.id, tries) {
        problem = ""
        try {
            loaded = m.episodes(s)
            if (loaded?.second.isNullOrEmpty()) problem = "The provider lists no episodes for this series."
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }
    val episodes = loaded?.second.orEmpty()
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    // The episode to go on with: the one watched last, or the first.
    val seen = remember(episodes, m.user.positions) { episodes.mapNotNull { e -> m.user.position(e.item.id)?.let { e to it.seen } }.maxByOrNull { it.second }?.first }
    val next = seen ?: episodes.firstOrNull()
    var picked by remember(s.id) { mutableStateOf<Int?>(null) }
    val season = picked ?: next?.season ?: 1
    val all = remember(episodes) { episodes.map { it.item } }
    val play = remember { FocusRequester() }
    if (LocalTv.current && next != null) LaunchedEffect(s.id) { runCatching { play.requestFocus() } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 14.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Head(s.name, s.group, s.poster, loaded?.first, "Back to all series") { m.openSeries = null } }
        if (next != null) item {
            Action(
                (if (seen != null) "Continue" else "Play") + " season ${next.season}, episode ${next.number}", Icons.Play,
                Modifier.padding(vertical = 8.dp).focusRequester(play), main = true,
            ) { m.watch(next.item, all) }
        }
        val d = (loaded?.first ?: Details()).let { if (it.about.isBlank()) it.copy(about = s.plot) else it }
        if ((d.about + d.cast + d.director).isNotBlank()) item { Box(Modifier.padding(bottom = 8.dp)) { About(d) } }
        if (seasons.size > 1) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(seasons) { n ->
                    Press({ picked = n }, Modifier.heightIn(min = 46.dp), base = if (n == season) Raised else Color.Transparent, active = n == season) { T("Season $n", bold = n == season) }
                }
            }
        }
        if (episodes.isEmpty()) item {
            if (problem.isBlank()) T("Loading episodes", color = Mute, modifier = Modifier.padding(vertical = 8.dp))
            else Empty("No episodes", problem) { Action("Try again", Icons.Refresh) { tries++ } }
        }
        items(episodes.filter { it.season == season }, key = { it.item.id }) { e ->
            Press({ m.watch(e.item, all) }, Modifier.fillMaxWidth(), base = Panel, pad = PaddingValues(12.dp, 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    T("${e.number}", Modifier.widthIn(min = 28.dp), 20.sp, bold = true)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        T(e.item.name, bold = true, lines = 2)
                        if (e.length.isNotBlank()) T(e.length, size = 14.sp, dim = true)
                        if (e.about.isNotBlank()) T(e.about, size = 15.sp, dim = true, lines = 3)
                        m.user.position(e.item.id)?.let { Progress(it.at.toFloat() / it.length) }
                    }
                    Glyph(Icons.Play, 18.dp)
                }
            }
        }
    }
}

/** What the player shows about the film, episode or programme that is on. */
suspend fun aboutPlaying(m: Model, item: Item): Pair<String, String> = when (item.kind) {
    Kind.LIVE -> m.programme(item).let { (it?.title ?: item.name) to it?.about.orEmpty() }
    Kind.MOVIE -> item.name to runCatching { m.details(item) }.getOrNull()?.about.orEmpty()
    Kind.EPISODE -> item.name to m.seriesOf(item)?.let { s ->
        runCatching { m.episodes(s) }.getOrNull()?.let { (d, l) -> l.firstOrNull { it.item.id == item.id }?.about.orEmpty().ifBlank { d.about } } ?: s.plot
    }.orEmpty()
}

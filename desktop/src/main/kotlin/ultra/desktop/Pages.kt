package ultra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import ultra.core.*

@Composable
private fun Head(name: String, group: String, art: String, d: Details?, back: String, m: Model, id: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column {
    IconPress(Icons.Back, back, onClick = onBack)
    Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(26.dp)) {
        Logo(name, art.ifBlank { d?.poster.orEmpty() }, Modifier.width(210.dp).aspectRatio(2f / 3f), poster = true, textSize = 21.sp)
        Column(Modifier.weight(1f).padding(top = 4.dp), Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(name, Modifier.weight(1f, fill = false).padding(end = 8.dp), 27.sp, bold = true)
                val on = m.user.isFavorite(id)
                IconPress(if (on) Icons.StarOn else Icons.Star, t(if (on) "Remove from favorites" else "Add to favorites")) { m.change { it.toggleFavorite(id) } }
            }
            val facts = listOfNotNull(d?.released?.take(4), d?.length, d?.genre, d?.rating?.takeIf { it.isNotBlank() }?.let { t("Rated %s", it) }, group).filter { it.isNotBlank() }
            T(facts.joinToString("   "), color = Mute)
            content()
        }
    }
}

@Composable
private fun About(d: Details) = Column(Modifier.widthIn(max = 760.dp), Arrangement.spacedBy(8.dp)) {
    if (d.about.isNotBlank()) T(d.about, size = 15.sp)
    if (d.cast.isNotBlank()) T(t("Cast") + "   " + d.cast, color = Mute, lines = 3)
    if (d.director.isNotBlank()) T(t("Director") + "   " + d.director, color = Mute)
}

@Composable
fun FilmPage(m: Model, f: Item) {
    var d by remember(f.id) { mutableStateOf<Details?>(null) }
    var loading by remember(f.id) { mutableStateOf(true) }
    var problem by remember(f.id) { mutableStateOf("") }
    LaunchedEffect(f.id) { try { d = m.details(f) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }; loading = false }
    val at = m.user.position(f.id)
    val done = m.user.isFinished(f.id)
    val state = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(18.dp, 12.dp, 30.dp, 30.dp)) {
            item {
                Head(f.name, f.group, f.logo, d, t("Back to the list"), m, f.id, { m.film = null }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Action(if (at != null) t("Continue from %s", duration(at.at)) else t("Play"), Icons.Play, main = true) { m.watch(f) }
                        if (at != null) Action(t("Start over")) { m.watch(f, startOver = true) }
                        Action(t(if (done) "Mark as not watched" else "Mark as watched"), Icons.Eye) { m.change { it.finish(listOf(f.id), !done) } }
                    }
                    if (at != null) Progress(at.at.toFloat() / at.length, Modifier.widthIn(max = 420.dp))
                    val i = d
                    when {
                        loading -> T(t("Loading the description"), color = Mute)
                        i != null && (i.about + i.cast + i.director).isNotBlank() -> About(i)
                        problem.isNotBlank() -> T(t("The description could not be loaded.") + " " + problem, color = Mute)
                        else -> T(t("Your provider has no description for this movie."), color = Mute)
                    }
                }
            }
        }
        Bar(state)
    }
}

@Composable
fun SeriesPage(m: Model, s: Series) {
    var loaded by remember(s.id) { mutableStateOf<Pair<Details, List<Episode>>?>(null) }
    var problem by remember(s.id) { mutableStateOf("") }
    var tries by remember(s.id) { mutableIntStateOf(0) }
    LaunchedEffect(s.id, tries) {
        problem = ""
        try { loaded = m.episodes(s); if (loaded?.second.isNullOrEmpty()) problem = t("The provider lists no episodes for this series.") }
        catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }
    val episodes = loaded?.second.orEmpty()
    val all = remember(episodes) { episodes.map { it.item } }
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    val next = remember(episodes, m.user) { m.user.nextEpisode(episodes) }
    val begun = remember(episodes, m.user) { episodes.any { m.user.position(it.item.id) != null || m.user.isFinished(it.item.id) } }
    var picked by remember(s.id) { mutableStateOf<Int?>(null) }
    val season = picked ?: next?.season ?: 1
    val shown = episodes.filter { it.season == season }
    val state = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(18.dp, 12.dp, 30.dp, 30.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Head(s.name, s.group, s.poster, loaded?.first, t("Back to all series"), m, s.id, { m.show = null }) {
                    if (next != null) Action(t(if (begun) "Continue season %1\$s, episode %2\$s" else "Play season %1\$s, episode %2\$s", next.season, next.number), Icons.Play, main = true) { m.watch(next.item, all) }
                    About((loaded?.first ?: Details()).let { if (it.about.isBlank()) it.copy(about = s.plot) else it })
                }
            }
            if (episodes.isEmpty()) item { if (problem.isBlank()) T(t("Loading episodes"), Modifier.padding(vertical = 14.dp), color = Mute) else Empty(t("No episodes"), problem) { Action(t("Try again"), Icons.Refresh) { tries++ } } }
            else item {
                FlowRow(Modifier.padding(top = 18.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp), Arrangement.spacedBy(4.dp)) {
                    seasons.forEach { n -> Press({ picked = n }, active = n == season, pad = PaddingValues(13.dp, 8.dp)) { T(t("Season %s", n), bold = n == season) } }
                    val on = shown.isNotEmpty() && shown.all { m.user.isFinished(it.item.id) }
                    Press({ m.change { u -> u.finish(shown.map { it.item.id }, !on) } }, pad = PaddingValues(13.dp, 8.dp)) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Glyph(Icons.Eye, 18.dp, Mute); T(t(if (on) "Mark the season as not watched" else "Mark the season as watched"), color = Mute) } }
                }
            }
            items(shown, key = { it.item.id }) { e ->
                val done = m.user.isFinished(e.item.id)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Press({ m.watch(e.item, all) }, Modifier.weight(1f), base = Panel, pad = PaddingValues(12.dp, 11.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            T("${e.number}", Modifier.widthIn(min = 24.dp), 18.sp, bold = true)
                            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                                T(e.item.name, bold = true, lines = 2)
                                val facts = listOfNotNull(e.length.ifBlank { null }, if (done) t("Watched") else null)
                                if (facts.isNotEmpty()) T(facts.joinToString("   "), size = 13.sp, dim = true)
                                if (e.about.isNotBlank()) T(e.about, size = 13.sp, dim = true, lines = 3)
                                m.user.position(e.item.id)?.let { Progress(it.at.toFloat() / it.length) }
                            }
                            Glyph(Icons.Play, 16.dp)
                        }
                    }
                    IconPress(Icons.Eye, t(if (done) "Mark as not watched" else "Mark as watched"), Modifier.padding(start = 4.dp), base = if (done) Raised else androidx.compose.ui.graphics.Color.Transparent) { m.change { it.finish(listOf(e.item.id), !done) } }
                }
            }
        }
        Bar(state)
    }
}

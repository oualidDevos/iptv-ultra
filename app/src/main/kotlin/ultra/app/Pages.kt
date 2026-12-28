package ultra.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import ultra.core.*

/** Poster, name and facts, the same for a film and a series. */
@Composable
private fun Head(name: String, group: String, poster: String, d: Details?, back: String, favorite: Boolean, onFavorite: () -> Unit, onBack: () -> Unit) = Column {
    if (d != null && d.backdrop.isNotBlank() && !LocalTv.current)
        AsyncImage(d.backdrop, null, Modifier.fillMaxWidth().padding(bottom = 14.dp).aspectRatio(16f / 9f).background(Panel, Round), contentScale = ContentScale.Crop)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Logo(name, poster.ifBlank { d?.poster.orEmpty() }, Modifier.width(if (LocalTv.current) 150.dp else 120.dp).aspectRatio(2f / 3f), 18.sp, poster = true)
        Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) {
            Row {
                IconPress(Icons.Back, back, onClick = onBack)
                IconPress(if (favorite) Icons.StarOn else Icons.Star, if (favorite) tr("Remove from favorites") else tr("Add to favorites"), onClick = onFavorite)
            }
            T(name, size = 26.sp, bold = true, lines = 4)
            val facts = listOfNotNull(d?.released?.take(4), d?.length, d?.rating?.takeIf { it.isNotBlank() }?.let { tr("Rated %s", it) }).filter { it.isNotBlank() }
            if (facts.isNotEmpty()) T(facts.joinToString("   "))
            T(d?.genre.orEmpty().ifBlank { group }, color = Mute, lines = 3)
        }
    }
}

@Composable
private fun About(d: Details) = Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(10.dp)) {
    if (d.about.isNotBlank()) T(d.about, size = 17.sp)
    if (d.director.isNotBlank()) Fact(tr("Director"), d.director)
    if (d.people.isNotEmpty()) {
        T(tr("Cast"), size = 14.sp, color = Mute)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(d.people) { p ->
                Column(Modifier.width(84.dp), Arrangement.spacedBy(4.dp)) {
                    Logo(p.name, p.photo, Modifier.fillMaxWidth().aspectRatio(0.8f), 22.sp, crop = true)
                    T(p.name, size = 14.sp, lines = 2)
                    if (p.role.isNotBlank()) T(p.role, size = 13.sp, color = Mute, lines = 2)
                }
            }
        }
    } else if (d.cast.isNotBlank()) Fact(tr("Cast"), d.cast)
}

@Composable
private fun Trailer(m: Model, d: Details?) {
    val context = LocalContext.current
    if (d == null || d.trailer.isBlank()) return
    Action(tr("Trailer"), Icons.Film) {
        m.playback.player.pause()
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${d.trailer}"))) }
        catch (e: android.content.ActivityNotFoundException) { m.notice = tr("This device has no app to show the trailer.") }
    }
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
        if (details?.about?.isNotBlank() == true) loading = false
        details = m.richer(film, details)
        loading = false
    }
    var alike by remember(film.id) { mutableStateOf(emptyList<Item>()) }
    LaunchedEffect(film.id, loading, details) { if (!loading) alike = m.like(film, details) }
    val play = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(film.id) { runCatching { play.requestFocus() } }
    val at = m.user.position(film.id)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 14.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Head(film.name, film.group, film.logo, details, tr("Back to the list"), m.user.isFavorite(film.id), { m.change { it.toggleFavorite(film.id) } }) { m.openFilm = null } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(if (at != null) tr("Continue from %s", duration(at.at)) else tr("Play"), Icons.Play, Modifier.focusRequester(play), main = true) { m.watch(film) }
                    if (at != null) Action(tr("Start over")) { m.watch(film, startOver = true) }
                    m.user.isFinished(film.id).let { on -> Action(if (on) tr("Mark as not watched") else tr("Mark as watched"), Icons.Eye) { m.change { it.finish(listOf(film.id), !on) } } }
                    Trailer(m, details)
                    if (m.downloads.canSave(film)) m.download(film).let { d ->
                        Action(if (d == null) tr("Download") else d.words(), if (d?.status == DownloadStatus.DONE) Icons.Check else Icons.Download) { if (d == null) m.save(film) else m.openDownloads = true }
                    }
                }
                if (m.user.isFinished(film.id)) T(tr("Watched"), color = Mute)
                if (at != null) Progress(at.at.toFloat() / at.length)
            }
        }
        item {
            val d = details
            when {
                loading -> T(tr("Loading the description"), color = Mute)
                d != null && (d.about + d.cast + d.director).isNotBlank() -> About(d)
                problem.isNotBlank() -> T(tr("The description could not be loaded.") + " " + problem, color = Mute)
                else -> T(tr("Your provider has no description for this movie."), color = Mute)
            }
        }
        if (alike.isNotEmpty()) item { Shelf(tr("More like this")) { items(alike) { f -> Poster(f.name, f.logo, Modifier.width(120.dp)) { m.open(f, alike) } } } }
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
            loaded = loaded?.let { (d, l) -> m.richer(s, d) to l }
            if (loaded?.second.isNullOrEmpty()) problem = tr("The provider lists no episodes for this series.")
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }
    var alike by remember(s.id) { mutableStateOf(emptyList<Series>()) }
    LaunchedEffect(s.id, loaded) { alike = m.like(s, loaded?.first) }
    val episodes = loaded?.second.orEmpty()
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    val next = remember(episodes, m.user) { m.user.nextEpisode(episodes) }
    val begun = remember(episodes, m.user) { episodes.any { m.user.position(it.item.id) != null || m.user.isFinished(it.item.id) } }
    var picked by remember(s.id) { mutableStateOf<Int?>(null) }
    val season = picked ?: next?.season ?: 1
    val all = remember(episodes) { episodes.map { it.item } }
    val play = remember { FocusRequester() }
    if (LocalTv.current && next != null) LaunchedEffect(s.id) { runCatching { play.requestFocus() } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 14.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Head(s.name, s.group, s.poster, loaded?.first, tr("Back to all series"), m.user.isFavorite(s.id), { m.change { it.toggleFavorite(s.id) } }) { m.openSeries = null } }
        if (next != null) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Action(
                tr(if (begun) "Continue season %1\$s, episode %2\$s" else "Play season %1\$s, episode %2\$s", next.season, next.number), Icons.Play,
                Modifier.padding(vertical = 8.dp).focusRequester(play), main = true,
            ) { m.watch(next.item, all) }
            Box(Modifier.padding(vertical = 8.dp)) { Trailer(m, loaded?.first) }
            }
        }
        val d = (loaded?.first ?: Details()).let { if (it.about.isBlank()) it.copy(about = s.plot) else it }
        if ((d.about + d.cast + d.director).isNotBlank()) item { Box(Modifier.padding(bottom = 8.dp)) { About(d) } }
        if (seasons.size > 1) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(seasons) { n ->
                    Press({ picked = n }, Modifier.heightIn(min = 46.dp), base = if (n == season) Raised else Color.Transparent, active = n == season) { T(tr("Season %s", n), bold = n == season) }
                }
            }
        }
        if (episodes.isEmpty()) item {
            if (problem.isBlank()) T(tr("Loading episodes"), color = Mute, modifier = Modifier.padding(vertical = 8.dp))
            else Empty(tr("No episodes"), problem) { Action(tr("Try again"), Icons.Refresh) { tries++ } }
        }
        val shown = episodes.filter { it.season == season }
        if (shown.isNotEmpty()) item {
            val on = shown.all { m.user.isFinished(it.item.id) }
            Action(if (on) tr("Mark the season as not watched") else tr("Mark the season as watched"), Icons.Eye) { m.change { u -> u.finish(shown.map { it.item.id }, !on) } }
        }
        items(shown, key = { it.item.id }) { e ->
            val done = m.user.isFinished(e.item.id)
            Row(verticalAlignment = Alignment.CenterVertically) {
            Press({ m.watch(e.item, all) }, Modifier.weight(1f), base = Panel, pad = PaddingValues(12.dp, 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    T("${e.number}", Modifier.widthIn(min = 28.dp), 20.sp, bold = true)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        T(e.item.name, bold = true, lines = 2)
                        listOfNotNull(e.length.ifBlank { null }, if (done) tr("Watched") else null).let { if (it.isNotEmpty()) T(it.joinToString("   "), size = 14.sp, dim = true) }
                        if (e.about.isNotBlank()) T(e.about, size = 15.sp, dim = true, lines = 3)
                        m.user.position(e.item.id)?.let { Progress(it.at.toFloat() / it.length) }
                    }
                    Glyph(Icons.Play, 18.dp)
                }
            }
            IconPress(Icons.Eye, if (done) tr("Mark as not watched") else tr("Mark as watched"), base = if (done) Raised else Color.Transparent, size = 52.dp) { m.change { it.finish(listOf(e.item.id), !done) } }
            if (m.downloads.canSave(e.item)) m.download(e.item).let { d ->
                if (d?.status == DownloadStatus.RUNNING) Press({ m.openDownloads = true }, Modifier.size(52.dp), pad = PaddingValues(0.dp), align = Alignment.Center, label = d.words()) { T("${d.percent}%", size = 14.sp, bold = true) }
                else IconPress(if (d?.status == DownloadStatus.DONE) Icons.Check else Icons.Download, d?.words() ?: tr("Download"), size = 52.dp) {
                    if (d == null) m.save(e.item, tr("%1\$s, season %2\$s, episode %3\$s", s.name, e.season, e.number)) else m.openDownloads = true
                }
            }
            }
        }
        if (alike.isNotEmpty() && episodes.isNotEmpty()) item { Shelf(tr("More like this")) { items(alike) { o -> Poster(o.name, o.poster, Modifier.width(120.dp)) { m.showSeries(o) } } } }
    }
}

/** What the player shows about the film, episode or programme that is on. */
suspend fun aboutPlaying(m: Model, item: Item): Pair<String, String> = when (item.kind) {
    Kind.LIVE -> m.programme(item).let { (it?.title ?: item.name) to it?.about.orEmpty() }
    Kind.MOVIE -> item.name to m.facts(item)?.about.orEmpty()
    Kind.EPISODE -> item.name to m.seriesOf(item)?.let { s ->
        runCatching { m.episodes(s) }.getOrNull()?.let { (d, l) -> l.firstOrNull { it.item.id == item.id }?.about.orEmpty().ifBlank { d.about } } ?: s.plot
    }.orEmpty()
}


/** Past programmes of one channel, by day. */
@Composable
fun ArchivePage(m: Model, channel: Item) {
    var list by remember(channel.id) { mutableStateOf<List<Past>?>(null) }
    var problem by remember(channel.id) { mutableStateOf("") }
    LaunchedEffect(channel.id) {
        try { list = m.archive(channel) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }
    val first = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(list == null) { runCatching { first.requestFocus() } }
    // Next in the player goes forward in time.
    val order = remember(list) { list.orEmpty().map { it.item }.reversed() }
    val days = remember(list) { list.orEmpty().groupBy { java.time.Instant.ofEpochMilli(it.programme.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate() } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconPress(Icons.Back, tr("Back"), if (list.isNullOrEmpty()) Modifier.focusRequester(first) else Modifier) { m.openArchive = null }
                Column(Modifier.padding(start = 8.dp)) { T(channel.name, size = 22.sp, bold = true, lines = 1); T(tr("Past programmes"), color = Mute) }
            }
        }
        if (list.isNullOrEmpty()) item {
            if (problem.isNotBlank()) Empty(tr("Could not load past programmes"), problem)
            else if (list == null) T(tr("Loading"), Modifier.padding(12.dp), color = Mute)
            else Empty(tr("Nothing to replay"), tr("The provider lists no past programmes for this channel."))
        }
        days.forEach { (date, items) ->
            item { T(date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", Words.locale)), Modifier.padding(4.dp, 14.dp, 4.dp, 4.dp), 18.sp, bold = true) }
            items(items, key = { it.item.id }) { p ->
                Press({ m.watch(p.item, order) }, (if (p === list?.first()) Modifier.focusRequester(first) else Modifier).fillMaxWidth(), base = Panel, pad = PaddingValues(12.dp, 11.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        T(clock(p.programme.start), bold = true)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            T(p.programme.title, bold = true, lines = 2)
                            if (p.programme.about.isNotBlank()) T(p.programme.about, size = 15.sp, dim = true, lines = 2)
                            m.user.position(p.item.id)?.let { Progress(it.at.toFloat() / it.length) }
                        }
                    }
                }
            }
        }
    }
}

fun DownloadInfo.words(): String = when (status) {
    DownloadStatus.WAITING -> tr("Waiting")
    DownloadStatus.RUNNING -> tr("Downloading %s%%", percent)
    DownloadStatus.DONE -> tr("Downloaded")
    DownloadStatus.FAILED -> tr("Download failed")
}

private fun size(bytes: Long) = if (bytes >= 1_000_000_000) tr("%.1f GB", bytes / 1e9) else tr("%s MB", bytes / 1_000_000)
private fun day(time: Long): String = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Words.locale)) + " " + clock(time)

@Composable
private fun Entry(title: String, under: String, state: String, remove: String, onRemove: () -> Unit, red: Boolean = false, onClick: () -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Press(onClick, Modifier.weight(1f), base = Panel, pad = PaddingValues(12.dp, 11.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T(title, bold = true, lines = 2)
                T(under, size = 15.sp, dim = true, lines = 2)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { if (red) Glyph(Icons.Record, 16.dp, OnAir); T(state, size = 14.sp, dim = true) }
            }
        }
        IconPress(Icons.Close, remove, size = 52.dp, onClick = onRemove)
    }

/** Recordings, and films and episodes kept on this device. */
@Composable
fun DownloadsPage(m: Model) {
    val list = m.saved
    val back = remember { FocusRequester() }
    if (LocalTv.current) LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconPress(Icons.Back, tr("Back"), Modifier.focusRequester(back)) { m.openDownloads = false }
                T(tr("Downloads and recordings"), Modifier.padding(start = 8.dp), 22.sp, bold = true)
            }
        }
        val plans = m.user.plans.filter { it.programme.end > m.now }.sortedBy { it.programme.start }
        val recorded = m.recorder.all
        item { T(tr("Recordings"), Modifier.padding(4.dp, 4.dp, 4.dp, 6.dp), 19.sp, bold = true) }
        if (plans.isEmpty() && recorded.isEmpty()) item { T(tr("Press the dot while you watch a channel, or a programme in the guide, to record it."), Modifier.padding(4.dp, 0.dp, 4.dp, 10.dp), color = Mute) }
        items(plans, key = { it.id }) { r ->
            val p = r.programme
            Entry(p.title, tr("%1\$s, %2\$s to %3\$s", r.item.name, day(p.start), clock(p.end)), tr("Will be recorded"), tr("Cancel the recording"), { m.togglePlan(r) }) {}
        }
        items(recorded, key = { it.id }) { r ->
            val busy = r.end == 0L
            val i = m.recorder.item(r)
            val state = if (busy) m.recorder.until(r)?.let { tr("Recording until %s", clock(it)) } ?: tr("Recording") else tr("%s minutes", ((r.end - r.start) / 60_000).coerceAtLeast(1))
            Entry(r.title, tr("%1\$s, %2\$s", r.channel.name, day(r.start)), listOf(state, size(r.size), r.problem).filter { it.isNotBlank() }.joinToString("   "), if (busy) tr("Stop recording") else tr("Delete %s", r.title), { if (busy) m.recorder.stop(r.id) else m.deleteRecording(r) }, busy) { m.watch(i, listOf(i)) }
        }
        item { T(tr("Movies and episodes"), Modifier.padding(4.dp, 18.dp, 4.dp, 6.dp), 19.sp, bold = true) }
        if (list.isEmpty()) item { Empty(tr("Nothing downloaded yet"), tr("Press the download button on a movie or an episode, and watch it later without internet.")) }
        else item { T(tr("If your provider allows one device at a time, download while you are not watching."), Modifier.padding(horizontal = 8.dp).padding(bottom = 6.dp), color = Mute) }
        items(list, key = { it.key }) { d ->
            val i = d.saved.item
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Press({ if (d.status == DownloadStatus.FAILED) m.save(i, d.saved.under) else m.watch(i, list.filter { it.status == DownloadStatus.DONE }.map { it.saved.item }) }, Modifier.weight(1f), base = Panel, pad = PaddingValues(12.dp, 11.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        T(i.name, bold = true, lines = 2)
                        if (d.saved.under.isNotBlank()) T(d.saved.under, size = 15.sp, dim = true, lines = 2)
                        val size = size(d.bytes)
                        T(if (d.status == DownloadStatus.FAILED) tr("Download failed. Press to try again.") else tr("%1\$s, %2\$s", d.words(), size), size = 14.sp, dim = true)
                        if (d.status == DownloadStatus.RUNNING) Progress(d.percent / 100f)
                    }
                }
                IconPress(Icons.Close, tr("Delete %s", i.name), size = 52.dp) { m.downloads.remove(d.key) }
            }
        }
    }
}

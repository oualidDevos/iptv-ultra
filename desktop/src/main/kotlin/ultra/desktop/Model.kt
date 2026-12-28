package ultra.desktop

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import ultra.app.Words
import ultra.core.*

enum class Page { LIVE, MOVIES, SERIES, SEARCH, SETTINGS }

/** A choice in the column of categories. */
sealed interface Group {
    data object All : Group
    data object Favorites : Group
    data object Recent : Group
    data class Named(val name: String) : Group
}

/** The lists of a playlist, made ready once so that opening and searching them is quick. */
class Catalog(val lib: Library) {
    val live = Names(lib.live) { it.name }
    val movies = Names(lib.movies) { it.name }
    val series = Names(lib.series) { it.name }
    val liveGroups = count(lib.live) { it.group }
    val movieGroups = count(lib.movies) { it.group }
    val seriesGroups = count(lib.series) { it.group }
    val byId: Map<String, Item> = HashMap<String, Item>((lib.live.size + lib.movies.size) * 4 / 3 + 1).also { m -> lib.live.forEach { m[it.id] = it }; lib.movies.forEach { m[it.id] = it } }
    val seriesById = lib.series.associateBy { it.id }

    private fun <T> count(all: List<T>, group: (T) -> String): List<Pair<String, Int>> {
        val n = LinkedHashMap<String, Int>()
        all.forEach { n.merge(group(it), 1, Int::plus) }
        return n.filterKeys { it.isNotBlank() }.toList()
    }
}

class Model(val store: Store, private val scope: CoroutineScope) {
    var user by mutableStateOf(store.user()); private set
    var local by mutableStateOf(store.local()); private set
    val player = Player()

    var catalog by mutableStateOf<Catalog?>(null); private set
    var guide by mutableStateOf<Guide>(emptyMap()); private set
    /** What is being loaded, in words, or empty. */
    var busy by mutableStateOf(""); private set
    var problem by mutableStateOf(""); private set
    var guideProblem by mutableStateOf(""); private set

    var page by mutableStateOf(Page.LIVE); private set
    var film by mutableStateOf<Item?>(null)
    var show by mutableStateOf<Series?>(null)
    var adding by mutableStateOf(false)
    /** The video has the whole window. */
    var big by mutableStateOf(false)
    var full by mutableStateOf(false)
    var note by mutableStateOf(""); private set
    var now by mutableLongStateOf(System.currentTimeMillis()); private set
    var unlocked by mutableStateOf(false); private set
    /** Why the stream failed. */
    var whyNot by mutableStateOf(""); private set

    /** What next and previous go through. */
    private var queue by mutableStateOf(emptyList<Item>())
    val playing get() = player.item
    private val place by derivedStateOf { player.item?.id?.let { id -> queue.indexOfFirst { it.id == id } } ?: -1 }
    val hasNext get() = place >= 0 && place < queue.size - 1
    val hasPrevious get() = place > 0

    private var loading: Job? = null
    private var saving: Job? = null
    private var noting: Job? = null

    init {
        Words.use(user.language)
        player.choose(local.volume)
        load()
        scope.launch { while (isActive) { delay(15_000); now = System.currentTimeMillis() } }
        scope.launch { while (isActive) { delay(5_000); remember() } }
        // A long open window also gets a fresh guide and new titles.
        scope.launch { while (isActive) { delay(30 * 60_000L); if (busy.isEmpty() && !adding) load() } }
        scope.launch {
            var was = Phase.IDLE
            androidx.compose.runtime.snapshotFlow { player.phase }.collect { p ->
                if (p == Phase.FAILED && was != Phase.FAILED) player.item?.let { i ->
                    whyNot = ""
                    launch { val s = if (player.broken.isNotEmpty()) t("The video player could not start.") + " " + player.broken else io { store.whyNot(i) }; if (player.item?.id == i.id) whyNot = s }
                }
                if (p == Phase.ENDED) ended()
                was = p
            }
        }
    }

    private suspend fun <T> io(what: () -> T): T = runInterruptible(Dispatchers.IO, what)

    fun say(text: String) { noting?.cancel(); note = text; noting = scope.launch { delay(4000); note = "" } }

    fun change(f: (UserState) -> UserState) {
        val new = f(user)
        if (new == user) return
        user = new
        Words.use(new.language)
        saving?.cancel()
        saving = scope.launch { delay(400); withContext(Dispatchers.IO) { store.save(new) } }
    }
    fun changeLocal(l: Local) { local = l }

    /** Called when the window closes. */
    fun quit() {
        remember()
        player.quit()
        store.save(user); store.save(local.copy(volume = player.volume))
    }

    // Playlists

    fun load(force: Boolean = false) {
        loading?.cancel()
        val s = user.source
        if (s == null) { catalog = null; guide = emptyMap(); busy = ""; problem = ""; return }
        loading = scope.launch {
            problem = ""; guideProblem = ""
            if (catalog == null) busy = t("Loading")
            try {
                var lib = catalog?.lib ?: io { store.library(s.id) }?.also { show(it) }
                if (lib != null) startLast()
                if (guide.isEmpty()) io { store.guide(s.id) }?.let { guide = it }
                val old = lib == null || !lib.isComplete || now() - lib.updatedAt > 12 * Store.HOUR
                if (force || old) {
                    busy = t(if (lib == null) "Reading the playlist" else "Updating channels")
                    val before = lib
                    var new = io { store.fetchLibrary(s) }
                    if (s.type == SourceType.XTREAM) {
                        // Channels can be watched while the rest is still on its way.
                        new = new.copy(movies = before?.movies.orEmpty(), series = before?.series.orEmpty())
                        show(new)
                        busy = t("Loading movies and series")
                        new = io { store.fetchVod(s, new) }
                    }
                    show(new); lib = new
                }
                if (force || io { store.guideAge(s.id) } > 6 * Store.HOUR) {
                    busy = t("Updating the TV guide")
                    try { val g = io { store.fetchGuide(s, lib!!) }; if (g.isNotEmpty()) guide = g }
                    catch (e: CancellationException) { throw e } catch (e: Throwable) { guideProblem = explain(e) }
                }
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { problem = explain(e) }
            busy = ""
        }
    }

    private var started = false
    /** Plays the last channel once, when the app has just opened and the person wants that. */
    private fun startLast() {
        if (started) return
        started = true
        if (!user.startWithLastChannel || player.item != null || page != Page.LIVE) return
        val live = catalog?.lib?.live.orEmpty().associateBy { user.key(it.id) }
        val ok = allowed()
        user.recent.firstNotNullOfOrNull { live[it] }?.takeIf { ok(it.group) }?.let { watch(it, live.values.filter { c -> ok(c.group) }) }
    }

    private fun now() = System.currentTimeMillis()
    private suspend fun show(lib: Library) { catalog = withContext(Dispatchers.Default) { Catalog(lib) } }

    private fun forget() { player.stop(); big = false; film = null; show = null; catalog = null; guide = emptyMap(); queue = emptyList() }

    fun use(s: Source) { if (s.id != user.source?.id) { forget(); change { it.copy(currentSource = s.id) }; load() } }
    fun remove(s: Source) {
        val mine = s.id == user.source?.id
        if (mine) { loading?.cancel(); forget() }
        change { it.without(s.id) }
        scope.launch { withContext(Dispatchers.IO) { store.delete(s.id) }; if (mine) load() }
    }

    /** Adds a playlist after trying it. Throws what went wrong. */
    suspend fun add(draft: Source, file: File?) {
        val link = if (draft.type == SourceType.M3U_URL) Xtream.fromLink(draft.url) else null
        val s = (if (link != null) draft.copy(type = SourceType.XTREAM, url = link.first, username = link.second, password = link.third) else draft)
            .copy(id = UUID.randomUUID().toString().take(8))
        try {
            io { if (file != null) store.importFile(s.id, file); if (s.type == SourceType.XTREAM) store.account(s) else store.fetchLibrary(s) }
        } catch (e: Throwable) { store.delete(s.id); throw e }
        forget()
        change { it.copy(sources = it.sources + s, currentSource = s.id) }
        adding = false; page = Page.LIVE
        load()
    }

    suspend fun openBackup(f: File) {
        val b = io { store.readBackup(f) }
        val m = user.plus(b) { UUID.randomUUID().toString().take(8) }
        io { m.added.forEach { (old, new) -> b.files[old]?.let { store.keepFile(new, it) } } }
        val first = user.sources.isEmpty()
        change { m.state }
        if (first) { forget(); load(); page = Page.LIVE }
        adding = false
        say(t("Your playlists, favorites and settings were added."))
    }
    suspend fun saveBackup(f: File) { val u = user; io { f.writeText(store.backup(u).write()) }; say(t("Backup saved.")) }

    // Lists

    /** What decides which titles may be seen. A change makes the lists anew. */
    val rules get() = Triple(user.source?.id, if (user.hasPin && !unlocked) user.lockedGroups else emptySet(), user.hiddenGroups)

    private fun allowed(): (String) -> Boolean {
        val (id, locked, hidden) = rules
        if (locked.isEmpty() && hidden.isEmpty()) return { true }
        val known = HashMap<String, Boolean>()
        return { g -> known.getOrPut(g) { "$id/$g".let { it !in locked && it !in hidden } } }
    }
    fun mayShow(group: String) = allowed()(group)
    fun unlock(pin: String): Boolean = user.checkPin(pin).also { if (it) unlocked = true }

    /** The titles of a category that fit [query]. It leaves the interface's thread alone, since lists can be very long. */
    private suspend fun <T> pick(names: Names<T>, group: Group, query: String, sort: Sort, id: (T) -> String, of: (T) -> String, name: (T) -> String, added: (T) -> Long, rating: (T) -> Float): List<T> {
        val u = user; val ok = allowed()
        return withContext(Dispatchers.Default) {
            val check = { ensureActive() }
            val all = if (query.isBlank()) names.all else names.find(query, check = check)
            val list = when (group) {
                Group.All -> all.filter { ok(of(it)) }
                Group.Favorites -> u.favoriteIds().let { f -> all.filter { id(it) in f && ok(of(it)) } }
                Group.Recent -> {
                    val order = u.recent.withIndex().associate { it.value to it.index }
                    all.filter { u.key(id(it)) in order && ok(of(it)) }.sortedBy { order[u.key(id(it))] }
                }
                is Group.Named -> all.filter { of(it) == group.name }
            }
            check()
            if (group == Group.Recent) list else when (sort) {
                Sort.PROVIDER -> list
                Sort.NAME -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, name))
                Sort.NEWEST -> list.sortedByDescending(added)
                Sort.RATING -> list.sortedByDescending(rating)
            }
        }
    }

    suspend fun items(kind: Kind, group: Group, query: String): List<Item> {
        val c = catalog ?: return emptyList()
        return pick(if (kind == Kind.LIVE) c.live else c.movies, group, query, if (kind == Kind.LIVE) user.sortLive else user.sortMovies, { it.id }, { it.group }, { it.name }, { it.added }, { it.rating })
    }
    suspend fun series(group: Group, query: String): List<Series> {
        val c = catalog ?: return emptyList()
        return pick(c.series, group, query, user.sortSeries, { it.id }, { it.group }, { it.name }, { it.added }, { it.rating })
    }

    fun programme(channel: Item) = guide.forItem(channel).at(now)
    fun seriesOf(i: Item) = catalog?.seriesById?.get(i.seriesId)

    private val known = java.util.concurrent.ConcurrentHashMap<String, Pair<Details, List<Episode>>>()
    suspend fun episodes(s: Series): Pair<Details, List<Episode>> {
        if (s.episodes.isNotEmpty()) return Details(about = s.plot, poster = s.poster) to s.episodes
        val source = user.source ?: return Details() to emptyList()
        return known["${source.id}/${s.id}"] ?: io { store.series(source, s) }.also { if (it.second.isNotEmpty()) known["${source.id}/${s.id}"] = it }
    }
    private val films = java.util.concurrent.ConcurrentHashMap<String, Details>()
    suspend fun details(i: Item): Details? {
        val source = user.source?.takeIf { it.type == SourceType.XTREAM && i.id.startsWith("xm|") } ?: return null
        return films["${source.id}/${i.id}"] ?: io { store.movie(source, i) }.also { films["${source.id}/${i.id}"] = it }
    }

    // Playing

    fun go(p: Page) {
        // Only the Live page keeps a channel going, where it can be seen.
        if (p != Page.LIVE && player.item != null) stop()
        page = p; film = null; show = null; adding = false
    }

    fun watch(i: Item, among: List<Item> = listOf(i), startOver: Boolean = false) {
        remember()
        queue = among
        start(i, startOver)
        if (i.kind != Kind.LIVE) big = true
    }

    private fun start(i: Item, startOver: Boolean = false) {
        whyNot = ""
        val s = user.source?.id.orEmpty()
        player.soundLanguage = user.audioLanguage; player.subtitleLanguage = user.subtitleLanguage
        player.play(i, if (i.kind == Kind.LIVE || startOver) 0 else user.position(i.id)?.at ?: 0, if (i.kind == Kind.LIVE) null else store.subtitles(s, i.id))
        change { it.watched(i.id) }
    }

    fun step(by: Int) {
        val n = place + by
        if (place < 0 || queue.isEmpty()) return
        // Channels go round, films and episodes don't.
        val i = queue.getOrNull(n) ?: if (playing?.kind == Kind.LIVE) queue[Math.floorMod(n, queue.size)] else return
        remember(); start(i)
    }

    fun channel(number: Int) {
        val ok = allowed()
        val i = catalog?.lib?.live?.firstOrNull { it.number == number && ok(it.group) } ?: return say(t("There is no channel %s.", number))
        if (queue.none { it.id == i.id }) queue = catalog!!.lib.live.filter { ok(it.group) }
        start(i)
    }

    private fun ended() {
        val i = playing ?: return
        change { it.remember(i, player.length.coerceAtLeast(1), player.length.coerceAtLeast(1), now()) }
        if (i.kind == Kind.EPISODE && hasNext) step(1) else leave()
    }

    /** Remembers how far a film is. */
    private fun remember() {
        val i = playing ?: return
        if (i.kind == Kind.LIVE || player.length <= 0 || player.phase != Phase.PLAYING && player.phase != Phase.PAUSED) return
        change { it.remember(i, player.time, player.length, now()) }
    }

    fun stop() { remember(); player.stop(); big = false; full = false }

    /** Back from the large picture. A channel goes on beside its list. */
    fun leave() { if (playing?.kind == Kind.LIVE && page == Page.LIVE) { big = false; full = false } else stop() }

    /** What Escape does. */
    fun back() {
        when {
            full && big -> { full = false; if (playing?.kind == Kind.LIVE) big = false }
            big -> leave()
            adding -> adding = false
            film != null -> film = null
            show != null -> show = null
        }
    }

    fun chooseSound(k: Track) { player.chooseSound(k); if (k.language.isNotBlank()) change { it.copy(audioLanguage = language(k.language)) } }
    fun chooseSubtitle(k: Track?) {
        player.chooseSubtitle(k)
        if (k == null) change { it.copy(subtitleLanguage = UserState.OFF) } else if (k.language.isNotBlank()) change { it.copy(subtitleLanguage = language(k.language)) }
    }
    fun addSubtitles(f: File) {
        val i = playing ?: return
        scope.launch { try { player.addSubtitles(io { store.keepSubtitles(user.source?.id.orEmpty(), i.id, f) }); say(t("Subtitles added.")) } catch (e: CancellationException) { throw e } catch (e: Exception) { say(explain(e)) } }
    }

    fun launch(what: suspend () -> Unit) = scope.launch { try { what() } catch (e: CancellationException) { throw e } catch (e: Throwable) { say(explain(e)) } }

    // Digits typed for a channel

    var digits by mutableStateOf(""); private set
    private var typing: Job? = null
    fun digit(d: Int) {
        if (digits.length >= 5) return
        digits += d
        typing?.cancel()
        typing = scope.launch { delay(1400); val n = digits.toIntOrNull(); digits = ""; n?.let(::channel) }
    }
}

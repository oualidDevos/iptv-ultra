package ultra.app

import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ultra.core.*

enum class Tab(val label: String) { LIVE("Live"), GUIDE("Guide"), FILMS("Movies"), SERIES("Series"), SEARCH("Search"), SETTINGS("Settings") }

const val ALL = "All"
const val FAVORITES = "Favorites"
const val RECENT = "Recent"

/** Everything the screens show. It belongs to the app, so it survives rotation. */
class Model(private val store: Store, val playback: Playback, private val scope: CoroutineScope) {
    var user by mutableStateOf(UserState()); private set
    var library by mutableStateOf(Library()); private set
    var guide by mutableStateOf<Guide>(emptyMap()); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(""); private set
    var notice by mutableStateOf("")
    var now by mutableLongStateOf(System.currentTimeMillis()); private set

    var tab by mutableStateOf(Tab.LIVE)
    var group by mutableStateOf(ALL)
    var full by mutableStateOf(false)
    var pip by mutableStateOf(false)
    var openSeries by mutableStateOf<Series?>(null)
    var openFilm by mutableStateOf<Item?>(null)
    /** Where the remote's focus goes back to when a film or series page closes. */
    var lastOpened by mutableStateOf("")
    var addingSource by mutableStateOf(false)
    var unlocked by mutableStateOf(false); private set

    /** A PIN question on screen, and what to do once it is answered correctly. */
    var pinAsk by mutableStateOf<(() -> Unit)?>(null)

    /** The channels that channel up and down move through. */
    private var zapList by mutableStateOf(emptyList<Item>())
    private val seriesCache = HashMap<String, Pair<Details, List<Episode>>>()
    private val filmCache = HashMap<String, Details>()
    private val saving = Mutex()
    private var loading: Job? = null

    val groups by derivedStateOf { library.live.map { it.group }.filter { it.isNotBlank() }.distinct() }
    val live by derivedStateOf { library.live.filter(::allowed) }
    val films by derivedStateOf { library.movies.filter(::allowed) }
    val series by derivedStateOf { library.series.filter { unlocked || !user.isLocked(it.group) } }

    init {
        playback.onPosition = { item, at, length -> change { it.remember(item, at, length, System.currentTimeMillis()) } }
        playback.onEnd = { if (it.kind == Kind.EPISODE && canStep(1)) step(1) }
        scope.launch {
            user = withContext(Dispatchers.IO) { store.user() }
            loadSource()
            ready = true
        }
        scope.launch { while (true) { delay(20_000); now = System.currentTimeMillis() } }
    }

    fun allowed(i: Item) = unlocked || !user.isLocked(i.group)

    fun channels(group: String): List<Item> = when (group) {
        ALL -> live
        FAVORITES -> live.filter { user.isFavorite(it.id) }
        RECENT -> live.associateBy { user.key(it.id) }.let { m -> user.recent.mapNotNull(m::get) }
        else -> live.filter { it.group == group }
    }

    fun change(f: (UserState) -> UserState) {
        val next = f(user)
        if (next == user) return
        user = next
        scope.launch(Dispatchers.IO) { saving.withLock { runCatching { store.save(user) } } }
    }

    // Playing

    fun play(item: Item, from: List<Item> = emptyList(), startOver: Boolean = false) {
        if (!allowed(item)) { pinAsk = { play(item, from, startOver) }; return }
        when {
            from.isNotEmpty() -> zapList = from
            zapList.any { it.id == item.id } -> Unit
            item.kind == Kind.MOVIE -> zapList = films.filter { it.group == item.group }
            item.kind == Kind.EPISODE -> {
                // Resumed from "Continue watching": look up its neighbours meanwhile.
                zapList = emptyList()
                library.series.firstOrNull { it.id == item.seriesId }?.let { s ->
                    scope.launch { runCatching { episodes(s) }.getOrNull()?.let { l -> if (playback.item?.id == item.id) zapList = l.second.map { it.item } } }
                }
            }
            else -> zapList = emptyList()
        }
        playback.play(item, if (startOver) 0 else user.position(item.id)?.at ?: 0)
        change { it.watched(item.id) }
    }

    /** Plays full screen. */
    fun watch(item: Item, from: List<Item> = emptyList(), startOver: Boolean = false) {
        if (!allowed(item)) { pinAsk = { watch(item, from, startOver) }; return }
        full = true
        play(item, from, startOver)
    }

    /** A film opens its page. A channel first plays in the page, and full screen when pressed again. */
    fun open(item: Item, from: List<Item> = emptyList()) {
        if (item.kind == Kind.MOVIE) { lastOpened = item.id; openFilm = item }
        else if (item.kind == Kind.EPISODE) watch(item, from)
        else if (playback.item?.id == item.id && playback.status != Status.ERROR) full = true
        else play(item, from)
    }

    fun zap(step: Int) {
        val list = zapList.filter { it.kind == Kind.LIVE }.ifEmpty { live }.filter(::allowed)
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == playback.item?.id }
        play(list[(i + step).mod(list.size)])
    }

    /** Previous and next film or episode. Unlike channels, these stop at the ends of the list. */
    private fun neighbour(step: Int) = zapList.indexOfFirst { it.id == playback.item?.id }.takeIf { it >= 0 }?.let { zapList.getOrNull(it + step) }?.takeIf(::allowed)
    fun canStep(step: Int) = neighbour(step) != null
    fun step(step: Int) { neighbour(step)?.let { play(it) } }

    fun showSeries(s: Series) { lastOpened = s.id; openSeries = s }
    fun seriesOf(item: Item) = library.series.firstOrNull { it.id == item.seriesId }

    fun playNumber(n: Int): Boolean {
        val item = live.firstOrNull { it.number == n } ?: return false
        play(item, live)
        return true
    }

    fun programme(item: Item) = guide.forItem(item).at(now)
    fun nextProgramme(item: Item) = guide.forItem(item).after(now)

    // Playlists

    private suspend fun loadSource() {
        val s = user.source ?: run { library = Library(); guide = emptyMap(); return }
        val (l, g) = withContext(Dispatchers.IO) { store.library(s.id) to store.guide(s.id) }
        library = l ?: Library()
        guide = g ?: emptyMap()
        val old = System.currentTimeMillis() - library.updatedAt > 12 * Store.HOUR
        if (l == null || old || !library.isComplete) refresh(quiet = l != null)
        else if (withContext(Dispatchers.IO) { store.guideAge(s.id) } > 6 * Store.HOUR) refreshGuide(s)
    }

    fun refresh(quiet: Boolean = false) {
        val s = user.source ?: return
        loading?.cancel()
        loading = scope.launch {
            if (!quiet) busy = "Updating channels"
            try {
                val lib = withContext(Dispatchers.IO) { store.fetchLibrary(s) }
                // Films and series stay on screen while their new lists load.
                library = if (s.type == SourceType.XTREAM) lib.copy(movies = library.movies, series = library.series) else lib
                refreshVod(s)
                refreshGuide(s)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { if (!quiet) notice = explain(e) }
            finally { busy = "" }
        }
    }

    private suspend fun refreshVod(s: Source) {
        if (s.type != SourceType.XTREAM) return
        busy = "Loading movies and series"
        try {
            val lib = library
            val full = withContext(Dispatchers.IO) { store.fetchVod(s, lib) }
            if (user.source?.id == s.id) library = full
        } finally { busy = "" }
    }

    private suspend fun refreshGuide(s: Source) {
        busy = "Updating the TV guide"
        try {
            val g = withContext(Dispatchers.IO) { store.fetchGuide(s, library) }
            if (user.source?.id == s.id) guide = g
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { if (guide.isEmpty()) notice = "Channels are ready, but not the TV guide. " + explain(e) }
        finally { busy = "" }
    }

    /** Tries the playlist first, so that a mistake can be corrected in the form. Returns what went wrong, or null. */
    suspend fun addSource(draft: Source, file: Uri? = null): String? {
        val id = UUID.randomUUID().toString().take(8)
        val login = if (draft.type == SourceType.M3U_URL) Xtream.fromLink(draft.url) else null
        val candidates = listOfNotNull(
            // A link that carries an Xtream login also gives films, series and the guide.
            login?.let { (server, u, p) -> draft.copy(id = id, type = SourceType.XTREAM, url = server, username = u, password = p) },
            draft.copy(id = id),
        )
        var failure: Throwable? = null
        for (s in candidates) {
            try {
                val lib = withContext(Dispatchers.IO) {
                    if (file != null) store.importFile(id, file)
                    store.fetchLibrary(s)
                }
                playback.stop()
                change { it.copy(sources = it.sources + s, currentSource = id) }
                reset(); library = lib; guide = emptyMap()
                loading?.cancel()
                loading = scope.launch {
                    try { refreshVod(s); refreshGuide(s) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Throwable) { notice = explain(e) }
                }
                return null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { failure = e }
        }
        withContext(Dispatchers.IO) { store.delete(id) }
        return failure?.let(::explain)
    }

    fun useSource(id: String) {
        if (user.source?.id == id) return
        playback.stop(); loading?.cancel(); busy = ""
        change { it.copy(currentSource = id) }
        reset()
        loading = scope.launch { loadSource() }
    }

    fun removeSource(id: String) {
        val current = user.source?.id == id
        if (current) { playback.stop(); loading?.cancel(); busy = "" }
        change { it.without(id) }
        scope.launch(Dispatchers.IO) { store.delete(id) }
        if (current) { reset(); loading = scope.launch { loadSource() } }
    }

    private fun reset() { group = ALL; openSeries = null; openFilm = null; full = false; zapList = emptyList(); tab = Tab.LIVE }

    suspend fun episodes(s: Series): Pair<Details, List<Episode>> {
        if (s.remoteId.isBlank()) return Details(s.plot) to s.episodes
        val source = user.source ?: return Details() to emptyList()
        val key = "${source.id}/${s.id}"
        return seriesCache[key] ?: withContext(Dispatchers.IO) { store.series(source, s) }.also { if (it.second.isNotEmpty()) seriesCache[key] = it }
    }

    /** Null when the playlist has no way of telling, which is so for M3U. */
    suspend fun details(film: Item): Details? {
        val source = user.source?.takeIf { it.type == SourceType.XTREAM } ?: return null
        val key = "${source.id}/${film.id}"
        return filmCache[key] ?: withContext(Dispatchers.IO) { store.movie(source, film) }.also { filmCache[key] = it }
    }

    // PIN

    fun answerPin(pin: String): Boolean {
        if (!user.checkPin(pin)) return false
        unlocked = true
        val then = pinAsk
        pinAsk = null
        then?.invoke()
        return true
    }

    fun setPin(pin: String) { change { it.withPin(pin, UUID.randomUUID().toString()) }; unlocked = true }
    fun lock() { unlocked = false; if (playback.item?.let(::allowed) == false) { playback.stop(); full = false }; if (user.isLocked(group)) group = ALL }
    fun toggleLock(g: String) = change { u -> u.key(g).let { u.copy(lockedGroups = if (it in u.lockedGroups) u.lockedGroups - it else u.lockedGroups + it) } }

    /** For tests: puts content on screen without files or network. */
    internal fun show(u: UserState, lib: Library, g: Guide, time: Long) { user = u; library = lib; guide = g; now = time; ready = true }
}

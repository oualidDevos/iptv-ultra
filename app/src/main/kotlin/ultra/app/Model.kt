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
    var addingSource by mutableStateOf(false)
    var unlocked by mutableStateOf(false); private set

    /** A PIN question on screen, and what to do once it is answered correctly. */
    var pinAsk by mutableStateOf<(() -> Unit)?>(null)

    /** The channels that channel up and down move through. */
    private var zapList = emptyList<Item>()
    private val saving = Mutex()
    private var loading: Job? = null

    val groups by derivedStateOf { library.live.map { it.group }.filter { it.isNotBlank() }.distinct() }
    val live by derivedStateOf { library.live.filter(::allowed) }
    val films by derivedStateOf { library.movies.filter(::allowed) }
    val series by derivedStateOf { library.series.filter { unlocked || !user.isLocked(it.group) } }

    init {
        playback.onPosition = { item, at, length -> change { it.remember(item, at, length, System.currentTimeMillis()) } }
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

    fun play(item: Item, from: List<Item> = emptyList()) {
        if (!allowed(item)) { pinAsk = { play(item, from) }; return }
        if (from.isNotEmpty()) zapList = from
        playback.play(item, user.position(item.id)?.at ?: 0)
        change { it.watched(item.id) }
    }

    /** First press plays in the page, the next one opens it full screen. Films open full screen at once. */
    fun open(item: Item, from: List<Item> = emptyList()) {
        if (item.kind != Kind.LIVE) { full = true; play(item, from); if (playback.item?.id != item.id) full = false }
        else if (playback.item?.id == item.id && playback.status != Status.ERROR) full = true
        else play(item, from)
    }

    fun zap(step: Int) {
        val list = zapList.ifEmpty { live }.filter(::allowed)
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == playback.item?.id }
        play(list[(i + step).mod(list.size)])
    }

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

    private fun reset() { group = ALL; openSeries = null; full = false; zapList = emptyList(); tab = Tab.LIVE }

    suspend fun episodes(s: Series): List<Episode> {
        if (s.episodes.isNotEmpty() || s.remoteId.isBlank()) return s.episodes
        val source = user.source ?: return emptyList()
        return withContext(Dispatchers.IO) { store.episodes(source, s) }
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

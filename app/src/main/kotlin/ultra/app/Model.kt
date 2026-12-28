package ultra.app

import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ultra.core.*

enum class Tab(val label: String) { HOME("Home"), LIVE("Live"), GUIDE("Guide"), FILMS("Movies"), SERIES("Series"), SEARCH("Search"), SETTINGS("Settings") }

const val ALL = "All"
const val FAVORITES = "Favorites"
const val RECENT = "Recent"
/** Programmes often end a little later than the guide says, so a recording goes on for a while. */
const val LATE = 3 * 60_000L

/** The settings that decide which titles are listed, apart from the ones that change all the time while watching. */
private data class Rules(val source: String?, val locked: Set<String>, val hidden: Set<String>, val sorts: List<Sort>)

/** The things with these ids, in the order of the ids. */
fun <T> List<String>.pick(from: List<T>, id: (T) -> String): List<T> {
    if (isEmpty()) return emptyList()
    val wanted = toSet()
    val found = from.filter { id(it) in wanted }.associateBy(id)
    return mapNotNull(found::get)
}

/** Everything the screens show. It belongs to the app, so it survives rotation. */
class Model(private val store: Store, val playback: Playback, val downloads: Downloads, private val alarms: Reminders, val recorder: Recorder, private val scope: CoroutineScope) {
    var user by mutableStateOf(UserState()); private set
    var library by mutableStateOf(Library()); private set
    var guide by mutableStateOf<Guide>(emptyMap()); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(""); private set
    var notice by mutableStateOf("")
    var now by mutableLongStateOf(System.currentTimeMillis()); private set

    var tab by mutableStateOf(Tab.HOME)
    var group by mutableStateOf(ALL)
    /** What is typed to narrow down the categories and the list on screen, or null while that is closed. */
    var filter by mutableStateOf<String?>(null)
    /** Set when the filter was just opened and should get the focus. */
    var filterOpened = false
    /** Keeps lists from taking the focus away from the text field. */
    var typingFilter = false
    fun openFilter() { filterOpened = true; filter = "" }
    var full by mutableStateOf(false)
    var pip by mutableStateOf(false)
    var openSeries by mutableStateOf<Series?>(null)
    /** The channel whose past programmes are on screen. */
    var openArchive by mutableStateOf<Item?>(null)
    var openDownloads by mutableStateOf(false)
    /** The reminder that is due while the app is on screen. */
    var due by mutableStateOf<Reminder?>(null)
    /** Subtitles the person opened from a file, for what is playing. */
    var cues by mutableStateOf(emptyList<Cue>()); private set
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
    private val pastCache = HashMap<String, Past>()

    /** When the sleep timer stops playback, or null. */
    var sleepAt by mutableStateOf<Long?>(null); private set
    private var sleep: Job? = null
    // Suggestions
    var filmPicks by mutableStateOf(Picks()); private set
    var seriesPicks by mutableStateOf(Picks()); private set
    var newFilms by mutableStateOf(emptyList<Item>()); private set
    var newSeries by mutableStateOf(emptyList<Series>()); private set
    /** The film at the top of the Home screen. */
    var feature by mutableStateOf<Item?>(null); private set
    private val saving = Mutex()
    private var loading: Job? = null

    private val rules by derivedStateOf(structuralEqualityPolicy()) {
        user.run { Rules(source?.id, if (hasPin && !unlocked) lockedGroups else emptySet(), hiddenGroups, listOf(sortLive, sortMovies, sortSeries)) }
    }
    /** Those that may be listed. Asks once for each group, since a list can have 100,000 titles. */
    private fun <T> Rules.listed(all: List<T>, group: (T) -> String): List<T> {
        if (locked.isEmpty() && hidden.isEmpty()) return all
        val known = HashMap<String, Boolean>()
        return all.filter { t -> group(t).let { g -> known.getOrPut(g) { "$source/$g".let { it !in locked && it !in hidden } } } }
    }
    private fun <T> Rules.groups(all: List<T>, group: (T) -> String): List<String> {
        val found = LinkedHashSet<String>()
        all.forEach { found += group(it) }
        return found.filter { it.isNotBlank() && "$source/$it" !in hidden }
    }

    val groups by derivedStateOf { rules.groups(library.live) { it.group } }
    val filmGroups by derivedStateOf { rules.groups(library.movies) { it.group } }
    val seriesGroups by derivedStateOf { rules.groups(library.series) { it.group } }
    val live by derivedStateOf { val r = rules; r.listed(library.live) { it.group }.sorted(r.sorts[0], { it.name }, { it.added }, { it.rating }) }
    val films by derivedStateOf { val r = rules; r.listed(library.movies) { it.group }.sorted(r.sorts[1], { it.name }, { it.added }, { it.rating }) }
    val series by derivedStateOf { val r = rules; r.listed(library.series) { it.group }.sorted(r.sorts[2], { it.name }, { it.added }, { it.rating }) }

    private fun <T> List<T>.sorted(by: Sort, name: (T) -> String, added: (T) -> Long, rating: (T) -> Float) = when (by) {
        Sort.PROVIDER -> this
        Sort.NAME -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, name))
        Sort.NEWEST -> sortedByDescending(added)
        Sort.RATING -> sortedByDescending(rating)
    }

    // The people who use the app

    /** Whether "Who is watching?" is on screen. */
    var choosing by mutableStateOf(false)
    /** Whether somebody was picked since the app started, so that the question can be closed without an answer. */
    var chosen = false; private set
    private var leftAt = 0L

    private fun startPlaying() { if (user.startWithLastChannel && playback.item == null) channels(RECENT).firstOrNull()?.let { tab = Tab.LIVE; play(it, live) } }

    fun askWho() { chosen = true; choosing = true }
    fun left() { leftAt = System.currentTimeMillis() }
    /** After some hours, it may be somebody else who comes back. */
    fun cameBack() { if (ready && leftAt > 0 && System.currentTimeMillis() - leftAt > 3 * Store.HOUR && user.askWho && user.profiles.size > 1 && playback.item == null) choosing = true }

    fun choose(id: String) {
        val first = !chosen
        chosen = true; choosing = false
        if (id != user.profile) {
            // Saves where the film stopped, for the one who was watching it.
            playback.stop()
            unlocked = false
            change { it.switchTo(id) }
            reset()
        }
        if (first) startPlaying()
    }

    /** Whoever used the app so far gets a profile too, the first time. */
    fun addProfile(name: String, color: Int) = change { u ->
        val first = Profile(UUID.randomUUID().toString().take(8), tr("Me"), if (color == 0) 1 else 0)
        u.add(Profile(UUID.randomUUID().toString().take(8), name.trim(), color), first)
    }
    fun editProfile(id: String, name: String, color: Int) = change { u -> u.copy(profiles = u.profiles.map { if (it.id == id) it.copy(name = name.trim(), color = color) else it }) }
    fun removeProfile(id: String) {
        if (id == user.profile) { playback.stop(); full = false }
        change { it.removeProfile(id) }
    }

    // Suggestions

    private data class Tastes(val films: List<Item>, val series: List<Series>, val watched: List<String>, val liked: List<String>, val on: Boolean, val key: String, val language: String)

    /** For work that nobody waits for. On a TV it would otherwise make moving around stutter. */
    private val slowly = java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }.apply { isDaemon = true } }.asCoroutineDispatcher()

    private suspend fun suggest() = snapshotFlow { user.let { u -> Tastes(films, series, u.watchedTitles(), u.favorites.filter { it.startsWith("${u.source?.id}/") }.map { it.substringAfter('/') }, u.suggestions, u.tmdbKey, Words.code) } }.collectLatest { t ->
        val none = !t.on || t.watched.isEmpty() && t.liked.isEmpty()
        if (none) { filmPicks = Picks(); seriesPicks = Picks() }
        delay(300)
        val (f0, s0) = withContext(slowly) { Taste.newest(t.films, { it.added }, { it.name }) to Taste.newest(t.series, { it.added }, { it.name }) }
        newFilms = f0; newSeries = s0
        if (none) { feature = f0.firstOrNull(); return@collectLatest }
        val day = now / 86_400_000L
        val (tf, ts) = withContext(slowly) { Taste(t.films.map { it.title() }) to Taste(t.series.map { it.title() }) }
        val (f, s) = withContext(slowly) { tf.picks(t.watched, t.liked, emptySet(), day) to ts.picks(t.watched, t.liked, emptySet(), day) }
        filmPicks = f; seriesPicks = s
        feature = f.forYou.take(1).pick(t.films) { it.id }.firstOrNull() ?: f0.firstOrNull { it.id !in t.watched }
        if (t.key.isBlank()) return@collectLatest
        // What people who liked the same title also like, as far as the playlist has it.
        val seen = (t.watched + t.liked).toSet()
        suspend fun better(p: Picks, taste: Taste, series: Boolean, name: (String) -> String?) = p.copy(because = p.because.map { (id, l) ->
            val names = name(id)?.let { extra(it, series) }?.alike.orEmpty()
            id to if (names.isEmpty()) l else withContext(slowly) { (taste.named(names, id).filter { it !in seen } + l).distinct().take(15) }
        })
        filmPicks = better(f, tf, false) { id -> t.films.firstOrNull { it.id == id }?.name }
        seriesPicks = better(s, ts, true) { id -> t.series.firstOrNull { it.id == id }?.name }
    }

    /** For "More like this". Only from what is listed, so nothing hidden or locked. */
    suspend fun like(film: Item, d: Details?): List<Item> { val l = films; return withContext(Dispatchers.Default) { Taste(l.map { it.title() }).alike(film.id, d).pick(l) { it.id } } }
    suspend fun like(s: Series, d: Details?): List<Series> { val l = series; return withContext(Dispatchers.Default) { Taste(l.map { it.title() }).alike(s.id, d).pick(l) { it.id } } }
    private fun Taste.alike(id: String, d: Details?) = (d?.alike.orEmpty().let { if (it.isEmpty()) emptyList() else named(it, id) } + like(id, d?.genre.orEmpty())).distinct().take(15)

    // Movie information

    /** What TMDB says about a title, or null without a key, when it doesn't know it, or when it can't be reached. */
    private suspend fun extra(name: String, series: Boolean, known: Int = 0): Extra? {
        val key = user.tmdbKey.ifBlank { return null }
        val language = Words.code
        return try { withContext(Dispatchers.IO) { store.extra(key, language, name, series, known) }.takeIf { it.id != 0 } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
    }

    /** Adds what TMDB says to what the provider says. */
    suspend fun richer(film: Item, d: Details?): Details? = if (film.id.startsWith("xc|") || film.id.startsWith("rec|")) d else extra(film.name, false, d?.tmdb ?: 0)?.let { (d ?: Details()) + it } ?: d
    suspend fun richer(s: Series, d: Details): Details = extra(s.name, true, d.tmdb)?.let { d + it } ?: d
    /** Everything about a film, as far as it can be had. */
    suspend fun facts(film: Item): Details? = richer(film, try { details(film) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null })

    /** Whether the page for the TMDB key is open. */
    var settingUpInfo by mutableStateOf(false)

    /** Tries the key first. Returns what went wrong, or null. */
    suspend fun setTmdbKey(key: String): String? {
        val k = key.trim()
        try { withContext(Dispatchers.IO) { store.checkTmdbKey(k) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return explain(e) }
        change { it.copy(tmdbKey = k) }
        return null
    }

    fun go(t: Tab) { filter = null; settingUpSubtitles = false; settingUpInfo = false; openDownloads = false; openArchive = null; openFilm = null; openSeries = null; tab = t }

    fun allowed(i: Item) = unlocked || !user.isLocked(i.group)

    fun channels(group: String): List<Item> = when (group) {
        ALL -> live
        FAVORITES -> user.favoriteIds().let { mine -> if (mine.isEmpty()) emptyList() else live.filter { it.id in mine } }
        RECENT -> "${user.source?.id}/".let { p -> user.recent.filter { it.startsWith(p) }.map { it.substring(p.length) } }.pick(live) { it.id }
        else -> live.filter { it.group == group }
    }

    fun change(f: (UserState) -> UserState) {
        val next = f(user)
        if (next == user) return
        keep(next.stamped(user, System.currentTimeMillis()))
    }

    /** Takes over [next], which was made from [from] with what another device knew. False when something else was changed since. */
    fun take(from: UserState, next: UserState): Boolean {
        if (user !== from) return false
        if (next != from) keep(next)
        return true
    }

    private fun keep(next: UserState) {
        user = next
        scope.launch(Dispatchers.IO) { saving.withLock { runCatching { store.save(user) } } }
    }

    fun setLanguage(code: String) { change { it.copy(language = code) }; Words.use(code) }

    // Downloads

    fun download(item: Item): DownloadInfo? = downloads.all[user.key(item.id)]
    /** Those of this playlist, without what is locked. */
    val saved by derivedStateOf { downloads.all.values.filter { it.key.startsWith("${user.source?.id}/") && allowed(it.saved.item) }.sortedBy { it.saved.under + it.saved.item.name } }
    fun save(item: Item, under: String = "") = downloads.add(user.key(item.id), item, under)

    // Reminders

    fun toggleReminder(item: Item, p: Programme) {
        val r = Reminder(user.source?.id.orEmpty(), item, p)
        val on = user.reminder(item, p) == null
        if (on) alarms.set(r) else alarms.cancel(r)
        change { u -> u.copy(reminders = u.reminders.filter { it.id != r.id && it.programme.end > now } + if (on) listOf(r) else emptyList()) }
    }

    // Recording

    /** What is being recorded of this channel. */
    fun recording(item: Item) = recorder.of(user.source?.id.orEmpty(), item.id)

    /** Records a channel from now on, or the rest of [programme] with what was already watched of it. */
    fun record(item: Item, until: Long, programme: Programme? = null) {
        val on = programme ?: guide.forItem(item).at(System.currentTimeMillis())
        begin(user.source?.id.orEmpty(), item, on?.title ?: item.name, on?.about.orEmpty(), until, programme?.start)
    }

    private fun begin(source: String, item: Item, title: String, about: String, until: Long, since: Long? = null) {
        val again = recorder.start(source, item, title, about, until, since)
        if (recorder.of(source, item.id) == null) return
        notice = tr("Recording %s", title)
        // Watching goes on over the stream of the recording, since the provider would otherwise see two devices.
        if (again && playback.item?.id == item.id && !playback.remote) playback.tryAgain()
        if (devices == 0) scope.launch { runCatching { account() } }
    }

    /** Sets a programme that is still to come to be recorded, or cancels that. */
    fun togglePlan(item: Item, p: Programme) = togglePlan(Reminder(user.source?.id.orEmpty(), item, p))
    fun togglePlan(r: Reminder) {
        val on = user.plans.none { it.id == r.id }
        if (on) alarms.set(r, true) else alarms.cancel(r, true)
        change { u -> u.copy(plans = u.plans.filter { it.id != r.id && it.programme.end > now } + if (on) listOf(r) else emptyList()) }
    }

    /** The time of a planned recording has come. Programmes often end a little late. */
    fun record(r: Reminder) {
        scope.launch {
            while (!ready) delay(50)
            if (user.plans.none { it.id == r.id }) return@launch
            change { u -> u.copy(plans = u.plans.filter { it.id != r.id }) }
            if (r.programme.end > System.currentTimeMillis()) begin(r.source, r.item, r.programme.title, r.programme.about, r.programme.end + LATE)
        }
    }

    fun deleteRecording(r: Recorded) {
        val i = recorder.item(r)
        if (playback.item?.id == i.id) { playback.stop(); full = false }
        recorder.delete(r.id)
        change { u -> u.forEveryone { p -> p.copy(positions = p.positions.filterKeys { !it.endsWith("/${i.id}") }) } }
    }

    /** How many devices the account may use at once, or 0 when that isn't known. */
    private var devices = 0
    /** Asked before something is played that would cut off a recording: what to do then. */
    var leaving by mutableStateOf<(() -> Unit)?>(null)

    fun watchReminder(id: String) {
        scope.launch {
            while (!ready) delay(50)
            val r = user.reminders.firstOrNull { it.id == id } ?: return@launch
            due = null; choosing = false
            useSource(r.source)
            watch(r.item, live)
        }
    }

    // New versions of the app

    /** The newest version, when it is newer than this one. */
    var update by mutableStateOf<Release?>(null); private set
    var openUpdate by mutableStateOf(false)
    /** The part of it that was downloaded, or null when no download is going on. */
    var updatePart by mutableStateOf<Float?>(null); private set
    var updateFile by mutableStateOf<java.io.File?>(null); private set
    var updateProblem by mutableStateOf(""); private set
    private var fetching: Job? = null
    private var lookedAt = 0L

    /** Called whenever the app comes on screen; looks a few times a day at most, and fails without a word. */
    fun lookForUpdate() {
        scope.launch {
            while (!ready) delay(50)
            if (user.updates && System.currentTimeMillis() - lookedAt > 6 * Store.HOUR) runCatching { findUpdate() }
        }
    }

    /** Whether there is a newer version. */
    suspend fun findUpdate(): Boolean {
        val r = withContext(Dispatchers.IO) { store.release() }
        lookedAt = System.currentTimeMillis()
        if (r?.isNewerThan(VERSION) != true) { update = null; withContext(Dispatchers.IO) { store.clearUpdates() }; return false }
        if (r != update) { stopUpdate(); updateFile = null; update = r }
        return true
    }

    fun fetchUpdate() {
        val r = update ?: return
        if (fetching?.isActive == true) return
        updateProblem = ""; updatePart = 0f
        fetching = scope.launch {
            try {
                val job = coroutineContext[Job]
                updateFile = withContext(Dispatchers.IO) { store.fetch(r) { p -> job?.ensureActive(); if (p - (updatePart ?: 0f) > 0.01f) updatePart = p } }
                if (openUpdate) installUpdate()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { updateProblem = explain(e) }
            finally { updatePart = null }
        }
    }
    fun stopUpdate() { fetching?.cancel(); updateProblem = "" }

    /** Android closes the app to replace it, so not during a recording. */
    fun installUpdate() {
        val f = updateFile ?: return
        if (recorder.busy.isNotEmpty()) return
        updateProblem = ""
        try { store.install(f) } catch (e: Exception) { updateProblem = explain(e) }
    }

    // Moving to another device

    /** The TV that asked for a copy, until the person answers. */
    var copyTo by mutableStateOf<String?>(null)

    /** Opened by the link on the page that a TV shows. */
    fun offerCopy(to: String) {
        scope.launch {
            while (!ready) delay(50)
            if (!isHomeAddress(to)) notice = tr("That address is not a TV on your Wi-Fi.")
            else if (user.sources.isEmpty()) notice = tr("There is no playlist on this phone to copy yet.")
            else if (user.hasPin && !unlocked) pinAsk = { copyTo = to }
            else copyTo = to
        }
    }

    // Phone as remote

    /** On a phone: whether the remote is on screen, and the TV whose code was just scanned, with its key. */
    var openRemote by mutableStateOf(false)
    var openSync by mutableStateOf(false)
    var typingCode by mutableStateOf(false)
    var pairWith by mutableStateOf<Pair<String, String>?>(null)
    /** On a TV: what a phone typed while no text field had the focus. */
    var phoneSearch by mutableStateOf<String?>(null)

    /** Opened by the link on the page of a TV. */
    fun offerRemote(to: String, key: String) {
        scope.launch {
            while (!ready) delay(50)
            if (isHomeAddress(to) && Seal.isKey(key)) pairWith = to to key else notice = tr("That address is not a TV on your Wi-Fi.")
        }
    }

    /** Runs something that can fail and says how it went. */
    private suspend fun <T> trying(done: String, what: suspend () -> T) {
        try { withContext(Dispatchers.IO) { what() }; notice = done }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { notice = explain(e) }
    }

    suspend fun sendCopy(to: String) = trying(tr("Copied. Look at the TV.")) { store.send(to, store.backup(user).write()) }
    fun saveBackup(uri: Uri) { scope.launch { trying(tr("Backup saved.")) { store.writeTo(uri, store.backup(user).write()) } } }
    fun openBackup(uri: Uri) {
        scope.launch {
            val text = try { withContext(Dispatchers.IO) { store.readFrom(uri) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { notice = explain(e); return@launch }
            takeBackup(text)?.let { notice = it }
        }
    }

    /** Adds what a backup holds to what is here. Returns what went wrong, or null. */
    suspend fun takeBackup(text: String): String? {
        val b = withContext(Dispatchers.Default) { Backup.read(text) }?.takeIf { it.state.sources.isNotEmpty() } ?: return tr("That is not a backup of Iptv Ultra.")
        val before = user.source?.id
        val merged = user.plus(b) { UUID.randomUUID().toString().take(8) }
        if (merged.state.sources.isEmpty()) return tr("Its playlist was a file that is too large to copy. Add that file here instead.")
        withContext(Dispatchers.IO) { merged.added.forEach { (old, new) -> b.files[old]?.let { store.keepFile(new, it) } } }
        change { merged.state }
        Words.use(user.language)
        if (user.source?.id != before) { playback.stop(); loading?.cancel(); reset(); loading = scope.launch { loadSource() } }
        addingSource = false
        notice = tr("Your playlists, favorites and settings were added.")
        return null
    }

    // Subtitle files

    private suspend fun loadSubtitles() {
        cues = emptyList()
        val i = playback.item?.takeIf { it.kind != Kind.LIVE } ?: return
        val s = user.source?.id ?: return
        cues = withContext(Dispatchers.IO) { runCatching { store.subtitles(s, i.id) }.getOrDefault(emptyList()) }
    }

    fun openSubtitles(uri: Uri) {
        val i = playback.item ?: return
        val s = user.source?.id ?: return
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { store.importSubtitles(s, i.id, uri) }
                change { it.copy(subtitleDelays = it.subtitleDelays - it.key(i.id)) }
                if (playback.item?.id == i.id) cues = list
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { notice = explain(e) }
        }
    }

    /** Whether the page for the OpenSubtitles key is open. */
    var settingUpSubtitles by mutableStateOf(false)

    /** Tries the key first. Returns what went wrong, or null. */
    suspend fun setSubtitleKey(key: String, name: String, password: String): String? {
        val next = user.copy(subtitleKey = key.trim(), subtitleUser = name.trim(), subtitlePassword = password)
        try { withContext(Dispatchers.IO) { store.checkSubtitleKey(next) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return explain(e) }
        change { it.copy(subtitleKey = next.subtitleKey, subtitleUser = next.subtitleUser, subtitlePassword = next.subtitlePassword) }
        return null
    }

    /** What to search for: a film by its name, an episode by its series and number. */
    suspend fun wanted(item: Item): Wanted {
        val s = seriesOf(item) ?: return OpenSubtitles.wanted(item.name)
        val e = runCatching { episodes(s) }.getOrNull()?.second?.firstOrNull { it.item.id == item.id }
        return OpenSubtitles.wanted(s.name).copy(season = e?.season ?: 0, episode = e?.number ?: 0)
    }

    suspend fun findSubtitles(w: Wanted, language: String): List<Found> {
        change { it.copy(searchLanguage = language) }
        val u = user
        return withContext(Dispatchers.IO) { store.findSubtitles(u, w, language) }
    }

    suspend fun useSubtitles(f: Found, i: Item) {
        val u = user
        val s = u.source?.id ?: return
        val (list, left) = withContext(Dispatchers.IO) { store.fetchSubtitles(u, f, s, i.id) }
        change { it.copy(subtitleDelays = it.subtitleDelays - it.key(i.id)) }
        if (playback.item?.id == i.id) cues = list
        notice = if (left == null) tr("Subtitles added.") else tr("Subtitles added. Downloads left today: %s", left)
    }

    fun closeSubtitles() {
        val i = playback.item ?: return
        val s = user.source?.id ?: return
        cues = emptyList()
        scope.launch(Dispatchers.IO) { store.removeSubtitles(s, i.id) }
    }

    val subtitleDelay get() = playback.item?.let { user.subtitleDelays[user.key(it.id)] } ?: 0L
    fun shiftSubtitles(ms: Long) { playback.item?.let { i -> change { u -> u.copy(subtitleDelays = u.subtitleDelays + (u.key(i.id) to subtitleDelay + ms)) } } }

    // Playing

    fun play(item: Item, from: List<Item> = emptyList(), startOver: Boolean = false) {
        if (!allowed(item)) { pinAsk = { play(item, from, startOver) }; return }
        // With one device at a time, another stream would cut the recording off.
        val others = recorder.busy.filter { it.source == user.source?.id && it.channel.id != item.id }
        if (devices == 1 && others.isNotEmpty() && item.url.startsWith("http") && downloads.offline(user.key(item.id)) == null) {
            leaving = { others.forEach { recorder.stop(it.id) }; play(item, from, startOver) }; return
        }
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
        // What is being recorded may come from a copy, and is shared.
        playback.play(if (item.kind == Kind.LIVE) recording(item)?.channel ?: item else item, if (startOver) 0 else user.position(item.id)?.at ?: 0)
        change { it.watched(item.id) }
    }

    private var copiesOf: Pair<List<Item>, Copies>? = null
    /** Looks for other copies of a channel in the list, without holding up its start. */
    private suspend fun findCopies(id: String) {
        val l = live
        val item = l.firstOrNull { it.id == id } ?: return
        val all = copiesOf?.takeIf { it.first === l }?.second
            ?: withContext(slowly) { val job = coroutineContext[Job]; Copies(l) { job?.ensureActive() } }.also { copiesOf = l to it }
        val found = all.of(item).filter(::allowed)
        if (playback.item?.id == id) playback.offer(found)
    }

    /** Whether the page on screen shows the channel that plays, when that isn't full screen. */
    val pictureInPage get() = playback.item?.kind == Kind.LIVE && tab == Tab.LIVE && !openDownloads && openArchive == null && openFilm == null && openSeries == null

    /** Back means done watching, unless the page behind goes on showing the channel. A Chromecast plays on. */
    fun closePlayer() { full = false; if (!pictureInPage) stopHere() }
    /** Stops what plays on this device. */
    fun stopHere() { if (!playback.remote) playback.stop() }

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
        else if (tab != Tab.LIVE) watch(item, from) // only the Live page has room for the picture
        else if (playback.item?.id == item.id && playback.status != Status.ERROR) full = true
        else play(item, from)
    }

    fun zap(step: Int) {
        val list = zapList.filter { it.kind == Kind.LIVE }.ifEmpty { live }.filter(::allowed)
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == playback.item?.id }
        play(list[(i + step).mod(list.size)])
    }

    /** Back to the channel watched before this one, and again to come back. */
    fun lastChannel() {
        val last = channels(RECENT).firstOrNull { it.id != playback.item?.id }
        if (last == null) notice = tr("You haven't watched another channel yet.") else play(last)
    }

    /** Previous and next film or episode. Unlike channels, these stop at the ends of the list. */
    private fun neighbour(step: Int) = zapList.indexOfFirst { it.id == playback.item?.id }.takeIf { it >= 0 }?.let { zapList.getOrNull(it + step) }?.takeIf(::allowed)
    fun canStep(step: Int) = neighbour(step) != null
    fun step(step: Int) { neighbour(step)?.let { play(it) } }

    fun showSeries(s: Series) { lastOpened = s.id; openSeries = s }
    private val seriesById by derivedStateOf { library.series.associateBy { it.id } }
    fun seriesOf(item: Item) = if (item.seriesId.isEmpty()) null else seriesById[item.seriesId]

    fun playNumber(n: Int): Boolean {
        val item = live.firstOrNull { it.number == n } ?: return false
        play(item, live)
        return true
    }

    /** The programmes of channels that were asked for. Finding them by name takes a while on a TV. */
    private val programmes by derivedStateOf { val g = guide; java.util.concurrent.ConcurrentHashMap<String, List<Programme>>() to g }
    fun programmes(item: Item): List<Programme> { val (known, g) = programmes; return known.getOrPut("${item.epgId}\n${item.name}") { g.forItem(item) } }
    fun programme(item: Item) = programmes(item).at(now)
    fun nextProgramme(item: Item) = programmes(item).after(now)

    // Searching

    /** Names made ready for searching, for the lists that were searched last. */
    private val names = object : LinkedHashMap<Any, Names<*>>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Any, Names<*>>) = size > 4 }
    private class Same(val list: Any) { override fun hashCode() = System.identityHashCode(list); override fun equals(other: Any?) = other is Same && other.list === list }
    private val naming = Mutex()

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> namesOf(list: List<T>, name: (T) -> String): Names<T> = naming.withLock {
        val job = currentCoroutineContext()[Job]
        (names[Same(list)] ?: Names(list, { job?.ensureActive() }, name).also { names[Same(list)] = it }) as Names<T>
    }

    /** Gets the lists ready, so that the first letters are quick too. */
    suspend fun prepareSearch() { val (l, f, s) = Triple(live, films, series); withContext(Dispatchers.Default) { namesOf(l) { it.name }; namesOf(f) { it.name }; namesOf(s) { it.name } } }

    /** Looks in one list, away from the thread that draws the screen. */
    suspend fun <T> find(list: List<T>, query: String, group: (T) -> String, name: (T) -> String): List<T> = withContext(Dispatchers.Default) {
        val job = coroutineContext[Job]
        namesOf(list, name).found(query, { job?.ensureActive() }, group)
    }

    class Results(val query: String, val live: List<Item>, val films: List<Item>, val series: List<Series>, val shows: List<Pair<Item, Programme>>, val done: Boolean)

    /** Looks everywhere. Programmes take longest, so [onPart] gets the rest before them. */
    suspend fun find(query: String, onPart: (Results) -> Unit) {
        val (l, f, s) = Triple(live, films, series)
        val time = now
        // The first time, going through all movies takes a slow TV a while. The channels need not wait for that.
        if (naming.withLock { Same(f) !in names }) {
            val channels = withContext(Dispatchers.Default) { val job = coroutineContext[Job]; namesOf(l) { it.name }.find(query, 40) { job?.ensureActive() } }
            if (channels.isNotEmpty()) onPart(Results(query, channels, emptyList(), emptyList(), emptyList(), false))
        }
        val first = withContext(Dispatchers.Default) {
            val job = coroutineContext[Job]
            val check = { job?.ensureActive() ?: Unit }
            Results(query, namesOf(l) { it.name }.find(query, 40, check), namesOf(f) { it.name }.find(query, 30, check), namesOf(s) { it.name }.find(query, 30, check), emptyList(), false)
        }
        onPart(first)
        val shows = withContext(Dispatchers.Default) {
            val job = coroutineContext[Job]
            val hit = finder(query)
            val out = ArrayList<Pair<Item, Programme>>()
            for (c in l) { job?.ensureActive(); programmes(c).firstOrNull { it.end > time && hit(it.title) }?.let { out += c to it }; if (out.size == 20) break }
            out
        }
        onPart(Results(query, first.live, first.films, first.series, shows, true))
    }

    // Playlists

    private suspend fun loadSource() {
        val s = user.source ?: run { library = Library(); guide = emptyMap(); return }
        val (l, g) = withContext(Dispatchers.IO) { store.library(s.id) to store.guide(s.id) }
        library = l ?: Library()
        guide = g ?: emptyMap()
        val old = System.currentTimeMillis() - library.updatedAt > 12 * Store.HOUR
        if (l == null || old || !library.isComplete) refresh(quiet = l != null)
        else if (withContext(Dispatchers.IO) { store.guideAge(s.id) } > 6 * Store.HOUR) loading = scope.launch { refreshGuide(s, slowly) } // the app opens meanwhile
    }

    fun refresh(quiet: Boolean = false) {
        val s = user.source ?: return
        loading?.cancel()
        loading = scope.launch {
            if (!quiet) busy = tr("Updating channels")
            val work = if (quiet) slowly else Dispatchers.IO
            try {
                val lib = withContext(work) { store.fetchLibrary(s) }
                // Films and series stay on screen while their new lists load.
                library = if (s.type == SourceType.XTREAM) lib.copy(movies = library.movies, series = library.series) else lib
                refreshVod(s, work)
                refreshGuide(s, work)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { if (!quiet) notice = explain(e) }
            finally { busy = "" }
        }
    }

    private suspend fun refreshVod(s: Source, work: CoroutineDispatcher = Dispatchers.IO) {
        if (s.type != SourceType.XTREAM) return
        busy = tr("Loading movies and series")
        try {
            val lib = library
            val full = withContext(work) { store.fetchVod(s, lib) }
            if (user.source?.id == s.id) library = full
        } finally { busy = "" }
    }

    private suspend fun refreshGuide(s: Source, work: CoroutineDispatcher = Dispatchers.IO) {
        busy = tr("Updating the TV guide")
        try {
            val g = withContext(work) { store.fetchGuide(s, library) }
            if (user.source?.id == s.id) guide = g
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { if (guide.isEmpty()) notice = tr("Channels are ready, but not the TV guide.") + " " + explain(e) }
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
        user.reminders.filter { it.source == id }.forEach { alarms.cancel(it) }
        user.plans.filter { it.source == id }.forEach { alarms.cancel(it, true) }
        recorder.busy.filter { it.source == id }.forEach { recorder.stop(it.id) }
        downloads.all.keys.filter { it.startsWith("$id/") }.forEach(downloads::remove)
        change { it.without(id) }
        scope.launch(Dispatchers.IO) { store.delete(id) }
        if (current) { reset(); loading = scope.launch { loadSource() } }
    }

    private fun reset() { group = ALL; openSeries = null; openFilm = null; openArchive = null; openDownloads = false; full = false; zapList = emptyList(); lastOpened = ""; filter = null; tab = Tab.HOME; devices = 0 }

    suspend fun episodes(s: Series): Pair<Details, List<Episode>> {
        if (s.remoteId.isBlank()) return Details(s.plot) to s.episodes
        val source = user.source ?: return Details() to emptyList()
        val key = "${source.id}/${s.id}"
        return seriesCache[key] ?: withContext(Dispatchers.IO) { store.series(source, s) }.also { if (it.second.isNotEmpty()) seriesCache[key] = it }
    }

    suspend fun archive(channel: Item): List<Past> {
        val source = user.source ?: return emptyList()
        return withContext(Dispatchers.IO) { store.archive(source, channel) }.also { l -> l.forEach { pastCache[it.item.id] = it } }
    }

    /** Null for playlists that are not an account. */
    suspend fun account() = user.source?.takeIf { it.type == SourceType.XTREAM }?.let { s -> withContext(Dispatchers.IO) { store.account(s) }.also { a -> if (user.source?.id == s.id) devices = a.maxConnections.toIntOrNull() ?: 0 } }

    fun sleepIn(minutes: Int) {
        sleep?.cancel()
        sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null
        sleep = if (minutes > 0) scope.launch { delay(minutes * 60_000L); sleepAt = null; playback.stop(); full = false } else null
    }

    fun toggleHidden(groups: List<String>, hide: Boolean) = change { u ->
        val keys = groups.map(u::key).toSet()
        u.copy(hiddenGroups = if (hide) u.hiddenGroups + keys else u.hiddenGroups - keys)
    }

    /** Null when the playlist has no way of telling, which is so for M3U. */
    suspend fun details(film: Item): Details? {
        if (film.id.startsWith("rec|")) return Details(recorder.all.firstOrNull { "rec|${it.id}" == film.id }?.about.orEmpty())
        if (film.id.startsWith("xc|")) return Details(pastCache[film.id]?.programme?.about.orEmpty())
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

    // Stays at the end: what is launched here can run at once, and needs everything above to be there.
    init {
        playback.onPosition = { item, at, length -> change { it.remember(item, at, length, System.currentTimeMillis()) } }
        playback.onEnd = { if (it.kind == Kind.EPISODE && canStep(1)) step(1) }
        playback.offline = { downloads.offline(user.key(it.id)) }
        playback.rewinds = { user.rewindLive }
        recorder.onProblem = { notice = it }
        playback.usesCopies = { user.backupChannels }
        playback.onCopy = { c, froze -> notice = if (froze) tr("The channel kept freezing. Now on %s.", c.name) else tr("The channel didn't play. Now on %s.", c.name) }
        playback.levels = { user.sameVolume }
        playback.languages = { user.audioLanguage to user.subtitleLanguage }
        playback.onLanguage = { type, l -> change { if (type == androidx.media3.common.C.TRACK_TYPE_TEXT) it.copy(subtitleLanguage = l) else it.copy(audioLanguage = l) } }
        scope.launch { snapshotFlow { playback.item?.id }.collectLatest { loadSubtitles() } }
        scope.launch { snapshotFlow { playback.item?.takeIf { it.kind == Kind.LIVE }?.id to live }.collectLatest { (id, _) -> if (id != null) findCopies(id) } }
        scope.launch {
            user = withContext(Dispatchers.IO) { store.user() }
            Words.use(user.language)
            loadSource()
            choosing = user.askWho && user.profiles.size > 1
            ready = true
            if (!choosing) startPlaying()
        }
        scope.launch { suggest() }
        scope.launch { while (true) { delay(20_000); now = System.currentTimeMillis() } }
    }
}

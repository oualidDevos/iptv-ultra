package ultra.core

import java.security.MessageDigest
import kotlinx.serialization.Serializable

@Serializable
data class Position(val item: Item, val at: Long, val length: Long, val seen: Long)

/** A programme to be reminded of. */
@Serializable
data class Reminder(val source: String, val item: Item, val programme: Programme) { val id get() = "$source/${item.id}/${programme.start}" }

/** What the person has set and done. Saved as one small file. */
@Serializable
data class UserState(
    val sources: List<Source> = emptyList(),
    val currentSource: String = "",
    /** Keys are "source id / item id", so playlists do not mix. */
    val favorites: Set<String> = emptySet(),
    val recent: List<String> = emptyList(),
    val positions: Map<String, Position> = emptyMap(),
    /** Films and episodes that were watched to the end, or marked so. */
    val finished: Set<String> = emptySet(),
    /** Films and series that were really watched, the newest first. Suggestions come from these. */
    val history: List<String> = emptyList(),
    val marks: Map<String, Mark> = emptyMap(),
    /** Counts the changes to what is shared between devices. */
    val rev: Long = 0,
    /** The people who use the app, when there are several. The fields above are those of [profile]. */
    val profiles: List<Profile> = emptyList(),
    val profile: String = "",
    /** Asks who is watching when the app opens. */
    val askWho: Boolean = true,
    val suggestions: Boolean = true,
    /** Keeps the last while of a channel, to pause and rewind it. */
    val rewindLive: Boolean = true,
    /** On a TV: switches the screen to the rate of the video. */
    val matchRate: Boolean = true,
    /** Brings channels to the same loudness. */
    val sameVolume: Boolean = true,
    /** Phones that may control this TV, and TVs that this phone controls, the one used last first. */
    val phones: List<Paired> = emptyList(),
    val tvs: List<Paired> = emptyList(),
    /** By which paired phones find this TV on the network. */
    val device: String = "",
    /** Changes to another copy of a channel that fails or keeps freezing. */
    val backupChannels: Boolean = true,
    val lockedGroups: Set<String> = emptySet(),
    val pinHash: String = "",
    val pinSalt: String = "",
    val keepPlayingInBackground: Boolean = true,
    val hiddenGroups: Set<String> = emptySet(),
    val sortLive: Sort = Sort.PROVIDER,
    val sortMovies: Sort = Sort.PROVIDER,
    val sortSeries: Sort = Sort.PROVIDER,
    /** 0 small, 1 normal, 2 large */
    val subtitleSize: Int = 1,
    val startWithLastChannel: Boolean = false,
    /** Looks for new versions of the app. */
    val updates: Boolean = true,
    /** The version that is not to be shown on the Home screen again. */
    val skippedUpdate: String = "",
    /** "fr", "ar" or "en", or empty to follow the device. */
    val language: String = "",
    val reminders: List<Reminder> = emptyList(),
    /** Programmes to be recorded. */
    val plans: List<Reminder> = emptyList(),
    /** The language chosen last, empty when none was, or [OFF]. */
    val subtitleLanguage: String = "",
    val audioLanguage: String = "",
    /** The person's own key for opensubtitles.com, and a login that is optional. */
    val subtitleKey: String = "",
    val subtitleUser: String = "",
    val subtitlePassword: String = "",
    /** The person's own key for themoviedb.org. */
    val tmdbKey: String = "",
    /** The language subtitles were searched in last. */
    val searchLanguage: String = "",
    val subtitleBox: Boolean = false,
    /** How much later an opened subtitle file is shown, in milliseconds. */
    val subtitleDelays: Map<String, Long> = emptyMap(),
) {
    val source get() = sources.firstOrNull { it.id == currentSource } ?: sources.firstOrNull()
    val hasPin get() = pinHash.isNotEmpty()

    fun key(id: String) = "${source?.id}/$id"
    fun isFavorite(id: String) = key(id) in favorites
    /** The favorites of this playlist, without its id in front. Quicker than [isFavorite] for going through a long list. */
    fun favoriteIds(): Set<String> { val p = "${source?.id}/"; return favorites.filter { it.startsWith(p) }.mapTo(HashSet()) { it.substring(p.length) } }
    fun toggleFavorite(id: String) = key(id).let { copy(favorites = if (it in favorites) favorites - it else favorites + it) }
    fun watched(id: String) = copy(recent = (listOf(key(id)) + (recent - key(id))).take(60))
    fun isLocked(group: String) = hasPin && key(group) in lockedGroups

    fun reminder(item: Item, p: Programme) = reminders.firstOrNull { it.id == Reminder(source?.id.orEmpty(), item, p).id }

    fun plan(item: Item, p: Programme) = plans.firstOrNull { it.id == Reminder(source?.id.orEmpty(), item, p).id }

    fun isHidden(group: String) = key(group) in hiddenGroups

    /** Remembers where a film stopped, and forgets it when it was barely started or nearly finished. */
    fun remember(item: Item, at: Long, length: Long, now: Long): UserState {
        val k = key(item.id)
        if (length <= 0) return this
        val barely = at < 15_000 && at < length / 10
        val history = if (barely || item.kind == Kind.LIVE || item.id.startsWith("xc|") || item.id.startsWith("rec|")) history else (listOf(key(item.seriesId.ifBlank { item.id })) + history).distinct().take(60)
        if (barely || at > length * 95 / 100) return copy(history = history, positions = positions - k, finished = if (at > length * 95 / 100 && item.kind != Kind.LIVE) (finished + k).capped() else finished)
        val all = positions + (k to Position(item, at, length, now))
        return copy(history = history, positions = if (all.size <= 200) all else all.entries.sortedByDescending { it.value.seen }.take(200).associate { it.key to it.value }, finished = finished - k)
    }

    /** What suggestions start from, the newest first: also what was watched before [history] was kept. */
    fun watchedTitles(): List<String> {
        val p = "${source?.id}/"
        return (history.filter { it.startsWith(p) }.map { it.removePrefix(p) } + continueWatching().map { it.item.seriesId.ifBlank { it.item.id } } + finished.filter { it.startsWith(p) }.map { it.removePrefix(p) }.reversed()).distinct()
    }

    fun isFinished(id: String) = key(id) in finished
    /** Marks by hand. Either way it no longer waits to be continued. */
    fun finish(ids: List<String>, on: Boolean): UserState {
        val keys = ids.map(::key).toSet()
        return copy(finished = if (on) (finished + keys).capped() else finished - keys, positions = positions - keys)
    }
    private fun Set<String>.capped() = if (size <= 5000) this else drop(size - 5000).toSet()

    /** The episode to go on with: the one played last, or the first unwatched one after it. */
    fun nextEpisode(all: List<Episode>): Episode? {
        val order = recent.withIndex().associate { it.value to it.index }
        val last = all.filter { key(it.item.id) in order }.minByOrNull { order.getValue(key(it.item.id)) }
            ?: all.filter { position(it.item.id) != null }.maxByOrNull { position(it.item.id)!!.seen }
            ?: all.lastOrNull { isFinished(it.item.id) } ?: return all.firstOrNull()
        if (!isFinished(last.item.id)) return last
        return all.drop(all.indexOf(last) + 1).firstOrNull { !isFinished(it.item.id) } ?: all.firstOrNull { !isFinished(it.item.id) } ?: all.first()
    }

    fun position(id: String) = positions[key(id)]
    fun continueWatching() = positions.filterKeys { it.startsWith("${source?.id}/") }.values.sortedByDescending { it.seen }
    fun filmsToContinue() = continueWatching().filter { it.item.kind != Kind.EPISODE }
    /** One episode per series: the one watched last. */
    fun episodesToContinue() = continueWatching().filter { it.item.kind == Kind.EPISODE }.distinctBy { it.item.seriesId.ifBlank { it.item.id } }

    fun withPin(pin: String, salt: String) = copy(pinHash = hash(pin, salt), pinSalt = salt)
    fun withoutPin() = copy(pinHash = "", pinSalt = "", lockedGroups = emptySet())
    fun checkPin(pin: String) = hasPin && hash(pin, pinSalt) == pinHash

    fun without(sourceId: String): UserState {
        val p = "$sourceId/"
        return forEveryone { it.without(sourceId) }.copy(
            sources = sources.filterNot { it.id == sourceId },
            currentSource = if (currentSource == sourceId) "" else currentSource,
            reminders = reminders.filterNot { it.source == sourceId },
            plans = plans.filterNot { it.source == sourceId },
            subtitleDelays = subtitleDelays.filterKeys { !it.startsWith(p) },
            lockedGroups = lockedGroups.filterNot { it.startsWith(p) }.toSet(),
            hiddenGroups = hiddenGroups.filterNot { it.startsWith(p) }.toSet(),
        )
    }

    companion object { const val OFF = "off" }

    private fun hash(pin: String, salt: String): String {
        var b = (salt + pin).toByteArray()
        val md = MessageDigest.getInstance("SHA-256")
        repeat(20_000) { b = md.digest(b) }
        return b.joinToString("") { "%02x".format(it) }
    }
}

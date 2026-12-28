package ultra.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everything the person set up, to keep or to move to another device. It holds the logins of the playlists. */
@Serializable
data class Backup(
    val state: UserState,
    /** The contents of playlists that were opened from a file, by source id, one character for each byte. */
    val files: Map<String, String> = emptyMap(),
) {
    fun write() = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        /** Null when it is something else. */
        fun read(text: String): Backup? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** What [UserState.plus] made: the new state, and the new id of each source that was added, by its old one. */
class Merged(val state: UserState, val added: Map<String, String>)

/**
 * Adds what a backup has and keeps what is here already. Settings such as the language are only taken when nothing was set up yet.
 * [newId] makes the id of a playlist whose own is taken.
 */
fun UserState.plus(b: Backup, newId: () -> String): Merged {
    val other = b.state
    val fresh = sources.isEmpty()
    val ids = HashMap<String, String>()
    val added = LinkedHashMap<String, String>()
    val all = ArrayList(sources)
    other.sources.forEach { s ->
        if (s.type == SourceType.M3U_FILE && s.id !in b.files && sources.none { it.id == s.id }) return@forEach
        val same = sources.firstOrNull { it.type == s.type && it.url == s.url && it.username == s.username && (s.type != SourceType.M3U_FILE || it.id == s.id) }
        val id = same?.id ?: if (all.none { it.id == s.id }) s.id else newId()
        ids[s.id] = id
        if (same == null) { all += s.copy(id = id); added[s.id] = id }
    }
    fun moved(key: String) = ids[key.substringBefore('/')]?.let { "$it/${key.substringAfter('/')}" }
    fun Collection<String>.moved() = mapNotNull(::moved)
    val positions = (positions.entries.map { it.key to it.value } + other.positions.mapNotNull { (k, v) -> moved(k)?.let { it to v } })
        .sortedBy { it.second.seen }.takeLast(200).toMap()
    // Locks mean nothing without their PIN, so they come along only where there is none.
    val pin = !hasPin && other.hasPin
    val base = if (!fresh) this else copy(
        keepPlayingInBackground = other.keepPlayingInBackground, sortLive = other.sortLive, sortMovies = other.sortMovies, sortSeries = other.sortSeries,
        suggestions = other.suggestions, rewindLive = other.rewindLive, matchRate = other.matchRate, sameVolume = other.sameVolume, subtitleSize = other.subtitleSize, subtitleBox = other.subtitleBox, startWithLastChannel = other.startWithLastChannel, updates = other.updates, language = other.language,
        subtitleLanguage = other.subtitleLanguage, audioLanguage = other.audioLanguage, searchLanguage = other.searchLanguage,
        currentSource = ids[other.currentSource].orEmpty(),
    )
    return Merged(base.copy(
        sources = all,
        favorites = favorites + other.favorites.moved(),
        recent = (recent + other.recent.moved()).distinct().take(60),
        positions = positions,
        history = (history + other.history.moved()).distinct().take(60),
        // Something finished on one device may have been started again on the other.
        finished = (finished + other.finished.moved()) - positions.keys,
        hiddenGroups = hiddenGroups + other.hiddenGroups.moved(),
        lockedGroups = if (pin) other.lockedGroups.moved().toSet() else lockedGroups,
        pinHash = if (pin) other.pinHash else pinHash, pinSalt = if (pin) other.pinSalt else pinSalt,
        tmdbKey = tmdbKey.ifBlank { other.tmdbKey },
        subtitleKey = subtitleKey.ifBlank { other.subtitleKey },
        subtitleUser = if (subtitleKey.isBlank()) other.subtitleUser else subtitleUser,
        subtitlePassword = if (subtitleKey.isBlank()) other.subtitlePassword else subtitlePassword,
    ), added)
}

private val home = Regex("(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}:\\d{1,5}/[a-z0-9]{5}")

/** Whether an address that came in a link is a device on a home network, since logins are sent there. */
fun isHomeAddress(to: String): Boolean {
    val (a, b) = home.matchEntire(to)?.destructured?.let { (a, b) -> a.toInt() to b.toInt() } ?: return false
    return a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31
}

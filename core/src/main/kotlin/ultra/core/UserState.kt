package ultra.core

import java.security.MessageDigest
import kotlinx.serialization.Serializable

@Serializable
data class Position(val item: Item, val at: Long, val length: Long, val seen: Long)

/** What the person has set and done. Saved as one small file. */
@Serializable
data class UserState(
    val sources: List<Source> = emptyList(),
    val currentSource: String = "",
    /** Keys are "source id / item id", so playlists do not mix. */
    val favorites: Set<String> = emptySet(),
    val recent: List<String> = emptyList(),
    val positions: Map<String, Position> = emptyMap(),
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
) {
    val source get() = sources.firstOrNull { it.id == currentSource } ?: sources.firstOrNull()
    val hasPin get() = pinHash.isNotEmpty()

    fun key(id: String) = "${source?.id}/$id"
    fun isFavorite(id: String) = key(id) in favorites
    fun toggleFavorite(id: String) = key(id).let { copy(favorites = if (it in favorites) favorites - it else favorites + it) }
    fun watched(id: String) = copy(recent = (listOf(key(id)) + (recent - key(id))).take(60))
    fun isLocked(group: String) = hasPin && key(group) in lockedGroups

    fun isHidden(group: String) = key(group) in hiddenGroups

    /** Remembers where a film stopped, and forgets it when it was barely started or nearly finished. */
    fun remember(item: Item, at: Long, length: Long, now: Long): UserState {
        val k = key(item.id)
        if (length <= 0) return this
        if (at < 15_000 && at < length / 10 || at > length * 95 / 100) return copy(positions = positions - k)
        val all = positions + (k to Position(item, at, length, now))
        return copy(positions = if (all.size <= 200) all else all.entries.sortedByDescending { it.value.seen }.take(200).associate { it.key to it.value })
    }

    fun position(id: String) = positions[key(id)]
    fun continueWatching() = positions.filterKeys { it.startsWith("${source?.id}/") }.values.sortedByDescending { it.seen }

    fun withPin(pin: String, salt: String) = copy(pinHash = hash(pin, salt), pinSalt = salt)
    fun withoutPin() = copy(pinHash = "", pinSalt = "", lockedGroups = emptySet())
    fun checkPin(pin: String) = hasPin && hash(pin, pinSalt) == pinHash

    fun without(sourceId: String): UserState {
        val p = "$sourceId/"
        return copy(
            sources = sources.filterNot { it.id == sourceId },
            currentSource = if (currentSource == sourceId) "" else currentSource,
            favorites = favorites.filterNot { it.startsWith(p) }.toSet(),
            recent = recent.filterNot { it.startsWith(p) },
            positions = positions.filterKeys { !it.startsWith(p) },
            lockedGroups = lockedGroups.filterNot { it.startsWith(p) }.toSet(),
            hiddenGroups = hiddenGroups.filterNot { it.startsWith(p) }.toSet(),
        )
    }

    private fun hash(pin: String, salt: String): String {
        var b = (salt + pin).toByteArray()
        val md = MessageDigest.getInstance("SHA-256")
        repeat(20_000) { b = md.digest(b) }
        return b.joinToString("") { "%02x".format(it) }
    }
}

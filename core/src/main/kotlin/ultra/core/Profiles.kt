package ultra.core

import kotlinx.serialization.Serializable

/** What belongs to one person: the fields with the same names in [UserState]. */
@Serializable
data class Personal(
    val favorites: Set<String> = emptySet(),
    val recent: List<String> = emptyList(),
    val positions: Map<String, Position> = emptyMap(),
    val finished: Set<String> = emptySet(),
    val history: List<String> = emptyList(),
    /** When each of these was set or taken away, by kind and key (Sync.kt). */
    val marks: Map<String, Mark> = emptyMap(),
) {
    fun without(sourceId: String): Personal {
        val p = "$sourceId/"
        return Personal(
            favorites.filterNot { it.startsWith(p) }.toSet(), recent.filterNot { it.startsWith(p) }, positions.filterKeys { !it.startsWith(p) },
            finished.filterNot { it.startsWith(p) }.toSet(), history.filterNot { it.startsWith(p) },
            marks.filterKeys { !it.startsWith(p, 2) },
        )
    }

    /** Adds what the same person did on another device. [moved] gives a key as it is called here, or null when its playlist isn't here. */
    fun plus(other: Personal, moved: (String) -> String?): Personal {
        fun Collection<String>.moved() = mapNotNull(moved)
        val positions = (positions.entries.map { it.key to it.value } + other.positions.mapNotNull { (k, v) -> moved(k)?.let { it to v } })
            .sortedBy { it.second.seen }.takeLast(200).toMap()
        return Personal(
            favorites + other.favorites.moved(), (recent + other.recent.moved()).distinct().take(60), positions,
            // Something finished on one device may have been started again on the other.
            (finished + other.finished.moved()) - positions.keys,
            (history + other.history.moved()).distinct().take(60), marks,
        )
    }
}

/** A person who uses the app. [color] is one of the colour bars. [data] is empty for the one who is using it now. */
@Serializable
data class Profile(val id: String, val name: String, val color: Int = 0, val data: Personal = Personal())

val UserState.personal get() = Personal(favorites, recent, positions, finished, history, marks)
fun UserState.with(p: Personal) = copy(favorites = p.favorites, recent = p.recent, positions = p.positions, finished = p.finished, history = p.history, marks = p.marks)

/** Who is using the app, or null while nobody made a profile. */
val UserState.person get() = profiles.firstOrNull { it.id == profile }

/** Puts away what belongs to the person of now, and takes out what belongs to another. */
fun UserState.switchTo(id: String): UserState {
    val next = profiles.firstOrNull { it.id == id } ?: return this
    if (id == profile) return this
    return with(next.data).copy(profile = id, profiles = profiles.map { if (it.id == profile) it.copy(data = personal) else if (it.id == id) it.copy(data = Personal()) else it })
}

/** Adds a person. When it is the first time, [first] is the profile for what is here already. */
fun UserState.add(p: Profile, first: Profile) = if (profiles.isEmpty()) copy(profiles = listOf(first, p), profile = first.id) else copy(profiles = profiles + p)

/** Forgets a person and what they did. The last one that stays needs no profile. */
fun UserState.removeProfile(id: String): UserState {
    val other = profiles.firstOrNull { it.id != id } ?: return this
    val s = if (id == profile) switchTo(other.id) else this
    val left = s.profiles.filter { it.id != id }
    return if (left.size > 1) s.copy(profiles = left) else s.copy(profiles = emptyList(), profile = "")
}

/** For what concerns everyone, such as a playlist that is removed. */
fun UserState.forEveryone(f: (Personal) -> Personal) = with(f(personal)).copy(profiles = profiles.map { it.copy(data = f(it.data)) })

/** Adds the people of [other] to those here. The same name means the same person. */
internal fun UserState.plusPeople(other: UserState, newId: () -> String, moved: (String) -> String?): UserState {
    // Without profiles on one side, whoever is using the app now is taken to be the same person.
    if (other.profiles.isEmpty()) return with(personal.plus(other.personal, moved))
    if (profiles.isEmpty()) return with(personal.plus(other.personal, moved)).copy(profile = other.profile, profiles = other.profiles.map { it.copy(data = Personal().plus(it.data, moved)) })
    return other.profiles.fold(this) { s, p ->
        val data = if (p.id == other.profile) other.personal else p.data
        val same = s.profiles.firstOrNull { it.name.equals(p.name, true) }
        when {
            same == null -> s.copy(profiles = s.profiles + p.copy(id = if (s.profiles.any { it.id == p.id }) newId() else p.id, data = Personal().plus(data, moved)))
            same.id == s.profile -> s.with(s.personal.plus(data, moved))
            else -> s.copy(profiles = s.profiles.map { if (it.id == same.id) it.copy(data = it.data.plus(data, moved)) else it })
        }
    }
}

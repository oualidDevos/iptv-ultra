package ultra.core

import java.security.MessageDigest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * When something of a person was last set or taken away. [time] decides between two devices, and [rev] says
 * what another device hasn't had yet: it counts up on this device, also for what came from elsewhere.
 */
@Serializable
data class Mark(@SerialName("t") val time: Long, @SerialName("r") val rev: Long, @SerialName("x") val off: Boolean = false)

/** The kinds of things that are kept the same on both devices. The marks are kept under the kind and the key. */
private const val FAVORITE = "f"
private const val FINISHED = "w"
private const val POSITION = "p"
private const val RECENT = "r"
private const val HISTORY = "h"

/** One thing that was set or taken away, on its way to another device. */
@Serializable
data class SyncEntry(@SerialName("k") val kind: String, @SerialName("i") val key: String, @SerialName("t") val time: Long, @SerialName("x") val off: Boolean = false, @SerialName("p") val position: Position? = null)

/** A playlist without its login: [mark] is the same on two devices that have the same one. */
@Serializable
data class SyncSource(val id: String, val mark: String)
@Serializable
data class SyncPerson(val id: String, val name: String)

/** What a device says about itself first. [allowed] is whether it wants to share with the one that asks. */
@Serializable
data class SyncHello(val allowed: Boolean = false, val refused: Boolean = false, val rev: Long = 0, val sources: List<SyncSource> = emptyList(), val people: List<SyncPerson> = emptyList())

@Serializable
data class SyncPack(/** Whose it is, by the id on the device that gets it. */ val person: String, val mine: String, val entries: List<SyncEntry>)

/** [had] is up to where the sender has the changes of the other, and [clock] is its time, since a TV's can be wrong. */
@Serializable
data class SyncTrade(val clock: Long, val rev: Long, val had: Long, val sources: List<SyncSource>, val packs: List<SyncPack>)

fun UserState.syncSources() = sources.map { s ->
    val what = if (s.type == SourceType.M3U_FILE) "file ${s.id}" else "${s.type} ${s.url.trim().trimEnd('/')} ${s.username} ${if (s.type == SourceType.XTREAM) "" else s.password}"
    SyncSource(s.id, MessageDigest.getInstance("SHA-256").digest(what.toByteArray()).take(12).joinToString("") { "%02x".format(it) })
}
fun UserState.syncPeople() = profiles.map { SyncPerson(it.id, it.name) }

/** Everybody here with what is theirs, by profile. Without profiles, there is one with an empty id. */
private fun UserState.everyone(): Map<String, Personal> =
    if (profiles.isEmpty()) mapOf("" to personal) else profiles.associate { it.id to if (it.id == profile) personal else it.data }
private fun UserState.withPerson(id: String, p: Personal) = if (id == (if (profiles.isEmpty()) "" else profile)) with(p) else copy(profiles = profiles.map { if (it.id == id) it.copy(data = p) else it })

private const val POSITIONS = 200
private const val LISTED = 60
private const val FINISHED_MOST = 5000
private const val MARKS = 6000
private const val DAY = 86_400_000L

/** Recordings are files of one device. */
private fun String.isOnlyHere() = startsWith("rec|", indexOf('/') + 1)

/** Notes what is different from [before], so that another device can be told. */
fun UserState.stamped(before: UserState, now: Long): UserState {
    val then = before.everyone()
    val ids = sources.mapTo(HashSet()) { it.id }
    val next = rev + 1
    var s = this
    for ((id, new) in everyone()) {
        // Whoever used the app so far becomes the first profile.
        val old = then[if (before.profiles.isEmpty() && id == profile) "" else id] ?: continue
        if (new.favorites === old.favorites && new.finished === old.finished && new.positions === old.positions && new.recent === old.recent && new.history === old.history) continue
        val marks = HashMap<String, Mark>()
        fun mark(kind: String, key: String, off: Boolean = false, at: Long = now) {
            // What goes with a playlist that is removed here stays on the other device.
            if (key.substringBefore('/') in ids && !key.isOnlyHere()) "$kind|$key".let { k -> marks[k] = Mark(maxOf(at, (new.marks[k]?.time ?: 0) + 1), next, off) }
        }
        fun set(kind: String, a: Set<String>, b: Set<String>, most: Int) {
            if (a === b) return
            b.forEach { if (it !in a) mark(kind, it) }
            // The oldest fall out of a full list, which doesn't mean that they were taken away.
            if (b.size < most) a.forEach { if (it !in b) mark(kind, it, true) }
        }
        set(FAVORITE, old.favorites, new.favorites, Int.MAX_VALUE)
        set(FINISHED, old.finished, new.finished, FINISHED_MOST)
        set(POSITION, old.positions.keys, new.positions.keys, POSITIONS)
        new.positions.forEach { (k, p) -> if (old.positions[k] != p) mark(POSITION, k, at = if (p.seen in 1..now) p.seen else now) }
        new.recent.firstOrNull()?.takeIf { it != old.recent.firstOrNull() }?.let { mark(RECENT, it) }
        new.history.firstOrNull()?.takeIf { it != old.history.firstOrNull() }?.let { mark(HISTORY, it) }
        if (marks.isNotEmpty()) s = s.withPerson(id, new.copy(marks = (new.marks + marks).let { if (it.size > MARKS) new.tidy(it, now) else it })).copy(rev = next)
    }
    return s
}

/** Forgets marks that hardly matter any more. */
private fun Personal.tidy(marks: Map<String, Mark>, now: Long): Map<String, Mark> {
    val (r, h) = recent.toHashSet() to history.toHashSet()
    return marks.filter { (k, m) ->
        val key = k.substring(2)
        when (k.substring(0, 1)) { RECENT -> key in r; HISTORY -> key in h; else -> if (m.off) now - m.time < 200 * DAY else k[0] != 'w' || key in finished }
    }
}

private fun Personal.has(kind: String, key: String) = when (kind) { FAVORITE -> key in favorites; FINISHED -> key in finished; POSITION -> key in positions; RECENT -> key in recent; else -> key in history }
private fun Personal.time(kind: String, key: String) = marks["$kind|$key"]?.time ?: if (kind == POSITION) positions[key]?.seen ?: 0 else 0

/** What [person] has that came after [since], for the playlists that [theirs] has too. Below 0 stands for everything. */
fun UserState.changes(person: String, since: Long, theirs: List<SyncSource>): List<SyncEntry> {
    val p = everyone()[person] ?: return emptyList()
    val known = theirs.mapTo(HashSet()) { it.mark }
    val shared = syncSources().filter { it.mark in known }.mapTo(HashSet()) { it.id }
    val out = ArrayList<SyncEntry>()
    fun add(kind: String, key: String) {
        if (key.substringBefore('/') !in shared || key.isOnlyHere()) return
        val m = p.marks["$kind|$key"]
        val there = p.has(kind, key)
        if ((m?.rev ?: 0) <= since || !there && m?.off != true) return
        out += SyncEntry(kind, key, p.time(kind, key), !there, if (kind == POSITION) p.positions[key] else null)
    }
    if (since < 0) {
        p.favorites.forEach { add(FAVORITE, it) }; p.finished.forEach { add(FINISHED, it) }; p.positions.keys.forEach { add(POSITION, it) }
        p.recent.forEach { add(RECENT, it) }; p.history.forEach { add(HISTORY, it) }
        p.marks.forEach { (k, m) -> if (m.off) add(k.substring(0, 1), k.substring(2)) }
    } else p.marks.forEach { (k, m) -> if (m.rev > since) add(k.substring(0, 1), k.substring(2)) }
    return out
}

/**
 * Takes over what another device changed later than this one did. Doing it twice, or in another order, makes no difference.
 * [ahead] is how much the clock of the other device is ahead.
 */
fun UserState.merge(person: String, entries: List<SyncEntry>, theirs: List<SyncSource>, ahead: Long = 0): UserState {
    val p = everyone()[person] ?: return this
    val mine = syncSources().associate { it.mark to it.id }
    val ids = theirs.mapNotNull { t -> mine[t.mark]?.let { t.id to it } }.toMap()
    // A little difference comes from the time a message takes.
    val shift = if (ahead in -3000..3000) 0 else ahead
    val next = rev + 1
    val favorites = LinkedHashSet(p.favorites); val finished = LinkedHashSet(p.finished); val positions = LinkedHashMap(p.positions)
    val marks = HashMap(p.marks)
    val recent = LinkedHashSet(p.recent); val history = LinkedHashSet(p.history)
    var changed = false
    var newer = false
    val touched = HashSet<String>()
    for (e in entries) {
        val key = ids[e.key.substringBefore('/')]?.let { "$it/${e.key.substringAfter('/')}" } ?: continue
        val place = "${e.kind}|$key"
        val time = if (e.time == 0L) 0 else (e.time - shift).coerceAtLeast(1)
        val was = marks[place]?.time ?: if (e.kind == POSITION) positions[key]?.seen ?: 0 else 0
        val there = when (e.kind) { FAVORITE -> key in favorites; FINISHED -> key in finished; POSITION -> key in positions; RECENT -> key in recent; HISTORY -> key in history; else -> continue }
        if (time < was || time == was && (e.off || there)) continue
        val position = e.position?.copy(seen = time)
        if (e.kind == POSITION && !e.off && position == null) continue
        val same = there != e.off && (e.kind != POSITION || e.off || positions[key]?.let { it.at == position?.at && it.length == position.length } == true)
        if (!same) when (e.kind) {
            FAVORITE -> if (e.off) favorites -= key else favorites += key
            FINISHED -> if (e.off) finished -= key else finished += key
            POSITION -> if (e.off) positions -= key else positions[key] = position!!
            RECENT -> recent += key
            HISTORY -> history += key
        }
        marks[place] = Mark(time, if (same) marks[place]?.rev ?: 0 else next, e.off)
        newer = true
        touched += key
        if (!same || e.kind == RECENT || e.kind == HISTORY) changed = true
    }
    if (!newer) return this
    // Finished on one device and started again on the other: what came later counts.
    for (k in touched) positions[k]?.takeIf { k in finished }?.let { if (it.seen >= (marks["$FINISHED|$k"]?.time ?: 0)) finished -= k else positions -= k }
    /** The latest first. Those from before there were marks keep their order, behind the others. */
    fun ordered(l: Set<String>, kind: String) = l.sortedByDescending { marks["$kind|$it"]?.time ?: 0 }.take(LISTED)
    val kept = if (positions.size <= POSITIONS) positions else positions.entries.sortedByDescending { it.value.seen }.take(POSITIONS).associate { it.key to it.value }
    return withPerson(person, p.copy(
        favorites = favorites, finished = if (finished.size <= FINISHED_MOST) finished else finished.drop(finished.size - FINISHED_MOST).toSet(),
        positions = kept, recent = ordered(recent, RECENT), history = ordered(history, HISTORY), marks = marks,
    )).copy(rev = if (changed) next else rev)
}

/** How this device and another one share. On a TV, only [on] is used. */
@Serializable
data class SyncLink(
    val on: Boolean = false, /** For the yes on the TV. */ val waiting: Boolean = false, /** Whether the person was asked at all. */ val asked: Boolean = false,
    /** The profiles here and there that were chosen to be the same person, when their names don't tell. */
    val picked: Map<String, String> = emptyMap(),
    /** Up to where the other has had the changes of this device, and this one those of the other. */
    val sent: Long = -1, val had: Long = -1,
    /** Which people and playlists that was about. When it becomes different, everything is compared again. */
    val about: String = "", val last: Long = 0,
)

/** Who is who, as pairs of a profile here and one there. Somebody without a match shares nothing. */
fun UserState.matches(link: SyncLink, people: List<SyncPerson>): List<Pair<String, String>> {
    val here = profiles.map { it.id }.ifEmpty { listOf("") }
    val there = people.map { it.id }.ifEmpty { listOf("") }
    if (profiles.isEmpty() && people.isEmpty()) return listOf("" to "")
    val picked = link.picked.filter { (a, b) -> a in here && b in there }.toList()
    if (profiles.isEmpty() || people.isEmpty()) return picked
    val left = profiles.filter { p -> picked.none { it.first == p.id } }
    val free = people.filterTo(ArrayList()) { p -> picked.none { it.second == p.id } }
    val byId = left.mapNotNull { p -> free.firstOrNull { it.id == p.id }?.let { free -= it; p.id to it.id } }
    val byName = left.filter { p -> byId.none { it.first == p.id } }.mapNotNull { p -> free.firstOrNull { it.name.trim().equals(p.name.trim(), true) }?.let { free -= it; p.id to it.id } }
    return picked + byId + byName
}

/** Whether the person has to say who is who before anything of the profile in use here is shared. */
fun UserState.mustChoose(link: SyncLink, people: List<SyncPerson>) = matches(link, people).none { it.first == if (profiles.isEmpty()) "" else profile }

/** What to send after [hello], and the link as it is then. Null when there is nothing to do. */
fun UserState.offer(link: SyncLink, hello: SyncHello, now: Long): Pair<SyncTrade, SyncLink>? {
    val who = matches(link, hello.people)
    val known = hello.sources.map { it.mark }.toSet()
    val shared = syncSources().filter { it.mark in known }
    if (who.isEmpty() || shared.isEmpty()) return null
    val about = who.sortedBy { it.first }.joinToString { "${it.first}=${it.second}" } + " " + shared.map { "${it.id}=${hello.sources.first { t -> t.mark == it.mark }.id}" }.sorted()
    // Also from the start when the other one lost its memory.
    val l = if (about == link.about && hello.rev >= link.had && rev >= link.sent) link else link.copy(about = about, sent = -1, had = -1)
    if (l.sent == rev && l.had == hello.rev) return null
    return SyncTrade(now, rev, l.had, syncSources(), who.map { (a, b) -> SyncPack(b, a, changes(a, l.sent, hello.sources)) }) to l
}

/** The side that is asked: takes what came, and gives what the other doesn't have yet. */
fun UserState.trade(t: SyncTrade, now: Long): Pair<UserState, SyncTrade> {
    val back = t.packs.map { SyncPack(it.mine, it.person, changes(it.person, t.had, t.sources)) }
    val next = t.packs.fold(this) { s, p -> s.merge(p.person, p.entries, t.sources, t.clock - now) }
    return next to SyncTrade(now, next.rev, t.rev, syncSources(), back)
}

/** The side that asked, once the answer is there. [sent] is what it had offered, with the link. */
fun UserState.finish(link: SyncLink, sent: SyncTrade, back: SyncTrade, now: Long): Pair<UserState, SyncLink> {
    val next = back.packs.fold(this) { s, p -> s.merge(p.person, p.entries, back.sources, back.clock - now) }
    // What just came needs no way back, unless something was changed here in the meantime.
    return next to link.copy(sent = if (rev == sent.rev) next.rev else sent.rev, had = back.rev, last = now)
}

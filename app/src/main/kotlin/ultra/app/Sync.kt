package ultra.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import ultra.core.*

private val json = Json { ignoreUnknownKeys = true }
private fun <T> read(s: KSerializer<T>, text: String): T? = try { json.decodeFromString(s, text) } catch (e: IllegalArgumentException) { null }

/** The TV's side: shares with a phone only after somebody said yes on the TV. */
class SyncDesk(private val m: Model) {
    /** The phone that wants to share and waits for an answer. */
    var asking by mutableStateOf<Paired?>(null); private set
    private val refused = HashSet<String>()

    /** What to answer to [a], or null when it is about something else. */
    fun answer(phone: Paired, a: RemoteAsk): String? = when (a.act) {
        "hello" -> onMain { hello(phone, a.text == "new") }.let { json.encodeToString(SyncHello.serializer(), it) }
        "trade" -> read(SyncTrade.serializer(), a.text)?.let { trade(phone, it) }?.let { json.encodeToString(SyncTrade.serializer(), it) }.orEmpty()
        "part" -> { onMain { if (asking?.id == phone.id) asking = null; share(phone.id, false) }; "" }
        else -> null
    }

    private fun hello(phone: Paired, new: Boolean): SyncHello {
        val u = m.user
        if (allowed(phone)) return SyncHello(allowed = true, rev = u.rev, sources = u.syncSources(), people = u.syncPeople())
        if (!new || refused.remove(phone.id)) return SyncHello(refused = true)
        if (asking == null) asking = phone
        return SyncHello()
    }

    private fun allowed(phone: Paired) = m.user.phones.any { it.id == phone.id && it.sync.on }

    /** Worked out here, off the main thread, and only taken when nothing was changed on the TV in the meantime. */
    private fun trade(phone: Paired, t: SyncTrade): SyncTrade? {
        repeat(20) {
            val (u, may) = onMain { m.user to allowed(phone) }
            if (!may) return null
            val (next, back) = u.trade(t, System.currentTimeMillis())
            if (onMain { m.take(u, next) }) return back
        }
        return null
    }

    fun reply(yes: Boolean) { val p = asking ?: return; asking = null; if (yes) share(p.id, true) else refused += p.id }
    fun share(id: String, on: Boolean) = m.change { u -> u.copy(phones = u.phones.map { if (it.id == id) it.copy(sync = it.sync.copy(on = on)) else it }) }

    private fun <T> onMain(what: () -> T): T = runBlocking(Dispatchers.Main) { what() }
}

/** The phone's side. It asks, since the TV only listens while the app is on its screen. */
class PhoneSync(private val app: UltraApp) {
    enum class State { WAITING, REFUSED, AWAY, UNPAIRED, OLD, NOTHING, DONE }

    /** How it went last, by TV, and who can be chosen there. */
    val state = mutableStateMapOf<String, State>()
    val people = mutableStateMapOf<String, List<SyncPerson>>()
    private var job: Job? = null

    /** Goes on while the app is on screen. */
    fun show(on: Boolean, scope: CoroutineScope) {
        job?.cancel(); job = null
        if (on) job = scope.launch {
            val m = app.model
            while (!m.ready) delay(50)
            plan(m.user)
            while (true) {
                val tvs = m.user.tvs.filter { it.sync.on }
                tvs.forEach { round(it, Live(m)) }
                delay(if (tvs.any { state[it.id] == State.WAITING }) 1500 else if (tvs.any { state[it.id] == State.AWAY }) 10_000 else 5000)
            }
        } else if (app.started && app.model.user.tvs.any { it.sync.on }) scope.launch { app.model.let { m -> m.user.tvs.filter { it.sync.on }.forEach { round(it, Live(m)) } } }
    }

    fun turn(tv: Paired, on: Boolean) {
        val m = app.model
        m.change { u -> u.link(tv.id) { SyncLink(on = on, waiting = on, asked = true, picked = it.picked) } }
        state.remove(tv.id)
        if (!on) app.scope.launch { runCatching { app.line.ask(tv, "part") } }
        plan(m.user)
        if (on) app.scope.launch { m.user.tvs.firstOrNull { it.id == tv.id }?.let { round(it, Live(m)) } }
    }

    /** Says that the person of now on this phone is [theirs] on the TV. */
    fun pick(tv: Paired, theirs: String) = app.model.change { u ->
        val mine = if (u.profiles.isEmpty()) "" else u.profile
        u.link(tv.id) { l -> l.copy(picked = l.picked.filterValues { it != theirs } + (mine to theirs)) }
    }

    /** Where what this phone knows is kept: in the app, or in its file while the app isn't running. */
    internal interface Kept { val user: UserState; fun take(from: UserState, next: UserState): Boolean }
    private class Live(val m: Model) : Kept { override val user get() = m.user; override fun take(from: UserState, next: UserState) = m.take(from, next) }
    private inner class Filed(override var user: UserState) : Kept {
        override fun take(from: UserState, next: UserState): Boolean {
            // The app was opened in the meantime, and does it itself.
            if (app.started) return false
            if (next != user) { user = next; runCatching { app.store.save(next) } }
            return true
        }
    }

    /** Once, while nobody uses the app. */
    suspend fun quietly() {
        val kept = if (app.started) { while (!app.model.ready) delay(50); Live(app.model) } else Filed(withContext(Dispatchers.IO) { app.store.user() })
        kept.user.tvs.filter { it.sync.on && !it.sync.waiting }.forEach { round(it, kept) }
    }

    internal suspend fun round(tv: Paired, kept: Kept) {
        state[tv.id] = try { exchange(tv, kept) } catch (e: IOException) {
            val at = app.line.find(tv.tvId)
            if (at != null && at != tv.address) kept.user.let { u -> kept.take(u, u.copy(tvs = u.tvs.map { if (it.id == tv.id) it.copy(address = at) else it })) }
            State.AWAY
        } ?: return
    }

    /** Null when the phone changed meanwhile; the next round does it. */
    private suspend fun exchange(tv: Paired, kept: Kept): State? {
        val said = app.line.ask(tv, "hello", if (tv.sync.waiting) "new" else "") ?: return State.UNPAIRED
        val hello = read(SyncHello.serializer(), said.data.ifEmpty { return State.OLD }) ?: return State.OLD
        fun link(f: (SyncLink) -> SyncLink) = kept.user.let { u -> kept.take(u, u.link(tv.id, f)) }
        if (!hello.allowed) {
            if (!hello.refused) return State.WAITING
            link { it.copy(on = false, waiting = false) }
            return State.REFUSED
        }
        if (tv.sync.waiting) link { it.copy(waiting = false) }
        people[tv.id] = hello.people
        val u = kept.user
        val l = u.tvs.firstOrNull { it.id == tv.id }?.sync?.takeIf { it.on } ?: return null
        val (known, mine) = hello.sources.map { it.mark } to u.syncSources().map { it.mark }
        if (mine.none { it in known }) return State.NOTHING
        val (trade, begun) = withContext(Dispatchers.Default) { u.offer(l, hello, System.currentTimeMillis()) } ?: return State.DONE
        val back = app.line.ask(tv, "trade", json.encodeToString(SyncTrade.serializer(), trade), true)?.data?.let { read(SyncTrade.serializer(), it) } ?: return null
        repeat(5) {
            val now = kept.user
            if (now.tvs.none { it.id == tv.id && it.sync.on }) return null
            val (next, link) = withContext(Dispatchers.Default) { now.finish(begun, trade, back, System.currentTimeMillis()) }
            if (kept.take(now, next.link(tv.id) { link.copy(on = it.on, waiting = it.waiting, asked = it.asked, picked = it.picked) })) return State.DONE
        }
        return null
    }

    /** Lets Android look now and then while the app is closed, as long as something is shared. */
    private fun plan(u: UserState) {
        val jobs = app.getSystemService(JobScheduler::class.java) ?: return
        if (u.tvs.none { it.sync.on }) return jobs.cancel(JOB)
        if (jobs.getPendingJob(JOB) != null) return
        val info = JobInfo.Builder(JOB, ComponentName(app, SyncService::class.java)).setPeriodic(15 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true).build()
        runCatching { jobs.schedule(info) }
    }

    private companion object { const val JOB = 19 }
}

private fun UserState.link(tv: String, f: (SyncLink) -> SyncLink) = copy(tvs = tvs.map { if (it.id == tv) it.copy(sync = f(it.sync)) else it })

/** Started by Android about every quarter of an hour. */
class SyncService : JobService() {
    private var job: Job? = null
    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as UltraApp
        job = app.scope.launch { try { app.sync.quietly() } finally { jobFinished(p, false) } }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { job?.cancel(); return false }
}

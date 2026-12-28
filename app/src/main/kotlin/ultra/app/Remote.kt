package ultra.app

import android.app.Instrumentation
import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import ultra.core.*

/** The text field that has the focus, so that a phone can type in it. */
object Typing {
    class Target(val label: String, val secret: Boolean, val text: () -> String, val set: (String) -> Unit) { val id = ++count }
    private var count = 0
    var target by mutableStateOf<Target?>(null)
}

private const val SERVICE = "_iptvultra._tcp"
private const val PORT = 8898

/** Lets paired phones control the app on this TV, as long as it is on screen. */
class RemoteHost(private val context: Context, private val m: Model, private val scope: CoroutineScope) {
    private val code = List(5) { "abcdefghjkmnpqrstuvwxyz23456789".random() }.joinToString("")
    private val audio = context.getSystemService(AudioManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val keys by lazy { Instrumentation() }
    private val desk = RemoteDesk({ m.user.phones }, ::paired, ::act)
    private var server: LocalServer? = null
    private var told: NsdManager.RegistrationListener? = null
    private var visible = false
    val sync = SyncDesk(m)
    private var closing: Job? = null

    fun show(on: Boolean) { 
        closing?.cancel(); closing = null
        if (!on) { desk.offer = null; desk.typed = null }
        // A phone that shares gets a moment to fetch where the film was left.
        if (!on && server != null && m.user.phones.any { it.sync.on }) closing = scope.launch { delay(12_000); visible = false; update() }
        else { visible = on; update() }
    }

    /** The address for the code on screen, by which one phone can be paired. What follows the # is never sent over the network. */
    fun offer(): String? {
        val key = Seal.newKey()
        desk.offer = key; update()
        val port = server?.port ?: return null
        return lanAddress()?.let { "http://$it:$port/$code#$key" }
    }
    fun endOffer() { desk.offer = null; desk.typed = null; update() }

    /** A code to type on the phone instead, once [offer] was called. It holds no port, so there is none when another app has ours. */
    suspend fun typedOffer(): String? {
        if (server?.port != PORT) return null
        val c = lanAddress()?.let(ShortCode::of) ?: return null
        val key = withContext(Dispatchers.Default) { c.key() }
        if (desk.offer == null) return null
        desk.typed = key
        return c.shown
    }

    /** Runs the server only while somebody could use it. */
    fun update() {
        val wanted = visible && (desk.offer != null || m.user.phones.isNotEmpty())
        if (wanted && server == null) {
            server = runCatching { LocalServer(PORT, 6 * 1024 * 1024, ::answer) }.getOrNull() ?: return
            if (m.user.device.isEmpty()) m.change { it.copy(device = UUID.randomUUID().toString().take(8)) }
            val info = NsdServiceInfo().apply { serviceName = m.user.device; serviceType = SERVICE; port = server!!.port }
            val l = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
            }
            if (runCatching { nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.isSuccess) told = l
        } else if (!wanted && server != null) {
            server?.stop(); server = null
            told?.let { l -> runCatching { nsd?.unregisterService(l) } }; told = null
        }
    }

    private fun answer(r: Request, reply: Reply) {
        if (r.method == "GET" && r.path == "/$code") return reply.send(200, page(r.query == "old").toByteArray(), mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store"))
        val id = if (r.path == "/$code/pair" || r.path == "/pair") "" else r.path.takeIf { it.startsWith("/r/") }?.substring(3)
        val back = if (id == null || r.method != "POST") null else desk.answer(id, r.body)
        if (back == null) reply.send(404, ByteArray(0), emptyMap()) else reply.send(200, back.toByteArray(), mapOf("Content-Type" to "text/plain"))
    }

    /** Opens the app on the phone. The key is in the address, where only the phone sees it. */
    private fun page(old: Boolean) = phoneHtml("""<h1>${esc(tr("Phone as remote"))}</h1>${if (old) needsApp("0.18") else ""}<p id="text">${esc(tr("Control the TV and type on it with Iptv Ultra on this phone."))}</p>
<a class="copy" id="go" href="#">${esc(tr("Use this phone"))}</a>
<script>var k=location.hash.slice(1),a=document.getElementById('go');
if(/^[A-Za-z0-9_-]{22}$/.test(k))a.href='intent://remote?to='+location.host+location.pathname+'&key='+k+'#Intent;scheme=iptvultra;package=io.github.oualiddevos.iptvultra;S.browser_fallback_url='+encodeURIComponent(location.origin+location.pathname+'?old#'+k)+';end';
else{a.style.display='none';document.getElementById('text').textContent=${"\""}${esc(tr("Scan the code on the TV again with your phone's camera."))}${"\""}}</script>""")

    private fun <T> onMain(what: () -> T): T = runBlocking(Dispatchers.Main) { what() }

    private fun paired(p: Paired): RemoteView = onMain {
        m.change { it.copy(phones = it.phones + p) }
        RemoteView(id = m.user.device, name = deviceName(context))
    }

    private fun act(phone: Paired, a: RemoteAsk): RemoteView {
        sync.answer(phone, a)?.let { return RemoteView(data = it) }
        val key = when (a.act) { "key" -> buttons[a.text]; "done" -> KeyEvent.KEYCODE_DPAD_DOWN; else -> null }
        if (key != null) press(key)
        return onMain {
            when (a.act) {
                "type" -> type(a.text)
                "home" -> { if (m.full) m.closePlayer(); m.go(Tab.HOME) }
                "play" -> if (m.playback.item != null) m.playback.toggle()
                "channel" -> step(if (a.text == "up") 1 else -1)
                "volume" -> runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, when (a.text) { "up" -> AudioManager.ADJUST_RAISE; "down" -> AudioManager.ADJUST_LOWER; else -> AudioManager.ADJUST_TOGGLE_MUTE }, AudioManager.FLAG_SHOW_UI) }
            }
            view()
        }
    }

    /** As the TV's own remote would. Android only lets an app press keys in its own windows. */
    private fun press(code: Int) { synchronized(keys) { try { keys.sendKeyDownUpSync(code) } catch (e: SecurityException) { /* something else is on screen */ } } }

    private fun step(by: Int) { val i = m.playback.item ?: return; if (i.kind == Kind.LIVE) m.zap(by) else m.step(by) }

    private fun type(text: String) {
        val t = Typing.target
        if (t != null) t.set(text)
        else if (m.user.sources.isNotEmpty() && !m.addingSource && !m.choosing) {
            if (m.full) m.closePlayer()
            if (m.tab != Tab.SEARCH || m.openFilm != null || m.openSeries != null) m.go(Tab.SEARCH)
            m.phoneSearch = text
        }
    }

    private fun view(): RemoteView {
        val i = m.playback.item
        val t = Typing.target
        return RemoteView(
            title = i?.name ?: tr(m.tab.label), under = i?.let { if (it.kind == Kind.LIVE) m.programme(it)?.title else m.seriesOf(it)?.name }.orEmpty(),
            playing = m.playback.status == Status.PLAYING || m.playback.status == Status.LOADING, plays = i != null, live = i?.kind == Kind.LIVE,
            volume = audio?.isVolumeFixed == false, field = t?.let { RemoteField(it.id, it.label, if (it.secret) "" else it.text(), it.secret) },
        )
    }

    private companion object {
        val buttons = mapOf(
            "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT, "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK,
        )
    }
}

fun deviceName(context: Context): String = runCatching { Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()?.ifBlank { null } ?: Build.MODEL ?: "Android"

/** The phone's way to its TVs, for one ask after the other. */
class TvLine(private val context: Context) {
    private val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).proxy(java.net.Proxy.NO_PROXY).build()
    /** For much at once, which takes a slow TV a while. */
    private val patient = http.newBuilder().readTimeout(40, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    private var long = false
    private val line = RemoteLine { to, body ->
        (if (long) patient else http).newCall(okhttp3.Request.Builder().url("http://$to").post(body.toRequestBody("text/plain".toMediaType())).build()).execute().use { r -> if (r.isSuccessful) r.body.string() else "" }
    }

    suspend fun pair(to: String, key: String) = lock.withLock { withContext(Dispatchers.IO) { line.pair(to, key, deviceName(context)) } }
    /** Null when what answers isn't the TV. */
    suspend fun ask(tv: Paired, act: String, text: String = "", much: Boolean = false) = lock.withLock { long = much; try { withContext(Dispatchers.IO) { line.ask(tv, act, text) } } finally { long = false } }

    /** Where the TV is now, when it can be found within a few seconds. */
    @Suppress("DEPRECATION") // The newer way needs Android 14
    suspend fun find(id: String): String? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        if (id.isEmpty()) return null
        val found = CompletableDeferred<String>()
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                if (!i.serviceName.startsWith(id)) return
                runCatching { nsd.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(i: NsdServiceInfo) { (i.host as? java.net.Inet4Address)?.hostAddress?.let { found.complete("$it:${i.port}") } }
                }) }
            }
        }
        if (runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }.isFailure) return null
        return try { withTimeoutOrNull(4000) { found.await() } } finally { runCatching { nsd.stopServiceDiscovery(l) } }
    }
}

/** The phone's side: sends what is pressed and typed to the TV, one after the other. */
class RemoteControl(private val m: Model, private val line: TvLine) {
    /** Presses that wait. Past a few they are dropped, so that the TV doesn't go on moving after the finger is lifted. */
    private val waiting = Channel<Pair<String, String>>(5)
    private var typed: String? = null

    /** What the TV said last, or null while it can't be reached. */
    var view by mutableStateOf<RemoteView?>(null); private set
    var problem by mutableStateOf(""); private set

    fun send(act: String, text: String = "") { waiting.trySend(act to text) }
    /** Only the newest text matters. */
    fun type(text: String) { typed = text }

    /** Returns what went wrong, or null. */
    suspend fun pair(to: String, key: String): String? {
        val tv = try { line.pair(to, key) } catch (e: IOException) { return tr("The TV can't be reached. Are both on the same Wi-Fi?") }
        if (tv == null) return tr("The TV shows another code now. Scan it again.")
        view = null
        m.change { u -> u.copy(tvs = listOf(tv) + u.tvs.filter { it.tvId != tv.tvId }) }
        return null
    }

    /** Pairs with the TV that shows [typed]. Its address starts like the one of this phone. */
    suspend fun pair(typed: String): String? {
        val c = ShortCode.read(typed) ?: return tr("The code has 12 letters and numbers.")
        val here = lanAddress() ?: return tr("Connect this phone to your Wi-Fi first.")
        return pair("${here.substringBeforeLast('.')}.${c.last}:$PORT", withContext(Dispatchers.Default) { c.key() })
    }

    /** Runs while the remote is on screen. */
    suspend fun run(tv: Paired) {
        var now = tv
        var refused = 0
        view = null; problem = ""; typed = null
        while (waiting.tryReceive().isSuccess) Unit
        var asked = 0L
        while (true) {
            val next = typed?.let { typed = null; "type" to it } ?: waiting.tryReceive().getOrNull() ?: if (System.currentTimeMillis() - asked > 1000) "look" to "" else null
            if (next == null) { delay(30); continue }
            try {
                val v = line.ask(now, next.first, next.second)
                asked = System.currentTimeMillis()
                if (v != null) { view = v; problem = ""; refused = 0; continue }
                // Another device may have got its address.
                if (++refused > 2) problem = tr("This phone is no longer paired with the TV. Scan the code on the TV again.")
            } catch (e: IOException) { if (problem.isEmpty()) problem = tr("Looking for the TV. Iptv Ultra has to be open on it, on the same Wi-Fi.") }
            view = null
            while (waiting.tryReceive().isSuccess) Unit
            val found = line.find(now.tvId)
            if (found != null && found != now.address) { now = now.copy(address = found); m.change { u -> u.copy(tvs = u.tvs.map { if (it.id == now.id) now else it }) } } else delay(800)
        }
    }
}

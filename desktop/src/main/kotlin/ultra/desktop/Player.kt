package ultra.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Pointer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import ultra.core.Item
import ultra.core.Kind
import ultra.core.UserState

enum class Phase { IDLE, LOADING, PLAYING, PAUSED, ENDED, FAILED }

/** Where a stream can be found, the best place first. */
fun addresses(item: Item): List<String> {
    val all = listOf(item.url, item.fallbackUrl).filter { it.isNotBlank() }
    // libVLC starts a plain stream sooner than one in pieces, so for a channel of an Xtream account that one goes first.
    return if (item.kind == Kind.LIVE && item.id.startsWith("xl|")) all.sortedBy { !it.substringBefore('?').endsWith(".ts") } else all
}

/**
 * Plays one thing at a time with libVLC. All its calls are made on one thread, since some take long.
 * The state is asked for a few times a second, which is simpler and safer than libVLC's own events.
 */
class Player {
    val frames = Frames()

    var item by mutableStateOf<Item?>(null); private set
    var phase by mutableStateOf(Phase.IDLE); private set
    var time by mutableLongStateOf(0L); private set
    var length by mutableLongStateOf(0L); private set
    var seekable by mutableStateOf(false); private set
    var sounds by mutableStateOf(emptyList<Track>()); private set
    var subtitles by mutableStateOf(emptyList<Track>()); private set
    var sound by mutableIntStateOf(-1); private set
    var subtitle by mutableIntStateOf(-1); private set
    var speed by mutableFloatStateOf(1f); private set
    var subtitleDelay by mutableLongStateOf(0L); private set
    var volume by mutableIntStateOf(100); private set
    var muted by mutableStateOf(false); private set
    /** Why the engine itself doesn't work. */
    var broken by mutableStateOf(""); private set

    /** The languages to choose, as saved: empty, a code, or [UserState.OFF]. */
    @Volatile var soundLanguage = ""
    @Volatile var subtitleLanguage = ""

    private val thread = Executors.newSingleThreadScheduledExecutor { Thread(it, "vlc").apply { isDaemon = true } }
    private val wanted = AtomicInteger()

    // Only for the thread above.
    private val vlc get() = Vlc.lib
    private var player: Pointer? = null
    private var media: Pointer? = null
    private var places = emptyList<String>()
    private var place = 0
    private var attempt = 0
    private var since = 0L
    private var goodSince = 0L
    private var lastFrames = 0L
    private var lastTime = 0L
    private var movedAt = 0L
    private var chosen = false
    private var ticks = 0
    private var retryAt = 0L
    private var resumeAt = 0L
    private var slave: File? = null

    init {
        run { Vlc.instance }
        thread.scheduleWithFixedDelay({ guarded { tick() } }, 250, 250, TimeUnit.MILLISECONDS)
    }

    private fun run(what: () -> Unit) { try { thread.execute { guarded(what) } } catch (_: RejectedExecutionException) { } }

    private fun guarded(what: () -> Unit) {
        try { what() } catch (e: Throwable) {
            e.printStackTrace()
            if (e is LinkageError || player == null) { broken = e.message ?: e.toString(); if (item != null) phase = Phase.FAILED }
        }
    }

    /** [subtitleFile] is a file of the person that goes with a film. */
    fun play(what: Item, at: Long = 0, subtitleFile: File? = null) {
        val n = wanted.incrementAndGet()
        item = what; phase = Phase.LOADING; time = at; length = 0; seekable = false
        sounds = emptyList(); subtitles = emptyList(); sound = -1; subtitle = -1; speed = 1f; subtitleDelay = 0
        run {
            // Someone stepping quickly through channels only wants the last one.
            if (wanted.get() != n) return@run
            places = addresses(what); place = 0; attempt = 0; retryAt = 0; slave = subtitleFile
            open(at)
        }
    }

    fun stop() {
        wanted.incrementAndGet()
        item = null; phase = Phase.IDLE
        run { close(); frames.clear() }
    }

    /** Tries again what failed, or goes back to the live moment of a channel. */
    fun again() { item?.let { play(it, if (it.kind == Kind.LIVE) 0 else time, slave) } }

    fun pause(on: Boolean) {
        val i = item ?: return
        if (phase == Phase.FAILED || phase == Phase.ENDED) { if (!on) play(i, 0, slave); return }
        // A server doesn't wait for a paused channel, so it is opened again.
        if (i.kind == Kind.LIVE) {
            if (on) { wanted.incrementAndGet(); phase = Phase.PAUSED; run(::close) } else play(i)
            return
        }
        if (phase != Phase.PLAYING && phase != Phase.PAUSED) return
        phase = if (on) Phase.PAUSED else Phase.PLAYING
        run { player?.let { vlc.libvlc_media_player_set_pause(it, if (on) 1 else 0) } }
    }

    fun toggle() = pause(phase == Phase.PLAYING || phase == Phase.LOADING)

    fun seek(to: Long) {
        if (!seekable || length <= 0) return
        val t = to.coerceIn(0, length - 1000)
        time = t
        run { player?.let { vlc.libvlc_media_player_set_time(it, t); movedAt = now(); lastTime = t } }
    }

    fun choose(volume: Int = this.volume, muted: Boolean = false) {
        this.volume = volume.coerceIn(0, 100); this.muted = muted
        run { player?.let(::applyVolume) }
    }

    fun chooseSound(t: Track) { sound = t.id; run { player?.let { vlc.libvlc_audio_set_track(it, t.id) } } }
    fun chooseSubtitle(t: Track?) { subtitle = t?.id ?: -1; run { player?.let { vlc.libvlc_video_set_spu(it, t?.id ?: -1) } } }
    fun chooseSpeed(s: Float) { speed = s; run { player?.let { vlc.libvlc_media_player_set_rate(it, s) } } }
    fun delaySubtitles(ms: Long) { subtitleDelay = ms; run { player?.let { vlc.libvlc_video_set_spu_delay(it, ms * 1000) } } }

    fun addSubtitles(f: File) = run { slave = f; player?.let { vlc.libvlc_media_player_add_slave(it, 0, f.toURI().toASCIIString().replace("file:/", "file:///").replace("file:////", "file:///"), true) } }

    /** Waits a little for libVLC to let go of the stream, so that the provider sees the device leave. */
    fun quit() {
        wanted.incrementAndGet()
        run { close() }
        thread.shutdown()
        thread.awaitTermination(3, TimeUnit.SECONDS)
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun close() {
        player?.let { vlc.libvlc_media_player_stop(it); vlc.libvlc_media_player_release(it) }
        media?.let { vlc.libvlc_media_release(it) }
        player = null; media = null; retryAt = 0
    }

    private fun open(at: Long) {
        close()
        val what = item ?: return
        frames.clear()
        val address = places.getOrNull(place) ?: return fail()
        val m = vlc.libvlc_media_new_location(Vlc.instance, address) ?: return fail()
        media = m
        val live = what.kind == Kind.LIVE
        fun option(s: String) = vlc.libvlc_media_add_option(m, s)
        option(":http-user-agent=${what.headers["User-Agent"] ?: USER_AGENT}")
        what.headers["Referer"]?.let { option(":http-referrer=$it") }
        option(":network-caching=${if (live) 1500 else 3000}")
        if (at > 0) option(":start-time=${at / 1000.0}")
        slave?.let { option(":sub-file=${it.path}") }
        val p = vlc.libvlc_media_player_new(Vlc.instance) ?: return fail()
        player = p
        vlc.libvlc_video_set_callbacks(p, frames.lock, frames.unlock, frames.display, null)
        vlc.libvlc_video_set_format_callbacks(p, frames.setup, frames.cleanup)
        vlc.libvlc_media_player_set_media(p, m)
        phase = Phase.LOADING
        chosen = false; ticks = 0; since = now(); movedAt = since; goodSince = 0; lastFrames = frames.total; lastTime = -1; resumeAt = at
        vlc.libvlc_media_player_play(p)
    }

    private fun applyVolume(p: Pointer) { vlc.libvlc_audio_set_volume(p, if (muted) 0 else volume) }

    private fun tick() {
        if (retryAt != 0L && now() >= retryAt) { retryAt = 0; open(resumeAt); return }
        val p = player ?: return
        val what = item ?: return
        val live = what.kind == Kind.LIVE
        val n = now()
        when (vlc.libvlc_media_player_get_state(p)) {
            ENDED -> return ended(live)
            ERROR -> return broke(live)
            PLAYING, PAUSED -> Unit
            else -> { if (n - since > 20_000) broke(live); return }
        }
        val t = vlc.libvlc_media_player_get_time(p)
        if (frames.total != lastFrames || t != lastTime) { movedAt = n; lastFrames = frames.total; if (t != lastTime && lastTime >= 0 && goodSince == 0L) goodSince = n; lastTime = t }
        // Something is really on once there is a picture, or sound that runs for what has no picture.
        val on = frames.size != null && frames.total > 0 && frames.count > 0 || goodSince != 0L && n - goodSince > 1500
        if (phase == Phase.LOADING && on) phase = Phase.PLAYING
        if (phase == Phase.PLAYING && n - movedAt > 12_000 || phase == Phase.LOADING && n - since > 25_000) return broke(live)
        // A minute without trouble earns new chances.
        if (goodSince != 0L && n - goodSince > 60_000) attempt = 0
        if (phase == Phase.PLAYING && !live) {
            if (t >= 0 && n - movedAt < 1000) time = t
            length = vlc.libvlc_media_player_get_length(p).coerceAtLeast(0)
            seekable = vlc.libvlc_media_player_is_seekable(p) != 0
        }
        if (vlc.libvlc_audio_get_volume(p) != (if (muted) 0 else volume)) applyVolume(p)
        // Tracks can turn up a little after the start, and change on a channel.
        if (ticks++ < 12 || ticks % 8 == 0) look(p)
    }

    private fun look(p: Pointer) {
        val (languages, shape) = vlc.about(media ?: return)
        frames.ratio = shape?.ratio ?: 0f
        val s = vlc.tracks(vlc.libvlc_audio_get_track_description(p), languages)
        val u = vlc.tracks(vlc.libvlc_video_get_spu_description(p), languages)
        val new = s != sounds || u != subtitles
        sounds = s; subtitles = u
        if (new && !chosen) {
            soundLanguage.takeIf { it.isNotEmpty() }?.let { l -> s.firstOrNull { sameLanguage(it.language, l) } }?.let { vlc.libvlc_audio_set_track(p, it.id) }
            if (slave == null) when (val l = subtitleLanguage) {
                "" -> Unit
                UserState.OFF -> vlc.libvlc_video_set_spu(p, -1)
                else -> u.firstOrNull { sameLanguage(it.language, l) }?.let { vlc.libvlc_video_set_spu(p, it.id) }
            }
        }
        if (ticks > 12) chosen = true
        sound = vlc.libvlc_audio_get_track(p); subtitle = vlc.libvlc_video_get_spu(p)
    }

    private fun ended(live: Boolean) {
        // A connection that breaks off also looks like an end.
        val early = !live && length > 0 && time < length * 95 / 100 && length - time > 20_000
        if (live || early || frames.size == null) broke(live) else { close(); phase = Phase.ENDED }
    }

    /** Tries the same place again when it worked before, then the next, then waits a little and starts over. */
    private fun broke(live: Boolean) {
        val worked = goodSince != 0L
        val at = if (live) 0 else if (worked) time else resumeAt
        close()
        if (!worked) place++
        if (place >= places.size || worked) {
            attempt++
            if (!worked) place = 0
            if (attempt > (if (worked) 6 else 1)) return fail()
        }
        phase = Phase.LOADING
        resumeAt = at
        retryAt = now() + if (attempt <= 1) 300 else minOf(attempt * 1000L, 5000)
    }

    private fun fail() { close(); phase = Phase.FAILED }

    private companion object { const val PLAYING = 3; const val PAUSED = 4; const val ENDED = 6; const val ERROR = 7 }
}

private val codes: Map<String, String> by lazy {
    java.util.Locale.getISOLanguages().flatMap { two ->
        val three = java.util.Locale.of(two).isO3Language
        listOf(two to two, three to two)
    }.toMap() + mapOf("fre" to "fr", "ger" to "de", "dut" to "nl", "gre" to "el", "chi" to "zh", "per" to "fa", "rum" to "ro", "cze" to "cs", "slo" to "sk", "alb" to "sq", "arm" to "hy", "baq" to "eu", "ice" to "is", "mac" to "mk", "may" to "ms", "wel" to "cy")
}

/** "fre", "fra" and "fr-CA" are all "fr". */
fun language(code: String): String = code.lowercase().substringBefore('-').let { codes[it] ?: it }
fun sameLanguage(a: String, b: String) = a.isNotBlank() && language(a) == language(b)

/** Such as "Français" or "Français, commentary". */
fun Track.words(): String {
    val code = language(language)
    val named = if (code.isBlank() || code == "und") "" else java.util.Locale.of(code).let { l -> l.getDisplayLanguage(ultra.app.Words.locale).takeIf { it != code }.orEmpty() }
    // libVLC gives names such as "Track 1 - [English]" and "Commentary - [English]".
    val own = name.replace(Regex(" ?- ?\\[.*]$"), "").trim().takeUnless { it.matches(Regex("(?i)track \\d+")) }.orEmpty()
    return listOf(named, own).filter { it.isNotBlank() }.distinct().joinToString(", ").replaceFirstChar { it.uppercase() }.ifBlank { name.ifBlank { "$id" } }
}


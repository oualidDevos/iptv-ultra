package ultra.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.ChannelName
import ultra.core.Item
import ultra.core.Kind
import ultra.core.UserState.Companion.OFF

enum class Status { IDLE, LOADING, PLAYING, PAUSED, ERROR }

/** The part of a live channel that can be watched again, in milliseconds on one clock. */
data class Rewind(val start: Long, val at: Long, val end: Long, val isLive: Boolean)

data class TrackChoice(val label: String, val selected: Boolean, val group: Tracks.Group?, val index: Int)

/** The one player of the app. It outlives the screens and is shared with [PlaybackService]. */
@OptIn(UnstableApi::class)
class Playback(private val context: Context, private val scope: CoroutineScope, val casting: Casting) {
    private val level = LevelProcessor()
    private val local: ExoPlayer = ExoPlayer.Builder(
        context,
        Renderers(context, level).setEnableDecoderFallback(true),
    )
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()

    /** The player on this device, or the one on a Chromecast. */
    var player by mutableStateOf<Player>(local); private set
    val remote get() = player !== local
    /** Called when [player] becomes another one. */
    var onPlayer: (Player) -> Unit = {}

    var item by mutableStateOf<Item?>(null); private set
    var status by mutableStateOf(Status.IDLE); private set
    var message by mutableStateOf(""); private set
    var tracksVersion by mutableIntStateOf(0); private set

    /** Called when a film or episode should have its position saved. */
    var onPosition: (Item, Long, Long) -> Unit = { _, _, _ -> }

    /** Called when a film or episode has played to its end. */
    var onEnd: (Item) -> Unit = {}

    /** The address and files of a finished download of an item, if there is one. */
    var offline: (Item) -> Pair<String, DataSource.Factory>? = { null }

    /** Whether to keep channels for rewinding, and whether to even out their loudness. */
    var rewinds: () -> Boolean = { false }
    var levels: () -> Boolean = { false }

    /** What of this channel can be watched again, or null when it can't be rewound. */
    var rewind by mutableStateOf<Rewind?>(null); private set
    private var tape: LiveTape? = null
    /** How far behind the newest data this stream plays by itself, which depends on how the server hands it out. Below 0 while unknown. */
    private var lag = -1L
    private val near get() = lag.coerceAtLeast(4_000)
    /** Addresses that only play when they are opened directly. */
    private val untaped = HashSet<String>()
    /** Set when keeping the stream failed, to try it once without. */
    private var direct = false

    /** Pictures per second of the video that plays, or 0 while that is not known. */
    var pictureRate by mutableFloatStateOf(0f); private set
    private val pictureTimes = java.util.Collections.synchronizedList(ArrayList<Long>())

    /** Languages to choose by themselves; for subtitles, "off" means none. */
    var languages: () -> Pair<String, String> = { "" to "" }
    var onLanguage: (Int, String) -> Unit = { _, _ -> }

    /** Other copies of the channel that plays, best first. They are filled in soon after it starts. */
    var copies by mutableStateOf(emptyList<Item>()); private set
    fun offer(found: List<Item>) {
        copies = found
        // It may have failed before they were found.
        if (status == Status.ERROR && copy == null && tried.isEmpty()) changeCopy(false)
    }
    /** The copy that plays in place of the channel itself, or null. */
    var copy by mutableStateOf<Item?>(null); private set
    /** Whether to change to a copy without being asked. */
    var usesCopies: () -> Boolean = { false }
    /** Called when that happens, with whether the channel kept freezing. */
    var onCopy: (Item, Boolean) -> Unit = { _, _ -> }
    /** The channel as the list has it. While a copy plays, [item] is this one with the address of the copy. */
    private var own: Item? = null
    private val tried = HashSet<String>()
    private val stalls = Stalls()
    private var beganAt = 0L
    /** Whether the channel or a copy of it has played, and whether we are back at the channel after all copies failed too. */
    private var everPlayed = false
    private var cameBack = false

    private data class Attempt(val url: String, val mime: String?)
    private var attempts = emptyList<Attempt>()
    private var attempt = 0
    private var retries = 0
    private var hasPlayed = false
    private var resumeAt = 0L
    private var retry: Job? = null
    private var castWatch: Job? = null
    /** Where a Chromecast was, which can't be asked any more once it is gone. */
    private var castAt = 0L

    /** Providers tend to offer the same formats on every channel, so start with the one that worked last. */
    private var fallbackWorks = false

    /** An address the server refuses will not start working by itself, so don't keep asking for it. */
    private val loadErrors = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val code = (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return if (!hasPlayed && code != null && code in 400..499) C.TIME_UNSET else super.getRetryDelayMsFor(info)
        }
    }

    /** The tape connects again by itself. */
    private val tapeErrors = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
    }

    init {
        LiveTape.clean(context)
        local.addListener(Events(local))
        local.setVideoFrameMetadataListener { time, _, _, _ ->
            val full = synchronized(pictureTimes) { if (pictureTimes.size >= 100) null else { pictureTimes += time; pictureTimes.takeIf { it.size == 100 }?.toList() } }
            if (full != null) { val r = ultra.core.pictureRate(full); if (r > 0) scope.launch { pictureRate = r } }
        }
        scope.launch { while (true) { delay(500); watchTape(); watchStalls() } }
        scope.launch { while (true) { delay(1000); if (remote && player.isPlaying) castAt = player.currentPosition } }
        scope.launch { while (true) { delay(10_000); if (player.isPlaying) savePosition() } }
    }

    /** Listens to one player, and only while it is the one in use. */
    private inner class Events(private val from: Player) : Player.Listener {
        private val current get() = from === player
        override fun onPlaybackStateChanged(state: Int) {
            if (!current) return
            if (state == Player.STATE_READY) {
                hasPlayed = true; everPlayed = true; cameBack = false; retries = 0; castWatch?.cancel()
                if (!remote) item?.fallbackUrl?.takeIf { it.isNotBlank() }?.let { fallbackWorks = attempts[attempt].url == it }
            }
            if (state == Player.STATE_ENDED) ended()
            // A Chromecast reports both the end and a failure as being idle.
            if (state == Player.STATE_IDLE && remote && item != null) { if (casting.finished) ended() else if (casting.failed) castFailed() }
            refresh()
        }
        override fun onIsPlayingChanged(playing: Boolean) { if (current) { if (!playing) savePosition(); refresh() } }
        override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) { if (current) refresh() }
        override fun onTracksChanged(tracks: Tracks) { tracksVersion++ }
        override fun onPlayerError(error: PlaybackException) { if (current) { if (remote) castFailed() else recover(error) } }
    }

    /** Tells the screen where we are, and the tape what is still needed. */
    private fun watchTape() {
        val t = tape
        val from = t?.from
        if (t == null || from == null || !hasPlayed) { rewind = null; return }
        val at = (from.time + local.currentPosition).coerceAtMost(t.tape.end)
        t.tape.keepFrom = t.tape.point(at)?.offset ?: 0
        val behind = t.tape.end - at
        if (lag < 0) lag = behind.coerceIn(4_000, 30_000)
        rewind = Rewind(minOf(t.tape.start, at), at, t.tape.end, behind < lag + 10_000)
    }

    /** The stream of a channel that is being recorded, which can be watched too. */
    var recorded: (Item) -> LiveTape? = { null }
    /** The stream that plays now, when it is one that can be recorded too. */
    fun tapeOf(i: Item) = tape?.takeIf { item?.id == i.id && hasPlayed }

    private fun endTape() { tape?.leave(); tape = null; rewind = null }

    /** Plays the tape from [p] on. */
    private fun playTape(t: LiveTape, p: ultra.core.Point?, start: Boolean) {
        t.from = p ?: ultra.core.Point(0, 0, 0, ByteArray(0))
        val media = media(item ?: return, "tape:live", null)
        local.setMediaSource(ProgressiveMediaSource.Factory({ t.Reader(p) }).setLoadErrorHandlingPolicy(tapeErrors).createMediaSource(media))
        local.prepare(); local.playWhenReady = start
        refresh(); watchTape()
    }

    /** Goes to a moment of a live channel. */
    private fun jump(to: Long, forward: Boolean) {
        val t = tape ?: return
        stalls.pardon(SystemClock.elapsedRealtime())
        if (to > t.tape.end - near) return toLive()
        t.tape.point(to, forward)?.let { playTape(t, it, player.playWhenReady) }
    }

    /** Back to what is on right now. */
    fun goLive() { stalls.pardon(SystemClock.elapsedRealtime()); toLive() }

    private fun toLive() {
        val t = tape ?: return
        // Once full, the tape has stopped, and what is on now has to be fetched anew.
        if (t.tape.finished) { retries = 0; resumeAt = 0; load() } else playTape(t, t.tape.point(t.tape.end - near), true)
    }

    private fun ended() {
        val t = tape
        if (item?.kind == Kind.LIVE && t != null && !remote) {
            val next = t.tape.afterPart(t.from?.part ?: 0)
            return if (next != null) playTape(t, next, player.playWhenReady) else if (t.tape.failure == null) toLive() else again()
        }
        if (item?.kind == Kind.LIVE && !player.isCurrentMediaItemSeekable) again()
        else { if (!remote) savePosition() else item?.let { onPosition(it, 1, 1) }; item?.let { i -> scope.launch { if (item?.id == i.id) onEnd(i) } } }
    }

    fun startCasting() = casting.start(
        onConnected = { p -> p.addListener(Events(p)); switchTo(p, true) },
        onGone = { switchTo(local, false) },
    )

    private fun switchTo(next: Player, start: Boolean) {
        if (next === player) return
        savePosition()
        retry?.cancel(); castWatch?.cancel()
        val i = item
        val at = if (i == null || i.kind == Kind.LIVE) 0 else if (remote) castAt else player.currentPosition
        if (!remote) { local.stop(); local.clearMediaItems(); endTape() }
        player = next
        onPlayer(next)
        if (i != null) begin(i, at, start)
    }

    private fun castFailed() {
        castWatch?.cancel()
        when {
            !hasPlayed && attempt + 1 < attempts.size -> { attempt++; load() }
            item?.kind == Kind.LIVE && hasPlayed && retries < 6 -> again()
            else -> { message = tr("The Chromecast can't play this one. Some formats only play on this device."); status = Status.ERROR }
        }
    }

    /** The address that is playing, for opening it in another app. */
    val address get() = attempts.getOrNull(attempt)?.url

    var speed by mutableFloatStateOf(1f); private set
    fun changeSpeed(to: Float) { speed = to; player.setPlaybackSpeed(to) }

    fun play(next: Item, from: Long = 0) {
        savePosition()
        if (next.id != own?.id) copies = emptyList()
        own = next; copy = null; tried.clear(); everPlayed = false; cameBack = false
        begin(next, from, true)
    }

    private fun begin(next: Item, from: Long, start: Boolean) {
        retry?.cancel()
        endTape(); direct = false
        item = next
        beganAt = SystemClock.elapsedRealtime(); stalls.clear()
        level.channel = next.id.takeIf { next.kind == Kind.LIVE && levels() }
        // A chosen speed stays for the next episode, but makes no sense on live TV.
        if (next.kind == Kind.LIVE && speed != 1f) changeSpeed(1f)
        message = ""
        attempts = if (remote) castAttempts(next) else offline(next)?.let { listOf(Attempt(it.first, null)) } ?: buildList {
            add(Attempt(next.url, null))
            // Links without a file extension may be HLS, which only shows once reading them as a video fails.
            if (!Regex("""\.(m3u8|mpd|mp4|mkv)(\?|$)""").containsMatchIn(next.url) && next.url.startsWith("http")) add(Attempt(next.url, MimeTypes.APPLICATION_M3U8))
            if (next.fallbackUrl.isNotBlank()) add(if (fallbackWorks) 0 else size, Attempt(next.fallbackUrl, null))
        }
        attempt = 0; retries = 0; hasPlayed = false; resumeAt = from; castAt = from
        val (audio, text) = languages()
        local.trackSelectionParameters = local.trackSelectionParameters.buildUpon().clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, text == OFF)
            .setPreferredTextLanguage(text.takeIf { it.isNotBlank() && it != OFF }).setPreferredAudioLanguage(audio.ifBlank { null }).build()
        load(start)
    }

    /** A Chromecast has to be told the format. */
    private fun castAttempts(i: Item) = listOf(i.url, i.fallbackUrl).filter { it.isNotBlank() }.flatMap { url ->
        when (Regex("""\.(\w{2,4})(\?|$)""").find(url)?.groupValues?.get(1)?.lowercase()) {
            "m3u8" -> listOf(MimeTypes.APPLICATION_M3U8)
            "mpd" -> listOf(MimeTypes.APPLICATION_MPD)
            "ts" -> listOf(MimeTypes.VIDEO_MP2T)
            "mp4", "m4v", "mov" -> listOf(MimeTypes.VIDEO_MP4)
            "mkv", "avi" -> listOf(MimeTypes.VIDEO_MATROSKA, MimeTypes.VIDEO_MP4)
            else -> if (i.kind == Kind.LIVE) listOf(MimeTypes.APPLICATION_M3U8, MimeTypes.VIDEO_MP2T) else listOf(MimeTypes.VIDEO_MP4, MimeTypes.APPLICATION_M3U8)
        }.map { Attempt(url, it) }
    }

    private fun media(it: Item, url: String, mime: String?) = MediaItem.Builder().setUri(url).setMimeType(mime).setMediaId(it.id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(it.name).setArtist(it.group)
                .setArtworkUri(it.logo.takeIf { l -> l.startsWith("http") }?.let(Uri::parse)).build(),
        ).build()

    private fun load(start: Boolean = true) {
        val it = item ?: return
        endTape(); lag = -1; pictureTimes.clear()
        val a = attempts[attempt]
        val network = network(it)
        val shared = if (remote) casting.relay.address(a.url, it.headers) else a.url
        if (shared == null) { message = tr("Connect to the same Wi-Fi as the Chromecast first."); status = Status.ERROR; return }
        val media = media(it, shared, a.mime)
        if (remote) {
            status = Status.LOADING
            player.setMediaItem(media, resumeAt)
            player.prepare(); player.playWhenReady = start
            // Some failures are never reported back.
            castWatch?.cancel()
            castWatch = scope.launch { delay(25_000); if (!hasPlayed) castFailed() }
            return
        }
        if (it.kind == Kind.LIVE && !direct) recorded(it)?.let { t ->
            t.watch(); tape = t
            return playTape(t, if (t.tape.isEmpty) null else t.tape.point(t.tape.end - 8_000), start)
        }
        if (it.kind == Kind.LIVE && !direct && a.url.startsWith("http") && a.url !in untaped && rewinds()) LiveTape.begin(context, a.url, network)?.let { t -> tape = t; t.watch(); t.start(); return playTape(t, null, start) }
        val source = item?.let(offline)?.second ?: DefaultDataSource.Factory(context, network)
        local.setMediaSource(DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(loadErrors).createMediaSource(media))
        if (resumeAt > 0) local.seekTo(resumeAt)
        local.prepare()
        local.playWhenReady = start
        refresh()
    }

    private fun recover(e: PlaybackException) {
        val live = item?.kind == Kind.LIVE
        val t = tape
        when {
            // Without the tape there is no rewinding, but the channel may still play.
            t != null && !hasPlayed && t.tape.failure !is HttpDataSource.InvalidResponseCodeException -> { if (t.tape.failure is ultra.core.NotTapeable) attempts.getOrNull(attempt)?.let { untaped += it.url }; direct = true; load() }
            // The picture broke off but the tape goes on.
            t != null && !t.tape.finished && retries < 3 -> { retries++; toLive() }
            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> { player.seekToDefaultPosition(); player.prepare() }
            !hasPlayed && attempt + 1 < attempts.size -> { attempt++; direct = false; load() }
            live && (hasPlayed || cameBack) && retries < (if (nextCopy(false) != null) 2 else 6) -> again()
            changeCopy(false) -> Unit
            // The connection itself may be gone for a while, so go on trying the channel for a bit.
            live && everPlayed && !cameBack && copy != null -> { useCopy(null); cameBack = true }
            else -> { message = describe(e); status = Status.ERROR; savePosition() }
        }
    }

    /** The next copy to try. A channel that freezes is only replaced by one that is no heavier. */
    private fun nextCopy(froze: Boolean): Item? {
        val i = item
        if (i?.kind != Kind.LIVE || remote || !usesCopies() || recorded(i) != null || tried.size > MOST_COPIES) return null
        // Without any network, no copy would play either.
        if (context.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) return null
        val now = ChannelName.of((copy ?: own ?: i).name).quality
        return copies.firstOrNull { it.url !in tried && it.url != i.url && (!froze || ChannelName.of(it.name).quality <= now) }
    }

    private fun changeCopy(froze: Boolean): Boolean {
        val next = nextCopy(froze) ?: return false
        useCopy(next)
        onCopy(next, froze)
        return true
    }

    /** Plays another copy of the channel, or the channel itself again when [c] is null. */
    fun useCopy(c: Item?) {
        val o = own ?: return
        item?.let { tried += it.url }
        val next = c?.let { o.copy(url = it.url, fallbackUrl = it.fallbackUrl, headers = it.headers) } ?: o
        retry?.cancel(); castWatch?.cancel()
        // Many accounts allow one stream at a time, so the provider has to see this one end first.
        player.stop(); endTape(); hasPlayed = false
        item = next; copy = c; message = ""; status = Status.LOADING; beganAt = 0
        retry = scope.launch { delay(800); begin(next, 0, true) }
    }

    /** Notices a channel that keeps freezing, or never starts. */
    private fun watchStalls() {
        val now = SystemClock.elapsedRealtime()
        if (item?.kind != Kind.LIVE || remote || !player.playWhenReady || status != Status.LOADING && status != Status.PLAYING || beganAt == 0L) return stalls.clear()
        if (!hasPlayed) { if (now - beganAt > SLOW_START) { beganAt = now; changeCopy(false) }; return }
        // Further back than now, the picture comes from this device.
        if (rewind?.isLive == false) return stalls.clear()
        if (stalls.see(status == Status.LOADING, now)) { stalls.clear(); changeCopy(true) }
    }

    /** Live connections drop now and then; wait a little longer each time before connecting again. */
    private fun again() {
        retry?.cancel()
        status = Status.LOADING
        retry = scope.launch {
            delay(1000L shl retries.coerceAtMost(4))
            retries++
            if (!hasPlayed) attempt = 0
            resumeAt = 0
            load()
        }
    }

    fun tryAgain() {
        // After everything failed, from the start. Else what plays goes on, which may be a copy.
        val o = own
        if (o?.kind == Kind.LIVE) return if (status == Status.ERROR) play(o) else begin(item ?: o, 0, true)
        item?.let { val at = if (it.kind == Kind.LIVE) 0 else maxOf(player.currentPosition, if (hasPlayed) castAt else resumeAt); play(it, at) }
    }

    fun toggle() {
        when {
            status == Status.ERROR || player.playbackState == Player.STATE_IDLE -> tryAgain()
            player.playbackState == Player.STATE_ENDED -> { player.seekTo(0); player.play() }
            else -> if (player.playWhenReady) player.pause() else player.play()
        }
    }

    fun stop() {
        savePosition(); retry?.cancel(); castWatch?.cancel(); item = null; own = null; copy = null; copies = emptyList(); pictureRate = 0f
        player.stop(); player.clearMediaItems(); endTape(); status = Status.IDLE; message = ""
    }

    /** Goes to a moment of what can be rewound. */
    fun rewindTo(at: Long) = jump(at, at > (rewind?.at ?: 0))

    fun seekBy(ms: Long) {
        rewind?.let { watchTape(); return jump((rewind ?: it).at + ms, ms > 0) }
        val end = player.duration.takeIf { it != C.TIME_UNSET } ?: return
        player.seekTo((player.currentPosition + ms).coerceIn(0, end))
    }

    fun savePosition() {
        val i = item ?: return
        if (i.kind == Kind.LIVE || !hasPlayed) return
        val length = player.duration
        if (length != C.TIME_UNSET) onPosition(i, player.currentPosition, length)
    }

    private fun refresh() {
        status = when {
            item == null -> Status.IDLE
            player.playerError != null || (remote && status == Status.ERROR && player.playbackState == Player.STATE_IDLE) -> status
            player.playbackState == Player.STATE_BUFFERING -> Status.LOADING
            player.playbackState == Player.STATE_ENDED -> if (retry?.isActive == true) Status.LOADING else Status.PAUSED
            player.playWhenReady && player.playbackState == Player.STATE_READY -> Status.PLAYING
            player.playbackState == Player.STATE_READY -> Status.PAUSED
            else -> status
        }
    }

    fun choices(type: Int): List<TrackChoice> {
        val groups = player.currentTracks.groups.filter { it.type == type }
        val list = groups.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
                val f = g.getTrackFormat(i)
                val language = f.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage }.orEmpty()
                val channels = when (f.channelCount) { 6 -> "5.1"; 8 -> "7.1"; else -> "" }
                val label = listOf(f.label.orEmpty().ifBlank { language }, channels).filter { it.isNotBlank() }.joinToString(" ")
                TrackChoice(label.ifBlank { tr("Track %s", i + 1) }, g.isTrackSelected(i), g, i)
            }
        }.distinctBy { it.label to it.group.takeIf { _ -> type == C.TRACK_TYPE_AUDIO }?.mediaTrackGroup?.id }
        return if (type == C.TRACK_TYPE_TEXT && list.isNotEmpty()) listOf(TrackChoice(tr("Off"), list.none { it.selected }, null, 0)) + list else list
    }

    fun choose(type: Int, c: TrackChoice) {
        val b = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, c.group == null)
        c.group?.let { b.addOverride(TrackSelectionOverride(it.mediaTrackGroup, c.index)) }
        player.trackSelectionParameters = b.build()
        onLanguage(type, if (c.group == null) OFF else c.group.getTrackFormat(c.index).language.orEmpty())
    }

    private fun describe(e: PlaybackException): String {
        val http = generateSequence(e.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return when {
            http?.responseCode == 403 || http?.responseCode == 401 -> tr("The provider refused this stream (%s). It may be in use on too many devices.", http.responseCode)
            http != null -> tr("The provider has no stream here right now (%s).", http.responseCode)
            e.errorCode in 2000..2999 -> tr("No connection to this stream. Check your internet, or try again.")
            e.errorCode in 3000..3999 -> tr("This stream is in a format the app can't read.")
            e.errorCode in 4000..4999 || e.errorCode in 5000..5999 -> tr("This device can't decode this stream.")
            else -> tr("This stream could not be played.")
        }
    }
}

/** Tells a channel that keeps freezing from one that just had to wait a moment. Times are in milliseconds. */
class Stalls {
    private val seen = ArrayDeque<Long>()
    private var since = 0L
    private var pardoned = 0L

    fun clear() { seen.clear(); since = 0; pardoned = 0 }
    /** The wait that begins now was asked for, such as by going back to live. */
    fun pardon(now: Long) { pardoned = now + 4_000 }

    /** To be told often whether the channel [waits]. True when it is time for another copy. */
    fun see(waits: Boolean, now: Long): Boolean {
        if (!waits) { since = 0; return false }
        if (since == 0L) {
            since = now
            if (now > pardoned) seen += now
            while (seen.isNotEmpty() && now - seen.first() > 120_000) seen.removeFirst()
        }
        return now - since > 12_000 || seen.size >= 4
    }
}

private const val SLOW_START = 25_000L
private const val MOST_COPIES = 4

/** Reaches the provider the way a playlist asks for. */
@OptIn(UnstableApi::class)
fun network(i: Item): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
    .setUserAgent(i.headers["User-Agent"] ?: USER_AGENT)
    .setDefaultRequestProperties(i.headers - "User-Agent")
    .setAllowCrossProtocolRedirects(true)
    .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)

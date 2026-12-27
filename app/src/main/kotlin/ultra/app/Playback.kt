package ultra.app

import android.content.Context
import android.net.Uri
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Item
import ultra.core.Kind
import ultra.core.UserState.Companion.OFF

enum class Status { IDLE, LOADING, PLAYING, PAUSED, ERROR }

data class TrackChoice(val label: String, val selected: Boolean, val group: Tracks.Group?, val index: Int)

/** The one player of the app. It outlives the screens and is shared with [PlaybackService]. */
@OptIn(UnstableApi::class)
class Playback(private val context: Context, private val scope: CoroutineScope, val casting: Casting) {
    private val local: ExoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setEnableDecoderFallback(true),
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

    /** Languages to choose by themselves; for subtitles, "off" means none. */
    var languages: () -> Pair<String, String> = { "" to "" }
    var onLanguage: (Int, String) -> Unit = { _, _ -> }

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

    init {
        local.addListener(Events(local))
        scope.launch { while (true) { delay(1000); if (remote && player.isPlaying) castAt = player.currentPosition } }
        scope.launch { while (true) { delay(10_000); if (player.isPlaying) savePosition() } }
    }

    /** Listens to one player, and only while it is the one in use. */
    private inner class Events(private val from: Player) : Player.Listener {
        private val current get() = from === player
        override fun onPlaybackStateChanged(state: Int) {
            if (!current) return
            if (state == Player.STATE_READY) {
                hasPlayed = true; retries = 0; castWatch?.cancel()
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

    private fun ended() {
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
        if (!remote) { local.stop(); local.clearMediaItems() }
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
        begin(next, from, true)
    }

    private fun begin(next: Item, from: Long, start: Boolean) {
        retry?.cancel()
        item = next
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

    private fun load(start: Boolean = true) {
        val it = item ?: return
        val a = attempts[attempt]
        val headers = it.headers
        val network = DefaultHttpDataSource.Factory()
            .setUserAgent(headers["User-Agent"] ?: USER_AGENT)
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
        val shared = if (remote) casting.relay.address(a.url, headers) else a.url
        if (shared == null) { message = tr("Connect to the same Wi-Fi as the Chromecast first."); status = Status.ERROR; return }
        val media = MediaItem.Builder().setUri(shared).setMimeType(a.mime).setMediaId(it.id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(it.name).setArtist(it.group)
                    .setArtworkUri(it.logo.takeIf { l -> l.startsWith("http") }?.let(Uri::parse)).build(),
            ).build()
        if (remote) {
            status = Status.LOADING
            player.setMediaItem(media, resumeAt)
            player.prepare(); player.playWhenReady = start
            // Some failures are never reported back.
            castWatch?.cancel()
            castWatch = scope.launch { delay(25_000); if (!hasPlayed) castFailed() }
            return
        }
        val source = item?.let(offline)?.second ?: DefaultDataSource.Factory(context, network)
        local.setMediaSource(DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(loadErrors).createMediaSource(media))
        if (resumeAt > 0) local.seekTo(resumeAt)
        local.prepare()
        local.playWhenReady = start
        refresh()
    }

    private fun recover(e: PlaybackException) {
        val live = item?.kind == Kind.LIVE
        when {
            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> { player.seekToDefaultPosition(); player.prepare() }
            !hasPlayed && attempt + 1 < attempts.size -> { attempt++; load() }
            live && hasPlayed && retries < 6 -> again()
            else -> { message = describe(e); status = Status.ERROR; savePosition() }
        }
    }

    /** Live connections drop now and then; wait a little longer each time before connecting again. */
    private fun again() {
        retry?.cancel()
        status = Status.LOADING
        retry = scope.launch {
            delay(1000L shl retries.coerceAtMost(4))
            retries++
            resumeAt = 0
            load()
        }
    }

    fun tryAgain() { item?.let { val at = if (it.kind == Kind.LIVE) 0 else maxOf(player.currentPosition, if (hasPlayed) castAt else resumeAt); play(it, at) } }

    fun toggle() {
        when {
            status == Status.ERROR || player.playbackState == Player.STATE_IDLE -> tryAgain()
            player.playbackState == Player.STATE_ENDED -> { player.seekTo(0); player.play() }
            else -> if (player.playWhenReady) player.pause() else player.play()
        }
    }

    fun stop() {
        savePosition(); retry?.cancel(); castWatch?.cancel(); item = null
        player.stop(); player.clearMediaItems(); status = Status.IDLE; message = ""
    }

    fun seekBy(ms: Long) {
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

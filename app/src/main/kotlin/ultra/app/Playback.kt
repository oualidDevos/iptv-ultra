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

enum class Status { IDLE, LOADING, PLAYING, PAUSED, ERROR }

data class TrackChoice(val label: String, val selected: Boolean, val group: Tracks.Group?, val index: Int)

/** The one player of the app. It outlives the screens and is shared with [PlaybackService]. */
@OptIn(UnstableApi::class)
class Playback(private val context: Context, private val scope: CoroutineScope) {
    val player: ExoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setEnableDecoderFallback(true),
    )
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()

    var item by mutableStateOf<Item?>(null); private set
    var status by mutableStateOf(Status.IDLE); private set
    var message by mutableStateOf(""); private set
    var tracksVersion by mutableIntStateOf(0); private set

    /** Called when a film or episode should have its position saved. */
    var onPosition: (Item, Long, Long) -> Unit = { _, _, _ -> }

    /** Called when a film or episode has played to its end. */
    var onEnd: (Item) -> Unit = {}

    private data class Attempt(val url: String, val mime: String?)
    private var attempts = emptyList<Attempt>()
    private var attempt = 0
    private var retries = 0
    private var hasPlayed = false
    private var resumeAt = 0L
    private var retry: Job? = null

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
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    hasPlayed = true; retries = 0
                    item?.fallbackUrl?.takeIf { it.isNotBlank() }?.let { fallbackWorks = attempts[attempt].url == it }
                }
                if (state == Player.STATE_ENDED) {
                    if (item?.kind == Kind.LIVE && !player.isCurrentMediaItemSeekable) again() else { savePosition(); item?.let { i -> scope.launch { if (item?.id == i.id) onEnd(i) } } }
                }
                refresh()
            }
            override fun onIsPlayingChanged(playing: Boolean) { if (!playing) savePosition(); refresh() }
            override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) = refresh()
            override fun onTracksChanged(tracks: Tracks) { tracksVersion++ }
            override fun onPlayerError(error: PlaybackException) = recover(error)
        })
        scope.launch { while (true) { delay(10_000); if (player.isPlaying) savePosition() } }
    }

    /** The address that is playing, for opening it in another app. */
    val address get() = attempts.getOrNull(attempt)?.url

    var speed by mutableFloatStateOf(1f); private set
    fun changeSpeed(to: Float) { speed = to; player.setPlaybackSpeed(to) }

    fun play(next: Item, from: Long = 0) {
        savePosition()
        retry?.cancel()
        item = next
        // A chosen speed stays for the next episode, but makes no sense on live TV.
        if (next.kind == Kind.LIVE && speed != 1f) changeSpeed(1f)
        message = ""
        attempts = buildList {
            add(Attempt(next.url, null))
            // Links without a file extension may be HLS, which only shows once reading them as a video fails.
            if (!Regex("""\.(m3u8|mpd|mp4|mkv)(\?|$)""").containsMatchIn(next.url) && next.url.startsWith("http")) add(Attempt(next.url, MimeTypes.APPLICATION_M3U8))
            if (next.fallbackUrl.isNotBlank()) add(if (fallbackWorks) 0 else size, Attempt(next.fallbackUrl, null))
        }
        attempt = 0; retries = 0; hasPlayed = false; resumeAt = from
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        load()
    }

    private fun load() {
        val it = item ?: return
        val a = attempts[attempt]
        val headers = it.headers
        val network = DefaultHttpDataSource.Factory()
            .setUserAgent(headers["User-Agent"] ?: USER_AGENT)
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
        val media = MediaItem.Builder().setUri(a.url).setMimeType(a.mime).setMediaId(it.id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(it.name).setArtist(it.group)
                    .setArtworkUri(it.logo.takeIf { l -> l.startsWith("http") }?.let(Uri::parse)).build(),
            ).build()
        player.setMediaSource(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, network)).setLoadErrorHandlingPolicy(loadErrors).createMediaSource(media))
        if (resumeAt > 0) player.seekTo(resumeAt)
        player.prepare()
        player.play()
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

    fun tryAgain() { item?.let { val at = if (it.kind == Kind.LIVE) 0 else player.currentPosition; play(it, at) } }

    fun toggle() {
        when {
            status == Status.ERROR || player.playbackState == Player.STATE_IDLE -> tryAgain()
            player.playbackState == Player.STATE_ENDED -> { player.seekTo(0); player.play() }
            else -> if (player.playWhenReady) player.pause() else player.play()
        }
    }

    fun stop() {
        savePosition(); retry?.cancel(); item = null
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
            player.playerError != null -> status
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
                TrackChoice(label.ifBlank { "Track ${i + 1}" }, g.isTrackSelected(i), g, i)
            }
        }.distinctBy { it.label to it.group.takeIf { _ -> type == C.TRACK_TYPE_AUDIO }?.mediaTrackGroup?.id }
        return if (type == C.TRACK_TYPE_TEXT && list.isNotEmpty()) listOf(TrackChoice("Off", list.none { it.selected }, null, 0)) + list else list
    }

    fun choose(type: Int, c: TrackChoice) {
        val b = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, c.group == null)
        c.group?.let { b.addOverride(TrackSelectionOverride(it.mediaTrackGroup, c.index)) }
        player.trackSelectionParameters = b.build()
    }

    private fun describe(e: PlaybackException): String {
        val http = generateSequence(e.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return when {
            http?.responseCode == 403 || http?.responseCode == 401 -> "The provider refused this stream (${http.responseCode}). It may be in use on too many devices."
            http != null -> "The provider has no stream here right now (${http.responseCode})."
            e.errorCode in 2000..2999 -> "No connection to this stream. Check your internet, or try again."
            e.errorCode in 3000..3999 -> "This stream is in a format the app can't read."
            e.errorCode in 4000..4999 || e.errorCode in 5000..5999 -> "This device can't decode this stream."
            else -> "This stream could not be played."
        }
    }
}

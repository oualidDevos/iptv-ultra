package ultra.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import ultra.core.*

/** A channel that is being kept on this device while it is watched, so that it can be paused and rewound. */
@OptIn(UnstableApi::class)
class LiveTape(dir: File, size: Long, url: String, source: DataSource.Factory) {
    val tape = Tape(dir.apply { mkdirs() }, size)
    private val feed = Feed(url, { address ->
        val d = source.createDataSource()
        val s = DataSourceInputStream(d, DataSpec(Uri.parse(address)))
        s.open()
        Opened(s, d.uri?.toString() ?: address)
    }, tape::write, tape::breakHere, tape::finish)
    /** Where the player started reading. */
    var from: Point? = null

    fun start() { feed.start() }
    fun close() { feed.close(); Thread { tape.close() }.start() }

    /** Reads on from a place, as if the stream began there. */
    inner class Reader(private val at: Point?) : BaseDataSource(true) {
        private var offset = at?.offset ?: 0
        private var head = at?.header ?: ByteArray(0)
        private var used = 0
        private var opened = false
        override fun open(spec: DataSpec): Long {
            transferInitializing(spec); opened = true; transferStarted(spec)
            var skip = spec.position
            val h = minOf(skip, head.size.toLong()).toInt(); used = h; skip -= h; offset += skip
            return C.LENGTH_UNSET.toLong()
        }
        override fun read(b: ByteArray, start: Int, length: Int): Int {
            if (length == 0) return 0
            if (used < head.size) { val n = minOf(length, head.size - used); System.arraycopy(head, used, b, start, n); used += n; bytesTransferred(n); return n }
            val n = try { tape.read(at?.part ?: 0, offset, b, start, length) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
            if (n < 0) return C.RESULT_END_OF_INPUT
            offset += n; bytesTransferred(n); return n
        }
        override fun getUri(): Uri = Uri.parse("tape:live")
        override fun close() { if (opened) { opened = false; transferEnded() } }
    }

    companion object {
        private const val LEAST = 160L shl 20
        private const val MOST = 2L shl 30
        private var number = 0

        /** Throws away what an earlier run of the app left behind. */
        fun clean(context: Context) { val old = File(context.cacheDir, "tape").listFiles() ?: return; Thread { old.forEach { it.deleteRecursively() } }.start() }

        /** Null when there is too little room for it. */
        fun begin(context: Context, url: String, source: DataSource.Factory): LiveTape? {
            val size = minOf(context.cacheDir.usableSpace / 3, MOST)
            if (size < LEAST) return null
            return LiveTape(File(context.cacheDir, "tape/${System.nanoTime()}-${number++}"), size, url, source).apply { start() }
        }
    }
}

/** Evens out the loudness of channels. Sound that goes to a receiver as it is, such as Dolby, is left alone. */
@OptIn(UnstableApi::class)
class LevelProcessor : BaseAudioProcessor() {
    /** The channel that plays, or null to leave the sound as it is. */
    @Volatile var channel: String? = null
    private var playing: String? = null
    private var leveler: Leveler? = null
    /** What each channel needed the last time. */
    private val known = object : LinkedHashMap<String, Float>(16, 0.75f, true) { override fun removeEldestEntry(e: Map.Entry<String, Float>) = size > 300 }

    override fun onConfigure(f: AudioProcessor.AudioFormat) = if (f.encoding == C.ENCODING_PCM_16BIT) f else AudioProcessor.AudioFormat.NOT_SET
    override fun onFlush(m: AudioProcessor.StreamMetadata) { playing = null }
    override fun onReset() { playing = null; leveler = null }

    override fun queueInput(input: ByteBuffer) {
        if (!input.hasRemaining()) return
        val now = channel
        if (now != playing || leveler == null && now != null) {
            playing = now
            leveler = now?.let { Leveler(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, known[it]) }
        }
        val out = replaceOutputBuffer(input.remaining())
        val l = leveler
        if (l == null) out.put(input) else { l.process(input, out); known[playing!!] = l.gain }
        out.flip()
    }
}

@OptIn(UnstableApi::class)
class Renderers(context: Context, private val level: LevelProcessor) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean): AudioSink =
        DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
            .setAudioProcessors(arrayOf(level)).build()
}

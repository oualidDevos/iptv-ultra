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
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import ultra.core.*

/**
 * A channel that is being kept on this device while it is watched, so that it can be paused and rewound.
 * It can be recorded at the same time, and goes on until neither needs it.
 */
@OptIn(UnstableApi::class)
class LiveTape(private val dir: File, private val size: Long, val url: String, source: DataSource.Factory, best: Boolean) {
    private var made = 0
    @Volatile var tape = make(); private set
    private fun make() = Tape(File(dir, "${made++}").apply { mkdirs() }, size)

    private class Recording(val file: TsFile, var since: Long?, val onEnd: (IOException?) -> Unit)
    @Volatile private var recording: Recording? = null
    private var watched = false
    /** Whether the stream still comes in. */
    @Volatile var alive = true; private set
    /** Where the player started reading. */
    var from: Point? = null

    private val feed = Feed(url, { address ->
        val d = source.createDataSource()
        val s = DataSourceInputStream(d, DataSpec(Uri.parse(address)))
        s.open()
        Opened(s, d.uri?.toString() ?: address)
    }, ::take, { tape.breakHere(); recording?.file?.breakHere() }, { e -> alive = false; tape.finish(e); recording?.onEnd?.invoke(e) }, { if (recording == null) 6 else 500 }, best)

    fun start() { feed.start() }

    /** Runs on the thread of the feed. Returns false when nobody wants more. */
    private fun take(b: ByteArray, n: Int): Boolean {
        val r = recording
        if (r != null) { r.since?.let { copy(r, it) }; r.since = null; r.file.write(b, n) }
        return tape.write(b, n) || r != null
    }

    /** Begins a recording with the last [ms] that are still on the tape. */
    private fun copy(r: Recording, ms: Long) {
        val t = tape
        val b = ByteArray(1 shl 16)
        var p = t.point(t.end - ms) ?: return
        while (recording === r) {
            r.file.write(p.header, p.header.size)
            var at = p.offset
            while (at < t.total) { val n = try { t.read(p.part, at, b, 0, b.size) } catch (e: IOException) { return }; if (n <= 0) break; r.file.write(b, n); at += n }
            p = t.afterPart(p.part) ?: return
            r.file.breakHere()
        }
    }

    /** [since] is how far back to begin, in milliseconds. */
    fun record(file: TsFile, since: Long?, onEnd: (IOException?) -> Unit) { recording = Recording(file, since, onEnd) }
    fun stopRecording() { recording = null; if (!watched) close() }

    /** A tape that got full, while a recording kept the stream going, is replaced. */
    fun watch() { watched = true; if (tape.finished) { val old = tape; tape = make(); Thread { old.close() }.start() } }
    fun leave() { watched = false; from = null; if (recording == null) close() else tape.keepFrom = Long.MAX_VALUE }

    private fun close() { feed.close(); Thread { tape.close(); dir.deleteRecursively() }.start() }

    /** Reads on from a place, as if the stream began there. */
    inner class Reader(private val at: Point?) : BaseDataSource(true) {
        private val tape = this@LiveTape.tape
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
        fun begin(context: Context, url: String, source: DataSource.Factory, most: Long = MOST, best: Boolean = false): LiveTape? {
            val size = minOf(context.cacheDir.usableSpace / 3, most)
            if (size < LEAST) return null
            return LiveTape(File(context.cacheDir, "tape/${System.nanoTime()}-${number++}"), size, url, source, best)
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

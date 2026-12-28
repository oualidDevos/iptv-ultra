package ultra.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** A place in a [Tape] where playing can start: usually a whole picture. [header] has to be read first. */
class Point(val part: Int, val offset: Long, val time: Long, val header: ByteArray)

/** The stream can't be taped, but may well play when it is opened directly. */
class NotTapeable(why: String) : IOException(why)

/**
 * The last while of a live stream (MPEG-TS), kept in files so that it can be paused and rewound.
 * One thread writes and others read. Where the stream breaks off and its clock starts over, a new part begins,
 * and a reader comes to an end at the end of a part.
 */
class Tape(private val dir: File, private val maxBytes: Long, private val chunk: Long = (maxBytes / 8).coerceIn(PACKET.toLong(), 4L shl 20)) : Closeable {
    private val lock = Object()
    private val points = ArrayDeque<Point>()
    private val partStarts = ArrayList<Long>().apply { add(0) }
    private var first = 0L
    private var written = 0L
    private var out: RandomAccessFile? = null
    /** Packets that go to the file together, at the end of [write]. */
    private val batch = ByteArray(PACKET * 256); private var batched = 0
    private var closed = false

    /** Nothing more will be written: it is full, the stream has ended, or it failed. */
    var finished = false; private set
    var failure: IOException? = null; private set
    /** What is played now. It is never thrown away; when it is in the way of new data, the tape is full. */
    @Volatile var keepFrom = 0L

    // The clock and contents of the stream
    private val rest = ByteArray(PACKET); private var restSize = 0
    private var pat = ByteArray(0); private var pmt = ByteArray(0)
    private var pmtPid = -1; private var clockPid = -1; private var picturePid = -1; private var soundPid = -1
    private var clock = -1L
    /** In the 90 kHz of the stream. */
    private var ticks = 0L
    private val time get() = ticks / 90
    private var pictureSince = -1L
    private var marked = false
    private var breaking = false

    val start get() = synchronized(lock) { points.firstOrNull()?.time ?: 0 }
    /** How long the tape is, in milliseconds since it began. */
    val end get() = synchronized(lock) { time }
    /** How many bytes were ever written. */
    val total get() = synchronized(lock) { written }
    val isEmpty get() = synchronized(lock) { written == 0L }

    /** The last place at or before [at], or the first one after it when [after]. Null when there is nothing yet. */
    fun point(at: Long, after: Boolean = false): Point? = synchronized(lock) {
        if (after) points.firstOrNull { it.time >= at } ?: points.lastOrNull() else points.lastOrNull { it.time <= at } ?: points.firstOrNull()
    }
    /** Where to go on after the end of a part. */
    fun afterPart(part: Int): Point? = synchronized(lock) { points.firstOrNull { it.part > part } }

    /** Call before writing what does not follow on from what was written last. */
    fun breakHere() { synchronized(lock) { restSize = 0; if (written > 0) breaking = true } }

    /** Returns false when nothing more is wanted. */
    fun write(b: ByteArray, size: Int): Boolean {
        synchronized(lock) {
            if (finished || closed) return false
            var i = 0
            while (i < size) {
                if (restSize == 0 && b[i] != SYNC) { i++; continue }
                val n = minOf(PACKET - restSize, size - i)
                System.arraycopy(b, i, rest, restSize, n); restSize += n; i += n
                if (restSize == PACKET) { restSize = 0; if (!packet(rest)) { finished = true; break } }
            }
            flush()
            lock.notifyAll()
            return !finished
        }
    }

    private fun packet(p: ByteArray): Boolean {
        val pid = (p[1].toInt() and 0x1f shl 8) or (p[2].toInt() and 0xff)
        val begins = p[1].toInt() and 0x40 != 0
        val extra = p[3].toInt() and 0x20 != 0 && p[4].toInt() != 0
        val flags = if (extra) p[5].toInt() else 0
        if (pid == 0 && begins) { pat = p.copyOf(); section(p) { s, n -> var k = 8; while (k + 4 <= n - 4) { if (s(k) shl 8 or s(k + 1) != 0) { pmtPid = s(k + 2) and 0x1f shl 8 or s(k + 3); break }; k += 4 } } }
        else if (pid == pmtPid) {
            if (begins) { pmt = p.copyOf(); section(p, ::contents) } else if (pmt.size in 1 until PACKET * 4) pmt += p
        }
        if (flags and 0x10 != 0 && (pid == clockPid || clockPid < 0)) {
            val c = ((p[6].toLong() and 0xff shl 25) or (p[7].toLong() and 0xff shl 17) or (p[8].toLong() and 0xff shl 9) or (p[9].toLong() and 0xff shl 1) or (p[10].toLong() and 0xff shr 7))
            if (clock >= 0 && !breaking) {
                val step = (c - clock).let { if (it < -WRAP / 2) it + WRAP else it }
                // The clock was set anew, as happens when a channel is looped or the server restarts.
                if (step < 0 || step > JUMP) breaking = true else ticks += step
            }
            clock = c
        }
        if (breaking) { breaking = false; partStarts += written; clock = if (flags and 0x10 != 0) clock else -1; marked = false; pictureSince = -1; points += Point(partStarts.size - 1, written, time, pat + pmt) }
        if (points.isEmpty()) points += Point(0, 0, 0, ByteArray(0))
        if (begins) {
            val last = points.last().time
            if (pid == picturePid) {
                if (pictureSince < 0) pictureSince = time
                val whole = flags and 0x40 != 0
                if (whole) marked = true
                // Some streams don't mark their whole pictures. Then any picture has to do.
                if (if (whole) time - last >= 1000 else !marked && time - pictureSince > 6000 && time - last >= 2000) points += Point(partStarts.size - 1, written, time, pat + pmt)
            } else if (picturePid < 0 && pid == soundPid && time - last >= 1000) points += Point(partStarts.size - 1, written, time, pat + pmt)
        }
        return store(p)
    }

    /** Reads a table that fits in one packet. */
    private fun section(p: ByteArray, use: ((Int) -> Int, Int) -> Unit) {
        val at = 4 + (if (p[3].toInt() and 0x20 != 0) 1 + (p[4].toInt() and 0xff) else 0)
        if (at >= PACKET) return
        val s = at + 1 + (p[at].toInt() and 0xff)
        if (s + 3 >= PACKET) return
        val length = 3 + ((p[s + 1].toInt() and 0x0f shl 8) or (p[s + 2].toInt() and 0xff))
        use({ k -> p[s + k].toInt() and 0xff }, minOf(length, PACKET - s))
    }

    private fun contents(s: (Int) -> Int, n: Int) {
        if (n < 12) return
        clockPid = s(8) and 0x1f shl 8 or s(9)
        picturePid = -1; soundPid = -1
        var k = 12 + (s(10) and 0x0f shl 8 or s(11))
        while (k + 5 <= n) {
            val pid = s(k + 1) and 0x1f shl 8 or s(k + 2)
            if (s(k) in PICTURES) { if (picturePid < 0) picturePid = pid } else if (soundPid < 0) soundPid = pid
            k += 5 + (s(k + 3) and 0x0f shl 8 or s(k + 4))
        }
    }

    private fun file(n: Long) = File(dir, "$n.ts")

    private fun store(p: ByteArray): Boolean {
        var at = 0
        while (at < p.size) {
            val inChunk = written % chunk
            if (inChunk == 0L) {
                while (written - first + chunk > maxBytes) {
                    if (first + chunk > keepFrom) return false
                    file(first / chunk).delete()
                    first += chunk
                    while (points.size > 1 && points.first().offset < first) points.removeFirst()
                }
                flush(); out?.close(); out = RandomAccessFile(file(written / chunk), "rw").apply { setLength(0) }
            }
            val n = minOf((p.size - at).toLong(), chunk - inChunk).toInt()
            if (batched + n > batch.size) flush()
            System.arraycopy(p, at, batch, batched, n); batched += n; written += n; at += n
        }
        return true
    }

    private fun flush() { if (batched > 0) { out!!.write(batch, 0, batched); batched = 0 } }

    /** Waits for data. Returns -1 at the end of [part], and when nothing more will come. */
    fun read(part: Int, offset: Long, b: ByteArray, at: Int, size: Int): Int {
        val n: Int
        synchronized(lock) {
            while (true) {
                if (closed) throw IOException("Closed")
                val stop = partStarts.getOrNull(part + 1) ?: written
                if (offset < stop) { n = minOf(size.toLong(), stop - offset, chunk - offset % chunk).toInt(); break }
                if (part + 1 < partStarts.size) return -1
                if (finished) return failure?.let { throw it } ?: -1
                lock.wait()
            }
            if (offset < first) throw IOException("No longer on the tape")
        }
        return RandomAccessFile(file(offset / chunk), "r").use { it.seek(offset % chunk); it.read(b, at, n) }
    }

    fun finish(why: IOException? = null) { synchronized(lock) { if (!finished) { failure = why; finished = true }; lock.notifyAll() } }

    override fun close() { synchronized(lock) { closed = true; finished = true; out?.close(); out = null; lock.notifyAll() }; dir.deleteRecursively() }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47
        private const val WRAP = 1L shl 33
        private const val JUMP = 5 * 90_000
        /** MPEG-1, MPEG-2, MPEG-4, H.264, H.265, AVS */
        private val PICTURES = setOf(0x01, 0x02, 0x10, 0x1b, 0x24, 0x42)
    }
}

/** An answer to a request. [url] is where it came from in the end, after being sent on. */
class Opened(val stream: InputStream, val url: String)

/** Fetches a live stream, plain or as HLS, and gives its MPEG-TS to [sink]. Connects again when it breaks off. */
class Feed(
    private val url: String, private val open: (String) -> Opened,
    /** Writes, and returns false when nothing more is wanted. */
    private val sink: (ByteArray, Int) -> Boolean,
    private val onBreak: () -> Unit, private val onEnd: (IOException?) -> Unit,
    /** How often to try in a row, once something has been received. */
    private val tries: () -> Int = { 6 },
    /** Takes the best of several qualities, instead of leaving such a stream to the player. */
    private val best: Boolean = false, private val pause: (Long) -> Unit = Thread::sleep,
) : Closeable {
    @Volatile private var stopped = false
    @Volatile private var current: InputStream? = null
    private var got = false
    private var gotNow = false
    private var last = -1L
    private val buffer = ByteArray(64 * 1024)

    fun start() = Thread(::run, "feed").apply { isDaemon = true; start() }

    override fun close() { stopped = true; Thread { runCatching { current?.close() } }.start() }

    fun run() {
        var failed = 0
        while (!stopped) {
            gotNow = false
            val problem = try { if (!once(url, 0)) return onEnd(null); null } catch (e: InterruptedException) { return } catch (e: IOException) { e } catch (e: RuntimeException) { IOException(e) } finally { runCatching { current?.close() } }
            if (stopped) return
            if (!got || problem is NotTapeable) return onEnd(problem ?: IOException("The stream was empty"))
            failed = if (gotNow) 0 else failed + 1
            if (failed >= tries()) return onEnd(problem ?: IOException("The stream ended"))
            pause(if (failed == 0) 300 else 1000L shl minOf(failed, 4))
            if (last < 0) onBreak()
        }
    }

    private fun <T> get(address: String, use: (InputStream, String) -> T): T {
        val o = open(address)
        current = o.stream
        return o.stream.use { use(it.buffered(), o.url) }
    }

    /** Returns false when the sink wants no more. */
    private fun once(address: String, depth: Int): Boolean {
        val list = get(address) { s, from ->
            s.mark(2048)
            val head = upTo(s, 1024); val n = head.size
            if (n == 0) throw IOException("The stream was empty")
            s.reset()
            if (String(head, 0, n, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) from to text(s)
            else { if (!isTs(head, n)) throw NotTapeable("Not MPEG-TS"); return@get if (copy(s)) null else "" to "" }
        } ?: return true
        if (list.first.isEmpty()) return false
        return hls(list.first, list.second, address, depth)
    }

    /** InputStream.readNBytes, which older Android versions lack. */
    private fun upTo(s: InputStream, max: Int): ByteArray {
        val b = java.io.ByteArrayOutputStream(); val part = ByteArray(minOf(max, 8192))
        while (b.size() < max) { val r = s.read(part, 0, minOf(part.size, max - b.size())); if (r < 0) break; b.write(part, 0, r) }
        return b.toByteArray()
    }
    private fun text(s: InputStream): String { return String(upTo(s, 1 shl 20), Charsets.UTF_8) }
    private fun isTs(b: ByteArray, n: Int) = n >= 3 * Tape.PACKET && (0 until Tape.PACKET).any { o -> (o until n step Tape.PACKET).count() >= 3 && (o until n step Tape.PACKET).all { b[it] == 0x47.toByte() } }

    private fun copy(s: InputStream): Boolean {
        while (!stopped) {
            val n = s.read(buffer)
            if (n < 0) return true
            got = true; gotNow = true
            if (!sink(buffer, n)) return false
        }
        return false
    }

    private fun hls(from: String, text: String, asked: String, depth: Int): Boolean {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val kinds = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i -> lines.drop(i + 1).firstOrNull { !it.startsWith("#") } }.distinct()
            // Several qualities, or sound of its own: the player handles those better itself.
            if (depth > 2 || kinds.isEmpty() || kinds.size > 1 && !best || lines.any { it.startsWith("#EXT-X-MEDIA") && "URI=" in it && "TYPE=SUBTITLES" !in it }) throw NotTapeable("Several streams")
            val top = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.maxByOrNull { Regex("""[:,]BANDWIDTH=(\d+)""").find(lines[it])?.groupValues?.get(1)?.toLongOrNull() ?: 0 }!!
            return once(resolve(from, lines.drop(top + 1).firstOrNull { !it.startsWith("#") } ?: kinds[0]), depth + 1)
        }
        var now = lines
        var base = from
        while (!stopped) {
            if (now.any { it.startsWith("#EXT-X-MAP") || it.startsWith("#EXT-X-BYTERANGE") || it.startsWith("#EXT-X-ENDLIST") || it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it }) throw NotTapeable("This kind of HLS")
            var n = now.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0
            var length = 0.0; var cut = false
            class Segment(val number: Long, val url: String, val length: Double, val cut: Boolean)
            val all = ArrayList<Segment>()
            now.forEach { l ->
                when {
                    l.startsWith("#EXTINF:") -> length = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    l == "#EXT-X-DISCONTINUITY" -> cut = true
                    !l.startsWith("#") -> { all += Segment(n++, resolve(base, l), length, cut); cut = false }
                }
            }
            // The numbers went back: the server started over.
            if (last >= 0 && all.isNotEmpty() && all.last().number < last - 1) { last = -1; onBreak() }
            val fresh = if (last < 0) all.takeLast(3) else all.filter { it.number > last }
            for (s in fresh) {
                if (stopped) return false
                if (last >= 0 && (s.cut || s.number > last + 1)) onBreak()
                last = s.number
                val more = get(s.url) { i, _ ->
                    i.mark(2048); val head = upTo(i, 1024); i.reset()
                    if (head.isNotEmpty() && !isTs(head, head.size)) throw NotTapeable("Not MPEG-TS")
                    copy(i)
                }
                if (!more) return false
            }
            val wait = (all.lastOrNull()?.length ?: 4.0).coerceIn(1.0, 10.0) * if (fresh.isEmpty()) 0.4 else 0.7
            pause((wait * 1000).toLong())
            get(base) { s, u -> base = u; now = text(s).lines().map { it.trim() }.filter { it.isNotEmpty() } }
            if (now.firstOrNull()?.trimStart('\uFEFF')?.startsWith("#EXTM3U") != true) throw IOException("Not a playlist any more")
        }
        return false
    }

    private fun resolve(base: String, to: String) = java.net.URI(base).resolve(to.replace(" ", "%20")).toString()
}

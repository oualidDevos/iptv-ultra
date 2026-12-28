package ultra.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.test.*

class TapeTest {
    private val dir = File.createTempFile("tape", "").apply { delete(); mkdirs() }
    @AfterTest fun clean() { dir.deleteRecursively() }

    private fun packet(pid: Int, begins: Boolean = false, clockMs: Long? = null, whole: Boolean = false, body: ByteArray = ByteArray(0)): ByteArray {
        val p = ByteArray(188) { 0xff.toByte() }
        p[0] = 0x47; p[1] = ((if (begins) 0x40 else 0) or (pid shr 8)).toByte(); p[2] = pid.toByte()
        val extra = clockMs != null || whole
        p[3] = (if (extra) 0x30 else 0x10).toByte()
        var at = 4
        if (extra) {
            p[4] = 7; p[5] = ((if (whole) 0x40 else 0) or (if (clockMs != null) 0x10 else 0)).toByte()
            val c = ((clockMs ?: 0) * 90) and ((1L shl 33) - 1)
            p[6] = (c shr 25).toByte(); p[7] = (c shr 17).toByte(); p[8] = (c shr 9).toByte(); p[9] = (c shr 1).toByte(); p[10] = ((c and 1) shl 7).toByte(); p[11] = 0
            at = 12
        }
        body.copyInto(p, at); return p
    }
    private fun bytes(vararg i: Int) = ByteArray(i.size) { i[it].toByte() }
    private val pat = packet(0, true, body = bytes(0, 0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xe1, 0x00, 0, 0, 0, 0))
    private val pmt = packet(0x100, true, body = bytes(0, 2, 0xb0, 23, 0, 1, 0xc1, 0, 0, 0xe1, 0x01, 0xf0, 0, 0x1b, 0xe1, 0x01, 0xf0, 0, 0x0f, 0xe1, 0x02, 0xf0, 0, 0, 0, 0, 0))
    /** Seconds of video that has a whole picture every second. */
    private fun video(from: Long, seconds: Int) = (0 until seconds * 10).fold(pat + pmt) { a, k -> a + packet(0x101, true, from + k * 100L, k % 10 == 0) + packet(0x102, true) }
    private fun Tape.put(b: ByteArray) = b.toList().chunked(1000).all { write(it.toByteArray(), it.size) }
    private fun Tape.all(p: Point): ByteArray { var o = p.offset; var r = ByteArray(0); val b = ByteArray(700); while (true) { val n = read(p.part, o, b, 0, b.size); if (n < 0) return r; r += b.copyOf(n); o += n } }

    @Test fun findsWholePicturesAndGoesBack() {
        val t = Tape(dir, 1 shl 20, 5000)
        val v = video(1000, 20)
        assertTrue(t.put(v)); t.finish()
        assertEquals(19_900, t.end)
        val p = t.point(7_500)!!
        assertEquals(7_000, p.time); assertEquals(8_000, t.point(7_500, true)!!.time); assertContentEquals(pat + pmt, p.header)
        assertContentEquals(v.copyOfRange(p.offset.toInt(), v.size), t.all(p))
        assertContentEquals(v, t.all(t.point(0)!!))
    }

    @Test fun beginsANewPartWhenTheClockStartsOver() {
        val t = Tape(dir, 1 shl 20, 5000)
        val wrap = (1L shl 33) / 90
        t.put(video(wrap - 2_000, 5)); assertEquals(4_900, t.end); assertNull(t.afterPart(0)) // the clock runs round every 26 hours
        t.put(video(500, 5)); t.finish()
        val second = t.afterPart(0)!!
        assertEquals(1, second.part); assertNull(t.afterPart(1))
        assertEquals(0, t.all(t.point(0)!!).size % 188); assertTrue(t.end in 9_000..10_000)
    }

    @Test fun keepsWhatIsBeingWatched() {
        val t = Tape(dir, 60_000, 5000)
        assertTrue(!t.put(video(0, 40))) // paused at the start: full, and nothing lost
        assertTrue(t.finished); assertEquals(0, t.start); assertTrue(t.all(t.point(0)!!).size in 50_000..60_000)
        val u = Tape(File(dir, "b").apply { mkdirs() }, 60_000, 5000); u.keepFrom = Long.MAX_VALUE
        assertTrue(u.put(video(0, 40))); assertTrue(u.start > 20_000); assertTrue(File(dir, "b").listFiles()!!.sumOf { it.length() } <= 60_000)
        assertFailsWith<IOException> { u.read(0, 0, ByteArray(10), 0, 10) }
    }

    private fun feed(answers: (String) -> ByteArray?, tape: Tape, best: Boolean = false, end: (IOException?) -> Unit = {}) {
        var asked = 0
        Feed("http://h/live/1.m3u8", { u -> if (asked++ > 60) throw IOException("enough"); Opened(ByteArrayInputStream(answers(u) ?: throw IOException("404")), u) }, tape::write, tape::breakHere, { e -> tape.finish(); end(e) }, { 2 }, best, {}).run()
    }

    @Test fun tapesHls() {
        val t = Tape(dir, 1 shl 20)
        var round = 0; val asked = ArrayList<String>()
        fun list(first: Int, n: Int) = ("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:$first\n" + (first until first + n).joinToString("") { "#EXTINF:4.0,\nseg$it.ts?x=1\n" }).toByteArray()
        var why: IOException? = null
        feed({ u ->
            asked += u
            when {
                u.endsWith("1.m3u8") -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n/hls/a.m3u8".toByteArray()
                u.endsWith("a.m3u8") -> when (round++) { 0 -> list(10, 5); 1 -> list(11, 5); 2 -> list(11, 5); 3 -> list(12, 5); else -> null }
                else -> Regex("seg(\\d+)").find(u)!!.groupValues[1].toInt().let { video(it * 4000L, 4) }
            }
        }, t) { why = it }
        assertEquals((12..16).map { "http://h/hls/seg$it.ts?x=1" }, asked.filter { "seg" in it })
        assertNotNull(why); assertNull(t.afterPart(0)); assertEquals(19_900, t.end)
    }

    @Test fun leavesOtherKindsToThePlayer() {
        listOf(
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nb.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts",
            "#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:4,\na.m4s", "<html>not found</html>",
        ).forEach { text -> var why: IOException? = null; feed({ text.toByteArray() }, Tape(dir, 1 shl 20)) { why = it }; assertTrue(why is NotTapeable, text) }
    }

    @Test fun recordsWithOneClock() {
        /** A bit of sound with a time, as it is spread over five bytes. */
        fun sound(ms: Long): ByteArray { val t = (ms * 90) and ((1L shl 33) - 1); return packet(0x102, true, body = bytes(0, 0, 1, 0xc0, 0, 0, 0x80, 0x80, 5, (0x21 or (t shr 30 shl 1).toInt()), (t shr 22).toInt(), ((t shr 14) or 1).toInt(), (t shr 7).toInt(), ((t shl 1) or 1).toInt())) }
        fun part(from: Long) = (0 until 40).fold(pat + pmt) { a, k -> a + packet(0x101, true, from + k * 100L, k % 10 == 0) + sound(from + k * 100L + 500) }
        val file = File(dir, "r.ts"); val r = TsFile(file)
        val wrap = (1L shl 33) / 90
        listOf(part(wrap - 1000), part(77_000), part(5_000)).forEachIndexed { i, b -> if (i == 2) r.breakHere(); b.toList().chunked(1000).forEach { r.write(it.toByteArray(), it.size) } }
        r.close(); r.write(pat, 188)
        val b = file.readBytes(); assertEquals(b.size.toLong(), r.size); assertEquals(3 * 82 * 188, b.size)
        val times = b.indices.step(188).filter { b[it + 2].toInt() == 2 }.map { o ->
            val v = { k: Int -> b[o + 13 + k].toLong() and 0xff }
            ((v(0) shr 1 and 7 shl 30) or (v(1) shl 22) or (v(2) shr 1 shl 15) or (v(3) shl 7) or (v(4) shr 1)) / 90 }
        assertEquals(1500, times.first()); assertEquals(120, times.size)
        assertTrue(times.zipWithNext().all { (x, y) -> y - x in 99..700 }, "$times"); assertTrue(r.length in 13_000..14_000)
    }

    @Test fun takesTheBestForARecording() {
        val asked = ArrayList<String>(); val t = Tape(dir, 1 shl 20)
        feed({ u -> asked += u; if (u.endsWith("1.m3u8")) "#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9,BANDWIDTH=10\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=200\nb.m3u8".toByteArray() else null }, t, true)
        assertEquals("http://h/live/b.m3u8", asked[1])
    }

    @Test fun findsRates() {
        fun times(rate: Double) = List(100) { (it * 1_000_000 / rate).toLong() }
        assertEquals(23.976f, pictureRate(times(24000 / 1001.0))); assertEquals(24f, pictureRate(times(24.0))); assertEquals(50f, pictureRate(times(50.0))); assertEquals(0f, pictureRate(times(50.0).take(10)))
        val tv = listOf(23.976f, 24f, 50f, 59.94f, 60f)
        assertEquals(50f, bestRefreshRate(25f, tv, 60f)); assertEquals(23.976f, bestRefreshRate(23.976f, tv, 60f)); assertEquals(59.94f, bestRefreshRate(29.97f, tv, 60f))
        assertNull(bestRefreshRate(30f, tv, 60f)); assertNull(bestRefreshRate(25f, listOf(60f), 60f)); assertNull(bestRefreshRate(0f, tv, 60f)); assertNull(bestRefreshRate(25f, tv, 50f))
    }

    /** Loudness in decibels of the last second, after [seconds] of a tone. */
    private fun level(l: Leveler, loud: Double, seconds: Int): Double {
        val n = 48_000 * seconds; val a = ByteBuffer.allocate(n * 4).order(ByteOrder.nativeOrder()); val b = ByteBuffer.allocate(n * 4).order(ByteOrder.nativeOrder())
        repeat(n) { val v = (sin(it * 2 * PI * 440 / 48_000) * loud * 32767).toInt().toShort(); a.putShort(v); a.putShort(v) }
        a.flip(); l.process(a, b); b.flip()
        var s = 0.0; var top = 0; repeat(n * 2) { i -> val v = b.getShort(); top = maxOf(top, kotlin.math.abs(v.toInt())); if (i >= (n - 48_000) * 2) s += (v / 32768.0) * (v / 32768.0) }
        assertTrue(top <= 32000, "clipped at $top"); return 10 * log10(s / 96_000)
    }

    @Test fun bringsChannelsToOneLoudness() {
        val quiet = Leveler(48_000, 2, null); val loud = Leveler(48_000, 2, null)
        assertEquals(-20.0, level(quiet, 0.05, 12), 1.5); assertEquals(-20.0, level(loud, 0.5, 12), 1.5)
        assertEquals(-20.0, level(Leveler(48_000, 2, quiet.gain), 0.05, 1), 1.5) // known from the last time
        val g = quiet.gain; level(quiet, 0.0, 5); assertEquals(g, quiet.gain) // silence is not made louder
    }
}

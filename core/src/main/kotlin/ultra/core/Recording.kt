package ultra.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.serialization.Serializable

/** A channel that was recorded, or is being recorded while [end] is 0. */
@Serializable
data class Recorded(
    val id: String, val source: String, val channel: Item, val title: String, val about: String = "",
    val start: Long, val end: Long = 0, val size: Long = 0, val problem: String = "",
)

/**
 * Writes MPEG-TS to a file and gives it one clock from beginning to end. A live stream's clock starts anywhere,
 * and starts over when the channel or the connection does, and then a player could not find its way in the file.
 */
class TsFile(file: File) : Closeable {
    private val out: OutputStream = file.outputStream().buffered(1 shl 17)
    private val rest = ByteArray(SIZE); private var restSize = 0
    private var clockPid = -1
    /** What is added to every time, once the first clock was seen. */
    private var shift = 0L
    private var clock = -1L
    private var latest = START
    /** Packets that came before the first clock of a part. */
    private val waiting = java.io.ByteArrayOutputStream()
    private var closed = false
    @Volatile var size = 0L; private set
    /** How much was recorded, in milliseconds. */
    @Volatile var length = 0L; private set

    fun write(b: ByteArray, count: Int) = synchronized(this) {
        if (closed) return@synchronized
        var i = 0
        while (i < count) {
            if (restSize == 0 && b[i] != SYNC) { i++; continue }
            val n = minOf(SIZE - restSize, count - i)
            System.arraycopy(b, i, rest, restSize, n); restSize += n; i += n
            if (restSize == SIZE) { restSize = 0; packet(rest) }
        }
    }

    /** What comes next does not follow on. */
    fun breakHere() = synchronized(this) { restSize = 0; if (clock >= 0) restart() }

    private fun restart() { clock = -1; clockPid = -1; waiting.reset() }

    private fun packet(p: ByteArray) {
        val pid = (p[1].toInt() and 0x1f shl 8) or (p[2].toInt() and 0xff)
        val extra = p[3].toInt() and 0x20 != 0 && p[4].toInt() and 0xff >= 7
        if (extra && p[5].toInt() and 0x10 != 0 && (clockPid < 0 || pid == clockPid)) {
            val c = (p[6].toLong() and 0xff shl 25) or (p[7].toLong() and 0xff shl 17) or (p[8].toLong() and 0xff shl 9) or (p[9].toLong() and 0xff shl 1) or (p[10].toLong() and 0xff shr 7)
            if (clock >= 0) ((c - clock).let { if (it < -HALF) it + WRAP else it }).let { step -> if (step < 0 || step > 5 * 90_000) restart() }
            if (clock < 0) {
                clockPid = pid
                shift = (latest - c) and MASK
                clock = c
                val early = waiting.toByteArray(); waiting.reset()
                for (k in early.indices step SIZE) put(early.copyOfRange(k, k + SIZE))
            }
            clock = c
        }
        if (clock < 0) { if (waiting.size() < MOST) waiting.write(p); return }
        put(p)
    }

    private fun put(p: ByteArray) {
        var at = 4
        if (p[3].toInt() and 0x20 != 0) {
            val n = p[4].toInt() and 0xff
            if (n >= 7 && p[5].toInt() and 0x10 != 0) {
                val c = ((p[6].toLong() and 0xff shl 25) or (p[7].toLong() and 0xff shl 17) or (p[8].toLong() and 0xff shl 9) or (p[9].toLong() and 0xff shl 1) or (p[10].toLong() and 0xff shr 7)).plus(shift) and MASK
                p[6] = (c shr 25).toByte(); p[7] = (c shr 17).toByte(); p[8] = (c shr 9).toByte(); p[9] = (c shr 1).toByte()
                p[10] = ((c and 1 shl 7).toInt() or (p[10].toInt() and 0x7f)).toByte()
                seen(c)
            }
            at += 1 + n
        }
        // The start of a picture or a bit of sound has its own times: 00 00 01, kind, length, flags. Only these kinds do.
        if (p[1].toInt() and 0x40 != 0 && p[3].toInt() and 0xd0 == 0x10 && at + 14 <= SIZE && p[at].toInt() == 0 && p[at + 1].toInt() == 0 && p[at + 2].toInt() == 1) {
            val kind = p[at + 3].toInt() and 0xff
            if (kind == 0xbd || kind >= 0xc0 && kind !in NO_TIMES) {
                val flags = p[at + 7].toInt() and 0xc0
                if (flags and 0x80 != 0) seen(move(p, at + 9))
                if (flags == 0xc0 && at + 19 <= SIZE) move(p, at + 14)
            }
        }
        out.write(p); size += SIZE
    }

    private fun seen(t: Long) { if (t > latest && t - latest < HALF) { latest = t; length = (t - START) / 90 } }

    /** Moves the time that is spread over five bytes, and gives the new one. */
    private fun move(p: ByteArray, i: Int): Long {
        fun b(k: Int) = p[i + k].toLong() and 0xff
        val t = ((b(0) shr 1 and 7 shl 30) or (b(1) shl 22) or (b(2) shr 1 shl 15) or (b(3) shl 7) or (b(4) shr 1)).plus(shift) and MASK
        p[i] = ((b(0) and 0xf1) or (t shr 30 shl 1)).toByte(); p[i + 1] = (t shr 22).toByte()
        p[i + 2] = ((t shr 15 and 0x7f shl 1) or 1).toByte(); p[i + 3] = (t shr 7).toByte(); p[i + 4] = ((t and 0x7f shl 1) or 1).toByte()
        return t
    }

    override fun close() = synchronized(this) { if (!closed) { closed = true; try { out.close() } catch (_: IOException) { } } }

    private companion object {
        const val SIZE = Tape.PACKET
        const val SYNC: Byte = 0x47
        const val WRAP = 1L shl 33
        const val HALF = WRAP / 2
        const val MASK = WRAP - 1
        const val START = 90_000L
        const val MOST = SIZE * 2000
        val NO_TIMES = setOf(0xf0, 0xf1, 0xf2, 0xf8, 0xff)
    }
}

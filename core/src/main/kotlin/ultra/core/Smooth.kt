package ultra.core

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pictures per second, from the times of the pictures in microseconds. 0 when it can't be told. */
fun pictureRate(times: List<Long>): Float {
    val steps = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 0 }
    if (steps.size < 20) return 0f
    val middle = steps.sorted()[steps.size / 2]
    val even = steps.filter { abs(it - middle) < middle * 0.3 }
    if (even.size < steps.size * 0.8) return 0f
    val rate = 1_000_000f / even.average().toFloat()
    return listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f).minBy { abs(it - rate) }.takeIf { abs(it - rate) < it * 0.01f } ?: 0f
}

/**
 * Which of a screen's [rates] shows a video of [video] pictures per second evenly, or null when none does or [current] already does.
 * Each picture then stays for the same number of refreshes.
 */
fun bestRefreshRate(video: Float, rates: List<Float>, current: Float): Float? {
    if (video <= 0) return null
    fun off(r: Float): Float { val times = (r / video).roundToInt(); return if (times < 1) 1f else abs(r / video - times) / times }
    if (off(current) < 0.0005f) return null
    val best = rates.filter { off(it) < 0.002f }.ifEmpty { return null }
    if (best.minOf(::off) >= off(current)) return null
    // As exact as possible, and then the fastest, which also keeps menus smooth.
    val exact = best.minOf(::off)
    return best.filter { off(it) <= exact + 0.0003f }.maxOrNull()
}

/** Brings channels to about the same loudness: slowly, so that a quiet scene stays quiet, and without clipping. For 16 bit sound. */
class Leveler(private val rate: Int, private val channels: Int, start: Float?) {
    /** In decibels. */
    var gain = start ?: 0f; private set
    private var known = start != null
    private var energy = 0.0; private var weight = 0.0
    private var sum = 0.0; private var count = 0
    private val block = rate / 10
    private var limit = 1f
    private val back = 1f / (rate * 0.15f)
    private var factor = db(gain)
    private var target = factor

    private fun db(v: Float) = 10f.pow(v / 20)

    fun process(input: ByteBuffer, output: ByteBuffer) {
        val frame = FloatArray(channels)
        while (input.remaining() >= channels * 2) {
            var peak = 0f
            for (c in 0 until channels) { val x = input.getShort() / 32768f; frame[c] = x; sum += (x * x).toDouble() / channels; if (abs(x) > peak) peak = abs(x) }
            if (++count == block) measure()
            factor += (target - factor) * 0.0005f
            val high = peak * factor
            limit = if (high * limit > CEILING) CEILING / high else minOf(1f, limit + (1 - limit) * back)
            val f = factor * limit
            for (c in 0 until channels) output.putShort((frame[c] * f * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
    }

    private fun measure() {
        val e = sum / count; sum = 0.0; count = 0
        if (e < SILENCE) return
        // An average of about the last ten seconds.
        energy = energy * 0.99 + e; weight = weight * 0.99 + 1
        val want = (TARGET - 10 * log10(energy / weight).toFloat()).coerceIn(-12f, 10f)
        // Quick while a new channel is being learnt, then 1 decibel a second.
        val step = if (!known && weight < 20) 1.5f else 0.1f
        gain += (want - gain).coerceIn(-step, step)
        target = db(gain)
    }

    private companion object { const val TARGET = -20f; const val CEILING = 0.95f; const val SILENCE = 1e-5 }
}

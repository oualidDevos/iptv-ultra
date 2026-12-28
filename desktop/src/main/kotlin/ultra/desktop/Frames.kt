package ultra.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.sun.jna.Memory
import com.sun.jna.Pointer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.Managed

/** How the picture fills the space it has. */
enum class Fit { WHOLE, FILL, STRETCH }

/**
 * The pictures of the video, on their way from libVLC to the screen. They are drawn like everything else,
 * so that buttons and lists can lie on top of them.
 */
class Frames {
    private class Buffers(val width: Int, val height: Int) {
        val pitch = (width * 4 + 63) / 64 * 64
        val all = List(COUNT) { buffer(pitch.toLong() * height) as Memory }
    }

    private class Owner(val memory: Memory) : Managed(Pointer.nativeValue(memory), 0, false)

    private var buffers: Buffers? = null
        set(value) { if (field != null) { old += field!!; while (old.size > 2) old.removeFirst() }; field = value }
    /** Pictures of the video before may still be on their way to the screen, so their memory stays for a while. */
    private val old = ArrayDeque<Buffers>()
    private var writing = -1
    private var latest = -1
    /** What was drawn last, which the graphics card may still be reading. */
    private val shown = ArrayDeque<Int>()
    private val images = ArrayDeque<Image>()

    /** Counts the pictures, so that each new one is drawn. */
    var count by mutableIntStateOf(0); private set
    /** The width by the height as it is meant to be seen, or 0 to take the pixels as square. */
    var ratio by mutableFloatStateOf(0f)

    @Volatile var total = 0L; private set
    val size: Pair<Int, Int>? get() = synchronized(this) { buffers?.let { it.width to it.height } }

    // libVLC calls these from its own thread. They are kept in fields, since libVLC doesn't keep Java objects alive.

    internal val setup = LibVlc.Setup { _, chroma, width, height, pitches, lines ->
        val w = width.getInt(0)
        // Decoders add lines below a wide picture. libVLC stretches it to the size given here, so leave them out to keep it sharp.
        val h = height.getInt(0).let { h -> if (h - w * 9 / 16 in 1..40) w * 9 / 16 else h }
        // More than this can't be told apart on most screens, and costs a lot to move around.
        val scale = minOf(1f, 2560f / w, 1440f / h)
        val b = Buffers(((w * scale).toInt() / 2 * 2).coerceAtLeast(2), ((h * scale).toInt() / 2 * 2).coerceAtLeast(2))
        chroma.write(0, "RV32".toByteArray(), 0, 4)
        width.setInt(0, b.width); height.setInt(0, b.height)
        pitches.setInt(0, b.pitch); lines.setInt(0, b.height)
        synchronized(this) { buffers = b; writing = -1; latest = -1; shown.clear() }
        1
    }.stayAttached()

    internal val cleanup = LibVlc.Cleanup { }.stayAttached()

    internal val lock = LibVlc.Lock { _, planes ->
        synchronized(this) {
            val b = buffers!!
            writing = (0 until COUNT).first { it != latest && it !in shown }
            planes.setPointer(0, b.all[writing])
        }
        Pointer.createConstant(1)
    }.stayAttached()

    internal val unlock = LibVlc.Unlock { _, _, _ -> }.stayAttached()

    internal val display = LibVlc.Display { _, _ ->
        synchronized(this) { latest = writing }
        total++
        count++
    }.stayAttached()

    /** Forgets the last picture, for when another video starts. */
    fun clear() { synchronized(this) { buffers = null; latest = -1; shown.clear() }; ratio = 0f; count++ }

    /** The newest picture, without copying it. Only for the interface's thread. */
    internal fun image(): Image? = synchronized(this) {
        val b = buffers ?: return null
        if (latest < 0) return null
        if (shown.lastOrNull() != latest) {
            shown += latest
            while (shown.size > 2) shown.removeFirst()
            val m = b.all[latest]
            images += Image.makeRaster(ImageInfo(b.width, b.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), Data.makeWithoutCopy(Pointer.nativeValue(m), b.pitch * b.height, Owner(m)), b.pitch)
            while (images.size > 3) images.removeFirst().close()
        }
        images.lastOrNull()
    }

    private companion object { const val COUNT = 5 }
}

@Composable
fun Video(frames: Frames, fit: Fit, modifier: Modifier = Modifier) = Canvas(modifier.clipToBounds()) {
    if (frames.count < 0) return@Canvas // reading it here redraws this at each picture
    val image = frames.image() ?: return@Canvas
    val ratio = frames.ratio.takeIf { it > 0 } ?: (image.width.toFloat() / image.height)
    val tall = size.width / size.height > ratio
    val (w, h) = when {
        fit == Fit.STRETCH -> size.width to size.height
        (fit == Fit.WHOLE) == tall -> size.height * ratio to size.height
        else -> size.width to size.width / ratio
    }
    val x = (size.width - w) / 2; val y = (size.height - h) / 2
    drawIntoCanvas {
        it.nativeCanvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeXYWH(x, y, w, h), SamplingMode.LINEAR, null, true)
    }
}

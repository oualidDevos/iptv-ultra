package ultra.desktop

import com.sun.jna.Callback
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.io.IOException

val isMac = System.getProperty("os.name").startsWith("Mac")
val isWindows = System.getProperty("os.name").startsWith("Windows")

/** The few functions of libVLC 3 that the player uses. */
@Suppress("FunctionName")
internal interface LibVlc : Library {
    fun libvlc_new(count: Int, args: Array<String>): Pointer?
    fun libvlc_get_version(): String
    fun libvlc_media_new_location(vlc: Pointer, address: String): Pointer?
    fun libvlc_media_add_option(media: Pointer, option: String)
    fun libvlc_media_release(media: Pointer)
    fun libvlc_media_tracks_get(media: Pointer, tracks: PointerByReference): Int
    fun libvlc_media_tracks_release(tracks: Pointer, count: Int)
    fun libvlc_media_player_new(vlc: Pointer): Pointer?
    fun libvlc_media_player_release(player: Pointer)
    fun libvlc_media_player_set_media(player: Pointer, media: Pointer)
    fun libvlc_media_player_play(player: Pointer): Int
    fun libvlc_media_player_set_pause(player: Pointer, pause: Int)
    fun libvlc_media_player_stop(player: Pointer)
    fun libvlc_media_player_get_state(player: Pointer): Int
    fun libvlc_media_player_get_time(player: Pointer): Long
    fun libvlc_media_player_set_time(player: Pointer, time: Long)
    fun libvlc_media_player_get_length(player: Pointer): Long
    fun libvlc_media_player_is_seekable(player: Pointer): Int
    fun libvlc_media_player_set_rate(player: Pointer, rate: Float): Int
    fun libvlc_media_player_add_slave(player: Pointer, type: Int, address: String, select: Boolean): Int
    fun libvlc_audio_set_volume(player: Pointer, volume: Int): Int
    fun libvlc_audio_get_volume(player: Pointer): Int
    fun libvlc_audio_get_track(player: Pointer): Int
    fun libvlc_audio_set_track(player: Pointer, id: Int): Int
    fun libvlc_audio_get_track_description(player: Pointer): Pointer?
    fun libvlc_video_get_spu(player: Pointer): Int
    fun libvlc_video_set_spu(player: Pointer, id: Int): Int
    fun libvlc_video_get_spu_description(player: Pointer): Pointer?
    fun libvlc_video_set_spu_delay(player: Pointer, microseconds: Long): Int
    fun libvlc_track_description_list_release(list: Pointer)
    fun libvlc_video_set_callbacks(player: Pointer, lock: Lock, unlock: Unlock, display: Display, opaque: Pointer?)
    fun libvlc_video_set_format_callbacks(player: Pointer, setup: Setup, cleanup: Cleanup)

    fun interface Lock : Callback { fun invoke(opaque: Pointer?, planes: Pointer): Pointer? }
    fun interface Unlock : Callback { fun invoke(opaque: Pointer?, picture: Pointer?, planes: Pointer) }
    fun interface Display : Callback { fun invoke(opaque: Pointer?, picture: Pointer?) }
    fun interface Setup : Callback { fun invoke(opaque: Pointer?, chroma: Pointer, width: Pointer, height: Pointer, pitches: Pointer, lines: Pointer): Int }
    fun interface Cleanup : Callback { fun invoke(opaque: Pointer?) }
}

internal object Vlc {
    /** Loads libVLC the first time, which can take a few seconds. Never call it on the interface's thread. */
    val lib: LibVlc by lazy(::load)
    val instance: Pointer by lazy {
        val args = listOf("--quiet", "--no-osd", "--no-video-title-show", "--no-stats", "--no-lua", "--no-snapshot-preview", "--http-reconnect")
        lib.libvlc_new(args.size, args.toTypedArray()) ?: throw IOException(t("The video player could not start."))
    }

    /** The folder with libVLC that came with the app, or null when it runs from the source code. */
    private val folder: File? get() = System.getProperty("compose.application.resources.dir")?.let { File(it, "vlc") }?.takeIf { it.isDirectory }
        ?: System.getenv("ULTRA_VLC")?.let(::File)

    private fun load(): LibVlc {
        val f = folder
        val options = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
        if (f == null) return Native.load(if (isWindows) "libvlc" else "vlc", LibVlc::class.java, options)
        val (core, main) = when {
            isMac -> "lib/libvlccore.dylib" to "lib/libvlc.dylib"
            isWindows -> "libvlccore.dll" to "libvlc.dll"
            else -> "lib/libvlccore.so" to "lib/libvlc.so"
        }
        // Windows finds the plugins beside the library by itself.
        if (!isWindows) NativeLibrary.getProcess().getFunction("setenv").invokeInt(arrayOf("VLC_PLUGIN_PATH", File(f, "plugins").path, 1))
        NativeLibrary.getInstance(File(f, core).path)
        return Native.load(File(f, main).path, LibVlc::class.java, options)
    }
}

/** A sound track or a subtitle of the video. [language] is a code such as "fr" or "fre", when the file tells. */
data class Track(val id: Int, val name: String, val language: String)

/** What the file says about its picture. The shape of a pixel matters for older channels, which are stored narrower than they are shown. */
internal class Shape(val width: Int, val height: Int, val ratio: Float)

/** Reads the languages of the tracks and the shape of the picture. */
internal fun LibVlc.about(media: Pointer): Pair<Map<Int, String>, Shape?> {
    val out = PointerByReference()
    val n = libvlc_media_tracks_get(media, out)
    if (n <= 0) return emptyMap<Int, String>() to null
    val languages = HashMap<Int, String>()
    var shape: Shape? = null
    // libvlc_media_track_t as laid out on 64 bit systems.
    out.value.getPointerArray(0, n).forEach { p ->
        p.getPointer(40)?.let { languages[p.getInt(8)] = it.getString(0, "UTF-8") }
        if (p.getInt(12) == 1 && shape == null) p.getPointer(24)?.let { v ->
            val h = v.getInt(0); val w = v.getInt(4); val num = v.getInt(8); val den = v.getInt(12)
            if (w > 0 && h > 0) shape = Shape(w, h, w.toFloat() / h * if (num > 0 && den > 0) num.toFloat() / den else 1f)
        }
    }
    libvlc_media_tracks_release(out.value, n)
    return languages to shape
}

/** Reads one of libVLC's linked lists of tracks. */
internal fun LibVlc.tracks(list: Pointer?, languages: Map<Int, String>): List<Track> {
    val out = ArrayList<Track>()
    var p = list
    while (p != null) {
        val id = p.getInt(0)
        if (id >= 0) out += Track(id, p.getPointer(8)?.getString(0, "UTF-8").orEmpty(), languages[id].orEmpty())
        p = p.getPointer(16)
    }
    if (list != null) libvlc_track_description_list_release(list)
    return out
}

/** Keeps one thread of libVLC attached to Java, in place of attaching it again for each picture. */
internal fun <T : Callback> T.stayAttached(): T = also { Native.setCallbackThreadInitializer(it, CallbackThreadInitializer(true, false, "vlc-picture")) }

internal fun buffer(size: Long) = Memory(size + 64).align(64)

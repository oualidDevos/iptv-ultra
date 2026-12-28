package ultra.desktop

import java.io.File
import kotlin.system.exitProcess
import ultra.core.Item
import ultra.core.Kind

/**
 * Plays files without a window and says what came out: `--check FILE...`. The workflow runs this in the finished app,
 * since a library that is missing or refused by the system only shows there.
 */
internal fun check(args: Array<String>) {
    var ok = true
    val p = Player()
    p.choose(0)
    args.filter { it != "--check" }.forEach { a ->
        val began = System.nanoTime()
        fun ms() = (System.nanoTime() - began) / 1_000_000
        p.play(Item(a, a, if ("://" in a) a else File(a).absoluteFile.toURI().toASCIIString().replaceFirst("file:/", "file:///"), Kind.MOVIE))
        while (p.phase == Phase.LOADING && ms() < 60_000) Thread.sleep(20)
        val start = ms(); val first = p.frames.total
        Thread.sleep(2500)
        val shown = p.frames.total - first
        val good = p.phase != Phase.FAILED && shown > 20 && p.sounds.isNotEmpty()
        ok = ok && good
        println("${if (good) "OK" else "FAILED"} ${File(a).name}: ${p.phase}, started in $start ms, $shown pictures in ${ms() - start} ms, ${p.frames.size}, shape ${p.frames.ratio}, ${p.length} ms long, sound ${p.sounds.map { it.words() }}, subtitles ${p.subtitles.map { it.words() }} ${p.broken}")
        System.getenv("ULTRA_PICTURES")?.let { d -> p.frames.image()?.encodeToData()?.let { File(d, File(a).name + ".png").writeBytes(it.bytes) } }
        p.stop()
    }
    println("libVLC ${runCatching { Vlc.lib.libvlc_get_version() }.getOrElse { it }}, Java ${System.getProperty("java.version")}, ${System.getProperty("os.name")} ${System.getProperty("os.arch")}")
    p.quit()
    System.out.flush()
    exitProcess(if (ok) 0 else 1)
}

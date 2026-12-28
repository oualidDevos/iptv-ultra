package ultra.desktop

import com.sun.jna.Function

/** Keeps the screen on while something plays. */
object Awake {
    private var helper: Process? = null

    fun keep(on: Boolean) {
        runCatching {
            when {
                // Ends by itself when the app does.
                isMac -> { helper?.destroy(); helper = if (on) ProcessBuilder("/usr/bin/caffeinate", "-d", "-i", "-w", "${ProcessHandle.current().pid()}").start() else null }
                // It counts for the thread that asks, and this is always called on the interface's thread, which lives as long as the app.
                isWindows -> Function.getFunction("kernel32", "SetThreadExecutionState").invokeInt(arrayOf(if (on) CONTINUOUS or SYSTEM or DISPLAY else CONTINUOUS))
            }
        }
    }

    private const val CONTINUOUS = 0x80000000.toInt()
    private const val SYSTEM = 1
    private const val DISPLAY = 2
}

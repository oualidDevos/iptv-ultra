package ultra.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import ultra.core.*

/** Records live channels to files. A channel that is watched and recorded at once uses one connection for both. */
@OptIn(UnstableApi::class)
class Recorder(private val context: Context, private val scope: CoroutineScope) {
    private class Running(var tape: LiveTape, val file: TsFile, val until: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val dir by lazy { File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings").apply { mkdirs() } }
    private val index get() = File(dir, "list.json")
    private val running = HashMap<String, Running>()

    /** The newest first. Those with an [Recorded.end] of 0 are being recorded. */
    var all by mutableStateOf(emptyList<Recorded>()); private set
    val busy get() = all.filter { it.end == 0L }
    fun of(source: String, channel: String) = busy.firstOrNull { it.source == source && it.channel.id == channel }
    fun until(r: Recorded) = running[r.id]?.until?.takeIf { it < FOREVER }

    /** Where to say what went wrong. */
    var onProblem: (String) -> Unit = {}
    /** The stream of a channel that is being watched, to record it without a second connection. */
    var watched: (Item) -> LiveTape? = { null }

    private var loaded = false

    init { scope.launch { load() } }

    private suspend fun load() {
        val old = withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString(ListSerializer(Recorded.serializer()), index.readText()) }.getOrDefault(emptyList())
                .filter { file(it).exists() }
                // Cut off when the app or the device stopped.
                .map { if (it.end == 0L) it.copy(end = file(it).lastModified().coerceAtLeast(it.start), size = file(it).length()) else it }
        }
        all = (all + old).distinctBy { it.id }
        loaded = true
    }

    fun file(r: Recorded) = File(dir, "${r.id}.ts")

    /** A recording as something to play. */
    fun item(r: Recorded) = Item("rec|${r.id}", r.title, android.net.Uri.fromFile(file(r)).toString(), Kind.MOVIE, r.channel.name, r.channel.logo)

    /**
     * Records until [until]. [since] is the start of the programme: what was already watched of it is kept too.
     * Gives whether the channel that is being watched has to be opened again, to share its connection.
     */
    fun start(source: String, channel: Item, title: String, about: String, until: Long, since: Long? = null): Boolean {
        if (of(source, channel.id) != null || until <= System.currentTimeMillis()) return false
        if (dir.usableSpace < ROOM * 2) { onProblem(tr("There is too little room on this device to record.")); return false }
        val now = System.currentTimeMillis()
        val r = Recorded("$now-${channel.id.hashCode().toUInt()}", source, channel, title, about, now)
        val file = TsFile(file(r))
        val shared = watched(channel)?.takeIf { it.alive }
        val tape = shared ?: open(r, channel.url) ?: run { file.close(); file(r).delete(); onProblem(tr("There is too little room on this device to record.")); return false }
        running[r.id] = Running(tape, file, until)
        tape.record(file, since?.let { now - it }) { e -> scope.launch { ended(r.id, e) } }
        if (shared == null) tape.start()
        all = listOf(r) + all; save()
        try { context.startForegroundService(Intent(context, RecordService::class.java)) } catch (e: RuntimeException) { /* Android won't have it; the recording goes on as long as the app does. */ }
        scope.launch {
            while (r.id in running) {
                delay(1000)
                all = all.map { if (it.id == r.id) it.copy(size = file.size) else it }
                if (System.currentTimeMillis() >= until) stop(r.id)
                else if (dir.usableSpace < ROOM) { stop(r.id, tr("The device is full.")); onProblem(tr("The recording stopped: the device is full.")) }
            }
        }
        return shared == null
    }

    private fun open(r: Recorded, url: String): LiveTape? = LiveTape.begin(context, url, network(r.channel), SMALL, best = true)?.also { it.tape.keepFrom = Long.MAX_VALUE }

    /** The stream of a channel that is being recorded, to watch it without a second connection. */
    fun tape(channel: Item): LiveTape? = all.firstOrNull { it.end == 0L && it.channel.id == channel.id && it.channel.url == channel.url }?.let { running[it.id]?.tape }?.takeIf { it.alive }

    private fun ended(id: String, why: IOException?) {
        val x = running[id] ?: return
        val r = all.firstOrNull { it.id == id } ?: return
        if (x.file.size == 0L) {
            // Channels often come in two forms, of which a provider may offer only one.
            if (r.channel.fallbackUrl.isNotBlank() && x.tape.url != r.channel.fallbackUrl) {
                val next = open(r, r.channel.fallbackUrl)
                if (next != null) { x.tape = next; next.record(x.file, null) { e -> scope.launch { ended(id, e) } }; return next.start() }
            }
            stop(id)
            return onProblem(if (why is NotTapeable) tr("%s can't be recorded. Its stream is encrypted or of another kind.", r.channel.name) else tr("%s could not be recorded.", r.channel.name))
        }
        stop(id, tr("The channel broke off."))
        onProblem(tr("The recording of %s ended early.", r.channel.name))
    }

    /** Ends a recording and keeps it, unless nothing came in. */
    fun stop(id: String, problem: String = "") {
        val x = running.remove(id) ?: return
        x.tape.stopRecording(); x.file.close()
        val r = all.firstOrNull { it.id == id } ?: return
        all = if (x.file.size == 0L) { file(r).delete(); all - r } else all.map { if (it.id == id) it.copy(start = System.currentTimeMillis().let { now -> minOf(it.start, now - x.file.length) }, end = System.currentTimeMillis(), size = x.file.size, problem = problem) else it }
        save()
        if (running.isEmpty()) RecordService.current?.stopSelf()
    }

    fun delete(id: String) { stop(id); val r = all.firstOrNull { it.id == id } ?: return; all = all - r; scope.launch(Dispatchers.IO) { file(r).delete() }; save() }

    private fun save() {
        scope.launch {
            while (!loaded) delay(20)
            val text = json.encodeToString(ListSerializer(Recorded.serializer()), all)
            withContext(Dispatchers.IO) { synchronized(json) { runCatching { val f = File(dir, "list.new"); f.writeText(text); f.renameTo(index) } } }
        }
    }

    companion object {
        /** "Until I stop it" */
        const val FOREVER = Long.MAX_VALUE
        /** Left free on the device. */
        private const val ROOM = 300L shl 20
        private const val SMALL = 256L shl 20
    }
}

/** Keeps recordings going when the app is left or the screen goes off. */
class RecordService : Service() {
    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        current = this
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultra:record").apply { acquire(24 * 3_600_000L) }
        wifi = applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ultra:record")?.apply { acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val busy = (application as UltraApp).recorder.busy
        try { ServiceCompat.startForeground(this, ID, notification(busy), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) } catch (e: RuntimeException) { stopSelf() }
        if (busy.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    private fun notification(busy: List<Recorded>): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, tr("Recordings"), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle(tr("Recording"))
            .setContentText(busy.joinToString(", ") { it.channel.name }).setContentIntent(open).setOngoing(true).build()
    }

    override fun onDestroy() { current = null; awake?.takeIf { it.isHeld }?.release(); wifi?.takeIf { it.isHeld }?.release(); super.onDestroy() }

    companion object { var current: RecordService? = null; private const val ID = 22; private const val CHANNEL = "recordings" }
}

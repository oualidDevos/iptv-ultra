package ultra.app

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ultra.core.Item
import ultra.core.Kind

/** What is remembered with a download, so that it can be listed without the playlist. */
@Serializable
data class Saved(val item: Item, val under: String = "")

enum class DownloadStatus { WAITING, RUNNING, DONE, FAILED }

data class DownloadInfo(val key: String, val saved: Saved, val status: DownloadStatus, val percent: Int, val bytes: Long)

/** Films and episodes kept on the device. */
@OptIn(UnstableApi::class)
class Downloads(private val context: Context, private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true }
    private val database = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads"), NoOpCacheEvictor(), database)
    private val headers = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    private val network = ResolvingDataSource.Factory(
        DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000),
    ) { spec -> headers[spec.uri.toString()]?.let { spec.withAdditionalHeaders(it) } ?: spec }

    /**
     * One at a time, because many accounts allow a single connection. By default downloads wait until Android has
     * confirmed that the network reaches Google, which some networks never do, so only the number of tries limits them.
     */
    val manager = DownloadManager(context, database, cache, network, Executors.newFixedThreadPool(2)).apply {
        maxParallelDownloads = 1; requirements = Requirements(0); minRetryCount = 30
    }

    var all by mutableStateOf<Map<String, DownloadInfo>>(emptyMap()); private set

    init {
        manager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(m: DownloadManager, d: Download, e: Exception?) { info(d)?.let { all = all + (it.key to it) } }
            override fun onDownloadRemoved(m: DownloadManager, d: Download) { all = all - d.request.id }
        })
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                manager.downloadIndex.getDownloads().use { c -> buildList { while (c.moveToNext()) info(c.download)?.let(::add) } }
            }
            all = list.associateBy { it.key } + all
            // Goes on with what was cut off when the app was closed.
            if (list.any { it.status == DownloadStatus.WAITING || it.status == DownloadStatus.RUNNING }) runCatching { DownloadService.start(context, DownloadsService::class.java) }
        }
        scope.launch {
            while (true) {
                delay(1000)
                val running = manager.currentDownloads.mapNotNull(::info)
                if (running.isNotEmpty()) all = all + running.associateBy { it.key }
            }
        }
    }

    private fun info(d: Download): DownloadInfo? {
        val saved = runCatching { json.decodeFromString(Saved.serializer(), String(d.request.data)) }.getOrNull() ?: return null
        if (saved.item.headers.isNotEmpty()) headers[saved.item.url] = saved.item.headers
        val status = when (d.state) {
            Download.STATE_COMPLETED -> DownloadStatus.DONE
            Download.STATE_FAILED -> DownloadStatus.FAILED
            Download.STATE_DOWNLOADING -> DownloadStatus.RUNNING
            Download.STATE_REMOVING -> return null
            else -> DownloadStatus.WAITING
        }
        return DownloadInfo(d.request.id, saved, status, d.percentDownloaded.toInt().coerceIn(0, 100), d.bytesDownloaded)
    }

    /** Live channels have no end, and adaptive streams would be saved in every quality. */
    fun canSave(item: Item) = item.kind != Kind.LIVE && !Regex("""\.(m3u8|mpd)(\?|$)""").containsMatchIn(item.url) && item.url.startsWith("http")

    fun add(key: String, item: Item, under: String) {
        val saved = Saved(item, under)
        if (item.headers.isNotEmpty()) headers[item.url] = item.headers
        val request = DownloadRequest.Builder(key, Uri.parse(item.url)).setData(json.encodeToString(Saved.serializer(), saved).toByteArray()).build()
        DownloadService.sendAddDownload(context, DownloadsService::class.java, request, false)
    }

    fun remove(key: String) = DownloadService.sendRemoveDownload(context, DownloadsService::class.java, key, false)

    /** The address and the files of a finished download. */
    fun offline(key: String): Pair<String, DataSource.Factory>? = all[key]?.takeIf { it.status == DownloadStatus.DONE }?.let {
        it.saved.item.url to CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(network).setCacheWriteDataSinkFactory(null)
    }
}

/** Keeps downloads going when the app is left. */
@OptIn(UnstableApi::class)
class DownloadsService : DownloadService(ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL, R.string.downloads, 0) {
    override fun getDownloadManager() = (application as UltraApp).downloads.manager
    override fun getScheduler() = null
    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val name = downloads.firstOrNull { it.state == Download.STATE_DOWNLOADING }?.let { (application as UltraApp).downloads.all[it.request.id]?.saved?.item?.name }
        return DownloadNotificationHelper(this, CHANNEL).buildProgressNotification(this, R.drawable.ic_notify, open, name, downloads, notMetRequirements)
    }

    private companion object { const val ID = 21; const val CHANNEL = "downloads" }
}

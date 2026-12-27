package ultra.app

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.cast.Cast
import androidx.media3.cast.DefaultCastOptionsProvider
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/** Finds Chromecasts and connects to them. [Playback] then plays there instead of here. */
@OptIn(UnstableApi::class)
class Casting(private val context: Context) {
    /** False on devices without Google Play services, which can't cast. */
    var available by mutableStateOf(false); private set
    /** The name of the device that is connected, or null. */
    var device by mutableStateOf<String?>(null); private set
    var routes by mutableStateOf(emptyList<MediaRouter.RouteInfo>()); private set
    val relay = Relay()

    private var remote: RemoteCastPlayer? = null
    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(DefaultCastOptionsProvider.APP_ID_DEFAULT_RECEIVER_WITH_DRM)).build()

    // The phone passes the stream on, so it has to stay awake with its screen off.
    private val awake by lazy { context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IptvUltra:cast").apply { setReferenceCounted(false) } }
    @Suppress("DEPRECATION")
    private val wifi by lazy { context.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "IptvUltra:cast").apply { setReferenceCounted(false) } }

    fun start(onConnected: (Player) -> Unit, onGone: () -> Unit) {
        if (remote != null || GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return
        try {
            Cast.getSingletonInstance(context).initialize()
            remote = RemoteCastPlayer.Builder(context).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000).build().also { p ->
                p.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                    override fun onCastSessionAvailable() {
                        device = Cast.getSingletonInstance(context).currentCastSession?.castDevice?.friendlyName ?: "Chromecast"
                        hold(true); onConnected(p)
                    }
                    override fun onCastSessionUnavailable() { device = null; hold(false); onGone(); relay.stop() }
                })
            }
            available = true
        } catch (e: RuntimeException) { available = false }
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun hold(on: Boolean) { if (on) { awake.acquire(); wifi.acquire() } else { awake.release(); wifi.release() } }

    private val found = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
    }
    private fun list(r: MediaRouter) { routes = r.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) } }

    fun look() = MediaRouter.getInstance(context).let { it.addCallback(selector, found, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN); list(it) }
    fun stopLooking() = MediaRouter.getInstance(context).removeCallback(found)

    /** Selecting the route is what makes the Cast library connect. */
    fun connect(route: MediaRouter.RouteInfo) = route.select()
    fun disconnect() = Cast.getSingletonInstance(context).endCurrentSession(true)

    private val idleReason get() = Cast.getSingletonInstance(context).currentCastSession?.remoteMediaClient?.idleReason
    val finished get() = idleReason == MediaStatus.IDLE_REASON_FINISHED
    val failed get() = idleReason == MediaStatus.IDLE_REASON_ERROR
}

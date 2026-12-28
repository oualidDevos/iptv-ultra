package ultra.app

import android.app.PictureInPictureParams
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Kind
import ultra.core.bestRefreshRate

class MainActivity : ComponentActivity() {
    private val model get() = (application as UltraApp).model
    private val tv by lazy { getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION }
    private val canPip by lazy { !tv && packageManager.hasSystemFeature("android.software.picture_in_picture") }
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (!tv) model.playback.startCasting()
        if (savedInstanceState == null) openFrom(intent)
        setContent {
            CompositionLocalProvider(LocalTv provides tv) { Root(model, if (canPip) ::startPip else null) }
            val full = model.full && model.playback.item != null
            val playing = !model.playback.remote && (model.playback.status == Status.PLAYING || model.playback.status == Status.LOADING)
            LaunchedEffect(full) { fullScreen(full) }
            // A TV would otherwise go to its screen saver, and the channel would be let go.
            val paused = tv && model.playback.rewind != null && model.playback.status == Status.PAUSED
            LaunchedEffect(playing, paused) {
                if (playing || paused) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            val rate = model.playback.pictureRate
            LaunchedEffect(full, rate, model.user.matchRate) { if (tv) matchScreen(if (full && model.user.matchRate) rate else 0f) }
            LaunchedEffect(full, playing) {
                if (canPip && Build.VERSION.SDK_INT >= 31) setPictureInPictureParams(pipParams().setAutoEnterEnabled(full && playing).build())
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); openFrom(intent) }
    private fun openFrom(i: Intent?) {
        i?.getStringExtra(EXTRA_REMINDER)?.let(model::watchReminder)
        i?.data?.takeIf { it.scheme == "iptvultra" && it.host == "copy" }?.getQueryParameter("to")?.let(model::offerCopy)
        i?.data?.takeIf { it.scheme == "iptvultra" && it.host == "remote" }?.let { d -> model.offerRemote(d.getQueryParameter("to").orEmpty(), d.getQueryParameter("key").orEmpty()) }
    }

    /** The volume buttons of the phone change the volume of the TV while the remote is on screen. */
    private fun tvVolume(code: Int): String? {
        val control = (application as UltraApp).control
        if (tv || !model.openRemote || control.view?.volume != true) return null
        return when (code) { KeyEvent.KEYCODE_VOLUME_UP -> "up"; KeyEvent.KEYCODE_VOLUME_DOWN -> "down"; else -> null }
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean { (application as UltraApp).control.send("volume", tvVolume(code) ?: return super.onKeyDown(code, e)); return true }
    override fun onKeyUp(code: Int, e: KeyEvent) = tvVolume(code) != null || super.onKeyUp(code, e)

    private fun fullScreen(on: Boolean) {
        if (!tv) requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** Shows video evenly, by switching the TV to a rate that fits. 0 goes back to the usual one. */
    @Suppress("DEPRECATION") // Context.getDisplay needs Android 11
    private fun matchScreen(video: Float) {
        val now = windowManager.defaultDisplay
        val id = if (video <= 0) 0 else {
            val mode = now.mode
            val same = now.supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
            val best = bestRefreshRate(video, same.map { it.refreshRate }, mode.refreshRate) ?: return
            same.first { it.refreshRate == best }.modeId
        }
        if (window.attributes.preferredDisplayModeId != id) window.attributes = window.attributes.apply { preferredDisplayModeId = id }
    }

    private fun pipParams() = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
    private fun startPip() { model.full = true; enterPictureInPictureMode(pipParams().build()) }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12 and later enter by themselves.
        if (canPip && Build.VERSION.SDK_INT < 31 && model.full && !model.playback.remote && model.playback.status == Status.PLAYING) startPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        model.pip = isInPictureInPictureMode
        // Closing the small window means stop watching; going back to the app keeps the activity started.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.playback.player.pause()
    }

    override fun onStart() {
        super.onStart()
        (application as UltraApp).visible = true
        model.lookForUpdate()
        if (tv) lifecycleScope.launch { while (!model.ready) delay(50); if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) (application as UltraApp).host.show(true) }
        else (application as UltraApp).let { it.sync.show(true, it.scope) }
        model.cameBack()
        // Being connected is what lets the service show media controls and keep playing after the app is left.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        super.onStop()
        (application as UltraApp).visible = false
        val p = model.playback
        p.savePosition()
        (application as UltraApp).let { if (tv) it.host.show(false) else it.sync.show(false, it.scope) }
        model.left()
        if (tv && p.item?.kind == Kind.LIVE) p.stop().also { model.full = false }
        else if (tv || !model.user.keepPlayingInBackground && !p.remote) p.player.pause()
        controller?.let(MediaController::releaseFuture)
        controller = null
    }
}

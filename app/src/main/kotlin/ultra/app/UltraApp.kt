package ultra.app

import android.app.ActivityManager
import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.bitmapFactoryMaxParallelism
import coil3.memory.MemoryCache
import coil3.request.allowRgb565
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class UltraApp : Application(), SingletonImageLoader.Factory {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store by lazy { Store(this) }
    val casting by lazy { Casting(this) }
    val downloads by lazy { Downloads(this, scope) }
    val reminders by lazy { Reminders(this) }
    val recorder: Recorder by lazy { Recorder(this, scope) }
    val playback by lazy { Playback(this, scope, casting).also { p -> p.recorded = recorder::tape; recorder.watched = p::tapeOf } }
    /** Whether [model] is there, which is then the only one to change what is kept. */
    var started = false; private set
    val model by lazy { started = true; Model(store, playback, downloads, reminders, recorder, scope) }
    val host by lazy { RemoteHost(this, model, scope) }
    val line by lazy { TvLine(this) }
    val control by lazy { RemoteControl(model, line) }
    val sync by lazy { PhoneSync(this) }

    /** Pictures are kept smaller in memory, and fewer are unpacked at once, so that a TV has room and time left for moving around. */
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val weak = getSystemService(ActivityManager::class.java).let { it.isLowRamDevice || it.memoryClass <= 256 } || getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        return ImageLoader.Builder(context).memoryCache { MemoryCache.Builder().maxSizePercent(context, if (weak) 0.15 else 0.25).build() }
            .apply { if (weak) allowRgb565(true).bitmapFactoryMaxParallelism(2) }.build()
    }

    /** Whether the app is on screen. */
    var visible = false
}

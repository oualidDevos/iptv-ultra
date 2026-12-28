package ultra.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class UltraApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store by lazy { Store(this) }
    val casting by lazy { Casting(this) }
    val downloads by lazy { Downloads(this, scope) }
    val reminders by lazy { Reminders(this) }
    val recorder: Recorder by lazy { Recorder(this, scope) }
    val playback by lazy { Playback(this, scope, casting).also { p -> p.recorded = recorder::tape; recorder.watched = p::tapeOf } }
    val model by lazy { Model(store, playback, downloads, reminders, recorder, scope) }

    /** Whether the app is on screen. */
    var visible = false
}

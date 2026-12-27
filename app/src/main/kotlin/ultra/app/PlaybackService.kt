package ultra.app

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Lets sound go on with the screen off, and shows the system's media controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val playback = (application as UltraApp).playback
        session = MediaSession.Builder(this, playback.player).setSessionActivity(open).build()
        playback.onPlayer = { session?.player = it }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        (application as UltraApp).playback.stop()
        stopSelf()
    }

    override fun onDestroy() {
        (application as UltraApp).playback.onPlayer = {}
        session?.release()
        session = null
        super.onDestroy()
    }
}

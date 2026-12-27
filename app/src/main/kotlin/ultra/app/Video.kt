package ultra.app

import androidx.annotation.OptIn
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

/** The picture and its subtitles. The controls around it are the app's own. */
@OptIn(UnstableApi::class)
@Composable
fun Video(p: Playback, modifier: Modifier = Modifier, resize: Int = 0, subtitles: Int = 1, box: Boolean = false) = AndroidView(
    factory = { c ->
        PlayerView(c).apply {
            useController = false
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setShutterBackgroundColor(Color.BLACK)
            subtitleView?.setApplyEmbeddedStyles(false)
        }
    },
    modifier = modifier,
    update = {
        // A Chromecast shows the picture itself.
        it.player = if (p.remote) null else p.player
        it.subtitleView?.setStyle(CaptionStyleCompat(Color.WHITE, if (box) 0xC0000000.toInt() else 0, 0, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
        it.resizeMode = resize;         it.subtitleView?.visibility = if (subtitles < 0) android.view.View.GONE else android.view.View.VISIBLE
        it.subtitleView?.setFractionalTextSize(0.0533f * floatArrayOf(0.75f, 1f, 1.45f)[subtitles.coerceIn(0, 2)])
    },
    onRelease = { it.player = null },
)

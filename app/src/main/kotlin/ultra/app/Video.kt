package ultra.app

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/** The picture and its subtitles. The controls around it are the app's own. */
@OptIn(UnstableApi::class)
@Composable
fun Video(p: Playback, modifier: Modifier = Modifier, resize: Int = 0, subtitles: Int = 1) = AndroidView(
    factory = { c ->
        PlayerView(c).apply {
            useController = false
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            player = p.player
        }
    },
    modifier = modifier,
    update = { it.resizeMode = resize; it.subtitleView?.setFractionalTextSize(0.0533f * floatArrayOf(0.75f, 1f, 1.45f)[subtitles.coerceIn(0, 2)]) },
    onRelease = { it.player = null },
)

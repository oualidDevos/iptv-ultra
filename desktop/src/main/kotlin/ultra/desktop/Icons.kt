package ultra.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The same drawings as in the Android app. */
internal object Icons {
    private fun line(d: String, filled: Boolean = false, mirror: Boolean = false) = ImageVector.Builder(autoMirror = mirror, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            addPathNodes(d), fill = if (filled) SolidColor(Color.White) else null, stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()

    private const val STAR = "M12 3.4l2.6 5.5 6 0.8-4.4 4.2 1.1 6L12 17l-5.3 2.9 1.1-6L3.4 9.7l6-0.8z"
    val Home = line("M4 11l8-7 8 7 M6.5 9v11h11V9")
    val Tv = line("M3 5h18v12H3z M8 21h8")
    val Guide = line("M4 5h16 M4 12h8 M16 12h4 M4 19h4 M12 19h8")
    val Film = line("M4 4h16v16H4z M9 4v16 M15 4v16 M4 9h5 M4 15h5 M15 9h5 M15 15h5")
    val Series = line("M7 3h14v12H7z M3 8v12h14")
    val Search = line("M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13z M15.5 15.5L21 21")
    val Settings = line("M4 7h9 M18 7h2 M15.5 4.5v5 M4 17h3 M12 17h8 M9.5 14.5v5")
    val Star = line(STAR)
    val StarOn = line(STAR, true)
    val Play = line("M7 4.5l12 7.5-12 7.5z", true)
    val Pause = line("M8 5v14 M16 5v14")
    val Next = line("M6 5l9 7-9 7z M18.5 5v14", true)
    val Previous = line("M18 5l-9 7 9 7z M5.5 5v14", true)
    val Back10 = line("M12 5a8 8 0 1 1-7.5 5.2 M12.6 1.9L9.3 5l3.3 3.1")
    val Forward10 = line("M12 5a8 8 0 1 0 7.5 5.2 M11.4 1.9L14.7 5l-3.3 3.1")
    val Info = line("M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z M12 11v5 M12 7.8v0.1")
    val More = line("M4.6 12h0.8 M11.6 12h0.8 M18.6 12h0.8")
    val Sort = line("M4 6h13 M4 12h9 M4 18h5 M18 10v9 M15 16l3 3 3-3")
    val Replay = line("M4 12a8 8 0 1 0 2.3-5.6 M4 3v5h5 M12 8v4.5l3 2")
    val Audio = line("M4 9.5v5h4l5 4v-13l-5 4z M16.5 9a4.2 4.2 0 0 1 0 6 M19 6.5a7.8 7.8 0 0 1 0 11")
    val Subtitles = line("M3 5h18v14H3z M7 12h4 M14 12h3 M7 15.5h7")
    val Shape = line("M3 6h18v12H3z M7 12v-2.5h2.5 M17 12v2.5h-2.5")
    val Pip = line("M3 5h18v14H3z M12 12h6v4h-6z")
    val Record = line("M12 6.5a5.5 5.5 0 1 0 0 11a5.5 5.5 0 1 0 0-11z", true)
    val Back = line("M15 5l-7 7 7 7", mirror = true)
    val Download = line("M12 4v11 M7 10.5l5 5 5-5 M5 20h14")
    val Bell = line("M6 16.5v-5a6 6 0 0 1 12 0v5l1.5 1.5h-15z M10.5 21h3")
    val Cast = line("M3 8V5h18v14h-7 M3 11.5a7.5 7.5 0 0 1 7.5 7.5 M3 15a4 4 0 0 1 4 4 M3 18.6v0.4")
    val Lock = line("M6 11h12v9H6z M8.5 11V7.5a3.5 3.5 0 0 1 7 0V11")
    val Mic = line("M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3z M5.5 11a6.5 6.5 0 0 0 13 0 M12 17.5V21")
    val Plus = line("M12 5v14 M5 12h14")
    val Close = line("M6 6l12 12 M18 6L6 18")
    val Refresh = line("M20 12a8 8 0 1 1-2.3-5.6 M20 3v5h-5")
    val Full = line("M4 9V4h5 M20 9V4h-5 M4 15v5h5 M20 15v5h-5")
    val Channels = line("M4 6h16 M4 12h16 M4 18h10")
    val Swap = line("M7 4L3 8l4 4 M3 8h14 M17 12l4 4-4 4 M21 16H7")
    val Eye = line("M2 12c2.5-4.5 6-6.5 10-6.5s7.500 2 10 6.500c-2.500 4.500-6 6.500-10 6.500s-7.500-2-10-6.500z M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z")
    val Check = line("M5 12.5l4.5 4.5L19 7.5")
    val Muted = line("M4 9.5v5h4l5 4v-13l-5 4z M17 9.5l5 5 M22 9.5l-5 5")
    val Note = line("M9 17.5V5l10-2v12.5 M9 17.5a2.8 2.3 0 1 1-5.6 0a2.8 2.3 0 1 1 5.6 0z M19 15.500a2.800 2.300 0 1 1-5.600 0a2.800 2.300 0 1 1 5.600 0z")
    val Small = line("M9 4v5H4 M15 4v5h5 M9 20v-5H4 M15 20v-5h5")
}

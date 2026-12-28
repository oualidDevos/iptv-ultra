package ultra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ultra.core.*

private val hiddenCursor by lazy {
    PointerIcon(java.awt.Toolkit.getDefaultToolkit().createCustomCursor(java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB), java.awt.Point(0, 0), "none"))
}

private enum class Ask { SOUND, SUBTITLES, SHAPE, SPEED }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlayerScreen(m: Model) {
    val item = m.playing ?: return
    val p = m.player
    val live = item.kind == Kind.LIVE
    var moved by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var over by remember { mutableStateOf(false) }
    LaunchedEffect(moved, item.id, p.phase, over, ask) {
        visible = true
        if (p.phase == Phase.PLAYING && !over && ask == null) { delay(3000); visible = false }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onPointerEvent(PointerEventType.Move) { moved++ }
            .onPointerEvent(PointerEventType.Scroll) { e -> val y = e.changes.first().scrollDelta.y; if (y != 0f) { moved++; p.choose(p.volume - if (y > 0) 3 else -3) } }
            .pointerHoverIcon(if (visible) PointerIcon.Default else hiddenCursor),
        Alignment.Center,
    ) {
        Video(p.frames, Fit.entries[m.local.fit], Modifier.fillMaxSize().pointerInput(live) { detectTapGestures(onDoubleTap = { m.full = !m.full }, onTap = { if (!live) p.toggle() else moved++ }) })
        Status(m)
        // The time runs from left to right in every language.
        if (visible) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xD0000000), Color.Transparent))).padding(16.dp, 12.dp, 16.dp, 34.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                IconPress(Icons.Back, t("Back"), size = 42.dp, over = glass, keys = false) { m.leave() }
                Column(Modifier.weight(1f)) {
                    T(item.name, size = 19.sp, bold = true, lines = 1)
                    val under = if (live) m.programme(item)?.let { "${it.title}   ${clock(it.start)} - ${clock(it.end)}" } else m.seriesOf(item)?.name
                    if (!under.isNullOrBlank()) T(under, dim = true, lines = 1)
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().onPointerEvent(PointerEventType.Enter) { over = true }.onPointerEvent(PointerEventType.Exit) { over = false }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE0000000)))).padding(16.dp, 34.dp, 16.dp, 12.dp),
                Arrangement.spacedBy(4.dp),
            ) {
                if (!live) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    var drag by remember { mutableStateOf<Float?>(null) }
                    val shown = drag?.let { (it * p.length).toLong() } ?: p.time
                    T(duration(shown))
                    Slider(if (p.length > 0) shown.toFloat() / p.length else 0f, Modifier.weight(1f), { drag = it }) { drag = null; p.seek((it * p.length).toLong()) }
                    T(duration(p.length))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    @Composable fun button(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, on: Boolean = true, click: () -> Unit) =
                        IconPress(icon, name, Modifier.usable(on), size = 42.dp, glyph = 23.dp, over = glass, keys = false) { if (on) click() }
                    val running = p.phase == Phase.PLAYING || p.phase == Phase.LOADING
                    button(Icons.Previous, t(if (live) "Previous channel" else "Previous"), live || m.hasPrevious) { m.step(-1) }
                    button(if (running) Icons.Pause else Icons.Play, t(if (running) "Pause" else "Play")) { p.toggle() }
                    button(Icons.Next, t(if (live) "Next channel" else "Next"), live || m.hasNext) { m.step(1) }
                    if (!live) { button(Icons.Back10, t("10 seconds back"), p.seekable) { p.seek(p.time - 10_000) }; button(Icons.Forward10, t("10 seconds forward"), p.seekable) { p.seek(p.time + 10_000) } }
                    button(if (p.muted || p.volume == 0) Icons.Muted else Icons.Audio, t(if (p.muted) "Unmute" else "Mute")) { p.choose(muted = !p.muted) }
                    Slider(if (p.muted) 0f else p.volume / 100f, Modifier.width(96.dp), { p.choose((it * 100).toInt()) }) { p.choose((it * 100).toInt()) }
                    Spacer(Modifier.weight(1f))
                    val on = m.user.isFavorite(item.id)
                    if (item.kind != Kind.EPISODE) button(if (on) Icons.StarOn else Icons.Star, t(if (on) "Remove from favorites" else "Add to favorites")) { m.change { it.toggleFavorite(item.id) } }
                    button(Icons.Subtitles, t("Subtitles"), !live || p.subtitles.isNotEmpty()) { ask = Ask.SUBTITLES }
                    if (p.sounds.size > 1) button(Icons.Note, t("Sound track")) { ask = Ask.SOUND }
                    if (!live) Press({ ask = Ask.SPEED }, Modifier.height(42.dp), over = glass, keys = false, label = t("Speed")) { T(speed(p.speed), size = 15.sp, bold = true) }
                    button(Icons.Shape, t("Picture shape")) { ask = Ask.SHAPE }
                    button(if (m.full) Icons.Small else Icons.Full, t(if (m.full) "Leave full screen" else "Full screen")) { m.full = !m.full }
                }
            }
        }
    }
    when (ask) {
        Ask.SOUND -> ChoiceDialog(t("Sound track"), p.sounds.map { k -> Choice(k.words(), k.id == p.sound) { m.chooseSound(k) } }) { ask = null }
        Ask.SPEED -> ChoiceDialog(t("Speed"), listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { s -> Choice(speed(s), s == p.speed) { p.chooseSpeed(s) } }) { ask = null }
        Ask.SHAPE -> ChoiceDialog(t("Picture shape"), listOf("Whole picture", "Fill the screen, cut the edges", "Stretch").mapIndexed { i, s -> Choice(t(s), i == m.local.fit) { m.changeLocal(m.local.copy(fit = i)) } }) { ask = null }
        Ask.SUBTITLES -> ChoiceDialog(
            t("Subtitles"),
            listOf(Choice(t("Off"), p.subtitle < 0) { m.chooseSubtitle(null) }) + p.subtitles.map { k -> Choice(k.words(), k.id == p.subtitle) { m.chooseSubtitle(k) } } +
                (if (live) emptyList() else listOf(Choice(t("Open a subtitle file")) { pickFile("srt", "vtt", "ass", "ssa")?.let(m::addSubtitles) })) +
                (if (p.subtitle < 0) emptyList() else listOf(500L, -500L).map { d -> Choice(p.subtitleDelay.plus(d).let { n -> t(if (n >= 0) "%s seconds later" else "%s seconds earlier", "%.1f".format(ultra.app.Words.locale, kotlin.math.abs(n) / 1000f)) }) { p.delaySubtitles(p.subtitleDelay + d) } }),
        ) { ask = null }
        null -> Unit
    }
}

private val glass = Color(0x40FFFFFF)
private fun speed(s: Float) = "${if (s % 1f == 0f) s.toInt() else s}x"
private fun Modifier.usable(on: Boolean) = if (on) this else alpha(0.35f)

/** A line to click or drag on. [onMove] hears each step, and [onDone] where it is let go. */
@Composable
private fun Slider(value: Float, modifier: Modifier, onMove: (Float) -> Unit, onDone: (Float) -> Unit) {
    val move by rememberUpdatedState(onMove); val done by rememberUpdatedState(onDone)
    Box(
        modifier.height(24.dp).pointerHoverIcon(PointerIcon.Hand).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                fun part(x: Float) = (x / size.width).coerceIn(0f, 1f)
                var last = part(down.position.x)
                move(last); down.consume()
                horizontalDrag(down.id) { last = part(it.position.x); move(last); it.consume() }
                done(last)
            }
        }.drawBehind {
            val h = 4.dp.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2); val x = size.width * value.coerceIn(0f, 1f)
            drawRoundRect(Color(0x55FFFFFF), Offset(0f, y), Size(size.width, h), r)
            drawRoundRect(OnAir, Offset(0f, y), Size(x, h), r)
            drawCircle(Ink, 7.dp.toPx(), Offset(x, size.height / 2))
        },
    )
}

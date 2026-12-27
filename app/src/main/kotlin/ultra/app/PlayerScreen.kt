package ultra.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.media3.common.C
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Kind

private val digits = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

@Composable
fun PlayerScreen(m: Model, pip: (() -> Unit)?) {
    val p = m.playback
    val item = p.item ?: return
    val live = item.kind == Kind.LIVE
    var controls by remember { mutableStateOf(true) }
    var touched by remember { mutableIntStateOf(0) }
    var resize by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    /** The open menu, by name. */
    var menu by remember { mutableStateOf("") }
    val context = LocalContext.current
    var about by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    val screen = remember { FocusRequester() }
    val playButton = remember { FocusRequester() }

    if (m.pip) { Video(p, Modifier.fillMaxSize().background(Color.Black)); return }

    val isTv = LocalTv.current
    BackHandler { if (controls && isTv && p.status != Status.ERROR) controls = false else m.full = false }
    LaunchedEffect(controls, touched, p.status, choosing, about, menu) {
        if (controls && p.status == Status.PLAYING && choosing == null && about == null && menu.isEmpty()) { delay(5000); controls = false }
    }
    LaunchedEffect(controls) { delay(50); runCatching { (if (controls) playButton else screen).requestFocus() } }
    LaunchedEffect(typed) { if (typed.isNotEmpty()) { delay(1500); typed.toIntOrNull()?.let { if (!m.playNumber(it)) m.notice = "There is no channel $it." }; typed = "" } }
    LaunchedEffect(p.status) { if (p.status == Status.ERROR) controls = true }

    fun key(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        touched++
        val digit = digits.indexOf(e.key)
        when {
            e.key == Key.MediaPlayPause || e.key == Key.Spacebar -> { p.toggle(); controls = true }
            e.key == Key.MediaPlay -> p.player.play()
            e.key == Key.MediaPause -> p.player.pause()
            e.key == Key.MediaStop -> { p.stop(); m.full = false }
            e.key == Key.MediaFastForward && !live -> { p.seekBy(30_000); controls = true }
            e.key == Key.MediaRewind && !live -> { p.seekBy(-30_000); controls = true }
            !live && (e.key == Key.MediaNext || e.key == Key.ChannelUp) -> { m.step(1); controls = true }
            !live && (e.key == Key.MediaPrevious || e.key == Key.ChannelDown) -> { m.step(-1); controls = true }
            live && e.key == Key.ChannelUp -> { m.zap(1); controls = true }
            live && e.key == Key.ChannelDown -> { m.zap(-1); controls = true }
            live && digit >= 0 -> { typed = (typed + digit).takeLast(5); controls = false }
            controls -> return false
            live && e.key == Key.DirectionUp -> { m.zap(1); controls = true }
            live && e.key == Key.DirectionDown -> { m.zap(-1); controls = true }
            !live && e.key == Key.DirectionLeft -> { p.seekBy(-10_000); controls = true }
            !live && e.key == Key.DirectionRight -> { p.seekBy(10_000); controls = true }
            e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.DirectionUp || e.key == Key.DirectionDown ||
                e.key == Key.DirectionLeft || e.key == Key.DirectionRight || e.key == Key.Menu -> controls = true
            else -> return false
        }
        return true
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent(::key).focusRequester(screen).focusable()
            .pointerInput(live) {
                // Tapping twice on the left or right side skips 10 seconds.
                detectTapGestures(
                    onDoubleTap = if (live) null else { at ->
                        val third = size.width / 3f
                        if (at.x < third) p.seekBy(-10_000) else if (at.x > third * 2) p.seekBy(10_000) else p.toggle()
                        controls = true; touched++
                    },
                ) { controls = !controls; touched++ }
            },
    ) {
        Video(p, Modifier.fillMaxSize(), resize, m.user.subtitleSize)
        if (p.status == Status.LOADING) T("Loading", Modifier.align(if (controls && !isTv) Alignment.TopCenter else Alignment.Center).padding(top = if (controls && !isTv) 64.dp else 0.dp).background(Ground.copy(alpha = 0.8f), Round).padding(18.dp, 10.dp), 18.sp, bold = true)
        if (typed.isNotEmpty()) T(typed, Modifier.align(Alignment.TopEnd).padding(36.dp).background(Ground, Round).padding(20.dp, 8.dp), 40.sp, bold = true)
        if (p.status == Status.ERROR) Column(
            Modifier.align(Alignment.Center).widthIn(max = 460.dp).background(Ground, Round).padding(22.dp), Arrangement.spacedBy(14.dp),
        ) { T(p.message, size = 18.sp); if (!controls) T("Press OK to try again.", color = Mute) }

        if (controls) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)))
                    .safeDrawingPadding().padding(20.dp, 14.dp, 20.dp, 40.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isTv) IconPress(Icons.Back, "Back") { m.full = false }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    T(if (live) "${item.number}  ${item.name}" else item.name, size = 24.sp, bold = true, lines = 1)
                    val under = m.seriesOf(item)?.name ?: item.group
                    if (under.isNotBlank()) T(under, color = Mute, lines = 1)
                }
                Column(horizontalAlignment = Alignment.End) {
                    T(clock(m.now), size = 22.sp, bold = true)
                    m.sleepAt?.let { T("Stops at ${clock(it)}", size = 14.sp, color = Mute) }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))))
                    .safeDrawingPadding().padding(24.dp, 48.dp, 24.dp, 18.dp),
                Arrangement.spacedBy(12.dp),
            ) {
                if (live) NowNext(m, item) else SeekBar(p) { touched++ }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // A phone has the main buttons in the middle of the picture, within reach of both thumbs.
                    if (isTv || p.status == Status.ERROR) MainButtons(m, live, 54.dp, playButton) { touched++ }
                    Spacer(Modifier.weight(1f))
                    p.tracksVersion // read, so that these appear once the tracks are known
                    if (p.choices(C.TRACK_TYPE_AUDIO).size > 1) IconPress(Icons.Audio, "Sound track", size = 54.dp) { choosing = C.TRACK_TYPE_AUDIO }
                    if (p.choices(C.TRACK_TYPE_TEXT).isNotEmpty()) IconPress(Icons.Subtitles, "Subtitles", size = 54.dp) { choosing = C.TRACK_TYPE_TEXT }
                    IconPress(Icons.Info, "Description", size = 54.dp) { scope.launch { about = aboutPlaying(m, item) } }
                    if (live) IconPress(if (m.user.isFavorite(item.id)) Icons.StarOn else Icons.Star, "Favorite", size = 54.dp) { m.change { it.toggleFavorite(item.id) }; touched++ }
                    if (pip != null) IconPress(Icons.Pip, "Small window", size = 54.dp, onClick = pip)
                    IconPress(Icons.More, "More", size = 54.dp) { menu = "More" }
                }
            }
        }
        if (controls && !isTv && p.status != Status.ERROR) Row(
            Modifier.align(Alignment.Center), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
        ) { MainButtons(m, live, 68.dp, playButton) { touched++ } }
        if (m.notice.isNotBlank()) {
            LaunchedEffect(m.notice) { delay(3000); m.notice = "" }
            T(m.notice, Modifier.align(Alignment.Center).background(Ground, Round).padding(18.dp, 10.dp))
        }
    }

    about?.let { (title, text) ->
        Dialog({ about = null }) {
            val close = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
            Column(Modifier.widthIn(max = 560.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
                T(title, size = 21.sp, bold = true)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { T(text.ifBlank { "Your provider has no description for this." }) }
                Action("Close", modifier = Modifier.focusRequester(close)) { about = null }
            }
        }
    }

    choosing?.let { type ->
        p.tracksVersion
        val sizes = if (type == C.TRACK_TYPE_TEXT) listOf(Choice("Text size") { menu = "Text size" }) else emptyList()
        ChoiceDialog(if (type == C.TRACK_TYPE_AUDIO) "Sound track" else "Subtitles", p.choices(type).map { c -> Choice(c.label, c.selected) { p.choose(type, c) } } + sizes) { choosing = null }
    }

    val close = { menu = "" }
    when (menu) {
        "More" -> ChoiceDialog("More", listOfNotNull(
            Choice("Picture shape") { menu = "Picture shape" },
            if (live) null else Choice("Speed") { menu = "Speed" },
            Choice("Sleep timer") { menu = "Sleep timer" },
            if (isTv) null else Choice("Open in another app, such as VLC") { openElsewhere(m, context) },
        ), close)
        // PlayerView modes: 0 fit, 4 zoom, 3 fill
        "Picture shape" -> ChoiceDialog(menu, listOf(0 to "Whole picture", 4 to "Fill the screen, cut the edges", 3 to "Stretch").map { (k, v) -> Choice(v, resize == k) { resize = k } }, close)
        "Speed" -> ChoiceDialog(menu, listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { f -> Choice(if (f == 1f) "Normal" else "${f.toString().removeSuffix(".0")}x", p.speed == f) { p.changeSpeed(f) } }, close)
        "Sleep timer" -> ChoiceDialog(menu, listOf(0, 15, 30, 45, 60, 90, 120).map { n -> Choice(if (n == 0) "Off" else "Stop in $n minutes", n == 0 && m.sleepAt == null) { m.sleepIn(n) } }, close)
        "Text size" -> ChoiceDialog(menu, listOf("Small", "Normal", "Large").mapIndexed { i, v -> Choice(v, m.user.subtitleSize == i) { m.change { it.copy(subtitleSize = i) } } }, close)
    }
}

/** Hands the stream to another player, and stops here, since many accounts allow one stream at a time. */
private fun openElsewhere(m: Model, context: android.content.Context) {
    val address = m.playback.address ?: return
    val name = m.playback.item?.name
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(address), "video/*").putExtra("title", name)
    m.playback.stop(); m.full = false
    try { context.startActivity(Intent.createChooser(view, name)) } catch (e: android.content.ActivityNotFoundException) { m.notice = "No other video app is installed." }
}

@Composable
private fun MainButtons(m: Model, live: Boolean, size: Dp, play: FocusRequester, onUse: () -> Unit) {
    val p = m.playback
    val on = p.status == Status.PLAYING || p.status == Status.LOADING
    val error = p.status == Status.ERROR
    val glyph = size * 0.46f
    // A button that has nothing to go to keeps its place, so that the others don't move.
    @Composable fun step(icon: ImageVector, label: String, by: Int) = Box(Modifier.size(size)) {
        if (live || m.canStep(by)) IconPress(icon, label, size = size, glyph = glyph) { if (live) m.zap(by) else m.step(by); onUse() }
    }
    step(Icons.Previous, if (live) "Previous channel" else "Previous", -1)
    if (!live && !error) Skip10(false, size) { p.seekBy(-10_000); onUse() }
    IconPress(
        if (error) Icons.Refresh else if (on) Icons.Pause else Icons.Play, if (error) "Try again" else if (on) "Pause" else "Play",
        Modifier.focusRequester(play), Raised.copy(alpha = 0.85f), size, glyph,
    ) { p.toggle(); onUse() }
    if (!live && !error) Skip10(true, size) { p.seekBy(10_000); onUse() }
    step(Icons.Next, if (live) "Next channel" else "Next", 1)
}

@Composable
fun NowNext(m: Model, item: ultra.core.Item, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(6.dp)) {
    val on = m.programme(item)
    val next = m.nextProgramme(item)
    if (on != null) {
        Row(verticalAlignment = Alignment.Bottom) {
            T(on.title, Modifier.weight(1f), 20.sp, bold = true, lines = 2)
            T("${clock(on.start)} to ${clock(on.end)}", Modifier.padding(start = 12.dp), 15.sp, color = Mute)
        }
        Progress((m.now - on.start).toFloat() / (on.end - on.start))
    }
    if (next != null) T("${clock(next.start)}  ${next.title}", color = Mute, lines = 1)
}

@Composable
private fun SeekBar(p: Playback, onUse: () -> Unit) {
    var at by remember { mutableLongStateOf(p.player.currentPosition) }
    var length by remember { mutableLongStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(p.item?.id) { while (true) { at = p.player.currentPosition; length = p.player.duration.takeIf { it != C.TIME_UNSET } ?: 0; delay(500) } }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val part = drag ?: if (length > 0) at.toFloat() / length else 0f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        T(duration(if (drag != null) (part * length).toLong() else at), size = 15.sp)
        Box(
            Modifier.weight(1f).height(40.dp)
                .onKeyEvent { e ->
                    val step = when (e.key) { Key.DirectionLeft -> -10_000L; Key.DirectionRight -> 10_000L; else -> 0L }
                    if (step == 0L) false else { if (e.type == KeyEventType.KeyDown) { p.seekBy(step); at = p.player.currentPosition; onUse() }; true }
                }
                .focusable(interactionSource = source)
                .pointerInput(length) { detectTapGestures { if (length > 0) { p.player.seekTo((it.x / size.width * length).toLong()); at = p.player.currentPosition; onUse() } } }
                .pointerInput(length) {
                    detectHorizontalDragGestures(
                        onDragEnd = { drag?.let { p.player.seekTo((it * length).toLong()); at = (it * length).toLong() }; drag = null },
                        onDragCancel = { drag = null },
                    ) { c, _ -> if (length > 0) drag = (c.position.x / size.width).coerceIn(0f, 1f); onUse() }
                },
            Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(if (focused) 10.dp else 5.dp).background(Ink.copy(alpha = 0.3f), Round))
            Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(if (focused) 10.dp else 5.dp).background(if (focused) Ink else OnAir, Round))
        }
        T(if (length > 0) duration(length) else "", size = 15.sp)
    }
}

private val hours = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
fun clock(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(hours)
fun duration(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

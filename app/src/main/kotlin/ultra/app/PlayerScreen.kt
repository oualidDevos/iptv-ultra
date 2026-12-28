package ultra.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.media3.common.C
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.Kind
import ultra.core.textAt

private val digits = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

@Composable
fun PlayerScreen(m: Model, pip: (() -> Unit)?) = LeftToRight {
    Player(m, pip)
}

@Composable
private fun Player(m: Model, pip: (() -> Unit)?) {
    val p = m.playback
    val item = p.item ?: return
    val live = item.kind == Kind.LIVE
    val recording = if (live) m.recording(item) else null
    var controls by remember { mutableStateOf(true) }
    var touched by remember { mutableIntStateOf(0) }
    var resize by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    /** The open menu, by name. */
    var menu by remember { mutableStateOf("") }
    val context = LocalContext.current
    var about by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    /** Whether the list of channels lies over the picture. */
    var channels by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    val screen = remember { FocusRequester() }
    val playButton = remember { FocusRequester() }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { f -> if (f != null) m.openSubtitles(f) }

    if (m.pip) { Video(p, Modifier.fillMaxSize().background(Color.Black)); return }

    val isTv = LocalTv.current
    BackHandler { if (controls && isTv && p.status != Status.ERROR) controls = false else m.closePlayer() }
    LaunchedEffect(controls, touched, p.status, choosing, about, menu) {
        if (controls && p.status == Status.PLAYING && choosing == null && about == null && menu.isEmpty()) { delay(5000); controls = false }
    }
    LaunchedEffect(controls, channels) { if (channels) return@LaunchedEffect; delay(50); runCatching { (if (controls) playButton else screen).requestFocus() } }
    LaunchedEffect(typed) { if (typed.isNotEmpty()) { delay(1500); typed.toIntOrNull()?.let { if (!m.playNumber(it)) m.notice = tr("There is no channel %s.", it) }; typed = "" } }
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
            e.key == Key.MediaFastForward && (!live || p.rewind != null) -> { p.seekBy(30_000); controls = true }
            e.key == Key.MediaRewind && (!live || p.rewind != null) -> { p.seekBy(-30_000); controls = true }
            !live && (e.key == Key.MediaNext || e.key == Key.ChannelUp) -> { m.step(1); controls = true }
            !live && (e.key == Key.MediaPrevious || e.key == Key.ChannelDown) -> { m.step(-1); controls = true }
            live && e.key == Key.ChannelUp -> { m.zap(1); controls = true }
            live && e.key == Key.ChannelDown -> { m.zap(-1); controls = true }
            live && digit >= 0 -> { typed = (typed + digit).takeLast(5); controls = false }
            live && e.key == Key.LastChannel -> { m.lastChannel(); controls = true }
            controls -> return false
            live && e.key == Key.DirectionLeft -> channels = true
            live && e.key == Key.DirectionRight -> { m.lastChannel(); controls = true }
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
            .pointerInput(live, p.rewind != null) {
                // Tapping twice on the left or right side skips 10 seconds.
                detectTapGestures(
                    onDoubleTap = if (live && p.rewind == null) null else { at ->
                        val third = size.width / 3f
                        if (at.x < third) p.seekBy(-10_000) else if (at.x > third * 2) p.seekBy(10_000) else p.toggle()
                        controls = true; touched++
                    },
                ) { controls = !controls; touched++ }
            },
    ) {
        Video(p, Modifier.fillMaxSize(), resize, if (m.cues.isEmpty()) m.user.subtitleSize else -1, m.user.subtitleBox)
        p.casting.device?.let { T(tr("Playing on %s", it), Modifier.align(Alignment.TopCenter).padding(top = 110.dp), 20.sp, bold = true) }
        if (m.cues.isNotEmpty() && !p.remote) OwnSubtitles(m, Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 150.dp else 28.dp))
        if (p.status == Status.LOADING) T(tr("Loading"), Modifier.align(if (controls && !isTv) Alignment.TopCenter else Alignment.Center).padding(top = if (controls && !isTv) 64.dp else 0.dp).background(Ground.copy(alpha = 0.8f), Round).padding(18.dp, 10.dp), 18.sp, bold = true)
        if (typed.isNotEmpty()) T(typed, Modifier.align(Alignment.TopEnd).padding(36.dp).background(Ground, Round).padding(20.dp, 8.dp), 40.sp, bold = true)
        if (p.status == Status.ERROR) Column(
            Modifier.align(Alignment.Center).widthIn(max = 460.dp).background(Ground, Round).padding(22.dp), Arrangement.spacedBy(14.dp),
        ) { T(p.message, size = 18.sp); if (!controls) T(tr("Press OK to try again."), color = Mute) }

        if (controls) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)))
                    .safeDrawingPadding().padding(20.dp, 14.dp, 20.dp, 40.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isTv) IconPress(Icons.Back, tr("Back")) { m.closePlayer() }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    T(if (live) "${item.number}  ${item.name}" else item.name, size = 24.sp, bold = true, lines = 1)
                    val under = m.seriesOf(item)?.name ?: item.group
                    if (recording != null) T(tr("Recording"), color = OnAir, bold = true, lines = 1)
                    else if (p.copy != null) T(tr("Playing %s", p.copy?.name), color = Mute, lines = 1)
                    else if (under.isNotBlank()) T(under, color = Mute, lines = 1)
                }
                Column(horizontalAlignment = Alignment.End) {
                    T(clock(m.now), size = 22.sp, bold = true)
                    m.sleepAt?.let { T(tr("Stops at %s", clock(it)), size = 14.sp, color = Mute) }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))))
                    .safeDrawingPadding().padding(24.dp, 48.dp, 24.dp, 18.dp),
                Arrangement.spacedBy(12.dp),
            ) {
                if (live) NowNext(m, item)
                if (live) p.rewind?.let { RewindBar(p, it) { touched++ } } else SeekBar(p) { touched++ }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // A phone has the main buttons in the middle of the picture, within reach of both thumbs.
                    if (isTv || p.status == Status.ERROR) MainButtons(m, live, 54.dp, playButton) { touched++ }
                    if (live) {
                        IconPress(Icons.Channels, tr("Channels"), size = 54.dp) { controls = false; channels = true }
                        IconPress(Icons.Swap, tr("Last channel"), size = 54.dp) { m.lastChannel(); touched++ }
                    }
                    Spacer(Modifier.weight(1f))
                    p.tracksVersion // read, so that these appear once the tracks are known
                    if (!p.remote && p.choices(C.TRACK_TYPE_AUDIO).size > 1) IconPress(Icons.Audio, tr("Sound track"), size = 54.dp) { choosing = C.TRACK_TYPE_AUDIO }
                    if (!p.remote && (!live || p.choices(C.TRACK_TYPE_TEXT).isNotEmpty())) IconPress(Icons.Subtitles, tr("Subtitles"), size = 54.dp) { choosing = C.TRACK_TYPE_TEXT }
                    IconPress(Icons.Info, tr("Description"), size = 54.dp) { scope.launch { about = aboutPlaying(m, item) } }
                    if (live && !p.remote) IconPress(Icons.Record, if (recording != null) tr("Stop recording") else tr("Record"), base = if (recording != null) OnAir else Color.Transparent, size = 54.dp) {
                        if (recording != null) { m.recorder.stop(recording.id); m.notice = tr("Recording saved.") } else menu = "Record"
                    }
                    if (live) IconPress(if (m.user.isFavorite(item.id)) Icons.StarOn else Icons.Star, tr("Favorite"), size = 54.dp) { m.change { it.toggleFavorite(item.id) }; touched++ }
                    CastButton(p, 54.dp)
                    if (pip != null && !p.remote) IconPress(Icons.Pip, tr("Small window"), size = 54.dp, onClick = pip)
                    IconPress(Icons.More, tr("More"), size = 54.dp) { menu = "More" }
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

    if (channels && live) ChannelPanel(m) { channels = false }

    about?.let { (title, text) ->
        Dialog({ about = null }) {
            val close = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
            Column(Modifier.widthIn(max = 560.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
                T(title, size = 21.sp, bold = true)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { T(text.ifBlank { tr("Your provider has no description for this.") }) }
                Action(tr("Close"), modifier = Modifier.focusRequester(close)) { about = null }
            }
        }
    }

    choosing?.let { type ->
        p.tracksVersion
        val more = if (type != C.TRACK_TYPE_TEXT) emptyList() else listOfNotNull(
            if (live) null else Choice(tr("Search for subtitles")) { menu = "Search" },
            if (live) null else Choice(tr("Open a subtitle file")) {
                try { pick.launch(arrayOf("*/*")) } catch (e: android.content.ActivityNotFoundException) { m.notice = tr("This device has no file picker.") }
            },
            if (m.cues.isEmpty()) null else Choice(tr("Timing of the subtitle file")) { menu = "Timing" },
            if (m.cues.isEmpty()) null else Choice(tr("Remove the subtitle file")) { m.closeSubtitles() },
            Choice(tr("Text size")) { menu = "Text size" },
            Choice(if (m.user.subtitleBox) tr("No dark box behind the text") else tr("Dark box behind the text")) { m.change { it.copy(subtitleBox = !it.subtitleBox) } },
        )
        ChoiceDialog(if (type == C.TRACK_TYPE_AUDIO) tr("Sound track") else tr("Subtitles"), p.choices(type).map { c -> Choice(c.label, c.selected) { p.choose(type, c) } } + more) { choosing = null }
    }

    val close = { menu = "" }
    when (menu) {
        "Timing" -> TimingDialog(m, close)
        "Search" -> SubtitleSearch(m, item, close)
        "More" -> ChoiceDialog(tr("More"), listOfNotNull(
            if (!live || p.copies.isEmpty() || recording != null) null else Choice(tr("Other copies of this channel")) { menu = "Copies" },
            Choice(tr("Picture shape")) { menu = "Picture shape" },
            if (live) null else Choice(tr("Speed")) { menu = "Speed" },
            Choice(tr("Sleep timer")) { menu = "Sleep timer" },
            if (isTv) null else Choice(tr("Open in another app, such as VLC")) { openElsewhere(m, context) },
        ), close)
        // PlayerView modes: 0 fit, 4 zoom, 3 fill
        "Picture shape" -> ChoiceDialog(tr("Picture shape"), listOf(0 to tr("Whole picture"), 4 to tr("Fill the screen, cut the edges"), 3 to tr("Stretch")).map { (k, v) -> Choice(v, resize == k) { resize = k } }, close)
        "Speed" -> ChoiceDialog(tr("Speed"), listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { f -> Choice(if (f == 1f) tr("Normal") else "${f.toString().removeSuffix(".0")}x", p.speed == f) { p.changeSpeed(f) } }, close)
        "Copies" -> ChoiceDialog(tr("Other copies of this channel"), (listOf(null) + p.copies).map { c -> Choice(c?.name ?: item.name, p.copy?.id == c?.id) { p.useCopy(c) } }, close)
        "Record" -> RecordDialog(m, item, close)
        "Sleep timer" -> ChoiceDialog(tr("Sleep timer"), listOf(0, 15, 30, 45, 60, 90, 120).map { n -> Choice(if (n == 0) tr("Off") else tr("Stop in %s minutes", n), n == 0 && m.sleepAt == null) { m.sleepIn(n) } }, close)
        "Text size" -> ChoiceDialog(tr("Text size"), listOf(tr("Small"), tr("Normal"), tr("Large")).mapIndexed { i, v -> Choice(v, m.user.subtitleSize == i) { m.change { it.copy(subtitleSize = i) } } }, close)
    }
}

/** The subtitle file the person opened, drawn over the picture. */
@Composable
private fun OwnSubtitles(m: Model, modifier: Modifier) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(m.cues) { while (true) { text = m.cues.textAt(m.playback.player.currentPosition - m.subtitleDelay); delay(100) } }
    if (text.isBlank()) return
    val size = (if (LocalTv.current) 26 else 20) * floatArrayOf(0.75f, 1f, 1.45f)[m.user.subtitleSize.coerceIn(0, 2)]
    BasicText(
        text, modifier.padding(horizontal = 24.dp).background(if (m.user.subtitleBox) Color.Black.copy(alpha = 0.75f) else Color.Transparent, Round).padding(10.dp, 4.dp),
        TextStyle(Color.White, size.sp, FontWeight.Bold, fontFamily = Sofia, textAlign = TextAlign.Center, textDirection = TextDirection.Content, lineHeight = (size * 1.25f).sp, shadow = Shadow(Color.Black, Offset(0f, 1f), 7f)),
    )
}

/** How long to record what is on. */
@Composable
private fun RecordDialog(m: Model, item: ultra.core.Item, onClose: () -> Unit) {
    val now = System.currentTimeMillis()
    val on = m.programme(item)?.takeIf { it.end > now }
    ChoiceDialog(tr("Record"), listOfNotNull(
        on?.let { Choice(tr("This programme, until %s", clock(it.end))) { m.record(item, it.end + LATE, it) } },
        Choice(tr("Until I stop it")) { m.record(item, Recorder.FOREVER) },
    ) + listOf(30, 60, 120, 180).map { n -> Choice(tr("%s minutes", n)) { m.record(item, now + n * 60_000L) } }, onClose)
}

@Composable
private fun TimingDialog(m: Model, onClose: () -> Unit) = Dialog(onClose) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val s = m.subtitleDelay / 1000f
    Column(Modifier.widthIn(max = 420.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(tr("Timing of the subtitle file"), size = 20.sp, bold = true)
        T(if (s == 0f) tr("As in the file") else if (s > 0) tr("%s seconds later", s) else tr("%s seconds earlier", -s))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Earlier"), modifier = Modifier.focusRequester(first)) { m.shiftSubtitles(-500) }
            Action(tr("Later")) { m.shiftSubtitles(500) }
            Action(tr("Close"), main = true, onClick = onClose)
        }
    }
}

/** Only there when this device can cast. */
@Composable
fun CastButton(p: Playback, size: Dp = 48.dp) {
    val cast = p.casting
    if (LocalTv.current || !cast.available) return
    var open by remember { mutableStateOf(false) }
    IconPress(Icons.Cast, "Chromecast", base = if (cast.device != null) OnAir else Color.Transparent, size = size) { open = true }
    if (!open) return
    if (cast.device != null) return ChoiceDialog(tr("Playing on %s", cast.device), listOf(Choice(tr("Stop casting")) { cast.disconnect() })) { open = false }
    DisposableEffect(Unit) { cast.look(); onDispose { cast.stopLooking() } }
    if (cast.routes.isEmpty()) Dialog({ open = false }) {
        Column(Modifier.widthIn(max = 420.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(10.dp)) {
            T(tr("Looking for a Chromecast"), size = 20.sp, bold = true)
            T(tr("It has to be on, and on the same Wi-Fi as this phone."), color = Mute)
        }
    } else ChoiceDialog(tr("Play on"), cast.routes.map { route -> Choice(route.name) { cast.connect(route) } }) { open = false }
}

/** Hands the stream to another player, and stops here, since many accounts allow one stream at a time. */
private fun openElsewhere(m: Model, context: android.content.Context) {
    val address = m.playback.address ?: return
    val name = m.playback.item?.name
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(address), "video/*").putExtra("title", name)
    m.playback.stop(); m.full = false
    try { context.startActivity(Intent.createChooser(view, name)) } catch (e: android.content.ActivityNotFoundException) { m.notice = tr("No other video app is installed.") }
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
    step(Icons.Previous, if (live) tr("Previous channel") else tr("Previous"), -1)
    val skips = !error && (!live || p.rewind != null)
    if (skips) Skip10(false, size) { p.seekBy(-10_000); onUse() }
    IconPress(
        if (error) Icons.Refresh else if (on) Icons.Pause else Icons.Play, if (error) tr("Try again") else if (on) tr("Pause") else tr("Play"),
        Modifier.focusRequester(play), Raised.copy(alpha = 0.85f), size, glyph,
    ) { p.toggle(); onUse() }
    if (skips) Skip10(true, size) { p.seekBy(10_000); onUse() }
    step(Icons.Next, if (live) tr("Next channel") else tr("Next"), 1)
}

@Composable
fun NowNext(m: Model, item: ultra.core.Item, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(6.dp)) {
    val on = m.programme(item)
    val next = m.nextProgramme(item)
    if (on != null) {
        Row(verticalAlignment = Alignment.Bottom) {
            T(on.title, Modifier.weight(1f), 20.sp, bold = true, lines = 2)
            T(tr("%1\$s to %2\$s", clock(on.start), clock(on.end)), Modifier.padding(start = 12.dp), 15.sp, color = Mute)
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

/** How far a live channel can be rewound, and where we are in it. */
@Composable
private fun RewindBar(p: Playback, r: Rewind, onUse: () -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val length = (r.end - r.start).coerceAtLeast(1)
    val now by rememberUpdatedState(r)
    fun at(part: Float) = now.start + (part.coerceIn(0f, 1f) * (now.end - now.start)).toLong()
    val part = drag ?: if (r.isLive) 1f else (r.at - r.start).toFloat() / length
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.weight(1f).height(32.dp).semantics { contentDescription = tr("Rewind this channel") }
                .onKeyEvent { e ->
                    val step = when (e.key) { Key.DirectionLeft -> -10_000L; Key.DirectionRight -> 10_000L; else -> 0L }
                    if (step == 0L) false else { if (e.type == KeyEventType.KeyDown) { p.seekBy(step); onUse() }; true }
                }
                .focusable(interactionSource = source)
                .pointerInput(Unit) { detectTapGestures { p.rewindTo(at(it.x / size.width)); onUse() } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(onDragEnd = { drag?.let { p.rewindTo(at(it)) }; drag = null }, onDragCancel = { drag = null }) { c, _ -> drag = (c.position.x / size.width).coerceIn(0f, 1f); onUse() }
                },
            Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(if (focused) 10.dp else 5.dp).background(Ink.copy(alpha = 0.3f), Round))
            Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(if (focused) 10.dp else 5.dp).background(if (focused) Ink else OnAir, Round))
        }
        if (r.isLive && drag == null) T(tr("Live"), size = 15.sp, bold = true)
        else {
            T("-" + duration((r.end - (drag?.let(::at) ?: r.at)).coerceAtLeast(0)), size = 15.sp)
            Action(tr("Go to live")) { p.goLive(); onUse() }
        }
    }
}

private val hours = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
fun clock(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(hours)
fun duration(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

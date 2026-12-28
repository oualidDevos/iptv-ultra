package ultra.app

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage

// The palette is a television test card: grey ground, white, and the colour bars.
val Ground = Color(0xFF17181A)
val Panel = Color(0xFF232527)
val Raised = Color(0xFF323538)
val Ink = Color(0xFFF4F4F0)
val Mute = Color(0xFFA9ABA8)
val Dark = Color(0xFF111213)
val OnAir = Color(0xFFE0453A)
val Bars = listOf(Color(0xFFE3C62B), Color(0xFF27B9C2), Color(0xFF3DAE55), Color(0xFFC646BE), OnAir, Color(0xFF4467DB))
val Sofia = FontFamily(Font(R.font.sofia_regular, FontWeight.Normal), Font(R.font.sofia_bold, FontWeight.Bold))
val Round = RoundedCornerShape(6.dp)

/** Text colour of the surface around it: dark on a focused (white) surface, light elsewhere. */
val LocalInk = compositionLocalOf { Ink }
val LocalTv = staticCompositionLocalOf { false }

@Composable
fun T(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 16.sp, bold: Boolean = false,
    color: Color = LocalInk.current, dim: Boolean = false, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start,
) = BasicText(
    text, modifier,
    // Playlists mix languages, so each text runs its own way, while all of them start on the same side.
    TextStyle(
        textDirection = TextDirection.Content,
        color = if (dim) color.copy(alpha = 0.68f) else color, fontSize = size, lineHeight = size * 1.25f,
        fontFamily = Sofia, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, textAlign = if (align != TextAlign.Start) align else if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
    ),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

/** Every button and list row. The remote's focus turns it white. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Press(
    onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = Round, base: Color = Color.Transparent,
    ink: Color = Ink, active: Boolean = false, label: String? = null, onLong: (() -> Unit)? = null,
    pad: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    align: Alignment = Alignment.CenterStart, content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Box(
        modifier
            .semantics { role = Role.Button; selected = active; if (label != null) contentDescription = label }
            .background(if (focused) Ink else base, shape) // not clipped, which costs a layer for each button
            .combinedClickable(source, ripple(), onClick = onClick, onLongClick = onLong)
            .padding(pad),
        contentAlignment = align,
    ) { CompositionLocalProvider(LocalInk provides if (focused) Dark else ink, content = content) }
}

@Composable
private fun ripple() = LocalIndication.current

@Composable
fun Action(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    Press(
        { if (enabled) onClick() }, modifier.heightIn(min = 48.dp), base = if (main) Ink.copy(alpha = if (enabled) 0.92f else 0.4f) else Raised,
        ink = if (main) Dark else Ink, pad = PaddingValues(horizontal = 18.dp, vertical = 10.dp), align = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (icon != null) Glyph(icon)
            T(text, bold = true, lines = 1)
        }
    }

@Composable
fun IconPress(icon: ImageVector, label: String, modifier: Modifier = Modifier, base: Color = Color.Transparent, size: Dp = 48.dp, glyph: Dp = 24.dp, onClick: () -> Unit) =
    Press(onClick, modifier.size(size), base = base, label = label, pad = PaddingValues(0.dp), align = Alignment.Center) { Glyph(icon, glyph) }

/** The arrow with a 10 inside it. */
@Composable
fun Skip10(forward: Boolean, size: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Press(onClick, modifier.size(size), label = if (forward) tr("10 seconds forward") else tr("10 seconds back"), pad = PaddingValues(0.dp), align = Alignment.Center) {
        Glyph(if (forward) Icons.Forward10 else Icons.Back10, size * 0.62f)
        T("10", Modifier.padding(top = size * 0.05f), (size.value * 0.17f).sp, bold = true)
    }

@Composable
fun Glyph(icon: ImageVector, size: Dp = 24.dp, color: Color = LocalInk.current) =
    Image(icon, null, Modifier.size(size), colorFilter = ColorFilter.tint(color))

/** A channel's logo, or a flat tile with its initials when it has none or it can't be loaded. */
@Composable
fun Logo(name: String, url: String, modifier: Modifier = Modifier, textSize: TextUnit = 17.sp, poster: Boolean = false, crop: Boolean = poster) {
    var loaded by remember(url) { mutableStateOf(false) }
    val color = Bars[(name.fold(7) { h, c -> (h * 131 + c.code) % 9973 }) % Bars.size]
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(if (loaded) Raised else color), Alignment.Center) {
        if (!loaded) T(
            if (poster) name else name.split(' ', '-', '.').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() },
            Modifier.padding(if (poster) 10.dp else 2.dp).then(if (poster) Modifier.align(Alignment.BottomStart) else Modifier),
            textSize, bold = true, color = if (color.luminance() > 0.3f) Dark else Ink, lines = if (poster) 5 else 1,
        )
        if (url.isNotBlank()) AsyncImage(
            url, null, Modifier.fillMaxSize().then(if (crop) Modifier else Modifier.padding(3.dp)),
            onSuccess = { loaded = true }, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
        )
    }
}

@Composable
fun Progress(part: Float, modifier: Modifier = Modifier, color: Color = OnAir) =
    Box(modifier.fillMaxWidth().height(3.dp).background(LocalInk.current.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(color))
    }

@Composable
fun ColourBars(modifier: Modifier = Modifier, height: Dp = 6.dp) =
    Row(modifier.height(height)) { Bars.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) } }

class Choice(val label: String, val selected: Boolean = false, val pick: () -> Unit)

/** A short list to pick one thing from. */
@Composable
fun ChoiceDialog(title: String, choices: List<Choice>, onClose: () -> Unit) = Dialog(onClose) {
    val first = remember { FocusRequester() }
    val start = choices.indexOfFirst { it.selected }.coerceAtLeast(0)
    LaunchedEffect(title) { runCatching { first.requestFocus() } }
    Column(Modifier.widthIn(max = 420.dp).background(Panel, Round).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        T(title, size = 20.sp, bold = true)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            choices.forEachIndexed { i, c ->
                Press({ onClose(); c.pick() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (i == start) Modifier.focusRequester(first) else Modifier), active = c.selected) {
                    Row(verticalAlignment = Alignment.CenterVertically) { T(c.label, Modifier.weight(1f), bold = c.selected); if (c.selected) Glyph(Icons.Check) }
                }
            }
        }
    }
}

/** For what runs from left to right in every language: player controls and the time in the guide. */
@Composable
fun LeftToRight(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
fun Empty(title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) =
    Column(modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(10.dp)) {
        T(title, size = 20.sp, bold = true)
        T(text, color = Mute, modifier = Modifier.widthIn(max = 460.dp))
        action()
    }

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false,
    type: KeyboardType = KeyboardType.Text, ime: ImeAction = ImeAction.Next, onDone: () -> Unit = {},
) {
    val focus = LocalFocusManager.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val keyboard = LocalSoftwareKeyboardController.current
    val now by rememberUpdatedState(value to onChange)
    // What a phone types replaces the keyboard of the TV, which covers half of the screen.
    if (LocalTv.current) DisposableEffect(focused) {
        val t = if (focused) Typing.Target(label, secret, { now.first }) { now.second(it); keyboard?.hide() } else null
        if (t != null) Typing.target = t
        onDispose { if (t != null && Typing.target === t) Typing.target = null }
    }
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        T(label, size = 14.sp, color = Mute)
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().semantics { contentDescription = label }.onPreviewKeyEvent { e ->
                // A text field would otherwise keep the remote's up and down keys to itself.
                val go = when (e.key) { Key.DirectionDown -> FocusDirection.Down; Key.DirectionUp -> FocusDirection.Up; else -> null }
                if (go != null) { if (e.type == KeyEventType.KeyDown) focus.moveFocus(go); true } else false
            },
            textStyle = TextStyle(color = Ink, fontSize = 17.sp, fontFamily = Sofia), singleLine = true, interactionSource = source,
            cursorBrush = SolidColor(Ink),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ime, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { onDone() }, onSearch = { onDone(); focus.moveFocus(FocusDirection.Down) }),
            decorationBox = { inner ->
                Box(Modifier.clip(Round).background(Panel).border(2.dp, if (focused) Ink else Raised, Round).heightIn(min = 50.dp).padding(horizontal = 14.dp), Alignment.CenterStart) { inner() }
            },
        )
    }
}

object Icons {
    /** The logo of TMDB, which it asks apps to show. From simple-icons (CC0). */
    val Tmdb = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes("M6.62 12a2.291 2.291 0 0 1 2.292-2.295h-.013A2.291 2.291 0 0 1 11.189 12a2.291 2.291 0 0 1-2.29 2.291h.013A2.291 2.291 0 0 1 6.62 12zm10.72-4.062h4.266a2.291 2.291 0 0 0 2.29-2.291 2.291 2.291 0 0 0-2.29-2.296H17.34a2.291 2.291 0 0 0-2.291 2.296 2.291 2.291 0 0 0 2.29 2.29zM2.688 20.645h8.285a2.291 2.291 0 0 0 2.291-2.292 2.291 2.291 0 0 0-2.29-2.295H2.687a2.291 2.291 0 0 0-2.291 2.295 2.291 2.291 0 0 0 2.29 2.292zm10.881-6.354h.81l1.894-4.586H15.19l-1.154 3.008h-.013l-1.135-3.008h-1.154zm4.208 0h1.011V9.705h-1.011zm2.878 0h3.235v-.93h-2.223v-.933h1.99v-.934h-1.99v-.855h2.107v-.934h-3.112zM1.31 7.941h1.01V4.247h1.31v-.895H0v.895h1.31zm3.747 0h1.011V5.959h1.958v1.984h1.011v-4.59h-1.01v1.711H6.061V3.351H5.057zm5.348 0h3.242v-.933H11.41v-.934h1.99v-.933h-1.99v-.856h2.107v-.934h-3.112zM.162 14.296h1.005v-3.52h.013l1.167 3.52h.765l1.206-3.52h.013v3.52h1.011v-4.59H3.82L2.755 12.7h-.013L1.686 9.705H.156zm14.534 6.353h1.641a3.188 3.188 0 0 0 .98-.149 2.531 2.531 0 0 0 .824-.437 2.123 2.123 0 0 0 .567-.713 2.193 2.193 0 0 0 .223-.983 2.399 2.399 0 0 0-.218-1.07 1.958 1.958 0 0 0-.586-.716 2.405 2.405 0 0 0-.873-.392 4.349 4.349 0 0 0-1.046-.13h-1.519zm1.013-3.656h.596a2.26 2.26 0 0 1 .606.08 1.514 1.514 0 0 1 .503.244 1.167 1.167 0 0 1 .34.412 1.28 1.28 0 0 1 .13.587 1.546 1.546 0 0 1-.13.658 1.127 1.127 0 0 1-.347.433 1.41 1.41 0 0 1-.518.238 2.797 2.797 0 0 1-.649.07h-.538zm4.686 3.656h1.88a2.997 2.997 0 0 0 .613-.064 1.735 1.735 0 0 0 .554-.214 1.221 1.221 0 0 0 .402-.39 1.105 1.105 0 0 0 .155-.606 1.188 1.188 0 0 0-.071-.415 1.01 1.01 0 0 0-.204-.34 1.087 1.087 0 0 0-.317-.24 1.297 1.297 0 0 0-.413-.13v-.012a1.203 1.203 0 0 0 .575-.366.962.962 0 0 0 .216-.648 1.081 1.081 0 0 0-.149-.603 1.022 1.022 0 0 0-.389-.354 1.673 1.673 0 0 0-.54-.169 4.463 4.463 0 0 0-.6-.041h-1.712zm1.011-3.734h.687a1.4 1.4 0 0 1 .24.022.748.748 0 0 1 .22.075.432.432 0 0 1 .16.147.418.418 0 0 1 .061.236.47.47 0 0 1-.055.233.433.433 0 0 1-.146.156.62.62 0 0 1-.204.084 1.058 1.058 0 0 1-.23.026h-.745zm0 1.835h.765a1.96 1.96 0 0 1 .266.02 1.015 1.015 0 0 1 .26.07.519.519 0 0 1 .204.152.406.406 0 0 1 .08.26.481.481 0 0 1-.06.253.519.519 0 0 1-.16.168.62.62 0 0 1-.217.09 1.155 1.155 0 0 1-.237.027H21.4z"), fill = SolidColor(Color.White)).build()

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
    val Undo = line("M8 5L4 9l4 4 M4 9h10a5.500 5.500 0 0 1 0 11H9")
    val Minus = line("M5 12h14")
    val Remote = line("M8 3h8v18H8z M12 6.500a1.800 1.800 0 1 0 0 3.600a1.800 1.800 0 1 0 0-3.600z M11 14h2 M11 17.500h2")
    val Close = line("M6 6l12 12 M18 6L6 18")
    val Refresh = line("M20 12a8 8 0 1 1-2.3-5.6 M20 3v5h-5")
    val Full = line("M4 9V4h5 M20 9V4h-5 M4 15v5h5 M20 15v5h-5")
    val Channels = line("M4 6h16 M4 12h16 M4 18h10")
    val Swap = line("M7 4L3 8l4 4 M3 8h14 M17 12l4 4-4 4 M21 16H7")
    val Eye = line("M2 12c2.5-4.5 6-6.5 10-6.5s7.500 2 10 6.500c-2.500 4.500-6 6.500-10 6.500s-7.500-2-10-6.500z M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z")
    val Check = line("M5 12.5l4.5 4.5L19 7.5")
}

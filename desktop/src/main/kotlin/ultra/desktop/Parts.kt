package ultra.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage

val Ground = Color(0xFF17181A)
val Panel = Color(0xFF232527)
val Raised = Color(0xFF323538)
val Ink = Color(0xFFF4F4F0)
val Mute = Color(0xFFA9ABA8)
val Dark = Color(0xFF111213)
val OnAir = Color(0xFFE0453A)
val Bars = listOf(Color(0xFFE3C62B), Color(0xFF27B9C2), Color(0xFF3DAE55), Color(0xFFC646BE), OnAir, Color(0xFF4467DB))
val Round = RoundedCornerShape(6.dp)

private val Sofia by lazy {
    fun font(name: String, w: FontWeight) = Font(name, resource("font/$name.ttf")!!.use { it.readBytes() }, w)
    FontFamily(font("sofia_regular", FontWeight.Normal), font("sofia_bold", FontWeight.Bold))
}

val LocalInk = compositionLocalOf { Ink }

@Composable
fun T(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 14.sp, bold: Boolean = false,
    color: Color = LocalInk.current, dim: Boolean = false, lines: Int = Int.MAX_VALUE, center: Boolean = false,
) = BasicText(
    text, modifier,
    // Playlists mix languages, so each text runs its own way, while all of them start on the same side.
    TextStyle(
        textDirection = TextDirection.Content, color = if (dim) color.copy(alpha = 0.68f) else color, fontSize = size, lineHeight = size * 1.3f, fontFamily = Sofia,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        textAlign = if (center) TextAlign.Center else if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
    ),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

/** Every button and list row. */
@Composable
fun Press(
    onClick: () -> Unit, modifier: Modifier = Modifier, base: Color = Color.Transparent, over: Color = Raised, ink: Color = Ink, active: Boolean = false,
    label: String? = null, onDouble: (() -> Unit)? = null, pad: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
    align: Alignment = Alignment.CenterStart,
    /** Whether it can hold the keyboard. Where the keys have their own meaning, as in the player, it must not. */
    keys: Boolean = true, content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    Box(
        modifier
            .semantics { role = Role.Button; selected = active; if (label != null) contentDescription = label }
            .background(if (pressed) over.copy(alpha = over.alpha * 0.75f) else if (hovered || active) over else base, Round)
            .then(if (focused) Modifier.border(1.5.dp, Ink.copy(alpha = 0.6f), Round) else Modifier)
            .hoverable(source).pointerHoverIcon(PointerIcon.Hand).focusProperties { canFocus = keys }
            .combinedClickable(source, null, onDoubleClick = onDouble, onClick = onClick)
            .padding(pad),
        contentAlignment = align,
    ) { CompositionLocalProvider(LocalInk provides ink, content = content) }
}

@Composable
fun Action(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    Press(
        { if (enabled) onClick() }, modifier.heightIn(min = 38.dp), base = if (main) Ink.copy(alpha = if (enabled) 0.92f else 0.4f) else Raised,
        over = if (main) Ink.copy(alpha = if (enabled) 1f else 0.4f) else Color(0xFF45494D), ink = if (main) Dark else Ink, pad = PaddingValues(horizontal = 14.dp, vertical = 8.dp), align = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (icon != null) Glyph(icon, 18.dp)
            T(text, bold = true, lines = 1)
        }
    }

@Composable
fun IconPress(icon: ImageVector, label: String, modifier: Modifier = Modifier, size: Dp = 38.dp, glyph: Dp = 20.dp, base: Color = Color.Transparent, over: Color = Raised, keys: Boolean = true, onClick: () -> Unit) =
    Press(onClick, modifier.size(size), base = base, over = over, keys = keys, label = label, pad = PaddingValues(0.dp), align = Alignment.Center) { Glyph(icon, glyph) }

@Composable
fun Glyph(icon: ImageVector, size: Dp = 20.dp, color: Color = LocalInk.current) = Image(icon, null, Modifier.size(size), colorFilter = ColorFilter.tint(color))

/** A logo or poster, or a flat tile with the name when there is none or it can't be loaded. */
@Composable
fun Logo(name: String, url: String, modifier: Modifier = Modifier, poster: Boolean = false, textSize: TextUnit = 13.sp) {
    var loaded by remember(url) { mutableStateOf(false) }
    val color = Bars[(name.fold(7) { h, c -> (h * 131 + c.code) % 9973 }) % Bars.size]
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(if (loaded) Raised else color), Alignment.Center) {
        if (!loaded) T(
            if (poster) name else name.split(' ', '-', '.').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() },
            Modifier.padding(if (poster) 9.dp else 2.dp).then(if (poster) Modifier.align(Alignment.BottomStart) else Modifier),
            textSize, bold = true, color = if (color.luminance() > 0.3f) Dark else Ink, lines = if (poster) 5 else 1,
        )
        if (url.isNotBlank()) AsyncImage(
            url, null, Modifier.fillMaxSize().then(if (poster) Modifier else Modifier.padding(3.dp)),
            onSuccess = { loaded = true }, contentScale = if (poster) ContentScale.Crop else ContentScale.Fit,
        )
    }
}

@Composable
fun Progress(part: Float, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(3.dp).background(LocalInk.current.copy(alpha = 0.18f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(OnAir)) }

@Composable
fun ColourBars(modifier: Modifier = Modifier) = Row(modifier.height(4.dp)) { Bars.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) } }

@Composable
fun Empty(title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) =
    Column(modifier.padding(24.dp), Arrangement.spacedBy(10.dp)) {
        T(title, size = 19.sp, bold = true)
        T(text, Modifier.widthIn(max = 460.dp), color = Mute)
        action()
    }

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false, icon: ImageVector? = null,
    /** Writes [label] inside the empty field in place of above it. */
    inside: Boolean = false, focus: FocusRequester? = null, onDone: () -> Unit = {},
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    DisposableEffect(focused) { if (focused) typing = true; onDispose { if (focused) typing = false } }
    Column(modifier, Arrangement.spacedBy(5.dp)) {
        if (!inside) T(label, size = 13.sp, color = Mute)
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label },
            textStyle = TextStyle(color = Ink, fontSize = 14.sp, fontFamily = Sofia), singleLine = true, interactionSource = source, cursorBrush = SolidColor(Ink),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }),
            decorationBox = { inner ->
                Row(
                    Modifier.clip(Round).background(Panel).border(1.5.dp, if (focused) Ink.copy(alpha = 0.7f) else Raised, Round).height(38.dp).padding(start = 10.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (icon != null) Glyph(icon, 16.dp, Mute)
                    Box(Modifier.weight(1f), Alignment.CenterStart) { if (inside && value.isEmpty()) T(label, color = Mute, lines = 1); inner() }
                    if (inside && value.isNotEmpty()) IconPress(Icons.Close, t("Clear"), size = 28.dp, glyph = 14.dp) { onChange("") }
                }
            },
        )
    }
}

@Composable
private fun bar() = defaultScrollbarStyle().copy(unhoverColor = Ink.copy(alpha = 0.16f), hoverColor = Ink.copy(alpha = 0.45f), thickness = 8.dp)

@Composable
fun BoxScope.Bar(state: LazyListState) = VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = bar())

@Composable
fun BoxScope.Bar(state: LazyGridState) = VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = bar())

/** True while someone types, when letters are no shortcuts. */
var typing = false; private set

class Choice(val label: String, val selected: Boolean = false, val pick: () -> Unit)

/** A short list to pick one thing from. */
@Composable
fun ChoiceDialog(title: String, choices: List<Choice>, onClose: () -> Unit) = Dialog(onClose, DialogProperties()) {
    Column(Modifier.widthIn(min = 260.dp, max = 420.dp).heightIn(max = 520.dp).background(Panel, Round).border(1.dp, Raised, Round).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        T(title, size = 17.sp, bold = true)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            choices.forEach { c ->
                Press({ onClose(); c.pick() }, Modifier.fillMaxWidth(), active = c.selected) {
                    Row(verticalAlignment = Alignment.CenterVertically) { T(c.label, Modifier.weight(1f), bold = c.selected); if (c.selected) Glyph(Icons.Check, 16.dp) }
                }
            }
        }
    }
}

fun clock(time: Long): String = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { "%d:%02d".format(java.util.Locale.ROOT, it.hour, it.minute) }

fun duration(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
}

/** The computer's own windows for picking files. They need the interface's thread, which keeps working meanwhile. */
fun pickFile(vararg kinds: String): java.io.File? = java.awt.FileDialog(null as java.awt.Frame?, "Iptv Ultra", java.awt.FileDialog.LOAD).run {
    // Windows ignores the filter and reads the pattern, macOS does the reverse.
    if (isWindows) file = kinds.joinToString(";") { "*.$it" } else setFilenameFilter { _, n -> kinds.any { n.endsWith(".$it", true) } }
    isVisible = true
    files.firstOrNull()
}

fun saveFile(name: String): java.io.File? = java.awt.FileDialog(null as java.awt.Frame?, "Iptv Ultra", java.awt.FileDialog.SAVE).run {
    file = name; isVisible = true
    file?.let { java.io.File(directory, it) }
}

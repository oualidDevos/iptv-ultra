package ultra.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ultra.core.*

/** As OpenSubtitles names them, each in its own language. */
private val languages = listOf(
    "ar" to "العربية", "fr" to "Français", "en" to "English", "es" to "Español", "de" to "Deutsch", "it" to "Italiano",
    "pt-pt" to "Português", "pt-br" to "Português (Brasil)", "nl" to "Nederlands", "tr" to "Türkçe", "ru" to "Русский",
)

/** Finds subtitles for what is playing, and shows the chosen one right away. */
@Composable
fun SubtitleSearch(m: Model, item: Item, onClose: () -> Unit) {
    if (m.user.subtitleKey.isBlank()) return NoKey(m, onClose)
    val scope = rememberCoroutineScope()
    var wanted by remember { mutableStateOf<Wanted?>(null) }
    var title by remember { mutableStateOf("") }
    var language by remember { mutableStateOf(m.user.searchLanguage.ifBlank { Words.code }) }
    var tries by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<List<Found>?>(null) }
    var problem by remember { mutableStateOf("") }
    var fetching by remember { mutableStateOf<Found?>(null) }
    val chosen = remember { FocusRequester() }

    LaunchedEffect(item.id) { m.wanted(item).let { title = it.title; wanted = it } }
    LaunchedEffect(wanted, language, tries) {
        val w = wanted ?: return@LaunchedEffect
        list = null; problem = ""
        try { list = m.findSubtitles(w, language) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
    }

    fun search() { if (title.isNotBlank()) { wanted = wanted?.let { if (it.title == title.trim()) it else it.copy(title = title.trim(), year = "") }; tries++ } }
    fun use(f: Found) {
        if (fetching != null) return
        fetching = f; problem = ""
        scope.launch {
            try { m.useSubtitles(f, item); onClose() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) }
            fetching = null
        }
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        if (LocalTv.current) LaunchedEffect(Unit) { delay(80); runCatching { chosen.requestFocus() } }
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(0.94f).padding(horizontal = 12.dp).background(Panel, Round).padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val w = wanted
                T(if (w != null && w.season > 0) tr("Subtitles for season %1\$s, episode %2\$s", w.season, w.episode) else tr("Search for subtitles"), Modifier.weight(1f), 20.sp, bold = true, lines = 1)
                IconPress(Icons.Close, tr("Close"), onClick = onClose)
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(title, { title = it }, tr("Title"), Modifier.weight(1f), ime = ImeAction.Search, onDone = ::search)
                IconPress(Icons.Search, tr("Search"), base = Raised, size = 50.dp, onClick = ::search)
            }
            val sorted = remember { languages.sortedByDescending { it.first == language } }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(sorted, key = { it.first }) { (code, name) ->
                    Press({ language = code }, Modifier.heightIn(min = 46.dp).then(if (code == sorted[0].first) Modifier.focusRequester(chosen) else Modifier), base = if (code == language) Raised else androidx.compose.ui.graphics.Color.Transparent, active = code == language) { T(name, bold = code == language, lines = 1) }
                }
            }
            if (problem.isNotBlank()) T(problem, color = Bars[0])
            val l = list
            when {
                l == null -> if (problem.isBlank()) T(tr("Searching"), color = Mute)
                l.isEmpty() -> T(tr("Nothing found. Try another language, or a shorter title."), color = Mute)
                else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(l, key = { it.fileId }) { f ->
                        Press({ use(f) }, Modifier.fillMaxWidth(), base = Ground) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                T(f.release.ifBlank { title }, bold = true, lines = 2)
                                T(if (fetching == f) tr("Loading") else tr("%s downloads", "%,d".format(Words.locale, f.downloads)) + if (f.forDeaf) "   " + tr("Describes sounds too") else "", size = 14.sp, dim = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoKey(m: Model, onClose: () -> Unit) = Dialog(onClose) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.widthIn(max = 460.dp).background(Panel, Round).padding(22.dp), Arrangement.spacedBy(12.dp)) {
        T(tr("Search for subtitles"), size = 20.sp, bold = true)
        T(tr("This needs a free key from opensubtitles.com, once. You type it in Settings."), color = Mute)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(tr("Set it up"), modifier = Modifier.focusRequester(first), main = true) { onClose(); m.playback.player.pause(); m.full = false; m.go(Tab.SETTINGS); m.settingUpSubtitles = true }
            Action(tr("Close"), onClick = onClose)
        }
    }
}

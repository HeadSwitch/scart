package de.scart.tv.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key as ComposeKey
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.LIVE
import de.scart.tv.data.Title
import de.scart.tv.net.Pairing
import de.scart.tv.tr
import kotlinx.coroutines.delay

@Stable
class SearchMemory {
    var text by mutableStateOf("")
    var hits by mutableStateOf<List<Title>?>(null)
    var hitsFor = ""
    val state = LazyGridState()
    var focus: String? = null
    /** Zaehlt hoch, wenn der Fokus zum Treffer [focus] springen soll, der schon zu sehen ist. */
    var jumps by mutableIntStateOf(0)
}

/** Vom Handy oder von der Spracherkennung. Ein eigenes Objekt, damit auch zweimal dasselbe zaehlt. */
private class Heard(val texts: List<String>)

/** Eigene Tastatur links, Treffer rechts: Die Tastatur des Systems wuerde die Treffer verdecken. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(app: Ui) {
    val m = app.memory { SearchMemory() }
    val context = LocalContext.current
    val mic = remember { FocusRequester() }
    var heard by remember { mutableStateOf<Heard?>(null) }
    /** Die Tastatur des Systems ist offen und wartet auf ein Diktat. */
    var dictating by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf<Pairing?>(null) }
    var showCode by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { phone?.close() } }

    var asked by remember { mutableLongStateOf(0L) }
    val recognizer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val texts = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        // Manche Geraete melden eine Spracherkennung an, die sofort wieder zugeht. Dann bleibt die Tastatur.
        if (texts.isNotEmpty()) heard = Heard(texts) else if (SystemClock.elapsedRealtime() - asked < 1500) dictating = true
    }
    fun speak() {
        val ask = speechIntent()
        if (ask.resolveActivity(context.packageManager) == null) {
            dictating = true
            return
        }
        asked = SystemClock.elapsedRealtime()
        try {
            recognizer.launch(ask)
        } catch (e: ActivityNotFoundException) {
            dictating = true
        } catch (e: SecurityException) {
            dictating = true
        }
    }
    LaunchedEffect(heard) {
        val h = heard ?: return@LaunchedEffect
        // Mit dem Feld fuers Diktat verschwindet auch der Fokus, bis die Treffer da sind, gehoert er dem Knopf.
        dictating = false
        showCode = false
        repeat(2) { withFrameNanos { } }
        runCatching { mic.requestFocus() }
        val (text, hits) = app.library.searchHeard(h.texts)
        m.hitsFor = text
        m.text = text
        m.hits = hits.takeIf { text.isNotEmpty() }
        m.state.scrollToItem(0)
        if (hits.isNotEmpty()) {
            m.focus = hits.first().key
            app.oweFocus()
            m.jumps++
        }
    }
    phone?.takeIf { showCode }?.let {
        return PairingScreen(
            it, tr(R.string.speak_phone_title),
            listOf(tr(R.string.speak_tap) to tr(R.string.speak_tap_text), tr(R.string.speak_send) to tr(R.string.speak_send_text)),
        ) {
            showCode = false
            app.oweFocus()
            m.focus = null
        }
    }
    LaunchedEffect(m.text) {
        if (m.hits != null && m.hitsFor == m.text) return@LaunchedEffect
        delay(180)
        m.hits = if (m.text.isBlank()) null else app.library.search(m.text)
        m.hitsFor = m.text
        m.state.scrollToItem(0)
    }
    fun type(c: Char) {
        if (m.text.length < 40 && !(c == ' ' && (m.text.isEmpty() || m.text.endsWith(' ')))) m.text += c
    }
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, top = 28.dp).onPreviewKeyEvent { e ->
            if (dictating) return@onPreviewKeyEvent false
            // Angeschlossene Tastatur oder die Tastatur der Fire-TV-App.
            val c = e.utf16CodePoint
            if (e.type == KeyEventType.KeyDown && c > 32 && Character.isLetterOrDigit(c)) {
                type(c.toChar().lowercaseChar())
                true
            } else false
        },
        Arrangement.spacedBy(28.dp),
    ) {
        Column(Modifier.width(232.dp), Arrangement.spacedBy(14.dp)) {
            Row(
                Modifier.size(228.dp, 42.dp).clip(Corner).background(Faint).border(2.dp, if (dictating) Accent else Color.Transparent, Corner)
                    .padding(horizontal = 12.dp),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                Icon(if (dictating) Icons.Mic else Icons.Search, 16.dp, Dim)
                if (dictating) Dictation(m) { heard = Heard(listOf(m.text)) }
                else if (m.text.isEmpty()) Txt(tr(R.string.search_hint), color = Dim) else Txt(m.text, size = 16.sp, weight = FontWeight.Medium)
            }
            Row(Modifier.focusGroup(), Arrangement.spacedBy(4.dp)) {
                IconKey(Icons.Mic, tr(R.string.speak), Modifier.size(126.dp, 35.dp).focusRequester(mic), { m.focus = null }, ::speak)
                IconKey(Icons.Phone, tr(R.string.speak_phone), Modifier.size(100.dp, 35.dp), { m.focus = null }) {
                    // Einmal gescannt, kann das Handy weitersuchen, solange die Suche offen ist.
                    if (phone?.open != true) {
                        phone?.close()
                        phone = app.library.listen(phonePage(context, R.raw.speak)) { heard = Heard(listOf(it)) }
                    }
                    showCode = true
                }
            }
            Keyboard(app, m, ::type)
        }
        val hits = m.hits
        val density = LocalDensity.current
        val spec = remember(density) { with(density) { Pin(12.dp.toPx()) } }
        when {
            dictating && m.text.isEmpty() -> Column(Modifier.width(430.dp).padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
                Txt(tr(R.string.speak_now), size = 22.sp, weight = FontWeight.Bold)
                Txt(tr(R.string.speak_remote), size = 15.sp, height = 22.sp, color = Soft, lines = 3)
                Txt(tr(R.string.speak_remote_no), size = 13.sp, height = 19.sp, color = Dim, lines = 3)
            }
            hits == null -> Unit
            hits.isEmpty() -> Txt(tr(R.string.search_nothing), Modifier.padding(top = 12.dp), color = Dim)
            else -> CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
                val enter = remember(hits) { FocusRequester() }
                val anchor = m.focus?.takeIf { k -> hits.any { it.key == k } } ?: hits.first().key
                LazyVerticalGrid(
                    GridCells.Fixed(5), Modifier.fillMaxSize().focusRestorer(enter), m.state,
                    contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = Edge, bottom = 60.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(hits, { it.key }) { t ->
                        val focus = remember { FocusRequester() }
                        val jump = m.jumps
                        if (m.focus == t.key) LaunchedEffect(jump) { if (app.claimFocus()) focus.requestFocus() }
                        PosterCard(
                            t.name, t.poster, { app.open(t) }, (if (t.key == anchor) Modifier.focusRequester(enter) else Modifier).focusRequester(focus),
                            logo = t.kind == LIVE,
                            onFocus = { m.focus = t.key },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Keyboard(app: Ui, m: SearchMemory, type: (Char) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (m.focus == null && app.claimFocus()) first.requestFocus() }
    Column(Modifier.focusRestorer(first).focusGroup(), Arrangement.spacedBy(4.dp)) {
        "abcdefghijklmnopqrstuvwxyz0123456789".chunked(6).forEachIndexed { row, letters ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                letters.forEachIndexed { i, c ->
                    val mod = if (row == 0 && i == 0) Modifier.focusRequester(first) else Modifier
                    Key(mod.size(35.dp), { m.focus = null }, { type(c) }) { Txt("$c", size = 15.sp, color = it) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Key(Modifier.size(113.dp, 35.dp), { m.focus = null }, { type(' ') }) { Txt(tr(R.string.key_space), size = 12.sp, color = it) }
            Key(Modifier.size(74.dp, 35.dp), { m.focus = null }, { m.text = "" }) { Txt(tr(R.string.key_clear), size = 12.sp, color = it) }
            Key(Modifier.size(35.dp), { m.focus = null }, { m.text = m.text.dropLast(1) }) { Icon(Icons.Erase, 18.dp, it) }
        }
    }
}

/** Die Tastatur des Systems nimmt auf vielen Fire TVs ein Diktat ueber die Mikrofontaste an, eine eigene darf das nicht. */
@Composable
private fun Dictation(m: SearchMemory, onDone: () -> Unit) {
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        m.text = ""
        field.requestFocus()
        keyboard?.show()
    }
    fun done() {
        keyboard?.hide()
        onDone()
    }
    val back = { e: KeyEvent ->
        if (e.key == ComposeKey.Back) {
            if (e.type == KeyEventType.KeyUp) done()
            true
        } else false
    }
    BasicTextField(
        m.text, { m.text = it.replace('\n', ' ').take(60) },
        Modifier.fillMaxWidth().focusRequester(field).onPreInterceptKeyBeforeSoftKeyboard(back).onPreviewKeyEvent { e ->
            // Ist die Tastatur schon zu, fuehrt jede Richtung zu den Treffern.
            if (e.key == ComposeKey.DirectionDown || e.key == ComposeKey.DirectionUp) {
                if (e.type == KeyEventType.KeyDown) done()
                true
            } else back(e)
        },
        singleLine = true, textStyle = TextStyle(color = Paper, fontSize = 16.sp, fontWeight = FontWeight.Medium), cursorBrush = SolidColor(Paper),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { done() }, onDone = { done() }),
    )
}

/** Fragt die Spracherkennung des Geraets. Fire TV hat keine, Android TV und Google TV schon. */
private fun speechIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Language.locale.toLanguageTag())
    .putExtra(RecognizerIntent.EXTRA_PROMPT, tr(R.string.search_hint))
    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)

@Composable
private fun IconKey(icon: ImageVector, label: String, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) = Key(modifier, onFocus, onClick) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, 17.dp, it)
        Txt(label, size = 13.sp, color = it)
    }
}

@Composable
fun Key(modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit, label: @Composable (Color) -> Unit) =
    Target(onClick, modifier, onFocus = onFocus) { focused ->
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(if (focused) Accent else Faint), Alignment.Center,
        ) { label(if (focused) Ink else Paper) }
    }

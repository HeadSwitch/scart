package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.CategoryRow
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.data.SERIES
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** Kategorien aus- und einblenden und verschieben. Jede Aenderung gilt sofort. */
@Composable
fun CategoriesScreen(app: Ui) {
    val lib = app.library
    var kind by remember { mutableIntStateOf(MOVIE) }
    var rows by remember { mutableStateOf<List<CategoryRow>?>(null) }
    /** Diese Kategorie haengt gerade an Hoch und Runter. */
    var moving by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val tab = remember { FocusRequester() }
    val every = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (app.claimFocus()) tab.requestFocus() }
    LaunchedEffect(kind) {
        rows = lib.dao.categoryRows(kind)
        list.scrollToItem(0)
    }
    // Laeuft weiter, auch wenn man die Seite gleich verlaesst.
    fun save(block: suspend () -> Unit) = app.background.launch { block() }

    fun hide(ids: Set<String>, hidden: Boolean) {
        if (ids.isEmpty()) return
        rows = rows?.map { if (it.id in ids) it.copy(hidden = hidden) else it }
        save { lib.setHidden(kind, ids, hidden) }
    }
    fun move(step: Int) {
        val all = rows ?: return
        val from = all.indexOfFirst { it.id == moving }
        val to = from + step
        if (from >= 0 && to in all.indices) rows = all.toMutableList().apply { add(to, removeAt(from)) }
    }
    fun drop() {
        moving = null
        val order = rows?.map { it.id } ?: return
        save { lib.setOrder(kind, order) }
    }
    BackHandler(moving != null) { drop() }

    val all = rows.orEmpty()
    val at = all.indexOfFirst { it.id == moving }
    // Die verschobene Zeile soll nie am Rand kleben oder verschwinden.
    LaunchedEffect(at) {
        if (at < 0) return@LaunchedEffect
        val seen = list.layoutInfo.visibleItemsInfo
        if (seen.isNotEmpty() && (at <= seen.first().index || at >= seen.last().index - 1)) list.scrollToItem((at - 3).coerceAtLeast(0))
    }

    Column(Modifier.fillMaxSize().padding(start = Rail + 12.dp, top = 28.dp, end = Edge)) {
        Txt(tr(R.string.categories), size = 24.sp, weight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth().padding(top = 16.dp).focusRestorer(tab).focusGroup(), Arrangement.spacedBy(10.dp)) {
            listOf(MOVIE to tr(R.string.movies), SERIES to tr(R.string.series), LIVE to tr(R.string.live_tv)).forEach { (k, name) ->
                Pill(name, { kind = k }, if (k == kind) Modifier.focusRequester(tab) else Modifier, selected = k == kind)
            }
            Spacer(Modifier.weight(1f))
            val foreign = remember(rows) { foreign(all) }
            if (foreign.isNotEmpty() && all.any { it.id in foreign && !it.hidden }) Pill(tr(R.string.only_language, Names.languageName(Language.code)), {
                // Der Knopf verschwindet gleich, der Fokus geht vorher zum Nachbarn.
                every.requestFocus()
                hide(foreign, true)
            })
            if (all.isNotEmpty()) {
                val some = all.any { it.hidden }
                Pill(if (some) tr(R.string.show_every) else tr(R.string.hide_every), { hide(all.mapTo(HashSet()) { it.id }, !some) }, Modifier.focusRequester(every))
            }
        }
        Txt(
            if (moving != null) tr(R.string.categories_moving) else tr(R.string.categories_help),
            Modifier.padding(top = 14.dp, bottom = 8.dp), size = 13.sp, color = if (moving != null) Paper else Dim,
        )
        val first = remember(kind) { FocusRequester() }
        LazyColumn(
            Modifier.fillMaxSize().focusRestorer(first), list, contentPadding = PaddingValues(bottom = 60.dp),
        ) {
            itemsIndexed(all, { _, c -> c.id }) { i, c ->
                val carried = c.id == moving
                Target(
                    { if (moving != null) drop() else hide(setOf(c.id), !c.hidden) },
                    (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().height(50.dp)
                        .onPreviewKeyEvent { e ->
                            if (!carried) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionUp, Key.DirectionDown -> {
                                    if (e.type == KeyEventType.KeyDown) move(if (e.key == Key.DirectionUp) -1 else 1)
                                    true
                                }
                                // Seitlich hinaus wuerde die Zeile haengen lassen.
                                Key.DirectionLeft, Key.DirectionRight -> true
                                else -> false
                            }
                        }
                        .semantics { contentDescription = if (c.hidden) tr(R.string.is_hidden, c.name) else c.name },
                    onLongClick = { if (moving == null) moving = c.id },
                ) { focused ->
                    val fg = if (carried) Ink else if (c.hidden) Faded else Paper
                    Row(
                        Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                            .background(if (carried) Accent else if (focused) Color.White.copy(alpha = .16f) else Color.Transparent)
                            .padding(horizontal = 16.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        // Der Rohname: Sonst sehen "DE | Horror" und "EN | Horror" gleich aus.
                        Txt(c.raw.ifEmpty { c.name }, Modifier.weight(1f), size = 15.sp, color = fg, weight = FontWeight.Medium)
                        Txt("${c.count}", size = 13.sp, color = if (carried) Ink else Dim)
                        if (carried) Icon(Icons.Move, 20.dp, Ink) else Toggle(!c.hidden)
                    }
                }
            }
        }
    }
}

/** Kategorien, die sich als andere Sprache ausweisen, falls es daneben auch welche in der eigenen gibt. */
private fun foreign(all: List<CategoryRow>): Set<String> {
    val languages = all.associate { it.id to Names.categoryMarks(it.raw).language }
    if (Language.code !in languages.values) return emptySet()
    return languages.filterValues { it != null && it != Language.code && it != Names.MULTI }.keys
}

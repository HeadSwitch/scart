package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.Continue
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Progress
import de.scart.tv.data.SERIES
import de.scart.tv.data.SyncState
import de.scart.tv.data.Title
import de.scart.tv.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

const val ROW_SIZE = 24

/** Eine Reihe. [load] wird erst aufgerufen, wenn sie in Sicht kommt. */
class Shelf(
    val id: String, val name: String, val wide: Boolean, val more: Screen.Grid?, val ranked: Boolean = false,
    val load: suspend () -> List<Card>,
)

/** Eine Kachel: Titel und, bei "Weiterschauen", die gemerkte Stelle. */
data class Card(val title: Title, val progress: Progress? = null)

/** Ueberlebt den Wechsel auf eine Detailseite, damit man an derselben Stelle weitermacht. */
@Stable
class ShelfMemory {
    val list = LazyListState()
    val rows = HashMap<String, LazyListState>()
    /** Je Reihe die zuletzt angesteuerte Kachel. */
    val last = HashMap<String, String>()
    val content = mutableStateMapOf<String, List<Card>>()
    var shelves by mutableStateOf<List<Shelf>?>(null)
    var version: Any? = null
    var focus by mutableStateOf<Pair<String, String>?>(null)
    val guideButton = FocusRequester()
    val hero = mutableStateOf<Facts?>(null)
    var title by mutableStateOf<Title?>(null)
}

@Composable
fun HomeScreen(app: Ui) {
    val lib = app.library
    val going by remember { lib.dao.continueWatching() }.collectAsState(null)
    val favorites by remember { lib.dao.favorites() }.collectAsState(null)
    val films by remember { lib.dao.chart(MOVIE) }.collectAsState(null)
    val shows by remember { lib.dao.chart(SERIES) }.collectAsState(null)
    KeepCharts(lib)
    val g = going
    val f = favorites
    val a = films
    val b = shows
    ShelfScreen(app, listOf(g, f, a, b), tr(R.string.library_empty)) {
        if (g == null || f == null || a == null || b == null) null else buildList {
            continueShelf(g)?.let(::add)
            chart(MOVIE, a)?.let(::add)
            chart(SERIES, b)?.let(::add)
            val (channels, titles) = f.partition { it.kind == LIVE }
            if (channels.isNotEmpty()) add(channelShelf(channels.take(ROW_SIZE)))
            if (titles.isNotEmpty()) add(Shelf("favorites", tr(R.string.favorites), false, null) { titles.take(ROW_SIZE).map { Card(it) } })
            addAll(newest(lib))
        }
    }
}

fun continueShelf(all: List<Continue>): Shelf? =
    if (all.isEmpty()) null else Shelf("continue", tr(R.string.continue_watching), true, null) { all.map { Card(it.title, it.progress) } }

private fun chart(kind: Int, titles: List<Title>): Shelf? =
    if (titles.isEmpty()) null
    else Shelf("chart$kind", tr(if (kind == MOVIE) R.string.top_movies else R.string.top_series), false, null, ranked = true) { titles.map { Card(it) } }

/** Solange die Ansicht offen ist, regelmaessig nachsehen. Abgefragt wird hoechstens alle zwei Stunden. */
@Composable
private fun KeepCharts(lib: Library) {
    val version by lib.version.collectAsState()
    LaunchedEffect(version) {
        lib.refreshCharts()
        while (true) {
            delay(10 * 60_000L)
            lib.refreshCharts()
        }
    }
}

private suspend fun newest(lib: Library): List<Shelf> = listOf(MOVIE, SERIES).filter { lib.dao.hasTitles(it) }.map { kind ->
    val name = if (kind == MOVIE) tr(R.string.new_movies) else tr(R.string.new_series)
    Shelf("new$kind", name, false, Screen.Grid(kind, null, name)) { lib.dao.newest(kind, ROW_SIZE, 0).map { Card(it) } }
}

@Composable
fun KindScreen(app: Ui, kind: Int) {
    val lib = app.library
    val top by remember { lib.dao.chart(kind) }.collectAsState(null)
    KeepCharts(lib)
    val t = top
    ShelfScreen(app, t, tr(if (kind == MOVIE) R.string.no_movies else R.string.no_series)) {
        if (t == null) null else listOfNotNull(chart(kind, t)) + newest(lib).filter { it.id == "new$kind" } + lib.dao.categories(kind).map { c ->
            Shelf("c${c.id}", c.name, false, Screen.Grid(kind, c.id, c.name)) {
                lib.dao.inCategory(kind, c.id, ROW_SIZE, 0).map { Card(it) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfScreen(
    app: Ui, input: Any?, empty: String,
    /** Aendert sich mit dem Inhalt der Reihen, zusaetzlich zum Abruf der Quelle. */
    stamp: Any? = null,
    sync: StateFlow<SyncState> = app.library.sync, build: suspend () -> List<Shelf>?,
) {
    val m = app.memory { ShelfMemory() }
    val loaded by app.library.version.collectAsState()
    val version = loaded to stamp
    LaunchedEffect(input, version) {
        val shelves = build() ?: return@LaunchedEffect
        // Nach einem Abruf schon gezeigte Reihen ersetzen statt leeren, sonst verliert die Kachel den Fokus.
        if (m.version != version) shelves.filter { it.more != null && it.id in m.content }.forEach { m.content[it.id] = it.load() }
        m.version = version
        // Reihen aus Verlauf und Favoriten aendern sich waehrend der Nutzung, der Rest nur mit der Quelle.
        shelves.filter { it.more == null }.forEach { m.content[it.id] = it.load() }
        m.shelves = shelves
        // Gibt es den angesteuerten Titel nicht mehr, uebernimmt ein sichtbarer Nachbar, notfalls der allererste.
        val at = m.focus
        if (at != null && (shelves.none { it.id == at.first } || m.content[at.first].orEmpty().none { it.title.key == at.second })) {
            if (!app.menuOpen) app.oweFocus()
            val row = m.content[at.first].orEmpty().takeIf { shelves.any { it.id == at.first } }.orEmpty()
            val near = row.getOrNull((m.rows[at.first]?.firstVisibleItemIndex ?: 0).coerceAtMost(row.lastIndex))
            if (near == null) m.list.scrollToItem(0)
            m.focus = near?.let { at.first to it.title.key }
        }
    }
    FollowFocus(app.library, m.title, m.hero)
    val scope = rememberCoroutineScope()
    /** Offenes Menue einer Kachel aus "Weiterschauen" und wohin der Fokus danach zurueckgeht. */
    var menu by remember { mutableStateOf<Pair<Card, FocusRequester>?>(null) }

    Box(Modifier.fillMaxSize()) {
        Backdrop(m.hero.value?.takeIf { it.title.kind != LIVE })
        SideEffect { app.shown = m.hero.value }
        val shelves = m.shelves ?: return@Box
        if (shelves.isEmpty()) return@Box Notice(app, if (LocalProfile.current.kids) tr(R.string.kids_empty) else empty, sync)
        Column(Modifier.fillMaxSize().arrive()) {
            Box(Modifier.fillMaxWidth().height(262.dp).padding(start = Rail + 12.dp, bottom = 12.dp), Alignment.BottomStart) {
                m.hero.value?.let { if (it.title.kind == LIVE) LiveInfo(app.library, it.title) else HeroInfo(it) }
                val button = when (app.place.screen) {
                    Screen.Live -> tr(R.string.tv_guide) to Screen.Guide
                    Screen.Torrents -> tr(R.string.torrent_form_title) to Screen.TorrentAdd
                    else -> null
                }
                button?.let { (name, to) ->
                    Pill(name, { app.open(to) }, Modifier.align(Alignment.BottomEnd).padding(end = Edge, bottom = 4.dp).focusRequester(m.guideButton))
                }
            }
            val density = LocalDensity.current
            val vertical = remember(density) { Pin(with(density) { 38.dp.toPx() }) }
            val horizontal = remember(density) { Pin(with(density) { (Rail + 12.dp).toPx() }) }
            CompositionLocalProvider(LocalBringIntoViewSpec provides vertical) {
                LazyColumn(Modifier.fillMaxSize(), m.list, contentPadding = PaddingValues(bottom = 240.dp)) {
                    items(shelves, { it.id }) { shelf ->
                        LaunchedEffect(shelf, m.version) {
                            if (shelf.id !in m.content) m.content[shelf.id] = shelf.load()
                        }
                        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontal) {
                            ShelfRow(app, m, shelf, shelf === shelves.first(), { card, back -> menu = card to back }) { key -> scope.launch { app.library.toggleFavorite(key) } }
                        }
                    }
                }
            }
        }
        menu?.let { (card, _) ->
            BackHandler { menu = null }
            Box(Modifier.align(Alignment.CenterEnd)) { ContinuePanel(app, card) { menu = null } }
        }
    }
    menu?.let { (_, back) -> DisposableEffect(back) { onDispose { runCatching { back.requestFocus() } } } }
}

/** Was sich mit einer Kachel aus "Weiterschauen" machen laesst. */
@Composable
private fun ContinuePanel(app: Ui, card: Card, close: () -> Unit) {
    val lib = app.library
    val t = card.title
    val favorite by produceState<Boolean?>(null) { value = lib.dao.isFavorite(lib.dao.family(t.key).ifEmpty { listOf(t.key) }).first() }
    val known = favorite ?: return
    val p = card.progress
    ChoicePanel(
        t.name,
        listOf(
            PanelRow(tr(R.string.seen_mark), p?.season?.let { tr(R.string.season_episode, it, p.number ?: 0) }),
            PanelRow(tr(R.string.continue_remove), tr(R.string.continue_remove_text)),
            PanelRow(tr(if (known) R.string.favorite_remove else R.string.favorite_add)),
        ),
        -1,
    ) { i ->
        app.background.launch {
            when (i) {
                0 -> lib.setWatched(t, if (t.series) lib.dao.episodes(t.key).filter { it.key == p?.key } else emptyList(), true)
                1 -> lib.leave(t)
                else -> lib.toggleFavorite(t.key)
            }
        }
        close()
    }
}

@Composable
private fun ShelfRow(app: Ui, m: ShelfMemory, shelf: Shelf, first: Boolean, onMenu: (Card, FocusRequester) -> Unit, onFavorite: (String) -> Unit) {
    val items = m.content[shelf.id]
    val state = m.rows.getOrPut(shelf.id) { LazyListState() }
    val firstItem = remember { FocusRequester() }
    // Dorthin geht der Fokus beim Betreten der Reihe.
    val anchor = m.last[shelf.id]?.takeIf { k -> items.orEmpty().any { it.title.key == k } } ?: items?.firstOrNull()?.title?.key
    Column(Modifier.height(if (shelf.wide) 222.dp else 218.dp)) {
        Txt(shelf.name, Modifier.padding(start = Rail + 12.dp, top = 8.dp), size = 15.sp, weight = FontWeight.SemiBold)
        if (!items.isNullOrEmpty()) LazyRow(
            Modifier.fadeUnderRail().focusRestorer(firstItem), state,
            contentPadding = PaddingValues(start = Rail + 12.dp, end = Edge, top = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(items, { it.title.key }) { t ->
                val here = shelf.id to t.title.key
                val start = if (m.focus == null) first && t === items.first() else m.focus == here
                val focus = remember { FocusRequester() }
                // Beim Betreten der Ansicht: gemerkte Kachel, sonst die erste.
                if (start) LaunchedEffect(Unit) { if (app.claimFocus()) focus.requestFocus() }
                var mod: Modifier = Modifier.focusRequester(focus)
                if (first && (app.place.screen == Screen.Live || app.place.screen == Screen.Torrents)) mod = mod.focusProperties { up = m.guideButton }
                if (t.title.key == anchor) mod = mod.focusRequester(firstItem)
                val onFocus = {
                    m.focus = here
                    m.last[shelf.id] = t.title.key
                    m.title = t.title
                }
                val open = { app.open(t.title) }
                if (shelf.wide) {
                    val p = t.progress
                    val note = if (p?.season != null) tr(R.string.season_episode, p.season, p.number ?: 0)
                    else p?.let { tr(R.string.time_left, duration(((it.duration - it.position) / 60_000).toInt().coerceAtLeast(1))) }
                    WideCard(
                        t.title.name, note, wideImage(app, t.title), p?.fraction ?: 0f, open, mod,
                        onLongClick = { onMenu(t, focus) }, onFocus = onFocus,
                    )
                } else if (t.title.kind == LIVE) ChannelCard(
                    t.title.name, t.title.poster, open, mod, onLongClick = { onFavorite(t.title.key) }, onFocus = onFocus,
                ) else if (shelf.ranked) RankCard(
                    items.indexOf(t) + 1, t.title.name, t.title.poster ?: extraPoster(app, t.title), open, mod,
                    onLongClick = { onFavorite(t.title.key) }, onFocus = onFocus,
                ) else PosterCard(
                    t.title.name, t.title.poster ?: extraPoster(app, t.title), open, mod,
                    onLongClick = { onFavorite(t.title.key) }, onFocus = onFocus,
                )
            }
            if (shelf.more != null && items.size >= ROW_SIZE) item("more") {
                MoreCard({ app.open(shelf.more) })
            }
        }
    }
}

/** Weggeblaetterte Poster laufen links aus, statt unter den Menuesymbolen zu liegen. */
private fun Modifier.fadeUnderRail() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val end = Rail.toPx()
    drawRect(
        Brush.horizontalGradient(0f to Color.Transparent, .75f to Color.Transparent, 1f to Color.Black, endX = end),
        size = Size(end, size.height), blendMode = BlendMode.DstIn,
    )
}

/** Querformat fuer "Weiterschauen": Hintergrundbild, sonst das Poster. */
@Composable
private fun wideImage(app: Ui, t: Title): String? {
    var url by remember(t.key) { mutableStateOf(t.backdrop) }
    LaunchedEffect(t.key) { url = app.library.dao.extra(t.key)?.backdrop ?: t.backdrop ?: t.poster }
    return url
}

@Composable
private fun extraPoster(app: Ui, t: Title): String? {
    var url by remember(t.key) { mutableStateOf<String?>(null) }
    LaunchedEffect(t.key) { url = app.library.dao.extra(t.key)?.poster }
    return url
}

/** Statt Inhalt: ein Satz, dazu der Stand des Abrufs. */
@Composable
fun Notice(app: Ui, text: String, source: StateFlow<SyncState> = app.library.sync) {
    val sync by source.collectAsState()
    val busy = sync is SyncState.Running
    // Waehrend des Ladens nichts ansteuern: Der Fokus gehoert gleich dem ersten Titel.
    LaunchedEffect(busy) {
        if (!busy) {
            delay(800)
            app.focusMenu()
        }
    }
    Box(Modifier.fillMaxSize().padding(start = Rail), Alignment.Center) {
        when (val s = sync) {
            is SyncState.Running -> Txt(s.step, size = 16.sp, color = Dim)
            is SyncState.Failed -> Txt(s.message, size = 16.sp, color = Dim, lines = 3)
            SyncState.Idle -> Txt(
                text, Modifier.widthIn(max = 440.dp), size = 16.sp, height = 23.sp, color = Dim, lines = 3, align = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Stable
class GridMemory {
    val state = LazyGridState()
    val items = mutableStateListOf<Title>()
    var end by mutableStateOf(false)
    var version = -1
    var focus: String? = null
}

@Composable
fun GridScreen(app: Ui, screen: Screen.Grid) {
    val m = app.memory { GridMemory() }
    val version by app.library.version.collectAsState()
    val nearEnd by remember {
        derivedStateOf { (m.state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= m.items.size - 28 }
    }
    LaunchedEffect(nearEnd, m.items.size, version) {
        if (m.version != version) {
            if (m.version != -1 && !app.menuOpen) app.oweFocus()
            m.items.clear()
            m.end = false
            m.version = version
        }
        if (!nearEnd || m.end) return@LaunchedEffect
        val dao = app.library.dao
        val page = if (screen.category == null) dao.newest(screen.kind, 84, m.items.size)
        else dao.inCategory(screen.kind, screen.category, 84, m.items.size)
        val known = m.items.mapTo(HashSet()) { it.key }
        m.items += page.filter { it.key !in known }
        m.end = page.size < 84
    }
    PosterGrid(app, screen.name, m.items, m.state, m.focus) { m.focus = it }
}

@Composable
fun FavoritesScreen(app: Ui) {
    val m = app.memory { GridMemory() }
    val all by remember { app.library.dao.favorites() }.collectAsState(null)
    val list = all ?: return
    if (list.isEmpty()) Notice(app, tr(R.string.no_favorites))
    else PosterGrid(app, tr(R.string.favorites), list, m.state, m.focus) { m.focus = it }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PosterGrid(app: Ui, name: String, items: List<Title>, state: LazyGridState, focus: String?, onFocus: (String) -> Unit) {
    val density = LocalDensity.current
    val spec = remember(density) { Pin(with(density) { 84.dp.toPx() }) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val anchor = focus?.takeIf { k -> items.any { it.key == k } } ?: items.firstOrNull()?.key
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        LazyVerticalGrid(
            GridCells.Fixed(7), Modifier.fillMaxSize().focusRestorer(first), state,
            contentPadding = PaddingValues(start = Rail + 12.dp, end = Edge, top = 28.dp, bottom = 60.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Txt(name, Modifier.padding(bottom = 4.dp), size = 24.sp, weight = FontWeight.Bold)
            }
            items(items, { it.key }) { t ->
                val requester = remember { FocusRequester() }
                if (if (focus == null) t === items.first() else focus == t.key) {
                    LaunchedEffect(Unit) { if (app.claimFocus()) requester.requestFocus() }
                }
                var mod: Modifier = Modifier.focusRequester(requester)
                if (t.key == anchor) mod = mod.focusRequester(first)
                PosterCard(
                    t.name, t.poster ?: extraPoster(app, t), { app.open(t) }, mod, logo = t.kind == LIVE,
                    onLongClick = { scope.launch { app.library.toggleFavorite(t.key) } }, onFocus = { onFocus(t.key) },
                )
            }
        }
    }
}

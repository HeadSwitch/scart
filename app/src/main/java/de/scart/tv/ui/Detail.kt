package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import de.scart.tv.R
import de.scart.tv.data.Copy
import de.scart.tv.data.Episode
import de.scart.tv.data.Person
import de.scart.tv.data.Progress
import de.scart.tv.data.SourceException
import de.scart.tv.data.Title
import de.scart.tv.data.inCopy
import de.scart.tv.tr
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Stable
class DetailMemory {
    val list = LazyListState()
    val episodesRow = LazyListState()
    val copyButton = FocusRequester()
    var facts by mutableStateOf<Facts?>(null)
    var episodes by mutableStateOf<List<Episode>?>(null)
    var similar by mutableStateOf<List<Title>>(emptyList())
    var error by mutableStateOf<String?>(null)
    var season by mutableStateOf<Int?>(null)
    var focus: String? = null
    var copies by mutableStateOf<List<Copy>>(emptyList())
    /** Die Fassung, die abgespielt wird. */
    var copy by mutableStateOf<Copy?>(null)
}

/** Womit die Haupttaste weitermacht: angefangene oder naechste Folge, sonst die erste. */
fun resumeEpisode(episodes: List<Episode>, progress: List<Progress>): Episode? {
    val last = progress.firstOrNull() ?: return episodes.firstOrNull()
    val i = episodes.indexOfFirst { it.key == last.key }
    if (i < 0) return episodes.firstOrNull()
    return if (last.finished) episodes.getOrNull(i + 1) ?: episodes.first() else episodes[i]
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(app: Ui, key: String) {
    val lib = app.library
    val m = app.memory { DetailMemory() }
    val family = m.copies.map { it.title.key }.ifEmpty { listOf(key) }
    val progress by remember(family) { lib.dao.progressOf(family) }.collectAsState(null)
    val favorite by remember(family) { lib.dao.isFavorite(family) }.collectAsState(false)
    var choosing by remember { mutableStateOf(false) }
    /** Zu welcher Folge gerade gefragt wird, was gesehen ist, und wohin der Fokus danach zurueckgeht. */
    var marking by remember { mutableStateOf<Pair<Episode?, FocusRequester>?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val t = lib.dao.title(key) ?: return@LaunchedEffect app.back().let { }
        if (m.facts == null) m.facts = Facts(t, lib.dao.extra(key))
        // Auch nach der Rueckkehr aus dem Player: Dort laesst sich die Fassung ebenfalls wechseln.
        m.copies = lib.copies(key)
        m.copy = lib.chosen(m.copies, key)
        m.similar = lib.dao.similar(t.kind, t.categoryId, m.copies.map { it.title.key }, 20)
        m.facts = Facts(t, lib.enrich(t, full = true))
    }
    // Der Player speichert die Wahl im Hintergrund, manchmal erst, wenn diese Seite schon offen ist.
    LaunchedEffect(m.copies) {
        if (m.copies.size > 1) lib.dao.choiceOf(family).distinctUntilChanged().collectLatest { chosen ->
            val c = m.copies.find { it.title.key == chosen && chosen != m.copy?.title?.key } ?: return@collectLatest
            // Erst die Folgen, dann der Wechsel: Sonst verschwindet kurz die Taste, auf der der Fokus steht.
            if (c.title.series) try {
                m.episodes = lib.dao.episodes(c.title.key).ifEmpty { lib.loadEpisodes(c.title) }
            } catch (e: SourceException) {
                m.episodes = null
            }
            m.copy = c
        }
    }
    LaunchedEffect(m.copy?.title?.key) {
        val t = m.copy?.title?.takeIf { it.series } ?: return@LaunchedEffect
        val known = lib.dao.episodes(t.key)
        // Nie die Folgen der einen Fassung neben dem Titel der anderen stehen lassen.
        if (known.isNotEmpty()) m.episodes = known else if (m.episodes?.firstOrNull()?.titleKey != t.key) m.episodes = null
        m.error = null
        try {
            m.episodes = lib.loadEpisodes(t)
        } catch (e: SourceException) {
            m.error = e.message
            m.episodes = emptyList()
        }
    }

    // Das Bild steht schon, waehrend der Rest noch laedt.
    (m.facts ?: app.shown?.takeIf { it.title.key == key })?.let { Backdrop(it) }
    val facts = m.facts ?: return
    val copy = m.copy ?: return
    val rows = progress ?: return
    val title = copy.title
    val seen = remember(rows, title, m.episodes) { rows.inCopy(title.key, if (title.series) m.episodes.orEmpty() else null) }
    val current = if (title.series) m.episodes?.let { resumeEpisode(it, seen) } else null
    val seasons = remember(m.episodes) { m.episodes.orEmpty().map { it.season }.distinct() }
    val season = m.season?.takeIf { it in seasons } ?: current?.season
    val density = LocalDensity.current
    val vertical = remember(density) { with(density) { Margin(96.dp.toPx(), 36.dp.toPx()) } }
    val horizontal = remember(density) { with(density) { Pin(48.dp.toPx()) } }
    val fade by remember { derivedStateOf { if (m.list.firstVisibleItemIndex > 0) 1f else (m.list.firstVisibleItemScrollOffset / 600f).coerceIn(0f, 1f) } }

    Box(Modifier.fillMaxSize().arrive()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade * .8f }.background(Ink))
        CompositionLocalProvider(LocalBringIntoViewSpec provides vertical) {
            LazyColumn(Modifier.fillMaxSize(), m.list, contentPadding = PaddingValues(bottom = 48.dp)) {
                item("info") {
                    val toTop: () -> Unit = { scope.launch { m.list.animateScrollToItem(0) } }
                    Column(Modifier.height(if (title.series) 340.dp else 400.dp).padding(start = 48.dp, bottom = 18.dp), Arrangement.Bottom) {
                        HeroInfo(facts, plotLines = 5)
                        Row(Modifier.padding(top = 18.dp), Arrangement.spacedBy(10.dp)) {
                            Actions(app, m, title, current, seen, favorite, toTop, { scope.launch { lib.toggleFavorite(key) } }, { back -> marking = current to back }) { choosing = true }
                        }
                    }
                }
                if (title.series) item("episodes") {
                    val all = m.episodes
                    CompositionLocalProvider(LocalBringIntoViewSpec provides horizontal) {
                        when {
                            all == null -> Txt(tr(R.string.episodes_loading), Modifier.padding(48.dp, 12.dp), color = Dim)
                            all.isEmpty() -> Txt(m.error ?: tr(R.string.episodes_none), Modifier.padding(48.dp, 12.dp), color = Dim, lines = 2)
                            else -> Episodes(app, m, title, all, seasons, season, current, seen) { e, back -> marking = e to back }
                        }
                    }
                }
                val cast = facts.extra?.cast.orEmpty()
                if (cast.isNotEmpty()) item("cast") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides horizontal) { Cast(cast) }
                }
                if (m.similar.isNotEmpty()) item("similar") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides horizontal) {
                        Column {
                            Heading(tr(R.string.similar))
                            val enter = remember { FocusRequester() }
                            val anchor = m.focus?.takeIf { k -> m.similar.any { it.key == k } } ?: m.similar.first().key
                            LazyRow(
                                Modifier.focusRestorer(enter), contentPadding = PaddingValues(48.dp, 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                items(m.similar, { it.key }) { t ->
                                    val focus = remember { FocusRequester() }
                                    if (m.focus == t.key) LaunchedEffect(Unit) { if (app.claimFocus()) focus.requestFocus() }
                                    PosterCard(
                                        t.name, t.poster, { app.open(Screen.Detail(t.key)) },
                                        (if (t.key == anchor) Modifier.focusRequester(enter) else Modifier).focusRequester(focus),
                                        onFocus = { m.focus = t.key },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (choosing) {
            BackHandler { choosing = false }
            Box(Modifier.align(Alignment.CenterEnd)) {
                CopyPanel(lib, m.copies, title.key) { c ->
                    choosing = false
                    if (c.title.key != title.key) {
                        m.copy = c
                        m.episodes = if (c.title.series) null else m.episodes
                        app.background.launch { lib.choose(c.title) }
                    }
                }
            }
        }
        marking?.let { (e, _) ->
            BackHandler { marking = null }
            Box(Modifier.align(Alignment.CenterEnd)) { SeenPanel(app, title, m.episodes.orEmpty(), e, season, seen) { marking = null } }
        }
    }
    marking?.let { (_, back) -> DisposableEffect(back) { onDispose { runCatching { back.requestFocus() } } } }
    // Aus der Auswahl zurueck auf den Knopf, der sie geoeffnet hat.
    if (choosing) DisposableEffect(Unit) { onDispose { runCatching { m.copyButton.requestFocus() } } }
}

@Composable
private fun Actions(
    app: Ui, m: DetailMemory, title: Title, current: Episode?, seen: List<Progress>, favorite: Boolean,
    toTop: () -> Unit, onFavorite: () -> Unit, onSeen: (FocusRequester) -> Unit, onCopies: () -> Unit,
) {
    val main = remember { FocusRequester() }
    val mine: () -> Unit = {
        m.focus = null
        toTop()
    }
    val ready = !title.series || current != null
    // Bei Serien warten, bis feststeht, mit welcher Folge es weitergeht.
    val settled = ready || m.episodes != null
    LaunchedEffect(settled) { if (settled && m.focus == null && app.claimFocus()) main.requestFocus() }
    val state = seen.firstOrNull { it.key == (current?.key ?: title.key) }?.takeIf { !it.finished && it.position > 0 }
    val part = current?.let { "  " + tr(R.string.episode_short, it.season, it.number) }.orEmpty()
    if (ready) Pill(
        (if (state != null) tr(R.string.resume) else tr(R.string.play)) + part,
        { app.open(Screen.Play(title.key, current?.key, restart = false)) },
        Modifier.focusRequester(main), Icons.Play, onFocus = mine,
    )
    if (ready && state != null) Pill(
        tr(R.string.from_start), { app.open(Screen.Play(title.key, current?.key, restart = true)) }, icon = Icons.Restart, onFocus = mine,
    )
    Pill(
        if (favorite) tr(R.string.favorite_yes) else tr(R.string.favorite_no), onFavorite,
        if (ready) Modifier else Modifier.focusRequester(main), if (favorite) Icons.HeartFull else Icons.Heart, onFocus = mine,
    )
    if (m.copies.size > 1) Pill(tr(R.string.copy_is, m.copy?.label.orEmpty()), onCopies, Modifier.focusRequester(m.copyButton), Icons.Copies, onFocus = mine)
    val watched = !title.series && seen.any { it.key == title.key && it.finished }
    val seenButton = remember { FocusRequester() }
    if (ready) Pill(
        tr(if (watched) R.string.seen else R.string.seen_already),
        { if (title.series) onSeen(seenButton) else app.background.launch { app.library.setWatched(title, emptyList(), !watched) } },
        Modifier.focusRequester(seenButton), Icons.Check, selected = watched, onFocus = mine,
    )
}

/** Folge, alles bis dahin, Staffel oder Serie als gesehen markieren. Ist alles davon gesehen, nimmt OK es zurueck. */
@Composable
private fun SeenPanel(app: Ui, title: Title, all: List<Episode>, episode: Episode?, season: Int?, seen: List<Progress>, close: () -> Unit) {
    val done = remember(seen) { seen.filter { it.finished }.mapTo(HashSet()) { it.key } }
    val choices = remember(all, episode, season) {
        buildList {
            if (episode != null) {
                add(tr(R.string.season_episode, episode.season, episode.number) to listOf(episode))
                val until = all.filter { it.season == episode.season }.let { s -> s.take(s.indexOf(episode) + 1) }
                if (until.size > 1) add(tr(R.string.seen_until, episode.number) to until)
            }
            val here = episode?.season ?: season
            if (here != null) add((if (here == 0) tr(R.string.extras) else tr(R.string.season, here)) to all.filter { it.season == here })
            if (all.any { it.season != here }) add(tr(R.string.seen_series) to all)
        }
    }
    ChoicePanel(
        tr(R.string.seen_mark),
        choices.map { (name, list) ->
            val n = list.count { it.key in done }
            PanelRow(name, if (n == list.size) tr(R.string.seen_undo) else if (list.size == 1) tr(R.string.seen_not) else tr(R.string.seen_count, n, list.size))
        },
        -1,
    ) { i ->
        val list = choices[i].second
        app.background.launch { app.library.setWatched(title, list, !list.all { it.key in done }) }
        close()
    }
}

@Composable
private fun Episodes(
    app: Ui, m: DetailMemory, title: Title, all: List<Episode>, seasons: List<Int>, season: Int?, current: Episode?, seen: List<Progress>,
    onSeen: (Episode, FocusRequester) -> Unit,
) = Column {
    val list = remember(all, season) { all.filter { it.season == season } }
    val byKey = remember(seen) { seen.associateBy { it.key } }
    if (seasons.size > 1) LazyRow(
        Modifier.focusRestorer(), contentPadding = PaddingValues(48.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(seasons) { s ->
            Pill(if (s == 0) tr(R.string.extras) else tr(R.string.season, s), { m.season = s }, selected = s == season, onFocus = {
                if (m.season != s) {
                    m.season = s
                    m.episodesRow.requestScrollToItem(0)
                }
            })
        }
    } else Heading(tr(R.string.episodes))
    LaunchedEffect(Unit) {
        // Beim ersten Oeffnen steht die Folge vorn, mit der es weitergeht.
        val at = list.indexOfFirst { it.key == current?.key }
        if (m.focus == null && at > 0) m.episodesRow.scrollToItem(at)
    }
    val enter = remember(season) { FocusRequester() }
    val anchor = (m.focus ?: current?.key)?.takeIf { k -> list.any { it.key == k } } ?: list.firstOrNull()?.key
    LazyRow(
        Modifier.focusRestorer(enter), m.episodesRow, contentPadding = PaddingValues(48.dp, 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(list, { _, e -> e.key }) { _, e ->
            val p = byKey[e.key]
            val focus = remember { FocusRequester() }
            if (m.focus == e.key) LaunchedEffect(Unit) { if (app.claimFocus()) focus.requestFocus() }
            WideCard(
                "${e.number}. ${e.label}", e.minutes?.let(::duration), e.image ?: m.facts?.backdrop, p?.fraction ?: 0f,
                { app.open(Screen.Play(title.key, e.key, restart = false)) },
                (if (e.key == anchor) Modifier.focusRequester(enter) else Modifier).focusRequester(focus),
                done = p?.finished == true, onLongClick = { onSeen(e, focus) }, onFocus = { m.focus = e.key },
            )
        }
    }
}

@Composable
private fun Heading(text: String) = Txt(text, Modifier.padding(start = 48.dp, top = 8.dp), size = 15.sp, weight = FontWeight.SemiBold)

@Composable
private fun Cast(cast: List<Person>) = Column {
    Heading(tr(R.string.cast))
    LazyRow(
        Modifier.focusRestorer(), contentPadding = PaddingValues(48.dp, 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(cast) { p ->
            // Gleich hoch, sonst fuehrt "Runter" zur hoeheren Nachbarkarte statt zur naechsten Reihe.
            Target({}, Modifier.size(92.dp, 128.dp), grow = 1.05f) { focused ->
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(72.dp).clip(CircleShape).background(if (focused) Accent else Tile), Alignment.Center,
                    ) {
                        val initials = p.name.split(' ').filter { it.isNotEmpty() }.let { w -> listOfNotNull(w.firstOrNull(), w.drop(1).lastOrNull()) }
                        Txt(initials.joinToString("") { it.take(1) }, size = 18.sp, color = Dim, weight = FontWeight.Medium)
                        if (p.photo != null) AsyncImage(
                            p.photo, null, Modifier.fillMaxSize().padding(if (focused) 2.dp else 0.dp).clip(CircleShape),
                            alignment = Alignment.TopCenter, contentScale = ContentScale.Crop,
                        )
                    }
                    Txt(p.name, Modifier.padding(top = 4.dp), size = 11.sp, weight = FontWeight.Medium, lines = 2, align = TextAlign.Center)
                    p.role?.let { Txt(it, Modifier.alpha(.9f), size = 10.sp, color = Dim, align = TextAlign.Center) }
                }
            }
        }
    }
}

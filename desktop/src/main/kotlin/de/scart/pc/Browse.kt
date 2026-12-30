package de.scart.pc

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

private val Edge = 32.dp

private val glows = ConcurrentHashMap<String, ImageBitmap>()

/** Winzig gerechnet und gross gezogen: ein weicher Schein ohne teuren Weichzeichner. */
private fun glow(name: String) = glows.getOrPut(name) {
    val from = SkiaImage.makeFromEncoded(object {}.javaClass.getResourceAsStream("/$name")!!.readBytes())
    Surface.makeRasterN32Premul(16, 9).run {
        canvas.drawImageRect(from, Rect.makeWH(from.width.toFloat(), from.height.toFloat()), Rect.makeWH(16f, 9f), SamplingMode.MITCHELL, null, true)
        makeImageSnapshot().toComposeImageBitmap()
    }
}

/** Das Bild des Titels leuchtet in den Raum, wie ein Fernseher im Dunkeln. */
@Composable
private fun Light(name: String?) = Crossfade(name, animationSpec = tween(500)) { n ->
    if (n != null) Box(Modifier.fillMaxWidth().height(620.dp)) {
        Image(glow(n), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, alpha = .3f, filterQuality = FilterQuality.High)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 1f to Ink)))
    }
}

@Composable
fun Browse(app: App, top: Int) = Box(Modifier.fillMaxSize()) {
    val title = app.open.lastOrNull()
    Light(title?.wide ?: if (app.query.isEmpty() && app.place == Place.Home) Library.going.firstOrNull()?.wide else null)
    // Jede Ansicht rollt fuer sich, zurueck steht man wieder an derselben Stelle.
    Box(Modifier.fillMaxSize().padding(top = top.dp)) { key(title?.key ?: app.query.isNotEmpty(), app.place) {
        if (title != null) TitlePage(app, title) else if (app.query.isNotEmpty()) Found(app) else when (app.place) {
            Place.Home -> Home(app)
            Place.Movies -> Wall(app, "Filme", Library.all.filter { !it.series })
            Place.Series -> Wall(app, "Serien", Library.all.filter { it.series })
            Place.Favorites -> Wall(app, "Favoriten", Library.all.filter { it.key in Library.favorites }, "Mit dem Herz auf einer Filmseite oder per Rechtsklick kommt ein Titel hierher.")
        }
    } }
}

/** Raster, das mit dem Fenster waechst. */
@Composable
private fun Grid(content: LazyGridScope.() -> Unit) = Box(Modifier.fillMaxSize()) {
    val state = rememberLazyGridState()
    LazyVerticalGrid(
        GridCells.Adaptive(148.dp), Modifier.fillMaxSize(), state, PaddingValues(start = Edge, end = Edge, top = 12.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
    )
    VerticalScrollbar(
        rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 4.dp, top = 4.dp, bottom = 4.dp),
        style = defaultScrollbarStyle().copy(unhoverColor = Color.White.copy(alpha = .1f), hoverColor = Color.White.copy(alpha = .3f), thickness = 6.dp),
    )
}

private fun LazyGridScope.wide(key: Any? = null, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun Heading(text: String, more: (() -> Unit)? = null) = Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Txt(text, size = 18.sp, weight = FontWeight.Medium)
    if (more != null) Press("$text: alle zeigen", more) { hovered -> Txt("Alle zeigen", Modifier.padding(8.dp, 4.dp), size = 13.sp, color = if (hovered) Paper else Dim) }
}

@Composable
private fun Home(app: App) = Grid {
    val going = Library.going
    if (going.isNotEmpty()) wide("weiter") { Lead(app, going) }
    wide("filme") { Heading("Filme") { app.go(Place.Movies) } }
    items(Library.all.filter { !it.series }.drop(3), { it.key }) { Poster(app, it) }
    wide("serien") { Heading("Serien") { app.go(Place.Series) } }
    items(Library.all.filter { it.series }, { it.key }) { Poster(app, it) }
}

@Composable
private fun Wall(app: App, name: String, all: List<Title>, empty: String = "") {
    var by by remember { mutableIntStateOf(0) }
    val sorted = when (by) { 1 -> all.sortedBy { it.name }; 2 -> all.sortedByDescending { it.year }; else -> all }
    Grid {
        wide("kopf") {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Txt(name, size = 28.sp, weight = FontWeight.Bold)
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = .06f)).padding(3.dp)) {
                    listOf("Neu", "Name", "Jahr").forEachIndexed { i, label ->
                        Press("Nach $label sortieren", { by = i }, radius = 6.dp) { hovered ->
                            Txt(label, Modifier.background(if (i == by) Color.White.copy(alpha = .16f) else if (hovered) Hover else Color.Transparent).padding(12.dp, 6.dp), size = 13.sp, color = if (i == by) Paper else Dim)
                        }
                    }
                }
            }
        }
        if (sorted.isEmpty()) wide("leer") { Txt(empty, Modifier.padding(top = 20.dp).widthIn(max = 460.dp), size = 15.sp, color = Dim, lines = 3, height = 22.sp) }
        items(sorted, { it.key }) { Poster(app, it) }
    }
}

@Composable
private fun Found(app: App) {
    val hits = Library.find(app.query)
    Grid {
        wide("kopf") {
            Txt(
                when (hits.size) { 0 -> "Nichts gefunden für „${app.query.trim()}“"; 1 -> "Ein Treffer"; else -> "${hits.size} Treffer" },
                Modifier.padding(top = 8.dp, bottom = 6.dp), size = 28.sp, weight = FontWeight.Bold,
            )
        }
        if (hits.isEmpty()) wide("leer") { Txt("Suche nach einem Namen, einem Genre oder einem Jahr.", size = 15.sp, color = Dim) }
        items(hits, { it.key }) { Poster(app, it) }
    }
}

/** Womit es weitergeht: der letzte Titel gross, die davor daneben als Liste. */
@Composable
private fun Lead(app: App, going: List<Title>) = BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    val first = going.first()
    val rest = going.drop(1)
    if (maxWidth > 760.dp) {
        val side = (maxWidth * .34f).coerceIn(280.dp, 440.dp)
        val high = ((maxWidth - side - 28.dp) * 9 / 16).coerceAtMost(430.dp)
        Row(Modifier.height(high), Arrangement.spacedBy(28.dp)) {
            Big(app, first, Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.width(side).fillMaxHeight(), Arrangement.spacedBy(6.dp)) {
                Txt("Weiterschauen", Modifier.padding(start = 10.dp, top = 2.dp, bottom = 6.dp), size = 18.sp, weight = FontWeight.Medium)
                rest.forEach { Row1(app, it, Modifier.weight(1f, fill = false)) }
            }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Big(app, first, Modifier.fillMaxWidth().aspectRatio(16 / 9f))
        Txt("Weiterschauen", Modifier.padding(top = 16.dp, bottom = 6.dp), size = 18.sp, weight = FontWeight.Medium)
        rest.forEach { Row1(app, it) }
    }
}

@Composable
private fun Big(app: App, t: Title, modifier: Modifier) = TitleMenu(app, t, modifier) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))) {
        Press(t.name, { app.open += t }, Modifier.fillMaxSize(), 12.dp, .995f) { Picture(t.wide, Modifier.fillMaxSize()) }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = .82f))).padding(24.dp, 60.dp, 24.dp, 22.dp),
        ) {
            Txt(t.name, size = 36.sp, weight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Button("Fortsetzen", Icons.Play, { app.play(t) }, main = true)
                Txt(Library.note(t), size = 13.sp, color = Soft)
                Bar(t.progress, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Row1(app: App, t: Title, modifier: Modifier = Modifier) = TitleMenu(app, t, modifier) {
    val over = remember { MutableInteractionSource() }
    val hovered by over.collectIsHoveredAsState()
    Box(Modifier.hoverable(over)) {
        Press(t.name, { app.open += t }, Modifier.fillMaxWidth(), 10.dp, .99f) {
            Row(Modifier.fillMaxWidth().background(if (hovered) Hover else Color.Transparent).padding(10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Picture(t.wide, Modifier.width(132.dp).aspectRatio(16 / 9f).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f)) {
                    Txt(t.name, size = 15.sp, weight = FontWeight.Medium)
                    Txt(Library.note(t), Modifier.padding(top = 3.dp, bottom = 9.dp), size = 12.sp, color = Dim)
                    Bar(t.progress)
                }
            }
        }
        PlayDot(hovered, { app.play(t) }, Modifier.align(Alignment.CenterStart).padding(start = 58.dp), 36.dp)
    }
}

@Composable
private fun TitlePage(app: App, t: Title) {
    var season by remember(t) { mutableIntStateOf(if (t.series) Library.current(t).season else 0) }
    var chosen by remember(t) { mutableStateOf(if (t.series) Library.current(t).key else "") }
    Grid {
        wide("kopf") {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                val beside = maxWidth > 760.dp
                val words: @Composable () -> Unit = {
                    Column {
                        Txt(t.name, size = 42.sp, weight = FontWeight.Bold, lines = 2, height = 48.sp)
                        Txt(listOf(t.genre, "${t.year}", t.length).filter { it.isNotEmpty() }.joinToString("  ·  "), Modifier.padding(top = 10.dp), color = Soft, weight = FontWeight.Medium)
                        Txt(t.plot, Modifier.padding(top = 14.dp).widthIn(max = 520.dp), size = 15.sp, height = 23.sp, color = Soft, lines = 6)
                        val on = t.progress in .001f.. .95f
                        Row(Modifier.padding(top = 24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            val part = if (t.series) Library.current(t).let { "  S${it.season} F${it.number}" } else ""
                            Button((if (on) "Fortsetzen" else "Abspielen") + part, Icons.Play, { app.play(t) }, main = true)
                            if (on) IconButton("Von vorn", Icons.Restart, { app.play(t, restart = true) }, color = Paper)
                            val liked = t.key in Library.favorites
                            IconButton(if (liked) "Aus Favoriten entfernen" else "Zu Favoriten hinzufügen", if (liked) Icons.HeartFull else Icons.Heart, { app.like(t) }, color = Paper)
                            if (!t.series) IconButton(if (t.progress > .95f) "Doch nicht gesehen" else "Schon gesehen", Icons.Check, { app.mark(t) }, on = t.progress > .95f, color = Paper)
                        }
                        if (on) Row(Modifier.padding(top = 20.dp).widthIn(max = 360.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                            Bar(t.progress, Modifier.weight(1f))
                            if (!t.series) Txt(Library.note(t), size = 12.sp, color = Dim)
                        }
                    }
                }
                if (beside) Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { words() }
                    Picture(t.wide, Modifier.weight(1.15f).aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp)))
                } else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Picture(t.wide, Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp)))
                    words()
                }
            }
        }
        if (t.series) {
            wide("staffeln") {
                Row(Modifier.padding(top = 22.dp, bottom = 2.dp), Arrangement.spacedBy(4.dp)) {
                    for (s in 1..Library.seasons(t)) Press("Staffel $s", { season = s }) { hovered ->
                        Txt("Staffel $s", Modifier.background(if (s == season) Color.White.copy(alpha = .14f) else if (hovered) Hover else Color.Transparent).padding(14.dp, 8.dp), color = if (s == season) Paper else Dim, weight = FontWeight.Medium)
                    }
                }
            }
            wide("folgen$season") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Library.episodes(t, season).forEach { EpisodeRow(app, it, it.key == chosen) { chosen = it.key } } }
            }
        } else {
            wide("mehr") { Heading("Ähnliche Filme") }
            items(Library.all.filter { it.genre == t.genre && it != t }.ifEmpty { Library.all.filter { !it.series && it != t }.take(6) }, { it.key }) { Poster(app, it) }
        }
    }
}

/** Klick waehlt aus, Doppelklick spielt ab, wie bei Dateien. Wer das nicht weiss, nimmt den Knopf auf dem Bild. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(app: App, e: Episode, chosen: Boolean, onChoose: () -> Unit) = ContextMenuArea({
    listOf(
        ContextMenuItem("Abspielen") { app.play(e) },
        ContextMenuItem(if (e.key in Library.seen) "Als nicht gesehen markieren" else "Als gesehen markieren") { app.mark(e) },
        ContextMenuItem("Alles bis hier als gesehen markieren") { Library.episodes(e.title, e.season).take(e.number).forEach { Library.seen += it.key } },
    )
}) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val seen = e.key in Library.seen
    val now = e == Library.current(e.title)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (chosen) Color.White.copy(alpha = .1f) else if (hovered) Hover else Color.Transparent)
            .pointerHoverIcon(PointerIcon.Hand).combinedClickable(touch, null, onDoubleClick = { app.play(e) }, onClick = onChoose).padding(12.dp, 10.dp),
        Arrangement.spacedBy(18.dp), Alignment.CenterVertically,
    ) {
        Txt("${e.number}", Modifier.width(18.dp), size = 15.sp, color = Dim)
        Box(Modifier.width(148.dp).aspectRatio(16 / 9f).clip(RoundedCornerShape(6.dp))) {
            Picture(e.wide, Modifier.fillMaxSize())
            if (hovered) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .3f)))
            PlayDot(hovered, { app.play(e) }, Modifier.align(Alignment.Center), 36.dp)
        }
        Column(Modifier.weight(1f)) {
            Txt(e.name.ifEmpty { "Folge ${e.number}" }, size = 15.sp, weight = FontWeight.Medium, color = if (seen) Dim else Paper)
            if (now && e.title.progress > 0) Bar(e.title.progress, Modifier.padding(top = 10.dp).widthIn(max = 260.dp))
        }
        if (seen) Icon(Icons.Check, 16.dp, Dim)
        Txt("40 Min.", size = 13.sp, color = Dim)
    }
}

package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.Program
import de.scart.tv.data.Title
import de.scart.tv.tr
import kotlinx.coroutines.delay

/** Lieblingssender zuerst, dann die Kategorien in der Reihenfolge der Quelle. */
@Composable
fun LiveScreen(app: Ui) {
    val dao = app.library.dao
    val all by remember { dao.favorites() }.collectAsState(null)
    val mine = all?.filter { it.kind == LIVE }
    ShelfScreen(app, mine, tr(R.string.no_channels)) {
        if (mine == null) null else buildList {
            if (mine.isNotEmpty()) add(channelShelf(mine))
            dao.categories(LIVE).forEach { c ->
                add(Shelf("l${c.id}", c.name, false, Screen.Grid(LIVE, c.id, c.name)) { dao.inCategory(LIVE, c.id, ROW_SIZE, 0).map { Card(it) } })
            }
        }
    }
}

fun channelShelf(channels: List<Title>) = Shelf("channels", tr(R.string.favorite_channels), false, null) { channels.map { Card(it) } }

/** Laufende und naechste Sendung, dazu die Uhrzeit, zu der das gilt. */
class NowNext(val now: Program?, val next: Program?, private val time: Long) {
    val fraction get() = now?.let { ((time - it.start).toFloat() / (it.stop - it.start)).coerceIn(0f, 1f) } ?: 0f
}

@Composable
fun nowNext(library: Library, channel: Title): NowNext? {
    var state by remember(channel.key) { mutableStateOf<NowNext?>(null) }
    val revision by library.lists.guides.collectAsState()
    LaunchedEffect(channel.key, revision) {
        // Beim schnellen Blaettern nicht jeden Sender abfragen.
        delay(250)
        while (true) {
            val guide = library.guide(channel)
            val time = library.time()
            state = NowNext(guide.firstOrNull { time in it.start until it.stop }, guide.firstOrNull { it.start > time }, time)
            delay(30_000)
        }
    }
    return state
}

@Composable
fun LiveBadge() = Box(Modifier.clip(RoundedCornerShape(5.dp)).background(Accent).padding(horizontal = 8.dp, vertical = 2.dp)) {
    Txt("LIVE", size = 11.sp, color = Ink, weight = FontWeight.Bold)
}

/** Sendung mit Zeitbalken und darunter, was danach kommt. */
@Composable
fun ProgramLine(program: NowNext?, modifier: Modifier = Modifier) {
    val now = program?.now
    if (program == null) return
    if (now == null) return Txt(tr(R.string.no_program), modifier, size = 14.sp, color = Dim)
    Column(modifier, Arrangement.spacedBy(9.dp)) {
        Txt(now.title, size = 18.sp, weight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(Language.time(now.start), size = 13.sp, color = Soft)
            Bar(program.fraction, Modifier.weight(1f))
            Txt(Language.time(now.stop), size = 13.sp, color = Soft)
        }
        program.next?.let { Txt(tr(R.string.program_next, Language.time(it.start), it.title), size = 13.sp, color = Dim) }
    }
}

@Composable
fun LiveInfo(library: Library, channel: Title) = Column(Modifier.width(470.dp), Arrangement.spacedBy(12.dp)) {
    LiveBadge()
    Txt(channel.name, size = 36.sp, weight = FontWeight.Bold, lines = 2, height = 40.sp)
    ProgramLine(nowNext(library, channel), Modifier.width(400.dp))
}

@Composable
fun ChannelCard(
    name: String, logo: String?, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, onFocus: () -> Unit = {},
) = Target(onClick, modifier.size(190.dp, 162.dp).semantics { contentDescription = name }, onLongClick, onFocus, 1.05f) { focused ->
    Column {
        Box(Modifier.size(190.dp, 107.dp).clip(Corner).focusFrame(focused)) { Logo(logo, name, Modifier.fillMaxSize()) }
        Txt(name, Modifier.padding(top = 8.dp), size = 13.sp, weight = FontWeight.Medium, color = if (focused) Paper else Soft)
    }
}

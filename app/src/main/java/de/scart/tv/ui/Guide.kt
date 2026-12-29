package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.LIVE
import de.scart.tv.data.Program
import de.scart.tv.data.Title
import de.scart.tv.tr
import kotlinx.coroutines.delay

private const val ROWS = 6
private const val STEP = 30 * 60_000L
private const val WINDOW = 4 * STEP
private const val DAY = 24 * 60 * 60_000L

private class GuideMemory {
    var group by mutableIntStateOf(0)
    var row by mutableIntStateOf(0)
    var header by mutableStateOf(false)
    /** 0 steht fuer jetzt. */
    var at by mutableLongStateOf(0)
}

/** Null als Kategorie steht fuer Lieblingssender. Alle Abfragen benutzen das aktive Profil. */
private data class GuideGroup(val id: String?, val name: String)

/** [first] ist die frueheste Zeit, mit Archiv liegt sie vor [now]. */
internal fun guideStep(programs: List<Program>, time: Long, direction: Int, now: Long, first: Long = now): Long {
    val boundary = if (direction > 0) programs.firstOrNull { it.start > time }?.start
        else programs.lastOrNull { it.start < time && it.stop <= time }?.start
    val fallback = time + STEP * direction
    val next = if (boundary == null || kotlin.math.abs(boundary - time) > WINDOW) fallback else boundary
    return next.coerceIn(first, now + 36 * 3_600_000L - 1)
}

@Composable
fun GuideScreen(app: Ui) {
    val lib = app.library
    val dao = lib.dao
    val memory = app.memory { GuideMemory() }
    val version by lib.version.collectAsState()
    val revision by lib.lists.guides.collectAsState()
    val all by remember { dao.favorites() }.collectAsState(null)
    val favorites = remember(all) { all?.filter { it.kind == LIVE } }
    val groups by produceState<List<GuideGroup>?>(null, version, favorites) {
        if (favorites == null) return@produceState
        value = buildList {
            if (favorites.isNotEmpty()) add(GuideGroup(null, tr(R.string.favorite_channels)))
            dao.categories(LIVE).forEach { add(GuideGroup(it.id, it.name)) }
        }
    }
    val categories = groups ?: return
    if (categories.isEmpty()) return Notice(app, tr(R.string.no_channels))
    val group = categories[memory.group.coerceIn(categories.indices)]
    val offset = memory.row / ROWS * ROWS
    val page = key(group, offset, version, favorites) {
        produceState<List<Title>?>(null) {
            val result = if (group.id == null) favorites.orEmpty().drop(offset).take(ROWS + 1)
                else dao.inCategory(LIVE, group.id, ROWS + 1, offset)
            if (result.isEmpty() && offset > 0) memory.row = 0 else {
                if (result.isNotEmpty()) memory.row = memory.row.coerceAtMost(offset + result.lastIndex)
                value = result
            }
        }.value
    }
    val schedules = remember(group, offset, revision, version) { mutableStateMapOf<String, List<Program>>() }
    var now by remember { mutableLongStateOf(lib.time()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = lib.time()
        }
    }
    val current = page?.getOrNull(memory.row - offset)
    val first = now - (current?.archive ?: 0) * DAY
    val at = if (memory.at == 0L) now else memory.at.coerceIn(first, now + 36 * 3_600_000L - 1)
    val from = (now / STEP + Math.floorDiv(at / STEP - now / STEP, 4L) * 4) * STEP
    val past = at < now
    val programs = current?.let { schedules[it.key] }.orEmpty()
    val selected = programs.firstOrNull { at in it.start until it.stop }
    val over = selected != null && selected.stop <= now
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        focus.requestFocus()
    }
    fun shift(by: Int) {
        if (memory.header) {
            memory.group = (memory.group + by).mod(categories.size)
            memory.row = 0
        } else memory.at = guideStep(programs, at, by, now, first).let { to ->
            val running = programs.firstOrNull { now in it.start until it.stop }
            // Was gerade laeuft, zaehlt als jetzt, auch wenn es vorhin begonnen hat. Zurueck geht es davor weiter.
            if (running == null || to !in running.start until running.stop) to
            else if (by > 0 || at > now || current?.archive == 0) 0 else (running.start - 1).coerceAtLeast(first)
        }
    }

    Column(Modifier.fillMaxSize().background(Ink).onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> if (!memory.header && at == now && current?.archive == 0) memory.header = true else shift(-1)
            Key.DirectionRight -> shift(1)
            Key.DirectionUp -> if (memory.row == 0) memory.header = true else memory.row--
            Key.DirectionDown -> if (memory.header) memory.header = false
                else if (page?.getOrNull(memory.row - offset + 1) != null) memory.row++
            Key.MediaRewind -> memory.at = 0
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                if (memory.header) { memory.at = 0; memory.header = false }
                else if (over) selected?.takeIf { it.archive != null }?.let { app.open(Screen.Play(current!!.key, null, restart = true, program = it)) }
                else current?.let { app.open(it) }
            }
            else -> return@onPreviewKeyEvent false
        }
        true
    }.focusRequester(focus).focusable().padding(horizontal = Edge, vertical = 22.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(tr(R.string.tv_guide), size = 25.sp, weight = FontWeight.Bold)
            Spacer(Modifier.width(20.dp))
            Txt("‹  " + group.name + "  ›", Modifier.widthIn(max = 410.dp).clip(Corner)
                .background(if (memory.header) Paper else Tile).padding(14.dp, 7.dp),
                color = if (memory.header) Ink else Paper, weight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            Txt(Language.date(at) + "  ·  " + Language.time(at), color = Soft, mono = true)
        }
        Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
            val interval = selected?.let { Language.time(it.start) + " – " + Language.time(it.stop) }
            Txt(interval ?: if (at == now) tr(R.string.guide_live_now) else Language.time(at), Modifier.width(178.dp), color = Soft)
            if (over) Txt(
                tr(if (selected?.archive != null) R.string.guide_past else R.string.guide_gone),
                Modifier.padding(end = 14.dp).clip(Corner).background(Tile).padding(10.dp, 4.dp), size = 12.sp, color = Soft,
            )
            Txt(selected?.title ?: tr(if (current != null && current.key in schedules) R.string.guide_empty else R.string.loading),
                Modifier.weight(1f), size = 19.sp, weight = FontWeight.SemiBold)
        }
        Row(Modifier.fillMaxWidth().height(26.dp)) {
            Txt("${memory.row + 1}", Modifier.width(178.dp), color = Dim, mono = true)
            repeat(4) { Txt(Language.time(from + it * STEP), Modifier.weight(1f), color = Soft, mono = true) }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.fillMaxSize()) {
                page.orEmpty().take(ROWS).forEachIndexed { index, channel ->
                    key(channel.key) {
                        LaunchedEffect(channel, schedules, revision, version, past) {
                            delay(120)
                            while (true) {
                                val next = lib.guide(channel)
                                // Der Rueckblick ist gross, deshalb erst, wenn jemand zurueckblaettert.
                                val before = if (past) lib.archive(channel).filter { p -> next.none { it.start < p.stop && p.start < it.stop } } else emptyList()
                                schedules[channel.key] = before + next
                                delay(60_000)
                            }
                        }
                        val active = !memory.header && memory.row == offset + index
                        GuideRow(channel, schedules[channel.key], from, at, active, now)
                    }
                }
            }
            if (now in from until from + WINDOW) BoxWithConstraints(Modifier.fillMaxSize().padding(start = 178.dp)) {
                Box(Modifier.offset(x = maxWidth * ((now - from).toFloat() / WINDOW)).width(1.dp)
                    .height((page.orEmpty().size.coerceAtMost(ROWS) * 53).dp).background(Accent.copy(alpha = .7f)))
            }
        }
        Txt(tr(if (memory.header) R.string.guide_group_help else if (over && selected?.archive != null) R.string.guide_past_help else if (current != null && current.archive > 0) R.string.guide_archive_help else R.string.guide_help), color = Soft, size = 13.sp)
    }
}

@Composable
private fun GuideRow(channel: Title, programs: List<Program>?, from: Long, at: Long, active: Boolean, now: Long) {
    Row(Modifier.fillMaxWidth().height(53.dp).padding(bottom = 4.dp)
        .then(if (active) Modifier.border(1.dp, Paper, Corner) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(178.dp).padding(horizontal = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Txt(channel.name, Modifier.weight(1f, fill = false), color = if (active) Paper else Soft, weight = FontWeight.SemiBold)
            // Hier laesst sich zurueckblaettern.
            if (channel.archive > 0) Icon(Icons.Restart, 12.dp, Dim)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(3.dp)) {
            val visible = programs?.filter { it.start < from + WINDOW && it.stop > from }
            if (visible.isNullOrEmpty()) {
                Txt(tr(if (visible == null) R.string.loading else R.string.guide_empty),
                    Modifier.align(Alignment.CenterStart).padding(start = 10.dp), color = Dim, size = 12.sp)
            } else visible.forEach { p ->
                val left = (p.start - from).coerceAtLeast(0)
                val right = (p.stop - from).coerceAtMost(WINDOW)
                val width = maxWidth * ((right - left).toFloat() / WINDOW)
                val on = active && at in p.start until p.stop
                Box(Modifier.offset(x = maxWidth * (left.toFloat() / WINDOW)).width(width)
                    .fillMaxHeight().padding(end = 3.dp).clip(Corner).background(if (on) Paper else Tile),
                    contentAlignment = Alignment.CenterStart) {
                    if (width > 32.dp) Txt(p.title, Modifier.padding(horizontal = 9.dp), size = 13.sp,
                        color = if (on) Ink else if (p.stop <= now && p.archive == null) Faded else Paper)
                }
            }
        }
    }
}

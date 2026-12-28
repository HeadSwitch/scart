package de.scart.tv.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.SyncState
import de.scart.tv.net.Pairing
import de.scart.tv.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Eigene M3U-Liste und eigene Programmdaten. [onBack] gibt es nur vor der ersten Anmeldung, wo das Menue noch fehlt. */
@Composable
fun ListsScreen(app: Ui, onBack: (() -> Unit)? = null) {
    val lists = app.library.lists
    val state by lists.state.collectAsState()
    val sync by lists.sync.collectAsState()
    val guide by lists.guide.collectAsState()
    val version by app.library.version.collectAsState()
    val counts by produceState(emptyMap<Int, Int>(), version, sync) { value = app.library.dao.listedCounts().associate { it.kind to it.count } }
    val guides by lists.guides.collectAsState()
    val covered by produceState(0, guides, state) { value = app.library.dao.guideCount() }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var m3u by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<Pairing?>(null) }
    var received by remember { mutableIntStateOf(0) }
    LaunchedEffect(pairing == null) {
        app.claimFocus()
        if (pairing == null) runCatching { first.requestFocus() }
    }
    DisposableEffect(Unit) { onDispose { lists.stopPairingSoon() } }
    fun endPairing() {
        lists.stopPairing()
        pairing = null
    }
    LaunchedEffect(received) {
        if (received > 0) {
            // Kurz warten, damit das Handy seine Antwort noch bekommt.
            delay(400)
            endPairing()
        }
    }
    pairing?.let {
        return PairingScreen(
            it, tr(R.string.lists), listOf(tr(R.string.list_paste) to tr(R.string.list_paste_text), tr(R.string.list_send) to tr(R.string.list_send_text)), ::endPairing,
        )
    }

    fun save(list: String?, guideLink: String?) {
        if (busy || list == null && guideLink == null) return
        runCatching { first.requestFocus() }
        keyboard?.hide()
        busy = true
        note = tr(R.string.checking)
        scope.launch {
            note = try {
                lists.set(list, guideLink)
                m3u = ""
                epg = ""
                null
            } catch (e: SourceException) {
                e.message
            }
            busy = false
        }
    }

    Row(
        Modifier.fillMaxSize().padding(start = if (onBack == null) Rail + 12.dp else 90.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(300.dp), Arrangement.spacedBy(14.dp)) {
            Txt(tr(R.string.lists), size = 30.sp, weight = FontWeight.Bold)
            Txt(tr(R.string.lists_text), size = 15.sp, height = 22.sp, color = Soft, lines = 6)
            Txt(tr(R.string.lists_epg_text), size = 13.sp, height = 19.sp, color = Dim, lines = 5)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
            Row(Modifier.focusGroup(), Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.list_phone), { pairing = lists.startPairing(phonePage(context, R.raw.link)) { received++ } }, Modifier.focusRequester(first))
                if (onBack != null) Pill(tr(R.string.back_to_setup), onBack)
            }
            Txt(tr(R.string.list_m3u), Modifier.padding(top = 12.dp), size = 15.sp, weight = FontWeight.SemiBold)
            val list = state.m3u
            if (list == null) Box(Modifier.width(430.dp)) {
                Field(tr(R.string.list_m3u_link), m3u, { m3u = it }, hint = tr(R.string.example_m3u), last = true, onDone = { save(m3u.ifBlank { null }, epg.ifBlank { null }) })
            } else {
                Txt(
                    list.host + "  ·  " + when (val s = sync) {
                        is SyncState.Running -> s.step
                        is SyncState.Failed -> s.message
                        SyncState.Idle -> tr(R.string.counts, counts[MOVIE] ?: 0, counts[SERIES] ?: 0, counts[LIVE] ?: 0)
                    },
                    color = Dim, lines = 2, height = 20.sp,
                )
                Pill(tr(R.string.list_remove), {
                    runCatching { first.requestFocus() }
                    scope.launch { lists.removeList() }
                })
            }
            Txt(tr(R.string.list_epg), Modifier.padding(top = 12.dp), size = 15.sp, weight = FontWeight.SemiBold)
            val guideLink = state.epg
            if (guideLink == null) {
                Box(Modifier.width(430.dp)) {
                    Field(tr(R.string.list_epg_link), epg, { epg = it }, hint = tr(R.string.example_epg), last = true, onDone = { save(m3u.ifBlank { null }, epg.ifBlank { null }) })
                }
                state.offered?.let { Pill(tr(R.string.list_epg_offered), { save(null, it) }) }
            } else {
                Txt(
                    guideLink.host + "  ·  " + when (val s = guide) {
                        is SyncState.Running -> s.step
                        is SyncState.Failed -> s.message
                        SyncState.Idle -> tr(R.string.guide_covers, covered)
                    },
                    color = Dim, lines = 2, height = 20.sp,
                )
                Pill(tr(R.string.guide_remove), {
                    runCatching { first.requestFocus() }
                    scope.launch { lists.removeGuide() }
                })
            }
            if (m3u.isNotBlank() || epg.isNotBlank()) Pill(tr(R.string.save), { save(m3u.ifBlank { null }, epg.ifBlank { null }) }, Modifier.padding(top = 6.dp))
            Box(Modifier.height(40.dp)) { note?.let { Txt(it, size = 13.sp, height = 18.sp, lines = 2) } }
        }
    }
}

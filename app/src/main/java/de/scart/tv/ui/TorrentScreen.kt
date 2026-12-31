package de.scart.tv.ui

import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.TorrentAccount
import de.scart.tv.msg
import de.scart.tv.torrent.Metainfo
import de.scart.tv.torrent.TorrentException
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** So viel darf vom Handy kommen: eine .torrent-Datei als Base64, dazu etwas Luft. */
private const val MOST = Metainfo.MAX / 3 * 4 + 64 * 1024

/** Hier schaltet man Torrents ein. Erst dann kommt der Baustein dafuer auf das Geraet, und erst dann gibt es den Bereich im Menue. */
@Composable
fun TorrentScreen(app: Ui) {
    val torrents = app.library.torrents ?: return
    val own = app.library.torrent
    val on = own.state.collectAsState().value.visible
    val list by torrents.list.collectAsState()
    val linked = torrents.vpn.collectAsState().value.linked
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val switch = remember { FocusRequester() }
    val add = remember { FocusRequester() }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    var doomed by remember { mutableStateOf<String?>(null) }
    val cloud = app.library.drive.state.collectAsState().value.visible
    val saving by torrents.saving.collectAsState()
    var picked by remember { mutableStateOf<Torrents.Entry?>(null) }
    val rows = remember { HashMap<String, FocusRequester>() }
    /** Wohin der Fokus zurueckgeht, wenn die Optionen zugehen. */
    var left by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(picked) {
        val p = picked
        if (p != null) left = p.hash else if (rows.isNotEmpty() && on) runCatching { (rows[left] ?: add).requestFocus() }
    }
    // Beim Zurueckkommen soll die Liste zeigen, was inzwischen fertig ist.
    LaunchedEffect(on) { if (on) torrents.entries() }

    val phone = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val (pairing, setPhone) = rememberPhone(app, {
        phoneForm(context, tr(R.string.torrent_form_title), tr(R.string.torrent_form_intro), listOf(
            FormField("link", tr(R.string.torrent_link), tr(R.string.torrent_link_hint), "magnet:?xt=…", "text", needed = false),
            FormField("file", tr(R.string.torrent_file), type = "file", needed = false),
        ))
    }, MOST) {
        val link = it["link"].orEmpty()
        val file = it["file"].orEmpty()
        if (link.isEmpty() && file.isEmpty()) throw TorrentException(msg(R.string.torrent_nothing))
        val content = if (file.isEmpty()) null else try {
            Base64.decode(file, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw TorrentException(msg(R.string.torrent_bad), e)
        }
        torrents.add(link, content)
        own.reload()
        phone[0]?.invoke(false)
    }
    phone[0] = setPhone
    LaunchedEffect(pairing == null) {
        if (pairing != null) return@LaunchedEffect
        app.claimFocus()
        if (on) add.requestFocus() else switch.requestFocus()
    }
    if (pairing != null) return PhoneSteps(pairing, tr(R.string.torrent_form_title)) { setPhone(false) }

    fun toggle() {
        if (busy) return
        note = null
        if (on) {
            if (list.isNotEmpty() && !sure) {
                sure = true
                return
            }
            sure = false
            busy = true
            app.background.launch {
                own.forget()
                torrents.wipe()
                busy = false
            }
        } else {
            busy = true
            scope.launch {
                try {
                    torrents.part.load { note = tr(R.string.torrent_loading, it) }
                    note = null
                    own.connect(TorrentAccount)
                } catch (e: TorrentException) {
                    note = e.message
                } finally {
                    busy = false
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(310.dp), Arrangement.spacedBy(14.dp)) {
            Txt(tr(R.string.torrents), size = 30.sp, weight = FontWeight.Bold)
            Txt(tr(R.string.torrent_text), size = 15.sp, height = 22.sp, color = Soft, lines = 5)
            Txt(tr(R.string.torrent_legal), size = 13.sp, height = 19.sp, color = Dim, lines = 8)
        }
        // Oben ausgerichtet: So bleibt der Schalter stehen, wenn darunter mehr oder weniger steht.
        Column(Modifier.weight(1f).height(400.dp), Arrangement.spacedBy(12.dp)) {
            val name = tr(R.string.torrent_switch) + ", " + tr(if (on) R.string.on else R.string.off)
            Target(::toggle, Modifier.fillMaxWidth().height(56.dp).focusRequester(switch).semantics { contentDescription = name }, onFocus = { doomed = null }) { focused ->
                Row(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = if (focused) .16f else .06f)).padding(horizontal = 18.dp),
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Txt(tr(R.string.torrent_switch), size = 16.sp, weight = FontWeight.Medium)
                    Toggle(on)
                }
            }
            val below = Modifier.padding(start = 18.dp)
            if (!on) {
                val size = torrents.part.megabytes
                Txt(note ?: if (size == null) tr(R.string.torrent_unsupported) else tr(R.string.torrent_part, size), below, color = if (note == null) Dim else Paper, lines = 2, height = 20.sp)
                // Trennen muss auch ohne Torrents gehen.
                if (cloud) Row(below) { Pill("Google Drive", { app.open(Screen.DriveSetup) }, icon = Icons.Save) }
                return@Column
            }
            val hint = if (sure) tr(R.string.torrent_off_sure) else if (!linked) tr(R.string.torrent_need_vpn) else if (list.isEmpty()) tr(R.string.torrent_none) else null
            if (hint != null) Txt(hint, below, color = if (sure || !linked) Paper else Dim, lines = 2, height = 20.sp)
            Row(below.focusRestorer(add).focusGroup(), Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.torrent_add), { setPhone(true) }, Modifier.focusRequester(add), Icons.Phone, onFocus = { sure = false; doomed = null })
                if (!linked) Pill(tr(R.string.vpn), { app.open(Screen.Vpn) }, icon = Icons.Shield)
                Pill("Google Drive", { app.open(Screen.DriveSetup) }, icon = Icons.Save, onFocus = { sure = false; doomed = null })
            }
            LazyColumn(Modifier.weight(1f)) {
                items(list, { it.hash }) { e ->
                    val text = tr(if (doomed == e.hash) R.string.torrent_delete_sure else if (cloud) R.string.torrent_options else R.string.torrent_delete)
                    val state = saving[e.hash]?.takeIf { cloud }
                    Target({
                        if (cloud) picked = e else if (doomed != e.hash) doomed = e.hash else scope.launch {
                            add.requestFocus()
                            torrents.remove(e)
                            own.reload()
                        }
                    }, Modifier.fillMaxWidth().height(58.dp).focusRequester(rows.getOrPut(e.hash) { FocusRequester() }).semantics { contentDescription = e.name + ", " + text }, onFocus = { if (doomed != e.hash) doomed = null }) { focused ->
                        Row(
                            Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.Transparent).padding(horizontal = 18.dp),
                            Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                                Txt(e.name, size = 15.sp, weight = FontWeight.Medium)
                                Txt(
                                    when (state) {
                                        null -> tr(R.string.torrent_entry, e.videos.size, Torrents.bytes(e.size))
                                        Torrents.Saving.Waiting -> tr(R.string.torrent_saving_waiting)
                                        is Torrents.Saving.Running -> tr(R.string.torrent_saving, state.percent)
                                        Torrents.Saving.Done -> tr(R.string.torrent_saved)
                                        is Torrents.Saving.Failed -> state.message
                                    },
                                    size = 12.sp, color = Dim,
                                )
                            }
                            if (focused) Txt(text, size = 12.sp, color = if (doomed == e.hash) Paper else Dim)
                        }
                    }
                }
            }
        }
    }
        picked?.let { e ->
            BackHandler { picked = null }
            val marked = e.hash in saving
            Box(Modifier.align(Alignment.CenterEnd)) {
                ChoicePanel(
                    e.name, listOf(
                        if (marked) PanelRow(tr(R.string.torrent_save_stop)) else PanelRow(tr(R.string.torrent_save), tr(R.string.torrent_save_note)),
                        PanelRow(tr(R.string.torrent_remove), tr(R.string.torrent_remove_note)),
                    ), -1,
                ) {
                    if (it == 1) left = null
                    picked = null
                    scope.launch {
                        if (it == 0) torrents.setSaving(e, !marked) else {
                            torrents.remove(e)
                            own.reload()
                        }
                    }
                }
            }
        }
    }
}

package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.Playable
import de.scart.tv.net.PhoneLine
import de.scart.tv.net.PhoneTalk
import de.scart.tv.torrent.AddTalk
import de.scart.tv.torrent.Metainfo
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** So viel darf vom Handy kommen: eine .torrent-Datei als Base64, dazu etwas Luft. */
private const val MOST = Metainfo.MAX / 3 * 4 + 64 * 1024

/** Haelt die Verbindung zum Handy, solange die Seite am Fernseher offen ist, und noch kurz danach: Das Handy soll das letzte Wort noch bekommen. */
@Composable
internal fun rememberLine(app: Ui, talk: PhoneTalk): PhoneLine {
    val context = LocalContext.current
    val line = remember(talk) { app.library.talk(phonePage(context, R.raw.talk), MOST, talk) }
    DisposableEffect(line) {
        onDispose {
            app.background.launch(Dispatchers.IO) {
                delay(1200)
                line.close()
            }
        }
    }
    return line
}

/** QR-Code, und fuer alle ohne Kamera Adresse und Code zum Abtippen. */
@Composable
internal fun LineCode(line: PhoneLine) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    val link = line.pairing.link
    if (link == null) Txt(tr(R.string.no_home_network), Modifier.width(300.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 4) else {
        Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Skin.Standard.paper).padding(18.dp)) { QrCode(link) }
        Txt(line.pairing.address!!.removePrefix("http://").trimEnd('/'), Modifier.padding(top = 16.dp), size = 15.sp, color = Soft, weight = FontWeight.Medium)
        Txt("Code " + line.pairing.code.chunked(4).joinToString(" "), Modifier.padding(top = 2.dp), size = 15.sp, color = Soft, weight = FontWeight.Medium)
    }
}

/** Torrent hinzufuegen. Handy und Fernseher zeigen denselben Stand, bedienen laesst es sich an beiden. */
@Composable
fun TorrentAddScreen(app: Ui, onLibrary: () -> Unit = { app.switch(Screen.Torrents) }) {
    val torrents = app.library.torrents ?: return
    val scope = rememberCoroutineScope()
    val linked = torrents.vpn.collectAsState().value.linked
    val saving by torrents.saving.collectAsState()
    val cloud = app.library.drive.state.collectAsState().value.visible
    fun play(p: Playable) = app.open(Screen.Play(p.title.key, p.episode?.key, false))
    val talk = remember { AddTalk(app.library, torrents, app.background) { play(it) } }
    val line = rememberLine(app, talk)
    val joined by line.joined.collectAsState()
    val step by talk.step.collectAsState()
    val first = remember { FocusRequester() }
    var typed by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(Unit) { onDispose { if (talk.step.value is AddTalk.Step.Search) talk.stop() } }
    BackHandler(step is AddTalk.Step.Search) { talk.stop() }
    BackHandler(step is AddTalk.Step.Open) { talk.answer("again", "", null) }
    val feeds by torrents.feeds.collectAsState()
    LaunchedEffect(step::class) {
        app.claimFocus()
        // Der Inhalt blendet erst ein.
        for (i in 0 until 10) if (runCatching { first.requestFocus() }.isFailure) delay(50) else break
    }
    Row(Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        AnimatedContent(step, Modifier.width(480.dp), { fadeIn() togetherWith fadeOut() }, contentKey = { it::class }, label = "schritt") { s ->
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (s) {
                    AddTalk.Step.Ask, is AddTalk.Step.Failed -> {
                        Txt(tr(R.string.torrent_form_title), size = 30.sp, weight = FontWeight.Bold)
                        if (s is AddTalk.Step.Failed) Txt(s.text.toString(), size = 16.sp, height = 23.sp, lines = 3)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Txt(tr(if (joined) R.string.add_joined else R.string.add_scan), size = 17.sp, weight = FontWeight.SemiBold)
                            Txt(tr(if (joined) R.string.add_joined_text else R.string.add_scan_text), size = 14.sp, height = 20.sp, color = Soft, lines = 2)
                        }
                        if (!linked) Txt(tr(R.string.torrent_need_vpn), size = 14.sp, color = Paper, lines = 2)
                        // Auch ohne Handy, und auf Fire TV laesst sich in jedes Feld ueber die App von Amazon tippen und einfuegen.
                        Field(tr(R.string.add_link), typed, { typed = it }, hint = "magnet:?xt=…", last = true, onDone = {
                            if (typed.isNotBlank()) {
                                keyboard?.hide()
                                talk.answer("send", typed, null)
                                typed = ""
                            }
                        })
                        // Mehr passen nicht, am Handy stehen alle.
                        if (linked) feeds.takeLast(3).forEach { f -> Pill(tr(R.string.feed_name, f.name.take(40)), { talk.answer("feed${feeds.indexOf(f)}", "", null) }, icon = Icons.Feed) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!linked) Pill(tr(R.string.vpn), { app.open(Screen.Vpn) }, Modifier.focusRequester(first), Icons.Shield)
                            if (app.place.screen == Screen.TorrentAdd) Pill(tr(R.string.back), { app.back() }, if (linked) Modifier.focusRequester(first) else Modifier)
                            else Pill(tr(R.string.settings), { app.open(Screen.TorrentSetup) }, if (linked) Modifier.focusRequester(first) else Modifier, Icons.Settings)
                        }
                    }
                    is AddTalk.Step.Open -> {
                        Txt(s.feed.name, size = 26.sp, weight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill(tr(R.string.back), { talk.answer("again", "", null) }, if (s.items.isEmpty()) Modifier.focusRequester(first) else Modifier)
                            Pill(tr(R.string.feed_remove), { talk.answer("forget", "", null) })
                        }
                        if (s.items.isEmpty()) Txt(tr(R.string.feed_empty), size = 15.sp, color = Dim, lines = 2)
                        LazyColumn(Modifier.height(360.dp)) {
                            itemsIndexed(s.items) { i, item ->
                                Target({ talk.answer("item$i", "", null) }, (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().height(52.dp)) { focused ->
                                    Row(
                                        Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.Transparent).padding(horizontal = 16.dp),
                                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                                    ) {
                                        Txt(item.name, Modifier.weight(1f), size = 15.sp)
                                        item.size?.let { Txt(Torrents.bytes(it), size = 12.sp, color = Dim) }
                                    }
                                }
                            }
                        }
                    }
                    is AddTalk.Step.Search -> {
                        Txt(tr(R.string.add_searching), size = 30.sp, weight = FontWeight.Bold)
                        s.peers?.let { Txt(tr(R.string.add_found_peers, it, s.seconds), size = 18.sp, color = Paper) }
                        Txt(tr(R.string.add_ask_someone), size = 14.sp, height = 20.sp, color = Dim, lines = 2)
                        Pill(tr(R.string.cancel), { talk.stop() }, Modifier.focusRequester(first))
                    }
                    is AddTalk.Step.Found -> {
                        Txt(tr(R.string.add_done), size = 14.sp, color = Dim)
                        Txt(s.entry.name, size = 28.sp, height = 34.sp, weight = FontWeight.Bold, lines = 3)
                        Txt(tr(R.string.torrent_entry, s.entry.videos.size, Torrents.bytes(s.entry.size)), size = 15.sp, color = Soft)
                        // Mehr passen nicht darunter, alle stehen in der Mediathek und am Handy.
                        s.videos.take(4).forEachIndexed { i, (file, what) ->
                            val name = if (s.videos.size == 1) tr(R.string.add_play_now) else tr(R.string.add_play_this, file.path.substringAfterLast('/').substringBeforeLast('.').take(44))
                            Pill(name, { play(what) }, if (i == 0) Modifier.focusRequester(first) else Modifier, Icons.Play)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (cloud) Pill(tr(R.string.add_save, tr(if (s.entry.hash in saving) R.string.on else R.string.off)), { scope.launch { talk.answer("drive", "", null) } }, icon = Icons.Save)
                            Pill(tr(R.string.add_more), { talk.answer("again", "", null) }, if (s.videos.isEmpty()) Modifier.focusRequester(first) else Modifier)
                        }
                        Pill(tr(R.string.add_library), onLibrary, icon = Icons.Swarm)
                    }
                }
            }
        }
        LineCode(line)
    }
}

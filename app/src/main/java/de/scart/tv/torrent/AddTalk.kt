package de.scart.tv.torrent

import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.data.Library
import de.scart.tv.data.Playable
import de.scart.tv.msg
import de.scart.tv.net.PhonePage
import de.scart.tv.net.PhoneTalk
import de.scart.tv.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Torrents hinzufuegen: am Handy oder am Fernseher, beide zeigen denselben Stand. [play] startet am Fernseher. */
class AddTalk(private val library: Library, private val torrents: Torrents, private val scope: CoroutineScope, private val play: (Playable) -> Unit) : PhoneTalk {
    sealed interface Step {
        data object Ask : Step
        /** [peers] ist null, solange es nur eine Datei zu holen gibt. */
        data class Search(val peers: Int?, val seconds: Int) : Step
        data class Found(val entry: Torrents.Entry, val videos: List<Pair<TorrentFile, Playable>>) : Step
        class Failed(val text: Msg) : Step
        data class Open(val feed: Feed, val items: List<FeedItem>) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Ask)
    val step: StateFlow<Step> = _step
    private val _page = MutableStateFlow(draw(Step.Ask))
    override val page: StateFlow<PhonePage> = _page
    private var job: Job? = null

    private fun show(s: Step) {
        _step.value = s
        _page.value = draw(s)
    }

    private fun ask() = PhonePage.Ask(tr(R.string.add_link), "magnet:?xt=…", tr(R.string.add_send), tr(R.string.add_file))

    private fun feeds() = torrents.feeds.value.mapIndexed { i, f -> PhonePage.Button("feed$i", tr(R.string.feed_name, f.name)) }

    private fun draw(s: Step): PhonePage = when (s) {
        Step.Ask -> PhonePage(tr(R.string.torrent_form_title), tr(R.string.add_text), ask = ask(), buttons = feeds())
        is Step.Failed -> PhonePage(tr(R.string.torrent_form_title), tr(R.string.add_text), problem = s.text.toString(), ask = ask(), buttons = feeds())
        is Step.Open -> PhonePage(
            s.feed.name, tr(if (s.items.isEmpty()) R.string.feed_empty else R.string.feed_pick), tr(R.string.feed),
            buttons = s.items.mapIndexed { i, f -> PhonePage.Button("item$i", f.name) } +
                listOf(PhonePage.Button("again", tr(R.string.back), true), PhonePage.Button("forget", tr(R.string.feed_remove))),
        )
        is Step.Search -> PhonePage(
            tr(R.string.add_searching), if (s.peers == null) "" else tr(R.string.add_found_peers, s.peers, s.seconds), busy = true,
            buttons = listOf(PhonePage.Button("stop", tr(R.string.cancel))),
        )
        is Step.Found -> {
            val saving = library.drive.state.value.visible
            PhonePage(
                s.entry.name, tr(R.string.torrent_entry, s.entry.videos.size, Torrents.bytes(s.entry.size)), tr(R.string.add_done),
                buttons = s.videos.take(MOST).mapIndexed { i, (file, _) ->
                    PhonePage.Button("play$i", if (s.videos.size == 1) tr(R.string.add_play) else tr(R.string.add_play_this, file.path.substringAfterLast('/').substringBeforeLast('.')), i == 0)
                } + listOfNotNull(
                    if (saving) PhonePage.Button("drive", tr(if (saved(s.entry)) R.string.torrent_save_stop else R.string.torrent_save)) else null,
                    PhonePage.Button("again", tr(R.string.add_more)),
                ),
            )
        }
    }

    fun saved(e: Torrents.Entry) = e.hash in torrents.saving.value

    override fun answer(button: String, text: String, file: ByteArray?) {
        val s = _step.value
        when {
            button == "send" && (s is Step.Ask || s is Step.Failed) -> add(text, file)
            button == "stop" -> stop()
            button == "again" -> show(Step.Ask)
            button.startsWith("feed") -> torrents.feeds.value.getOrNull(button.drop(4).toIntOrNull() ?: -1)?.let { add(it.url, null) }
            s is Step.Open && button == "forget" -> {
                torrents.dropFeed(s.feed)
                show(Step.Ask)
            }
            s is Step.Open && button.startsWith("item") -> s.items.getOrNull(button.drop(4).toIntOrNull() ?: -1)?.let { add(it.link, null) }
            s is Step.Found && button == "drive" -> scope.launch {
                torrents.setSaving(s.entry, !saved(s.entry))
                show(s)
            }
            s is Step.Found && button.startsWith("play") -> s.videos.getOrNull(button.drop(4).toIntOrNull() ?: 0)?.let { play(it.second) }
        }
    }

    fun stop() {
        job?.cancel()
        torrents.stopSeeking()
        show(Step.Ask)
    }

    private fun add(text: String, file: ByteArray?) {
        // Manche Seiten geben den Link mit etwas Text darum herum weiter.
        val link = Regex("magnet:\\?\\S+|https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value ?: text.trim()
        if (link.isEmpty() && file == null) return show(Step.Failed(msg(R.string.torrent_nothing)))
        job?.cancel()
        val magnet = file == null && link.startsWith("magnet:", true)
        show(Step.Search(if (magnet) 0 else null, 0))
        job = scope.launch {
            val clock = launch {
                var n = 0
                while (true) {
                    delay(1000)
                    n++
                    show(Step.Search(if (magnet) torrents.seeking.value ?: 0 else null, n))
                }
            }
            val next = try {
                // Bei einer Adresse zeigt erst der Inhalt, ob es ein Feed ist oder eine .torrent-Datei.
                val feed = if (magnet || file != null || link.substringBefore('?').endsWith(".torrent", true)) null else torrents.feed(link)
                if (feed != null) {
                    clock.cancel()
                    return@launch show(Step.Open(feed.first, feed.second))
                }
                val entry = torrents.add(link, file)
                library.torrent.reload()
                // Bis die Mediathek ihn einsortiert hat.
                suspend fun known() = entry.videos.mapNotNull { v -> library.at(torrents.url(entry, v).toString())?.let { v to it } }
                withTimeoutOrNull(10_000) { while (known().isEmpty()) delay(100) }
                val videos = known()
                Step.Found(entry, videos)
            } catch (e: TorrentException) {
                Step.Failed(e.text)
            }
            clock.cancel()
            show(next)
        }
    }

    private companion object {
        /** Mehr Knoepfe werden unuebersichtlich, der Rest steht in der Mediathek. */
        const val MOST = 12
    }
}

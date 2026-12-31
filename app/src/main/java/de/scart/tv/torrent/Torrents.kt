package de.scart.tv.torrent

import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.Msg
import de.scart.tv.data.DavEntry
import de.scart.tv.data.Drive
import de.scart.tv.data.SourceException
import de.scart.tv.data.TorrentAccount
import de.scart.tv.msg
import de.scart.tv.net.Guard
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Die Torrents, die jemand hinzugefuegt hat, und der eine, der gerade laeuft. Gespeichert wird nur das Verzeichnis jedes Torrents. Der Film
 * selbst kommt beim Schauen und verschwindet danach wieder.
 */
class Torrents(
    home: File,
    private val temp: File,
    private val http: OkHttpClient,
    private val guard: Guard,
    private val scope: CoroutineScope,
    val part: TorrentPart,
    private val start: (File) -> TorrentEngine,
    /** So lange darf sich nichts tun, bis Scart aufgibt. */
    private val patience: Long = 90_000,
    private val free: () -> Long = { temp.usableSpace },
    /** Kann das Geraet Platz mitten in einer Datei freigeben? */
    private val holes: () -> Boolean = { Hole.works(temp) },
    /** So viel muss fuer einen Film frei sein, der nicht ganz passt. */
    private val least: Long = 1_000_000_000,
    /** Wo die Feeds des Nutzers stehen. In ihren Adressen steckt oft ein persoenlicher Schluessel. */
    private val shelf: Shelf = object : Shelf { override var torrentFeeds = emptyList<Feed>() },
) {
    interface Shelf {
        var torrentFeeds: List<Feed>
    }

    private val _feeds = MutableStateFlow(shelf.torrentFeeds)
    val feeds: StateFlow<List<Feed>> = _feeds

    class Entry(val hash: String, val name: String, val videos: List<TorrentFile>, internal val file: File) {
        val size get() = videos.sumOf { it.size }
    }

    /** Wie es um das Speichern in Google Drive steht. */
    sealed interface Saving {
        /** Vorgemerkt: Es beginnt beim naechsten Abspielen, oder es geht dann weiter. */
        data object Waiting : Saving
        data class Running(val percent: Int) : Saving
        data object Done : Saving
        data class Failed(val text: Msg) : Saving {
            val message get() = text.toString()
        }
    }

    private val folder = File(home, "list")
    private val _list = MutableStateFlow<List<Entry>>(emptyList())
    val list: StateFlow<List<Entry>> = _list
    private val _loaded = MutableStateFlow(false)
    /** Vorher ist [list] nur leer, weil noch niemand nachgesehen hat. */
    val loaded: StateFlow<Boolean> = _loaded
    private val _saving = MutableStateFlow<Map<String, Saving>>(emptyMap())
    /** Je Torrent, nur fuer die, die in Google Drive sollen. */
    val saving: StateFlow<Map<String, Saving>> = _saving
    /** Alles fuer die Anzeige im Player, einmal je Sekunde. [rates] ist das Tempo der letzten Minute, [size] die Groesse des Films. */
    class Live(val status: TorrentStatus, val rates: List<Int>, val size: Long, val saving: Saving?)

    private val _live = MutableStateFlow<Live?>(null)
    /** Nur, solange ein Torrent laeuft. */
    val live: StateFlow<Live?> = _live
    private val _status = MutableStateFlow<TorrentStatus?>(null)
    /** Nur, solange der Player auf Daten wartet. */
    val status: StateFlow<TorrentStatus?> = _status
    /** Torrents gehen nur mit VPN, auch wenn der Kill-Switch aus ist. */
    val vpn: StateFlow<Guard.State> = guard.state

    private fun read() {
        _list.value = folder.listFiles().orEmpty().filter { it.extension == "torrent" }.sortedByDescending { it.lastModified() }
            .mapNotNull { f -> Metainfo.read(f.readBytes())?.let { Entry(it.hash, it.name, it.videos, f) } }
        _loaded.value = true
        _saving.update { old ->
            _list.value.mapNotNull { e ->
                val n = Note.read(note(e.hash)) ?: return@mapNotNull null
                val now = old[e.hash]
                e.hash to if (now is Saving.Running || now is Saving.Failed) now else if (e.videos.all { it.path in n.done }) Saving.Done else Saving.Waiting
            }.toMap()
        }
    }

    /** Alle Videos als Dateien eines Speichers, damit sie sich einsortieren wie die aus der Cloud. */
    suspend fun entries(): List<DavEntry> = withContext(Dispatchers.IO) {
        read()
        _list.value.flatMap { e -> e.videos.map { DavEntry(url(e, it), it.path, false, it.size, e.file.lastModified()) } }
    }

    internal fun url(e: Entry, f: TorrentFile): HttpUrl =
        TorrentAccount.base.newBuilder().addPathSegment(e.hash).apply { f.path.split('/').forEach(::addPathSegment) }.build()

    /** So viele Gegenstellen hat die Suche nach einem Magnet-Link bisher gefunden, null, wenn keine laeuft. */
    private val _seeking = MutableStateFlow<Int?>(null)
    val seeking: StateFlow<Int?> = _seeking

    /** Fuegt einen Torrent hinzu: Magnet-Link, Adresse einer .torrent-Datei oder deren Inhalt. */
    suspend fun add(link: String, content: ByteArray?): Entry = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val bytes = content ?: if (link.startsWith("magnet:?", true)) magnet(link) else fetch(link)
        val meta = Metainfo.read(bytes) ?: throw TorrentException(msg(R.string.torrent_bad))
        if (meta.videos.isEmpty()) throw TorrentException(msg(R.string.torrent_no_video))
        val file = File(folder, "${meta.hash}.torrent")
        val next = File(folder, "${meta.hash}.neu")
        next.writeBytes(bytes)
        if (!next.renameTo(file)) throw TorrentException(msg(R.string.no_space))
        read()
        _list.value.first { it.hash == meta.hash }
    }

    private fun keepFeeds(all: List<Feed>) {
        shelf.torrentFeeds = all
        _feeds.value = all
    }

    /** Holt einen Feed und merkt ihn sich. null, wenn unter [url] keiner steht. */
    suspend fun feed(url: String): Pair<Feed, List<FeedItem>>? = withContext(Dispatchers.IO) {
        val (name, items) = Feeds.read(fetch(url)) ?: return@withContext null
        val feed = Feed(url, name.ifEmpty { url.toHttpUrlOrNull()?.host.orEmpty() })
        synchronized(shelf) { keepFeeds((_feeds.value.filter { it.url != url } + feed).takeLast(MANY)) }
        feed to items
    }

    fun dropFeed(feed: Feed) = synchronized(shelf) { keepFeeds(_feeds.value - feed) }

    private fun fetch(link: String): ByteArray {
        // Auch die Suche nach Torrents geht nur ueber das VPN.
        if (!guard.state.value.linked) throw TorrentException(msg(R.string.torrent_need_vpn))
        val url = link.toHttpUrlOrNull() ?: throw TorrentException(msg(R.string.torrent_bad))
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw TorrentException(msg(R.string.torrent_link_failed))
                val source = r.body.source()
                if (source.request(Metainfo.MAX + 1L)) throw TorrentException(msg(R.string.torrent_bad))
                return source.readByteArray()
            }
        } catch (e: TorrentException) {
            throw e
        } catch (e: IOException) {
            throw TorrentException(msg(R.string.torrent_link_failed), e)
        }
    }

    @Volatile private var seeker: TorrentEngine? = null

    /** Bricht die Suche nach einem Magnet-Link ab. */
    fun stopSeeking() {
        scope.launch(Dispatchers.IO) { if (_seeking.value != null) seeker?.close() }
    }

    private fun magnet(link: String): ByteArray = synchronized(lock) {
        stop()
        val into = File(folder, "magnet.neu")
        try {
            launch().also { seeker = it }.use { engine ->
                _seeking.value = 0
                val counting = scope.launch(Dispatchers.IO) {
                    while (true) {
                        _seeking.value = try { engine.status().peers } catch (e: IOException) { break }
                        delay(500)
                    }
                }
                try {
                    if (!engine.metadata(link, 60, into)) throw TorrentException(msg(R.string.torrent_silent))
                } finally {
                    counting.cancel()
                }
            }
            into.readBytes()
        } finally {
            _seeking.value = null
            into.delete()
        }
    }

    suspend fun remove(entry: Entry) = withContext(Dispatchers.IO) {
        synchronized(lock) { if (running?.hash == entry.hash) stop() }
        entry.file.delete()
        note(entry.hash).delete()
        read()
    }

    /** Beim Ausschalten: alles weg, auch der Baustein. */
    suspend fun wipe() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            stop()
            temp.deleteRecursively()
        }
        folder.deleteRecursively()
        part.remove()
        synchronized(shelf) { keepFeeds(emptyList()) }
        read()
    }

    /**
     * Fragt im Torrent-Teil selbst nach, unter welcher Adresse er im Netz erscheint. [found] bekommt den Inhalt von [url] und die Adressen, die
     * andere melden, letztere bis zu [seconds] lang immer wieder. Laeuft gerade ein Film, wird er dafuer nicht angehalten.
     */
    suspend fun probe(url: String, seconds: Int, found: (String, List<String>) -> Unit) = withContext(Dispatchers.IO) {
        val busy = synchronized(lock) { running?.engine }
        val engine = busy ?: launch()
        try {
            val page = engine.page(url)
            found(page, engine.seenAs())
            for (i in 1..seconds) {
                val seen = engine.seenAs()
                if (seen.isNotEmpty()) {
                    found(page, seen)
                    if (i > 3) break
                }
                delay(1000)
            }
        } finally {
            if (busy == null) engine.close()
        }
    }

    // ---- Der laufende Film

    private class Running(val url: String, val hash: String, val engine: TorrentEngine, val file: File, val what: TorrentFile) {
        val size get() = what.size
        /** Speichert den Film nebenbei in Google Drive. */
        var saver: Job? = null
        var watcher: Job? = null
    }

    private val lock = Any()
    @Volatile private var running: Running? = null
    /** Zu welchem Film die Dateien in [temp] gehoeren. Bricht das VPN kurz weg, geht es damit weiter. */
    private var kept: String? = null
    /** Ist er zu gross und liegt nur stueckweise dort? */
    private var pieces = false
    @Volatile private var wanted: String? = null

    private fun launch(): TorrentEngine {
        if (!guard.state.value.linked) throw TorrentException(msg(R.string.torrent_need_vpn))
        if (!part.ready) throw TorrentException(msg(R.string.torrent_failed))
        return start(part.file)
    }

    private fun stop() {
        running?.saver?.cancel()
        running?.watcher?.cancel()
        _live.value = null
        running?.engine?.close()
        running = null
        _status.value = null
    }

    /** Der Player spielt ab jetzt [url], bei null gar nichts mehr. Was dafuer nicht gebraucht wird, endet und wird geloescht. */
    fun keep(url: String?) {
        wanted = url
        scope.launch(Dispatchers.IO) {
            synchronized(lock) {
                val r = running
                // Nach dem Schauen darf das Speichern noch zu Ende gehen. Ein anderer Torrent hat Vorrang.
                if (r != null && r.url != wanted) if (wanted == null && r.saver?.isActive == true) runCatching { r.engine.leave() } else stop()
                tidy()
            }
        }
    }

    private fun tidy() {
        if (running != null || kept == null || kept == wanted) return
        temp.deleteRecursively()
        kept = null
    }

    // ---- Speichern in Google Drive

    /** Was dazu gespeichert ist: welche Videos schon oben sind, und wo ein angefangenes weitergeht. */
    private class Note(val done: Set<String>, val sessions: Map<String, String>) {
        fun write(to: File) {
            val next = File(to.path + ".neu")
            next.writeText(JSONObject().put("done", JSONArray(done.toList())).put("sessions", JSONObject(sessions)).toString())
            next.renameTo(to)
        }

        companion object {
            fun read(from: File): Note? = if (!from.exists()) null else try {
                val j = JSONObject(from.readText())
                val s = j.getJSONObject("sessions")
                Note(j.getJSONArray("done").let { a -> List(a.length(), a::getString) }.toSet(), s.keys().asSequence().associateWith(s::getString))
            } catch (e: JSONException) {
                Note(emptySet(), emptyMap())
            }
        }
    }

    private fun note(hash: String) = File(folder, "$hash.drive")
    private var drive: () -> Drive? = { null }
    private var saved: () -> Unit = {}

    /** [drive] ist null, solange nichts verbunden ist. [saved] kommt, sobald wieder ein Film oben ist. */
    fun saveTo(drive: () -> Drive?, saved: () -> Unit) {
        this.drive = drive
        this.saved = saved
    }

    /** Merkt einen Torrent fuers Speichern vor oder nimmt ihn wieder heraus. Was schon in Drive liegt, bleibt dort. */
    suspend fun setSaving(entry: Entry, on: Boolean) = withContext(Dispatchers.IO) {
        if (on) Note(emptySet(), emptyMap()).write(note(entry.hash)) else note(entry.hash).delete()
        _saving.update { it - entry.hash }
        read()
        synchronized(lock) {
            val r = running?.takeIf { it.hash == entry.hash } ?: return@synchronized
            if (on) save(r) else r.saver?.cancel()
        }
        Unit
    }

    /** Laeuft neben dem Player her und nimmt nur, was fuer ihn schon geladen ist. */
    private fun save(r: Running) {
        val to = drive() ?: return
        if (r.saver?.isActive == true) return
        val note = note(r.hash)
        val known = Note.read(note) ?: return
        if (r.what.path in known.done) return
        fun change(block: (Note) -> Note) = synchronized(note.path.intern()) { Note.read(note)?.let { block(it).write(note) } }
        fun show(s: Saving) = _saving.update { if (r.hash in it) it + (r.hash to s) else it }
        r.saver = scope.launch(Dispatchers.IO) {
            var end: Saving = Saving.Waiting
            var broken = false
            try {
                show(Saving.Running(0))
                to.upload(Drive.name(r.what.path), Growing(r), known.sessions[r.what.path], { s -> change { Note(it.done, it.sessions + (r.what.path to s)) } }) {
                    show(Saving.Running((it * 100 / r.size).toInt()))
                }
                change { Note(it.done + r.what.path, it.sessions - r.what.path) }
                end = Saving.Done
                saved()
            } catch (e: SourceException) {
                end = Saving.Failed(e.text)
            } catch (e: TorrentException) {
                // Das VPN ist weg, oder etwas anderes laeuft. Beim naechsten Abspielen geht es weiter.
                broken = true
            } finally {
                show(end)
                synchronized(lock) {
                    r.saver = null
                    if (running === r) runCatching { r.engine.have(-1) }
                    if (running === r && (broken || wanted != r.url)) stop()
                    tidy()
                }
                read()
            }
        }
    }

    private inner class Growing(private val r: Running) : Drive.Supply {
        override val file get() = r.file
        override val size get() = r.size

        override suspend fun ready(at: Long, count: Long) {
            var since = System.nanoTime()
            var before = -1L
            while (true) {
                if (running !== r) throw TorrentException(msg(R.string.torrent_stopped))
                // Wartet der Zuschauer, gehoert ihm die ganze Leitung.
                if (_status.value == null) {
                    val n = r.engine.have(at)
                    if (n >= count) return
                    if (n != before) {
                        before = n
                        since = System.nanoTime()
                    }
                    // Schaut niemand mehr und kommt auch nichts mehr, ist es sinnlos.
                    if (wanted == null && (System.nanoTime() - since) / 1_000_000 > patience * 4) throw TorrentException(msg(R.string.torrent_nobody))
                }
                delay(400)
            }
        }
    }

    /** Offene Datei fuer den Player. */
    internal class Stream(val file: File, val size: Long, val await: (Long) -> Long)

    internal fun open(url: String): Stream = synchronized(lock) {
        val r = running?.takeIf { it.url == url } ?: begin(url)
        Stream(r.file, r.size) { at -> await(r, at) }
    }

    private fun begin(url: String): Running {
        stop()
        val parts = url.toHttpUrl().pathSegments
        val hash = parts.first()
        val meta = File(folder, "$hash.torrent")
        val file = Metainfo.read(if (meta.exists()) meta.readBytes() else ByteArray(0))?.videos?.find { it.path == parts.drop(1).joinToString("/") }
            ?: throw TorrentException(msg(R.string.torrent_failed))
        // Ein Film mit Loechern laesst sich nicht wieder aufnehmen: Der neue Durchlauf weiss nicht, was davon noch da ist.
        if (kept != url || pieces) temp.deleteRecursively()
        temp.mkdirs()
        // Schon Geladenes zaehlt nicht doppelt. Belegt ist nur, was wirklich geschrieben wurde.
        val room = free() - RESERVE + if (kept == url && !pieces) file.size else 0
        // Passt er nicht ganz, wandert ein Fenster durch den Film. Das braucht auch etwas Platz.
        pieces = room < file.size
        if (pieces && (room < least || !holes())) throw TorrentException(msg(R.string.torrent_space, bytes(file.size), bytes(least), bytes(room.coerceAtLeast(0))))
        kept = url
        val engine = launch()
        return try {
            Running(url, hash, engine, engine.open(meta, file, temp, if (pieces) minOf(room, MOST) else 0), file).also {
                running = it
                save(it)
                observe(it)
            }
        } catch (e: IOException) {
            engine.close()
            throw e
        }
    }

    private fun observe(r: Running) {
        r.watcher = scope.launch(Dispatchers.IO) {
            val rates = ArrayDeque<Int>()
            while (running === r) {
                val s = try {
                    r.engine.status()
                } catch (e: IOException) {
                    break
                }
                rates += s.rate
                if (rates.size > MINUTE) rates.removeFirst()
                // Unter dem Schloss: stop() soll nicht gleich danach von einem alten Stand ueberschrieben werden.
                synchronized(lock) { if (running === r) _live.value = Live(s, rates.toList(), r.size, _saving.value[r.hash]) }
                delay(1000)
            }
        }
    }

    /** Wartet, bis ab [at] etwas da ist, und liefert, wie viel. */
    private fun await(r: Running, at: Long): Long {
        var since = System.nanoTime()
        var before = -1L
        try {
            while (true) {
                val n = r.engine.ready(at, 500)
                if (n > 0) return n
                // Der Player bricht das Warten so ab, zum Beispiel beim Spulen.
                if (Thread.interrupted()) throw InterruptedIOException()
                val s = r.engine.status()
                _status.value = s
                if (s.done != before || s.checking) {
                    before = s.done
                    since = System.nanoTime()
                }
                if ((System.nanoTime() - since) / 1_000_000 > patience) throw TorrentException(msg(R.string.torrent_nobody))
            }
        } catch (e: TorrentException) {
            // Beim naechsten Versuch faengt der Torrent-Teil neu an.
            synchronized(lock) { if (running === r) stop() }
            throw if (guard.state.value.linked) e else TorrentException(msg(R.string.torrent_stopped), e)
        } finally {
            _status.value = null
        }
    }

    // Ganz am Ende: Der andere Faden darf erst loslaufen, wenn alles darueber angelegt ist.
    init {
        scope.launch(Dispatchers.IO) {
            // Von einem Film, bei dem Scart unterbrochen wurde.
            synchronized(lock) { if (running == null) temp.deleteRecursively() }
            read()
        }
    }

    companion object {
        /** Bleibt frei, damit das Geraet nicht ins Stocken geraet. */
        const val RESERVE = 300_000_000L
        /** So viele Messungen zeigt die Kurve. */
        const val MINUTE = 60
        private const val MANY = 20
        /** Mehr nimmt sich ein solcher Film nicht. */
        private const val MOST = 6_000_000_000L

        fun handles(url: String) = url.startsWith(TorrentAccount.base.toString())

        /** Groesse zum Lesen, etwa "1,4 GB". */
        fun bytes(n: Long): String = when {
            n >= 1_000_000_000_000 -> "%.1f TB".format(Language.locale, n / 1e12)
            n >= 1_000_000_000 -> "%.1f GB".format(Language.locale, n / 1e9)
            else -> "%.0f MB".format(Language.locale, n / 1e6)
        }

        /** Tempo, etwa "2,3 MB" oder "480 KB". */
        fun rate(n: Int): String = if (n >= 1_000_000) "%.1f MB".format(Language.locale, n / 1e6) else "%.0f KB".format(Language.locale, n / 1e3)
    }
}

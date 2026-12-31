package de.scart.tv.torrent

import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.DavEntry
import de.scart.tv.data.TorrentAccount
import de.scart.tv.msg
import de.scart.tv.net.Guard
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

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
) {
    class Entry(val hash: String, val name: String, val videos: List<TorrentFile>, internal val file: File) {
        val size get() = videos.sumOf { it.size }
    }

    private val folder = File(home, "list")
    private val _list = MutableStateFlow<List<Entry>>(emptyList())
    val list: StateFlow<List<Entry>> = _list
    private val _status = MutableStateFlow<TorrentStatus?>(null)
    /** Nur, solange der Player auf Daten wartet. */
    val status: StateFlow<TorrentStatus?> = _status
    /** Torrents gehen nur mit VPN, auch wenn der Kill-Switch aus ist. */
    val vpn: StateFlow<Guard.State> = guard.state

    private fun read() {
        _list.value = folder.listFiles().orEmpty().filter { it.extension == "torrent" }.sortedByDescending { it.lastModified() }
            .mapNotNull { f -> Metainfo.read(f.readBytes())?.let { Entry(it.hash, it.name, it.videos, f) } }
    }

    /** Alle Videos als Dateien eines Speichers, damit sie sich einsortieren wie die aus der Cloud. */
    suspend fun entries(): List<DavEntry> = withContext(Dispatchers.IO) {
        read()
        _list.value.flatMap { e -> e.videos.map { DavEntry(url(e, it), it.path, false, it.size, e.file.lastModified()) } }
    }

    private fun url(e: Entry, f: TorrentFile): HttpUrl =
        TorrentAccount.base.newBuilder().addPathSegment(e.hash).apply { f.path.split('/').forEach(::addPathSegment) }.build()

    /** Fuegt einen Torrent hinzu: Magnet-Link, Adresse einer .torrent-Datei oder deren Inhalt. Liefert den Namen. */
    suspend fun add(link: String, content: ByteArray?): String = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val bytes = content ?: if (link.startsWith("magnet:?", true)) magnet(link) else fetch(link)
        val meta = Metainfo.read(bytes) ?: throw TorrentException(msg(R.string.torrent_bad))
        if (meta.videos.isEmpty()) throw TorrentException(msg(R.string.torrent_no_video))
        val file = File(folder, "${meta.hash}.torrent")
        val next = File(folder, "${meta.hash}.neu")
        next.writeBytes(bytes)
        if (!next.renameTo(file)) throw TorrentException(msg(R.string.no_space))
        read()
        meta.name
    }

    private fun fetch(link: String): ByteArray {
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

    private fun magnet(link: String): ByteArray = synchronized(lock) {
        stop()
        val into = File(folder, "magnet.neu")
        try {
            launch().use { if (!it.metadata(link, 60, into)) throw TorrentException(msg(R.string.torrent_silent)) }
            into.readBytes()
        } finally {
            into.delete()
        }
    }

    suspend fun remove(entry: Entry) = withContext(Dispatchers.IO) {
        synchronized(lock) { if (running?.hash == entry.hash) stop() }
        entry.file.delete()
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
        read()
    }

    // ---- Der laufende Film

    private class Running(val url: String, val hash: String, val engine: TorrentEngine, val file: File, val size: Long)

    private val lock = Any()
    private var running: Running? = null
    /** Zu welchem Film die Dateien in [temp] gehoeren. Bricht das VPN kurz weg, geht es damit weiter. */
    private var kept: String? = null
    @Volatile private var wanted: String? = null

    private fun launch(): TorrentEngine {
        if (!guard.state.value.linked) throw TorrentException(msg(R.string.torrent_need_vpn))
        if (!part.ready) throw TorrentException(msg(R.string.torrent_failed))
        return start(part.file)
    }

    private fun stop() {
        running?.engine?.close()
        running = null
        _status.value = null
    }

    /** Der Player spielt ab jetzt [url], bei null gar nichts mehr. Was dafuer nicht gebraucht wird, endet und wird geloescht. */
    fun keep(url: String?) {
        wanted = url
        scope.launch(Dispatchers.IO) {
            synchronized(lock) {
                if (running != null && running?.url != wanted) stop()
                if (kept != null && kept != wanted) {
                    temp.deleteRecursively()
                    kept = null
                }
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
        if (kept != url) temp.deleteRecursively()
        temp.mkdirs()
        // Schon Geladenes zaehlt nicht doppelt. Belegt ist nur, was wirklich geschrieben wurde.
        val room = free() - RESERVE + if (kept == url) file.size else 0
        if (room < file.size) throw TorrentException(msg(R.string.torrent_space, bytes(file.size), bytes((free() - RESERVE).coerceAtLeast(0))))
        kept = url
        val engine = launch()
        return try {
            Running(url, hash, engine, engine.open(meta, file, temp), file.size).also { running = it }
        } catch (e: IOException) {
            engine.close()
            throw e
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

        fun handles(url: String) = url.startsWith(TorrentAccount.base.toString())

        /** Groesse zum Lesen, etwa "1,4 GB". */
        fun bytes(n: Long): String = if (n >= 1_000_000_000) "%.1f GB".format(Language.locale, n / 1e9) else "%.0f MB".format(Language.locale, n / 1e6)

        /** Tempo, etwa "2,3 MB". */
        fun rate(n: Int): String = "%.1f MB".format(Language.locale, n / 1e6)
    }
}

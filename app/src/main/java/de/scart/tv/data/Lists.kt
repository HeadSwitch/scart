package de.scart.tv.data

import android.util.Xml
import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.HomeServer
import de.scart.tv.net.NoVpnException
import de.scart.tv.net.Pairing
import de.scart.tv.net.VpnException
import de.scart.tv.tr
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Liest M3U-Listen, Zeile fuer Zeile, weil manche hundert Megabyte gross sind. */
object M3u {
    data class Entry(val name: String, val id: String, val logo: String?, val group: String, val url: String)

    private val attribute = Regex("([\\w-]+)=\"([^\"]*)\"")
    private val files = setOf("mkv", "mp4", "m4v", "mov", "avi", "webm", "mpg", "mpeg", "wmv", "flv")
    private val episode = Regex("^(.*?)[\\s._\\-|:(\\[]*(?<![A-Za-z0-9])S(\\d{1,3})[\\s._-]*E(\\d{1,4})(?!\\d)[)\\]]*[\\s._\\-:|]*(.*)$", RegexOption.IGNORE_CASE)

    /** [onGuide] meldet den Link zum Programm, falls die Liste einen nennt. */
    fun read(input: BufferedReader, base: HttpUrl, onGuide: (String) -> Unit = {}, onEntry: (Entry) -> Unit) {
        var info: String? = null
        var group = ""
        while (true) {
            val line = (input.readLine() ?: break).trim().removePrefix("\uFEFF")
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTM3U", true) -> attribute.findAll(line).map { it.groupValues }
                    .firstOrNull { it[1].lowercase() in listOf("x-tvg-url", "url-tvg", "tvg-url") }?.let { g ->
                        // Manche Listen nennen mehrere, durch Komma getrennt.
                        g[2].split(',').map { it.trim() }.firstOrNull { it.toHttpUrlOrNull() != null }?.let(onGuide)
                    }
                line.startsWith("#EXTINF", true) -> info = line
                line.startsWith("#EXTGRP:", true) -> group = line.substringAfter(':').trim()
                line.startsWith("#") -> Unit
                else -> {
                    // Hinter "|" stehen Angaben fuer Kodi.
                    val url = base.resolve(line.substringBefore('|'))
                    if (url != null) onEntry(entry(info, group, url.toString()))
                    info = null
                    group = ""
                }
            }
        }
    }

    private fun entry(info: String?, group: String, url: String): Entry {
        val found = info?.let { attribute.findAll(it).toList() }.orEmpty()
        val values = found.associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        val name = info?.let { line ->
            val comma = line.indexOf(',', (found.lastOrNull()?.range?.last ?: -1) + 1)
            if (comma < 0) null else line.substring(comma + 1).trim().ifEmpty { null }
        }
        return Entry(
            name ?: values["tvg-name"]?.ifEmpty { null } ?: url.substringBefore('?').trimEnd('/').substringAfterLast('/'),
            values["tvg-id"].orEmpty(), values["tvg-logo"]?.ifEmpty { null },
            (values["group-title"]?.ifEmpty { null } ?: group).substringBefore(';').trim(), url,
        )
    }

    /** Eine Liste sagt nicht, was Sender, Film oder Folge ist. Das verraten Adresse und Name. */
    fun kind(e: Entry): Int {
        val path = e.url.substringBefore('?').lowercase()
        val file = path.substringAfterLast('/').substringAfterLast('.', "") in files
        return when {
            ("/series/" in path || file) && episode.matches(e.name) -> SERIES
            file || "/movie/" in path || "/series/" in path -> MOVIE
            else -> LIVE
        }
    }

    data class Part(val show: String, val season: Int, val number: Int, val name: String)

    /** Aus "Dark (2017) S01 E03 - Gestern" wird Staffel 1, Folge 3 von "Dark (2017)". */
    fun part(e: Entry): Part? = episode.find(e.name)?.groupValues?.let { (_, show, season, number, name) ->
        Part(show.trim().ifEmpty { e.group }.ifEmpty { return null }, season.toInt(), number.toInt(), name.trim())
    }
}

/** Liest Programmdaten im Format XMLTV. */
object Xmltv {
    /** [onChannel] bekommt Kennung und Namen, [onShow] Kennung, Beginn, Ende und Titel. */
    fun read(input: InputStream, onChannel: (String, List<String>) -> Unit, wanted: (String, Long, Long) -> Boolean, onShow: (String, Long, Long, String) -> Unit) {
        val xml = Xml.newPullParser().apply { setInput(input, null) }
        var seen = false
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType != XmlPullParser.START_TAG) continue
            when (xml.name) {
                "tv" -> seen = true
                "channel" -> {
                    val id = xml.getAttributeValue(null, "id").orEmpty()
                    val names = children(xml, "display-name", all = true)
                    if (id.isNotEmpty()) onChannel(id, names)
                }
                "programme" -> {
                    val id = xml.getAttributeValue(null, "channel").orEmpty()
                    val start = time(xml.getAttributeValue(null, "start"))
                    val stop = time(xml.getAttributeValue(null, "stop"))
                    if (start != null && stop != null && stop > start && wanted(id, start, stop)) {
                        children(xml, "title", all = false).firstOrNull()?.ifEmpty { null }?.let { onShow(id, start, stop, it) }
                    }
                }
            }
        }
        if (!seen) throw XmlPullParserException("tv")
    }

    /** Texte der Kinder namens [name]. Danach steht [xml] am Ende des Elements. */
    private fun children(xml: XmlPullParser, name: String, all: Boolean): List<String> {
        val out = ArrayList<String>(2)
        val depth = xml.depth
        while (!(xml.next() == XmlPullParser.END_TAG && xml.depth == depth)) {
            if (xml.eventType == XmlPullParser.END_DOCUMENT) break
            if (xml.eventType == XmlPullParser.START_TAG && xml.depth == depth + 1 && xml.name == name && (all || out.isEmpty())) out += xml.nextText().trim()
        }
        return out
    }

    /** "20261227201500 +0100", die Zone ist freiwillig. */
    fun time(s: String?): Long? {
        val t = s?.trim() ?: return null
        val digits = t.takeWhile { it.isDigit() }.padEnd(14, '0')
        if (digits.length != 14) return null
        fun n(from: Int, to: Int) = digits.substring(from, to).toInt()
        val zone = Regex("([+-])(\\d{2}):?(\\d{2})$").find(t)?.groupValues
        val offset = if (zone == null) 0 else (zone[2].toInt() * 60 + zone[3].toInt()) * if (zone[1] == "-") -1 else 1
        return try {
            (LocalDateTime.of(n(0, 4), n(4, 6), n(6, 8), n(8, 10), n(10, 12), n(12, 14)).toEpochSecond(ZoneOffset.UTC) - offset * 60) * 1000
        } catch (e: DateTimeException) {
            null
        }
    }
}

/**
 * Eine eigene M3U-Liste und eigene Programmdaten, beides freiwillig. Die Eintraege stehen in denselben Tabellen wie die der
 * Quelle, ihre Schluessel beginnen mit "p". So gelten Suche, Kopien, Profile und Freigaben ohne Zutun auch fuer sie.
 */
class Lists(
    private val library: Library,
    private val db: ScartDb,
    private val http: OkHttpClient,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    /** Hierhin wird zuerst geladen: Bricht die Verbindung ab, bleibt alles, wie es war. */
    private val folder: File,
    private val home: () -> InetAddress?,
) {
    private val dao = db.dao()

    /** [offered]: Programmdaten, die die M3U nennt, der Nutzer aber noch nicht eingeschaltet hat. */
    data class State(val m3u: HttpUrl?, val epg: HttpUrl?, val offered: String?)

    private fun stored() = State(prefs.m3u?.toHttpUrlOrNull(), prefs.epg?.toHttpUrlOrNull(), prefs.epgOffer)
    private val _state = MutableStateFlow(stored())
    val state: StateFlow<State> = _state

    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val sync: StateFlow<SyncState> = _sync
    private val _guide = MutableStateFlow<SyncState>(SyncState.Idle)
    val guide: StateFlow<SyncState> = _guide
    private val _guides = MutableStateFlow(0)
    /** Zaehlt hoch, sobald sich das Programm geaendert hat. [guide] allein reicht nicht: Geht das Laden schnell, sieht niemand das Dazwischen. */
    val guides: StateFlow<Int> = _guides

    private var job: Job? = null
    private val edits = kotlinx.coroutines.sync.Mutex()

    init {
        folder.deleteRecursively()
        if (prefs.listFormat < 2 && state.value.m3u != null) scope.launch(Dispatchers.IO) {
            db.runInTransaction {
                dao.clearOldPaths()
                dao.clearOldParts()
            }
        }
    }

    private fun show(s: SyncState) {
        _sync.value = s
        library.listProgress(s)
    }

    /** Prueft beide Links und speichert sie nur, wenn unter jedem das Richtige liegt. null laesst einen, wie er ist. */
    suspend fun set(m3u: String?, epg: String?) = edits.withLock {
        val list = m3u?.let(::link)
        val guide = epg?.let(::link)
        if (list != null && library.sameAccount(list)) throw SourceException(msg(R.string.list_same))
        if (list != null) peek(list) { "#EXTM3U" in it || "#EXTINF" in it }.let { if (!it) throw SourceException(msg(R.string.list_not_m3u)) }
        if (guide != null) peek(guide) { "<tv" in it || "<?xml" in it }.let { if (!it) throw SourceException(msg(R.string.list_not_epg)) }
        stop()
        // Beim Ersetzen erst die ganze neue Liste pruefen. Bis dahin bleibt die alte benutzbar.
        if (list != null && state.value.m3u != null && list != state.value.m3u) {
            try {
                loadList(list)
            } catch (e: SourceException) {
                show(SyncState.Failed(e.text))
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(SyncState.Failed(msg(R.string.list_failed)))
                throw SourceException(msg(R.string.list_failed), e)
            }
            show(SyncState.Idle)
            prefs.guideSync = 0
        } else if (list != null) {
            prefs.m3u = list.toString()
            prefs.listSync = 0
        }
        if (guide != null) {
            prefs.epg = guide.toString()
            prefs.guideSync = 0
        }
        _state.value = stored()
        library.followSource()
        start(MAX_AGE, editing = true)
    }

    private fun link(text: String): HttpUrl =
        text.trim().let { if ("://" in it) it else "http://$it" }.toHttpUrlOrNull()?.takeIf { '.' in it.host || ':' in it.host || it.host == "localhost" }
            ?: throw SourceException(msg(R.string.list_bad_link))

    suspend fun removeList() = edits.withLock {
        stop()
        withContext(kotlinx.coroutines.NonCancellable) {
            withContext(Dispatchers.IO) { db.runInTransaction { drop(-1) } }
            prefs.m3u = null
            prefs.epgOffer = null
            _state.value = stored()
            library.followSource()
            library.forgetGuides()
            listOf(MOVIE, SERIES).forEach { library.regroup(it) }
            library.changed()
        }
    }

    suspend fun removeGuide() = edits.withLock {
        stop()
        prefs.epg = null
        _state.value = stored()
        withContext(Dispatchers.IO) { dao.dropOldShows(-1) }
        library.forgetGuides()
        _guides.update { it + 1 }
    }

    suspend fun forget() = edits.withLock {
        stop()
        prefs.m3u = null
        prefs.epg = null
        prefs.epgOffer = null
        _state.value = stored()
    }

    private suspend fun stop() {
        job?.cancelAndJoin()
        show(SyncState.Idle)
        _guide.value = SyncState.Idle
    }

    fun refreshIfOld() = start(MAX_AGE)

    fun refresh() = start(0)

    private fun start(age: Long, editing: Boolean = false) {
        if (!editing && edits.isLocked) return
        val s = _state.value
        if (s.m3u == null && s.epg == null || job?.isActive == true) return
        val list = s.m3u?.takeIf { prefs.listFormat != 2 || now() - prefs.listSync > age }
        val guide = s.epg?.takeIf { now() - prefs.guideSync > age || list != null }
        if (list == null && guide == null) return
        job = scope.launch {
            // Erst die Sender, dann ihr Programm: Behalten wird nur, was zu einem Sender passt.
            if (list != null) guarded(::show, R.string.list_failed) { loadList(list) }
            if (guide != null) guarded({ _guide.value = it }, R.string.guide_failed) { loadGuide(guide) }
        }
    }

    private suspend fun guarded(show: (SyncState) -> Unit, failed: Int, block: suspend () -> Unit) {
        try {
            block()
            show(SyncState.Idle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceException) {
            show(SyncState.Failed(e.text))
        } catch (e: Exception) {
            show(SyncState.Failed(msg(failed)))
        }
    }

    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toByteString(0, 10).hex()

    private suspend fun loadList(link: HttpUrl) {
        show(SyncState.Running(msg(R.string.loading_list)))
        val gen = now()
        var count = 0
        var pendingOffer: String? = null
        download(link, "liste.m3u") { file ->
            // Auch nach einem Lesefehler darf keine halbe Liste sichtbar sein.
            db.runInTransaction {
                val batch = ArrayList<Title>(BATCH)
                val parts = ArrayList<Episode>(BATCH)
                val groups = LinkedHashMap<Pair<Int, String>, Category>()
                val shows = HashSet<String>()
                val identity = Identity(link)
                val paths = StreamPaths(prefs.listKey(), link.toString())
                // Die erste Gruppe behaelt beim Update den bisherigen Schluessel samt Verlauf.
                val groupsByKey = dao.listedSeries().associate { it.key to it.categoryId }.toMutableMap()
                fun flush() {
                    dao.putTitles(batch)
                    dao.putEpisodes(parts)
                    batch.clear()
                    parts.clear()
                    show(SyncState.Running(msg(R.string.loading_count, msg(R.string.loading_list), count)))
                }
                file.inputStream().let { if (packed(file)) GZIPInputStream(it) else it }.bufferedReader().use { reader ->
                    M3u.read(reader, link, { pendingOffer = it }) { e ->
                        val kind = M3u.kind(e)
                        val category = "p:" + hash(e.group)
                        val id = identity.normalized(e.url)
                        val path = paths.seal(e.url)
                        count++
                        if (kind == SERIES) {
                            val p = M3u.part(e) ?: return@read
                            val clean = Names.clean(p.show)
                            val stem = if (clean.name.any { it.isLetter() && it.code > 0x24F }) clean.name.lowercase() else Names.fold(clean.name)
                            val legacy = "ps" + hash(stem + clean.year)
                            val key = if (groupsByKey.getOrPut(legacy) { category } == category) legacy else legacy + ":" + category
                            if (shows.add(key)) batch += title(key, SERIES, clean, p.show, e, category, count, gen, "")
                            parts += Episode("pe" + hash(id) + (if (":" in key) ":$category" else ""), key, gen, p.season, p.number, p.name, null, null, null, "", path)
                        } else {
                            val clean = if (kind == LIVE) CleanName(Names.channel(e.name) ?: return@read, null) else Names.clean(e.name)
                            // Derselbe Eintrag darf in mehreren Gruppen stehen.
                            batch += title((if (kind == LIVE) "pl" else "pm") + hash(id + "\n" + e.group), kind, clean, e.name, e, category, count, gen, path)
                        }
                        groups.getOrPut(kind to category) {
                            val raw = e.group.ifEmpty { "M3U" }
                            Category(kind, category, if (kind == LIVE) raw else Names.clean(raw).name, AFTER_SOURCE + groups.size, gen, raw)
                        }
                        if (batch.size + parts.size >= BATCH) flush()
                    }
                }
                flush()
                // Nichts gefunden ist eher eine Stoerung als eine leere Liste.
                if (groups.isEmpty()) throw SourceException(msg(R.string.list_empty))
                dao.putCategories(groups.values.toList())
                drop(gen)
            }
        }
        withContext(kotlinx.coroutines.NonCancellable) {
            prefs.m3u = link.toString()
            prefs.epgOffer = pendingOffer?.takeIf { it != prefs.epg }
            prefs.listFormat = 2
            prefs.listSync = now()
            _state.value = stored()
            library.forgetGuides()
            listOf(MOVIE, SERIES).forEach { library.regroup(it) }
            library.changed()
        }
    }

    private fun title(key: String, kind: Int, clean: CleanName, raw: String, e: M3u.Entry, category: String, at: Int, gen: Long, path: String) = Title(
        key, kind, 0, clean.name, Names.fold(clean.name), clean.year, imageUrl(e.logo), null, null, null, null,
        // In der Reihenfolge der Liste, und bei "Neu" hinter dem, was ein echtes Datum hat.
        added = -at.toLong(), categoryId = category, ext = "", tmdbId = null, gen = gen, raw = raw, path = path, epg = if (kind == LIVE) e.id.lowercase() else "",
    )

    private fun drop(gen: Long) {
        listOf(MOVIE, SERIES, LIVE).forEach {
            dao.dropOldListed(it, gen)
            dao.dropOldGroups(it, gen)
        }
        dao.dropOldParts(gen)
    }

    private suspend fun loadGuide(link: HttpUrl) {
        _guide.value = SyncState.Running(msg(R.string.loading_guide))
        val gen = now()
        val from = gen - 2 * HOUR
        val until = gen + AHEAD
        download(link, "programm.xml") { file ->
            val ids = HashSet<String>()
            val names = HashSet<String>()
            dao.channels().forEach {
                if (it.epg.isNotEmpty()) ids += it.epg
                names += Names.channelKey(it.name)
            }
            val matched = HashMap<String, String>()
            val batch = ArrayList<Show>(BATCH)
            var found = 0
            try {
                file.inputStream().let { if (packed(file)) GZIPInputStream(it) else it }.buffered().use { input ->
                    Xmltv.read(
                        input,
                        { id, all ->
                            // Viele Kennungen sind selbst ein Name: "DasErste.de".
                            (all + id.substringBeforeLast('.')).map(Names::channelKey).filter { it in names }.forEach {
                                if (matched.putIfAbsent(it, id.lowercase()) == null) ids += id.lowercase()
                            }
                        },
                        { id, start, stop -> stop > from && start < until && id.lowercase() in ids },
                    ) { id, start, stop, title ->
                        batch += Show(id.lowercase(), start, stop, title.take(200), gen)
                        found++
                        if (batch.size == BATCH) {
                            dao.putShows(batch)
                            batch.clear()
                        }
                    }
                }
            } catch (e: XmlPullParserException) {
                throw SourceException(msg(R.string.list_not_epg), e)
            }
            dao.putShows(batch)
            if (found == 0) throw SourceException(msg(R.string.guide_no_match))
            dao.replaceEpgNames(matched.map { EpgName(it.key, it.value) })
            dao.dropOldShows(gen)
        }
        prefs.guideSync = now()
        library.forgetGuides()
        _guides.update { it + 1 }
    }

    /** Was gerade und danach laeuft. */
    suspend fun programs(channel: Title): List<Program> {
        if (_state.value.epg == null) return emptyList()
        val at = now()
        val own = if (channel.epg.isEmpty()) emptyList() else dao.shows(channel.epg, at)
        return own.ifEmpty { dao.epgChannel(Names.channelKey(channel.name))?.let { dao.shows(it, at) }.orEmpty() }.map { Program(it.title, it.start, it.stop) }
    }

    fun url(sealed: String): String = _state.value.m3u?.let { StreamPaths(prefs.listKey(), it.toString()).open(sealed) }
        ?: throw SourceException(msg(R.string.list_failed))

    /** Nur fuer die bisherigen Verlaufsschluessel, die Ausgabe wird nie als Adresse gespeichert. */
    private class Identity(link: HttpUrl) {
        private val values = (link.encodedQuery.orEmpty().split('&').map { it.substringAfter('=', "") } + link.encodedUsername + link.encodedPassword)
            .filter { it.length >= 4 && it !in COMMON }.distinct().sortedByDescending { it.length }

        fun normalized(url: String) = values.foldIndexed(url) { i, s, v -> s.replace(v, "\u0001$i\u0002") }

        private companion object {
            val COMMON = setOf("m3u_plus", "m3u8", "mpegts", "true", "false")
        }
    }

    private fun packed(file: File) = file.inputStream().use { it.read() == 0x1f && it.read() == 0x8b }

    /** Nur der Anfang, um zu sehen, ob dort das Erwartete liegt. */
    private suspend fun peek(link: HttpUrl, fits: (String) -> Boolean): Boolean = call(link) { r ->
        val input = BufferedInputStream(r.body.byteStream(), 8192).apply { mark(4) }
        val zipped = input.read() == 0x1f && input.read() == 0x8b
        input.reset()
        val from = if (zipped) GZIPInputStream(input) else input
        val head = ByteArray(4096)
        var at = 0
        while (at < head.size) {
            val n = from.read(head, at, head.size - at)
            if (n < 0) break
            at += n
        }
        fits(String(head, 0, at))
    }

    private suspend fun download(link: HttpUrl, name: String, use: (File) -> Unit) {
        val file = File(folder, name)
        try {
            call(link) { r ->
                folder.mkdirs()
                file.outputStream().use { out ->
                    val input = r.body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        if (size > MAX_SIZE) throw SourceException(msg(R.string.list_too_big))
                        out.write(buffer, 0, n)
                    }
                }
            }
            runInterruptible(Dispatchers.IO) { use(file) }
        } finally {
            file.delete()
        }
    }

    private suspend fun <T> call(link: HttpUrl, read: (Response) -> T): T = runInterruptible(Dispatchers.IO) {
        try {
            var at = link
            repeat(4) {
                http.newCall(Request.Builder().url(at).build()).execute().use { r ->
                    val to = r.header("Location")?.let { at.resolve(it) }
                    when {
                        // Der Client folgt nur innerhalb von HTTP oder HTTPS. Zur sicheren Seite hin ist es in Ordnung.
                        r.isRedirect && to != null && to.isHttps -> at = to
                        r.isRedirect -> throw SourceException(msg(R.string.list_redirect))
                        r.code == 401 || r.code == 403 -> throw SourceException(msg(R.string.list_refused, r.code))
                        !r.isSuccessful -> throw SourceException(msg(R.string.list_error, r.code))
                        else -> return@runInterruptible read(r)
                    }
                }
            }
            throw SourceException(msg(R.string.list_redirect))
        } catch (e: SourceException) {
            throw e
        } catch (e: NoVpnException) {
            throw SourceException(msg(R.string.no_vpn), e)
        } catch (e: IOException) {
            throw SourceException(msg(R.string.list_down), e)
        }
    }

    /** Offene Eingabe per Handy. */
    internal var pairing: Pairing? = null
        private set

    fun startPairing(page: ByteArray, onDone: () -> Unit): Pairing {
        pairing?.close()
        return Pairing(page, scope, home()) { text ->
            val lines = text.lines().associate { it.substringBefore('=') to it.substringAfter('=', "").trim() }
            val m3u = lines["m3u"]?.ifEmpty { null }
            val epg = lines["epg"]?.ifEmpty { null }
            try {
                if (m3u == null && epg == null) throw SourceException(msg(R.string.list_bad_link))
                set(m3u, epg)
            } catch (e: SourceException) {
                throw VpnException(e.text, e)
            }
            onDone()
            tr(R.string.phone_done)
        }.also { pairing = it }
    }

    fun stopPairing() {
        pairing?.close()
        pairing = null
    }

    /** Erst kurz danach: Beim ersten Einrichten verschwindet die Seite sofort, das Handy soll seine Antwort trotzdem bekommen. */
    fun stopPairingSoon() {
        val open = pairing ?: return
        pairing = null
        scope.launch {
            delay(800)
            open.close()
        }
    }

    private companion object {
        const val BATCH = 500
        const val HOUR = 60 * 60 * 1000L
        const val MAX_AGE = 12 * HOUR
        /** So weit im Voraus wird das Programm behalten. Reicht ueber das naechste Auffrischen hinaus. */
        const val AHEAD = 36 * HOUR
        const val AFTER_SOURCE = 100_000
        const val MAX_SIZE = 400L * 1024 * 1024
    }
}

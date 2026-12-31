package de.scart.tv.data

import android.content.Context
import androidx.room.withTransaction
import de.scart.tv.Language
import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.HomeServer
import de.scart.tv.net.Pairing
import de.scart.tv.net.PhoneLine
import de.scart.tv.net.PhoneTalk
import de.scart.tv.net.VpnException
import de.scart.tv.torrent.TorrentException
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

sealed interface SyncState {
    data object Idle : SyncState
    data class Running(val text: Msg) : SyncState {
        val step get() = text.toString()
    }
    data class Failed(val text: Msg) : SyncState {
        val message get() = text.toString()
    }
}

/** Unter welcher Adresse das Netz dieses Geraet sieht. */
data class PublicIp(val address: String, val country: String?, val provider: String?, val lat: Double? = null, val lon: Double? = null)

/**
 * Der Leak-Test fuer Torrents. [vpn] ist die Adresse, unter der Scart selbst erscheint, [torrent] die des Torrent-Teils, [seen] nennen andere im
 * Torrent-Netz. [asked] heisst, dass [torrent] schon abgefragt ist.
 */
data class LeakTest(val vpn: PublicIp? = null, val torrent: PublicIp? = null, val seen: List<String> = emptyList(), val asked: Boolean = false, val done: Boolean = false) {
    enum class Result { Running, Safe, Other, Failed }

    val result: Result get() {
        val known = setOfNotNull(vpn?.address, torrent?.address)
        return when {
            !asked -> Result.Running
            // Ohne beide Adressen laesst sich nichts vergleichen.
            vpn == null || torrent == null -> Result.Failed
            vpn.address != torrent.address -> Result.Other
            seen.any { it !in known } -> Result.Other
            else -> Result.Safe
        }
    }
}

/** Eine Sendung, Zeiten in Millisekunden. [archive] ist ihr Beginn in der Zeit des Servers, wenn sie sich nachholen laesst. */
data class Program(val title: String, val start: Long, val stop: Long, val archive: LocalDateTime? = null)

/** Was abgespielt wird: ein Film, eine Folge, ein Sender oder von dort eine vergangene Sendung. */
data class Playable(val title: Title, val episode: Episode?, val program: Program? = null) {
    val live get() = title.kind == LIVE && program == null
    val key get() = episode?.key ?: title.key
}

class Library(
    private val app: Context,
    private val db: ScartDb,
    private val http: OkHttpClient,
    val prefs: Prefs,
    private val scope: CoroutineScope,
    private val tmdbFor: (String) -> Tmdb = { Tmdb(http, it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val ipService: String = "https://api.protonvpn.ch/vpn/location",
    davAuth: DavAuth = DavAuth(),
    private val watch: SourceWatch = SourceWatch(),
    private val home: () -> java.net.InetAddress? = HomeServer::homeAddress,
    val torrents: Torrents? = null,
) {
    val dao = db.dao()
    /** TorBox oder ein anderer Speicher mit WebDAV. */
    val own = OwnMedia(Storage.Own, this, db, http, davAuth, prefs, scope, now)
    val debrid = OwnMedia(Storage.Debrid, this, db, http, davAuth, prefs, scope, now)
    /** Jellyfin, Emby oder Plex. */
    val server = OwnMedia(Storage.Server, this, db, http, davAuth, prefs, scope, now)
    /** Selbst hinzugefuegte Torrents. */
    val torrent = OwnMedia(Storage.Torrent, this, db, http, davAuth, prefs, scope, now)
    /** Was davon in Google Drive liegt. */
    val drive = OwnMedia(Storage.Drive, this, db, http, davAuth, prefs, scope, now)
    val storages = listOf(own, debrid, server, torrent, drive)

    init {
        torrents?.saveTo({ drive.drive }) { scope.launch { drive.reload() } }
    }

    /** Eigene M3U-Liste und eigene Programmdaten. */
    val lists = Lists(this, db, http, prefs, scope, now, app.cacheDir.resolve("listen"), home)
    val profiles = Profiles(db, prefs, now) { _account.value?.pass ?: prefs.m3u }

    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val sync: StateFlow<SyncState> = _sync

    /** Steigt nach jedem erfolgreichen Abruf. Ansichten laden daraufhin neu. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val _account = MutableStateFlow(prefs.account.also {
        watch.follow(it?.base?.host ?: prefs.m3u?.toHttpUrlOrNull()?.host, prefs.sourceIp)
        watch.onSeen = { s -> prefs.sourceIp = s.ip }
    })
    /** Der Xtream-Server, bei dem man angemeldet ist. */
    val sourceServer: StateFlow<SourceServer?> = watch.server
    val account: StateFlow<Account?> = _account

    private var job: Job? = null
    private val locks = Array(64) { Mutex() }

    private fun source(): Xtream =
        Xtream(http, _account.value ?: throw SourceException(msg(R.string.source_missing)))

    /** Prueft die Anmeldung und speichert sie nur bei Erfolg. */
    suspend fun connect(account: Account) {
        val info = Xtream(http, account).login()
        prefs.account = account
        prefs.expires = info.expires
        // Bei einem anderen Server gilt die gemerkte Adresse nicht mehr.
        if (account.base.host != _account.value?.base?.host) watch.follow(account.base.host, null)
        _account.value = account
        refresh()
    }

    /** Ohne Xtream-Login ist der Server der M3U-Liste die Quelle auf der Weltkarte. */
    internal fun followSource() {
        if (_account.value == null) watch.follow(lists.state.value.m3u?.host, null)
    }

    internal fun sameAccount(link: HttpUrl) =
        _account.value?.let { it.base.host == link.host && it.user == link.queryParameter("username") } == true

    /** Ohne Xtream-Login zeigen alle Ansichten den Stand der Liste. */
    internal fun listProgress(s: SyncState) {
        if (_account.value == null) _sync.value = s
    }

    internal fun changed() = _version.update { it + 1 }

    internal fun forgetGuides() {
        guides.evictAll()
        archives.evictAll()
    }

    suspend fun setTmdbKey(key: String?): Boolean {
        val k = key?.trim().orEmpty()
        if (k.isNotEmpty() && !tmdbFor(k).check()) return false
        prefs.tmdbKey = k.ifEmpty { null }
        chartChecks.clear()
        _version.update { it + 1 }
        return true
    }

    suspend fun signOut() {
        job?.cancel()
        job?.join()
        storages.forEach { it.forget() }
        torrents?.wipe()
        lists.forget()
        prefs.clear()
        qualities.clear()
        chartChecks.clear()
        forgetGuides()
        withContext(Dispatchers.IO) { db.clearAllTables() }
        _sync.value = SyncState.Idle
        watch.follow(null, null)
        _account.value = null
    }

    fun refreshIfOld() {
        followLanguage()
        lists.refreshIfOld()
        if (_account.value != null && (now() - prefs.lastSync > MAX_AGE || prefs.format != FORMAT)) refresh()
    }

    fun refresh() {
        lists.refresh()
        if (_account.value == null || job?.isActive == true) return
        job = scope.launch {
            try {
                load()
                forgetGuides()
                prefs.lastSync = now()
                prefs.format = FORMAT
                _sync.value = SyncState.Idle
                _version.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                _sync.value = SyncState.Failed(e.text)
            } catch (e: Exception) {
                _sync.value = SyncState.Failed(msg(R.string.library_failed))
            }
        }
    }

    private suspend fun load() {
        val source = source()
        val gen = now()
        for (kind in listOf(MOVIE, SERIES, LIVE)) {
            val what = msg(listOf(R.string.loading_movies, R.string.loading_series, R.string.loading_channels)[kind])
            _sync.value = SyncState.Running(what)
            val categories = ArrayList<Category>()
            source.list(listOf("get_vod_categories", "get_series_categories", "get_live_categories")[kind], CATEGORY_KEYS) { m ->
                val id = m["category_id"] ?: return@list
                // Bei Sendern bleibt das Land stehen, sonst gaebe es "Sport" fuenfmal.
                val raw = m["category_name"]?.trim() ?: return@list
                categories += Category(kind, id, if (kind == LIVE) raw else Names.clean(raw).name, categories.size, gen, raw)
            }
            var count = 0
            val batch = ArrayList<Title>(BATCH)
            source.list(listOf("get_vod_streams", "get_series", "get_live_streams")[kind], TITLE_KEYS) { m ->
                val title = toTitle(kind, m, gen) ?: return@list
                batch += title
                if (batch.size == BATCH) {
                    dao.putTitles(batch)
                    count += batch.size
                    batch.clear()
                    _sync.value = SyncState.Running(msg(R.string.loading_count, what, count))
                }
            }
            withContext(Dispatchers.IO) {
                dao.putTitles(batch)
                count += batch.size
                // Eine leere Antwort ist eher eine Stoerung als eine leere Bibliothek: Altes behalten.
                if (count > 0) db.runInTransaction {
                    dao.putCategories(categories)
                    dao.dropOldTitles(kind, gen)
                    dao.dropOldCategories(kind, gen)
                }
            }
            regroup(kind)
        }
    }

    private val grouping = Mutex()

    /** Sucht mehrfach vorhandene Titel. Sender bleiben, wie sie sind. */
    internal suspend fun regroup(kind: Int) {
        if (kind != LIVE) grouping.withLock {
            withContext(Dispatchers.IO) {
                // Eigene Dateien heissen auch mal gleich, ohne dasselbe zu sein. Dort muss das Jahr bekannt sein.
                val loose = Storage.entries.any { kind == it.movie }
                val items = dao.slim(kind).filter { !loose || it.year != null }
                val hidden = dao.rules(kind).filter { it.hidden }.mapTo(HashSet()) { it.id }
                dao.replaceTwins(kind, Copies.twins(kind, items, dao.rawCategories(kind).associateBy { it.id }, hidden))
            }
        }
    }

    /** Stellt die Sprache nach den Einstellungen ein. */
    fun useLanguage() {
        Language.use(app, prefs.language)
        followLanguage()
    }

    /**
     * Beschreibungen, Titel-Logos und die Reihenfolge der Kopien haengen an der Sprache. Hat sie sich geaendert, holt der
     * naechste Blick auf einen Titel seine Angaben neu, bis dahin bleiben die alten stehen.
     */
    private fun followLanguage() {
        val code = Language.code
        if (prefs.contentLanguage == code) return
        prefs.contentLanguage = code
        qualities.clear()
        scope.launch {
            withContext(Dispatchers.IO) { dao.forgetTmdb() }
            (listOf(MOVIE, SERIES) + Storage.entries.flatMap { listOf(it.movie, it.series) }).forEach { regroup(it) }
            _version.update { it + 1 }
        }
    }

    suspend fun setHidden(kind: Int, ids: Collection<String>, hidden: Boolean) = changeRules(kind) { old ->
        ids.map { (old[it] ?: CategoryRule(kind, it, false, null)).copy(hidden = hidden) }
    }

    suspend fun setOrder(kind: Int, ids: List<String>) = changeRules(kind) { old ->
        ids.mapIndexed { i, id -> (old[id] ?: CategoryRule(kind, id, false, null)).copy(place = i) }
    }

    private val changed = ConcurrentHashMap<Int, Job>()

    private suspend fun changeRules(kind: Int, block: (Map<String, CategoryRule>) -> List<CategoryRule>) {
        withContext(Dispatchers.IO) { db.runInTransaction { dao.putRules(block(dao.rules(kind).associateBy { it.id })) } }
        // Beim Durchschalten vieler Kategorien erst am Ende neu ordnen: Die beste Fassung soll nie eine ausgeblendete sein.
        changed.put(kind, scope.launch {
            delay(600)
            regroup(kind)
            _version.update { it + 1 }
        })?.cancel()
    }

    /** Alle Fassungen, die beste zuerst. Mindestens eine, solange es den Titel gibt. */
    suspend fun copies(key: String): List<Copy> {
        val all = dao.copies(key).ifEmpty { listOfNotNull(dao.title(key)) }
        val kind = all.firstOrNull()?.kind ?: return emptyList()
        return Copies.label(all, withContext(Dispatchers.IO) { dao.rawCategories(kind) }.associateBy { it.id })
    }

    /** Zuletzt gewaehlt oder gesehen, sonst die, deren Poster gedrueckt wurde. */
    suspend fun chosen(copies: List<Copy>, opened: String): Copy? {
        val key = dao.choice(copies.map { it.title.key }) ?: opened
        return copies.find { it.title.key == key } ?: copies.firstOrNull()
    }

    suspend fun voice(title: Title): Voice? = dao.voice(family(title.key))

    suspend fun saveVoice(title: Title, voice: Voice) = dao.putVoice(voice.copy(titleKey = title.key, at = now(), profile = dao.me()))

    suspend fun choose(title: Title) = dao.putChoice(Choice(title.key, now(), dao.me()))

    /** Derselbe Film oder dieselbe Folge in einer anderen Fassung. null, wenn die Folge dort fehlt. */
    suspend fun inCopy(copy: Title, p: Playable): Playable? {
        val e = p.episode ?: return Playable(copy, null)
        val episodes = dao.episodes(copy.key).ifEmpty { loadEpisodes(copy) }
        return episodes.same(e.key, e.season, e.number)?.let { Playable(copy, it) }
    }

    private val qualities = ConcurrentHashMap<String, String>()

    /** Aufloesung und Datenrate laut Quelle, leer, wenn sie nichts dazu sagt. */
    suspend fun quality(title: Title): String = if (title.own || title.listed) "" else qualities[title.key] ?: try {
        val info = if (title.kind == MOVIE) source().details("get_vod_info", "vod_id", title.sourceId).optJSONObject("info")
        else firstInfo(source().details("get_series_info", "series_id", title.sourceId).opt("episodes"))
        videoText(info).also { qualities[title.key] = it }
    } catch (e: SourceException) {
        ""
    }

    private suspend fun family(key: String) = dao.family(key).ifEmpty { listOf(key) }

    /** Der letzte Stand dieses Films oder dieser Folge, egal in welcher Fassung. */
    suspend fun progress(p: Playable): Progress? = dao.progressNow(family(p.title.key)).firstOrNull {
        p.episode == null || it.key == p.episode.key || (it.season == p.episode.season && it.number == p.episode.number)
    }

    /**
     * Ergaenzt einen Titel. [full] holt auch die Einzelangaben der Quelle, sonst nur, wenn TMDB fehlt.
     * Netzfehler sind hier kein Fehler: Dann bleibt es bei dem, was schon da ist.
     */
    suspend fun enrich(title: Title, full: Boolean): Extra =
        if (title.kind == LIVE) Extra(title.key) else enrichTitle(title, full)

    fun time() = now()

    private val guides = android.util.LruCache<String, Pair<Long, List<Program>>>(96)
    private val guideSlots = kotlinx.coroutines.sync.Semaphore(3)

    /** Laufendes und folgendes Programm eines Senders, leer, wenn die Quelle keins hat. */
    suspend fun guide(channel: Title): List<Program> = guideSlots.withPermit {
        guides[channel.key]?.let { (until, list) -> if (now() < until) return list }
        val list = try {
            if (channel.listed) emptyList() else toPrograms(source().details("get_short_epg", "stream_id", channel.sourceId))
        } catch (e: SourceException) {
            emptyList()
        }
        val schedule = combinePrograms(list, lists.programs(channel))
        guides.put(channel.key, now() + (if (schedule.isEmpty()) 60_000L else 5 * 60_000L) to schedule)
        schedule
    }

    private val archives = android.util.LruCache<String, Pair<Long, List<Program>>>(24)

    /** Was auf einem Sender schon lief, soweit der Anbieter es noch weiss. Leer ohne Archiv. */
    suspend fun archive(channel: Title): List<Program> {
        if (channel.archive == 0) return emptyList()
        return guideSlots.withPermit {
            archives[channel.key]?.let { (until, list) -> if (now() < until) return list }
            val time = now()
            val list = try {
                toPrograms(source().details("get_simple_data_table", "stream_id", channel.sourceId), time - channel.archive * DAY)
                    .filter { it.start < time }
            } catch (e: SourceException) {
                emptyList()
            }
            archives.put(channel.key, time + (if (list.isEmpty()) 60_000L else 10 * 60_000L) to list)
            list
        }
    }

    private suspend fun enrichTitle(title: Title, full: Boolean): Extra = locks[title.key.hashCode() and 63].withLock {
        var e = dao.extra(title.key) ?: Extra(title.key)
        val before = e
        val key = prefs.tmdbKey
        val t = now()
        if ((full || key == null) && title.kind == MOVIE && !title.listed && t - e.sourceAt > MONTH) {
            quietly { e = withSource(e, source().details("get_vod_info", "vod_id", title.sourceId), t) }
        }
        val age = if (e.tmdbId != null) MONTH else WEEK
        if (key != null && t - e.tmdbAt > age) {
            quietly { e = withTmdb(e, tmdbFor(key).find(title.copy(tmdbId = title.tmdbId ?: e.tmdbId)), t) }
        }
        if (e != before) dao.putExtra(e)
        e
    }

    private val charts = Mutex()
    private val chartChecks = ConcurrentHashMap<Pair<Int, Int>, Long>()

    /**
     * Haelt die Top 10 aktuell: TMDB-Trends des Tages in ihrer Reihenfolge, beschraenkt auf Titel aus
     * der Quelle. Ohne TMDB-Schluessel gibt es keine Top 10.
     */
    suspend fun refreshCharts(force: Boolean = false): Unit = charts.withLock {
        val key = prefs.tmdbKey ?: return
        val tmdb = tmdbFor(key)
        val me = dao.me()
        for (kind in listOf(MOVIE, SERIES)) quietly {
            val age = dao.chartAge(kind) ?: chartChecks[me to kind]
            if (!force && age != null && now() - age in 0 until CHART_AGE) return@quietly
            if (!dao.hasTitles(kind)) return@quietly
            val found = LinkedHashMap<String, Title>()
            var page = 1
            while (found.size < 10 && page <= CHART_PAGES) {
                val trends = tmdb.trending(kind, page++)
                if (trends.isEmpty()) break
                for (t in trends) if (found.size < 10) match(kind, t)?.let { found.putIfAbsent(it.key, it) }
            }
            val at = now()
            // Wer waehrenddessen das Profil wechselt, bekommt nicht die Liste des anderen.
            if (dao.me() != me) return
            val chart = found.keys.mapIndexed { i, k -> Chart(kind, i + 1, k, at, me) }
            withContext(Dispatchers.IO) { dao.replaceChart(kind, me, chart) }
            if (chart.isEmpty()) chartChecks[me to kind] = at else chartChecks.remove(me to kind)
        }
    }

    /** Gleiche TMDB-Nummer, sonst gleicher Name und passendes Jahr. */
    private suspend fun match(kind: Int, t: Trend): Title? {
        val all = dao.candidates(kind, t.tmdbId, t.names)
        val fits = all.filter { it.tmdbId == t.tmdbId } +
            all.filter { it.tmdbId == null && (it.year == null || t.year == null || kotlin.math.abs(it.year - t.year) <= 1) }
        return fits.firstNotNullOfOrNull { dao.shown(it.key) }
    }

    /** Sorgt dafuer, dass [sourceServer] bekannt ist. Fragt nur die Quelle selbst, und nur, wenn noetig. */
    suspend fun findSource() {
        if (sourceServer.value == null && _account.value != null) quietly { source().login() }
    }

    /** Fragt einen Dienst von Proton, unter welcher Adresse Scart im Netz erscheint. */
    suspend fun publicIp(): PublicIp = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
        http.newCall(okhttp3.Request.Builder().url(ipService).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            readIp(r.body.string())
        }
    }

    private fun readIp(text: String): PublicIp {
        val j = try {
            JSONObject(text)
        } catch (e: org.json.JSONException) {
            throw IOException("unlesbar", e)
        }
        return PublicIp(j.text("IP") ?: throw IOException("leer"), j.text("Country"), j.text("ISP"), j.text("Lat")?.toDoubleOrNull(), j.text("Long")?.toDoubleOrNull())
    }

    /** Vergleicht, wo die Torrents hinausgehen, mit dem VPN. [show] bekommt jeden Zwischenstand. */
    suspend fun leakTest(show: (LeakTest) -> Unit) {
        val torrents = torrents ?: return
        var now = LeakTest()
        fun next(t: LeakTest) {
            now = t
            show(t)
        }
        next(now)
        next(now.copy(vpn = try { publicIp() } catch (e: IOException) { null }))
        torrents.probe(ipService, 40) { page, seen -> next(now.copy(torrent = try { readIp(page) } catch (e: IOException) { null }, asked = true, seen = seen)) }
        next(now.copy(done = true))
    }

    /** Laedt die Folgen neu. Schlaegt das fehl und es sind keine gespeichert, wird der Fehler gemeldet. */
    suspend fun loadEpisodes(title: Title): List<Episode> {
        if (title.served) try {
            val (list, seen) = server.server?.episodes(title.key) ?: throw SourceException(msg(R.string.source_missing))
            if (list.isNotEmpty()) withContext(Dispatchers.IO) { dao.replaceEpisodes(title.key, list) }
            learn(seen)
        } catch (e: SourceException) {
            if (dao.episodes(title.key).isEmpty()) throw e
        }
        if (!title.own && !title.listed) try {
            val j = source().details("get_series_info", "series_id", title.sourceId)
            val list = toEpisodes(title.key, j.opt("episodes"))
            if (list.isNotEmpty()) withContext(Dispatchers.IO) { dao.replaceEpisodes(title.key, list) }
        } catch (e: SourceException) {
            if (dao.episodes(title.key).isEmpty()) throw e
        }
        return dao.episodes(title.key)
    }

    suspend fun neighbor(c: Title, direction: Int): Title? =
        if (direction > 0) dao.afterChannel(c.categoryId, c.added, c.key)
            ?: dao.afterChannel(c.categoryId, Long.MAX_VALUE, "")
        else dao.beforeChannel(c.categoryId, c.added, c.key)
            ?: dao.beforeChannel(c.categoryId, Long.MIN_VALUE, "\uFFFF")

    suspend fun next(p: Playable): Playable? {
        val current = p.episode ?: return null
        val all = dao.episodes(p.title.key)
        return all.getOrNull(all.indexOfFirst { it.key == current.key } + 1)
            ?.takeIf { current.key in all.map(Episode::key) }
            ?.let { Playable(p.title, it) }
    }

    /** [skip] ueberspringt den Anfang einer vergangenen Sendung, auf ganze Minuten: Genauer nimmt es der Server nicht. */
    fun url(p: Playable, skip: Long = 0): String =
        if (p.program?.archive != null) source().archiveUrl(
            p.title.sourceId, p.program.archive.plusMinutes(skip / 60_000), ((p.program.stop - p.program.start - skip + 59_999) / 60_000).coerceAtLeast(1),
        )
        else if (p.title.served) server.server?.url(p.episode?.path ?: p.title.path) ?: throw SourceException(msg(R.string.source_missing))
        else if (p.title.own) p.episode?.path ?: p.title.path
        else if (p.title.listed) lists.url(p.episode?.path ?: p.title.path)
        else if (p.episode != null) source().streamUrl(SERIES, p.episode.sourceId, p.episode.ext)
        else source().streamUrl(p.title.kind, p.title.sourceId, p.title.ext)

    /** Merkt sich die Stelle. Ist eine Folge zu Ende, rueckt die naechste in "Weiterschauen" nach. */
    suspend fun saveProgress(p: Playable, position: Long, duration: Long) {
        if (duration <= 0 || p.title.kind == LIVE) return
        val finished = isFinished(position, duration)
        if (!finished && position < MIN_WATCHED) return
        val t = now()
        val me = dao.me()
        val family = family(p.title.key)
        dao.putProgress(Progress(p.key, p.title.key, position, duration, t, finished, p.episode?.season, p.episode?.number, me))
        if (family.size > 1) {
            // Der Stand gilt fuer den Film, nicht fuer die Fassung. Und was laeuft, taugt als Standard.
            dao.forgetProgress(family - p.title.key, p.episode?.season, p.episode?.number, me)
            if (dao.choice(family) != p.title.key) choose(p.title)
        }
        if (finished) next(p)?.let { n ->
            val known = progress(n)
            if (family.size > 1) dao.forgetProgress(family - p.title.key, n.episode?.season, n.episode?.number, me)
            val start = if (known == null || known.finished) 0 else known.position
            dao.putProgress(
                Progress(n.key, n.title.key, start, known?.duration ?: 0, t + 1, false, n.episode?.season, n.episode?.number, me)
            )
        }
    }

    /**
     * Markiert einen Film oder [episodes] von Hand als gesehen oder nimmt es zurueck. Danach geht es mit der naechsten offenen
     * Folge weiter. Ist gerade eine andere angefangen, bleibt "Weiterschauen" dort.
     */
    suspend fun setWatched(title: Title, episodes: List<Episode>, on: Boolean) {
        val family = family(title.key)
        val t = now()
        db.withTransaction {
            val me = dao.me()
            val all = if (title.series) dao.episodes(title.key) else emptyList()
            val parts: List<Episode?> = if (title.series) all.filter { e -> episodes.any { it.key == e.key } } else listOf(null)
            if (parts.isEmpty()) return@withTransaction
            fun Progress.fits(e: Episode?) = e == null || season == e.season && number == e.number
            val before = dao.progressNow(family)
            parts.forEach { dao.forgetProgress(family, it?.season, it?.number, me) }
            val rest = before.filter { p -> parts.none { p.fits(it) } }
            // Eine nachgerueckte Folge, die noch niemand angefangen hat, wird unten neu bestimmt.
            val (waiting, real) = rest.partition { !it.finished && it.position == 0L }
            waiting.forEach { dao.forgetProgress(family, it.season, it.number, me) }
            // Nur was zuletzt lief zaehlt, nicht eine frueher abgebrochene Folge.
            val open = before.firstOrNull { it.finished || it.position > 0 }?.takeIf { !it.finished && it in real }
            if (on) {
                val from = if (open != null) open.updated - parts.size - 1 else t
                parts.forEachIndexed { i, e ->
                    val length = before.firstOrNull { it.fits(e) }?.duration?.takeIf { it > 0 } ?: 1
                    dao.putProgress(Progress(e?.key ?: title.key, title.key, length, length, from + i, true, e?.season, e?.number, me))
                }
            }
            if (open != null || !title.series) return@withTransaction
            val last = if (on) all.indexOf(parts.last()) else real.firstOrNull()?.takeIf { it.finished }?.let { p -> all.indexOfFirst { p.fits(it) } } ?: return@withTransaction
            val done = real.filter { it.finished }
            val next = all.drop(last + 1).firstOrNull { e -> done.none { it.fits(e) } && !(on && e in parts) } ?: return@withTransaction
            val known = real.firstOrNull { it.fits(next) }
            dao.forgetProgress(family, next.season, next.number, me)
            val at = if (on) t + parts.size else real.first().updated + 1
            dao.putProgress(Progress(next.key, title.key, known?.position ?: 0, known?.duration ?: 0, at, false, next.season, next.number, me))
        }
        if (title.served) (if (title.series) episodes.map { it.key } else listOf(title.key)).forEach { tellSeen(it, on) }
    }

    /** Nimmt einen Titel aus "Weiterschauen". Gesehene Folgen bleiben gesehen. */
    suspend fun leave(title: Title) {
        val family = family(title.key)
        // Sonst stuende er nach dem naechsten Abgleich wieder da.
        if (title.served) dao.progressNow(family).filter { !it.finished && it.position > 0 }.forEach { tellSeen(it.key, false) }
        dao.forgetOpen(family, dao.me())
    }

    /** Nur das Profil, mit dem der Medienserver verbunden wurde, gleicht sich mit ihm ab. Sonst mischten sich die Staende. */
    private suspend fun synced() = server.server?.takeIf { dao.me() == prefs.serverProfile }

    private suspend fun tellSeen(key: String, on: Boolean) {
        try {
            synced()?.mark(key, on)
        } catch (e: SourceException) {
            // Der Server ist gerade nicht da. Hier gilt es trotzdem.
        }
    }

    /** Sagt dem Medienserver, was laeuft. Dann geht es dort und auf anderen Geraeten an derselben Stelle weiter. */
    suspend fun report(p: Playable, position: Long, duration: Long, state: Watching, session: String) {
        if (!p.title.served || duration <= 0 && state != Watching.Start) return
        try {
            synced()?.report(p.key, position, duration, state, session)
        } catch (e: SourceException) {
            // Beim naechsten Mal wieder.
        }
    }

    /** Uebernimmt, was auf anderen Geraeten geschaut wurde. Was hier spaeter lief, bleibt. */
    internal suspend fun learn(all: List<Seen>) {
        if (all.isEmpty() || synced() == null) return
        val me = dao.me()
        val shows = LinkedHashSet<String>()
        db.withTransaction {
            all.sortedBy { it.at ?: 0 }.forEachIndexed { i, s ->
                val known = dao.progress(s.key)
                if (known != null && (s.at == null || s.at <= known.updated + SLACK)) return@forEachIndexed
                // Ohne Zeitangabe hinter alles, was hier schon lief.
                dao.putProgress(Progress(s.key, s.titleKey, s.position, s.duration, s.at ?: (i + 1L), s.finished, s.season, s.number, me))
                if (s.season != null) shows += s.titleKey
            }
        }
        // Ist zuletzt eine Folge zu Ende gegangen, rueckt die naechste nach.
        for (key in shows.toList().takeLast(NEXT_SHOWS)) {
            val last = dao.progressNow(listOf(key)).firstOrNull()?.takeIf { it.finished } ?: continue
            val title = dao.title(key) ?: continue
            val list = dao.episodes(key).ifEmpty {
                try {
                    server.server?.episodes(key)?.first.orEmpty().also { l -> withContext(Dispatchers.IO) { dao.replaceEpisodes(key, l) } }
                } catch (e: SourceException) {
                    emptyList()
                }
            }
            val done = dao.progressNow(listOf(key)).filter { it.finished }.mapTo(HashSet()) { it.key }
            val next = list.drop(list.indexOfFirst { it.key == last.key } + 1).firstOrNull { it.key !in done } ?: continue
            if (list.none { it.key == last.key } || dao.progress(next.key).let { it != null && it.position > 0 }) continue
            dao.putProgress(Progress(next.key, title.key, 0, 0, last.updated + 1, false, next.season, next.number, me))
        }
    }

    suspend fun toggleFavorite(key: String) {
        if (dao.removeFavorite(family(key)) == 0) dao.addFavorite(Favorite(key, now(), dao.me()))
    }

    suspend fun search(text: String): List<Title> {
        val q = Names.fold(text).ifEmpty { return emptyList() }
        val first = dao.startingWith(q, q + "\uFFFF", 60)
        val left = 60 - first.size
        if (left == 0) return first
        return first + if (profiles.active().kids) dao.searchAllowed(q, left) else dao.search(q, left)
    }

    /**
     * Sucht nach Gesprochenem. [heard] sind die Deutungen, die wahrscheinlichste zuerst. Zurueck kommt die erste, zu der
     * es Treffer gibt, sonst die erste ohne Treffer.
     */
    suspend fun searchHeard(heard: List<String>): Pair<String, List<Title>> {
        val tries = heard.flatMap(Names::spoken).distinct()
        for (t in tries) search(t).let { if (it.isNotEmpty()) return t to it }
        return tries.firstOrNull().orEmpty() to emptyList()
    }

    /** Nimmt Eingetipptes vom Handy an, bis es jemand schliesst. Wirft [take] eine [SourceException], steht ihr Text am Handy. */
    fun receive(page: ByteArray, most: Int = Pairing.MAX, take: suspend (String) -> Unit) = Pairing(page, scope, home(), most) {
        try {
            take(it)
        } catch (e: SourceException) {
            throw VpnException(e.text, e)
        } catch (e: TorrentException) {
            throw VpnException(e.text, e)
        }
        tr(R.string.phone_done)
    }

    /** Eine Seite am Handy, die mit dem Fernseher mitlaeuft. */
    fun talk(html: ByteArray, most: Int, talk: PhoneTalk) = PhoneLine(html, scope, home(), most, talk).also { lastLineForTest = it }
    internal var lastLineForTest: PhoneLine? = null
        private set

    /** Findet zu einer Datei den Film oder die Folge dazu. */
    suspend fun at(path: String): Playable? = dao.titleAt(path)?.let { Playable(it, null) } ?: dao.episodeAt(path)?.let { e -> dao.title(e.titleKey)?.let { Playable(it, e) } }

    /** Nimmt Gesuchtes vom Handy an, bis es jemand schliesst. */
    fun listen(page: ByteArray, heard: (String) -> Unit) = Pairing(page, scope, home()) {
        heard(it)
        tr(R.string.phone_done)
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            // Beim naechsten Anzeigen erneut versuchen.
        }
    }

    companion object {
        private const val BATCH = 500
        /** Hochzaehlen, wenn ein Abruf Neues speichert: 1 Sender, 2 Rohnamen, 3 Kennungen fuers Programm, 4 Archiv. */
        private const val FORMAT = 4
        private const val DAY = 24 * 60 * 60 * 1000L
        private const val WEEK = 7 * DAY
        private const val MONTH = 30 * DAY
        private const val MAX_AGE = DAY / 2
        private const val CHART_AGE = 2 * 60 * 60 * 1000L
        private const val CHART_PAGES = 10
        private const val MIN_WATCHED = 30_000L
        /** So weit duerfen die Uhren von Server und Fernseher auseinanderliegen. */
        private const val SLACK = 10_000L
        /** Fuer so viele Serien fragt ein Abgleich hoechstens nach der naechsten Folge. */
        private const val NEXT_SHOWS = 12
        private val CATEGORY_KEYS = setOf("category_id", "category_name")
        private val TITLE_KEYS = setOf(
            "stream_id", "series_id", "name", "stream_icon", "cover", "plot", "genre", "rating", "added", "last_modified",
            "category_id", "container_extension", "num", "backdrop_path", "releaseDate", "release_date", "year", "tmdb", "tmdb_id", "epg_channel_id",
            "tv_archive", "tv_archive_duration",
        )

        /** Hoechstens die letzten drei Minuten gelten als Abspann. */
        fun isFinished(position: Long, duration: Long): Boolean =
            duration > 0 && duration - position <= minOf(duration / 20, 180_000L)

        /** Programmdaten der Quelle haben Vorrang. XMLTV fuellt die freien Zeitraeume. */
        internal fun combinePrograms(source: List<Program>, xml: List<Program>): List<Program> {
            if (source.isEmpty()) return xml
            if (xml.isEmpty()) return source
            return (source + xml.filter { p -> source.none { it.start < p.stop && p.start < it.stop } }).sortedBy { it.start }
        }

        /** Mit [since] tragen vergangene Sendungen ab dieser Zeit ihren Beginn fuers Nachholen. */
        internal fun toPrograms(j: JSONObject, since: Long = Long.MAX_VALUE): List<Program> = j.optJSONArray("epg_listings").objects().mapNotNull { p ->
            val title = p.text("title")?.let { raw ->
                // Die Texte kommen in Base64, bei manchen Servern aber auch einfach so.
                runCatching { String(android.util.Base64.decode(raw, android.util.Base64.DEFAULT)) }.getOrNull()
                    ?.takeIf { s -> s.none { it == '\uFFFD' || it < ' ' } } ?: raw
            }?.trim()
            val start = p.text("start_timestamp")?.toLongOrNull()
            val stop = p.text("stop_timestamp")?.toLongOrNull()
            if (title.isNullOrEmpty() || start == null || stop == null || stop <= start) null
            else Program(title, start * 1000, stop * 1000, if (start * 1000 >= since && p.text("has_archive") != "0") serverTime(p.text("start")) else null)
        }.sortedBy { it.start }

        /** "2026-12-29 20:15:00", ohne Zeitzone. Fehlt es, bleibt nur, die Sendung nicht anzubieten. */
        private fun serverTime(s: String?): LocalDateTime? = s?.let { runCatching { LocalDateTime.parse(it.trim().replace(' ', 'T')) }.getOrNull() }

        internal fun toTitle(kind: Int, m: Map<String, String>, gen: Long): Title? {
            if (kind == LIVE) {
                val id = m["stream_id"]?.toLongOrNull() ?: return null
                val name = Names.channel(m["name"] ?: return null) ?: return null
                return Title(
                    "l$id", LIVE, id, name, Names.fold(name), null, imageUrl(m["stream_icon"]), null, null, null, null,
                    // Sortiert wird absteigend, Sender sollen aber mit Nummer 1 beginnen.
                    added = -(m["num"]?.toLongOrNull() ?: id), categoryId = m["category_id"] ?: "", ext = "ts", tmdbId = null, gen = gen, raw = m["name"].orEmpty(),
                    epg = m["epg_channel_id"].orEmpty().trim().lowercase(),
                    archive = if (m["tv_archive"] == "1") (m["tv_archive_duration"]?.toIntOrNull() ?: 1).coerceIn(1, 30) else 0,
                )
            }
            val id = (if (kind == MOVIE) m["stream_id"] else m["series_id"])?.toLongOrNull() ?: return null
            val clean = Names.clean(m["name"] ?: return null)
            return Title(
                key = (if (kind == MOVIE) "m" else "s") + id,
                kind = kind,
                sourceId = id,
                name = clean.name,
                fold = Names.fold(clean.name),
                year = clean.year ?: Names.yearOf(m["year"]) ?: Names.yearOf(m["releaseDate"] ?: m["release_date"]),
                poster = imageUrl(m["stream_icon"] ?: m["cover"]),
                backdrop = imageUrl(m["backdrop_path"]),
                plot = m["plot"],
                genre = genres(m["genre"]),
                rating = rating(m["rating"]),
                added = (m["added"] ?: m["last_modified"])?.toLongOrNull() ?: 0,
                categoryId = m["category_id"] ?: "",
                ext = m["container_extension"].orEmpty(),
                tmdbId = (m["tmdb"] ?: m["tmdb_id"])?.toIntOrNull()?.takeIf { it > 0 },
                gen = gen,
                raw = m["name"].orEmpty(),
            )
        }

        private fun rating(s: String?): Double? = s?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 }

        private fun genres(s: String?): String? =
            s?.split(',', '/', '|')?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(3)?.joinToString(", ")?.ifEmpty { null }

        internal fun withSource(e: Extra, j: JSONObject, at: Long): Extra {
            val i = j.optJSONObject("info") ?: return e.copy(sourceAt = at)
            val images = i.optJSONArray("backdrop_path")
            return e.copy(
                plot = e.plot ?: i.text("plot") ?: i.text("description"),
                genre = e.genre ?: genres(i.text("genre")),
                cast = e.cast.ifEmpty {
                    (i.text("cast") ?: i.text("actors")).orEmpty().split(',').map { it.trim() }
                        .filter { it.isNotEmpty() }.take(16).map { Person(it, null, null) }
                },
                backdrop = e.backdrop ?: imageUrl(images?.optString(0) ?: i.text("backdrop_path")),
                poster = e.poster ?: imageUrl(i.text("movie_image") ?: i.text("cover_big")),
                minutes = e.minutes ?: i.text("duration_secs")?.toDoubleOrNull()?.div(60)?.toInt()?.takeIf { it > 0 },
                year = e.year ?: Names.yearOf(i.text("releasedate") ?: i.text("release_date")),
                rating = e.rating ?: rating(i.text("rating")),
                tmdbId = e.tmdbId ?: i.text("tmdb_id")?.toIntOrNull()?.takeIf { it > 0 },
                sourceAt = at,
            )
        }

        internal fun withTmdb(e: Extra, t: Extra?, at: Long): Extra =
            if (t == null) e.copy(tmdbAt = at)
            else t.copy(
                plot = t.plot ?: e.plot,
                genre = t.genre ?: e.genre,
                cast = t.cast.ifEmpty { e.cast },
                backdrop = t.backdrop ?: e.backdrop,
                poster = t.poster ?: e.poster,
                minutes = t.minutes ?: e.minutes,
                year = t.year ?: e.year,
                rating = t.rating ?: e.rating,
                sourceAt = e.sourceAt,
                tmdbAt = at,
            )

        private fun firstInfo(v: Any?): JSONObject? = when (v) {
            is JSONObject -> if (v.has("id")) v.optJSONObject("info") else v.keys().asSequence().firstNotNullOfOrNull { firstInfo(v.opt(it)) }
            is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { firstInfo(v.opt(it)) }
            else -> null
        }

        /** Etwa "1080p, 8,2 Mbit/s". Breitbildfilme haben weniger Zeilen, deshalb entscheidet die Breite. */
        internal fun videoText(info: JSONObject?): String {
            val video = info?.optJSONObject("video")
            val width = video?.optInt("width") ?: 0
            val size = when {
                width >= 3200 -> "4K"
                width >= 1800 -> "1080p"
                width >= 1200 -> "720p"
                width > 0 -> "${video!!.optInt("height")}p"
                else -> null
            }
            val rate = info?.text("bitrate")?.toDoubleOrNull()?.takeIf { it >= 100 }?.let { "%.1f Mbit/s".format(Language.locale, it / 1000) }
            return listOfNotNull(size, rate).joinToString(", ")
        }

        /** "episodes" kommt je nach Server als {"1":[...]}, als [[...]] oder als flache Liste. */
        internal fun toEpisodes(titleKey: String, raw: Any?): List<Episode> {
            val out = LinkedHashMap<String, Episode>()
            fun add(j: JSONObject, seasonHint: Int?) {
                val id = j.text("id")?.toLongOrNull() ?: return
                val season = j.text("season")?.toIntOrNull() ?: seasonHint ?: 1
                val number = j.text("episode_num")?.toIntOrNull() ?: (out.values.count { it.season == season } + 1)
                val info = j.optJSONObject("info")
                val seconds = info?.text("duration_secs")?.toDoubleOrNull()
                out["e$id"] = Episode(
                    "e$id", titleKey, id, season, number, episodeName(j.text("title")),
                    info?.text("plot"), imageUrl(info?.text("movie_image")), seconds?.div(60)?.toInt()?.takeIf { it > 0 },
                    j.text("container_extension").orEmpty(),
                )
            }
            fun walk(v: Any?, hint: Int?) {
                when (v) {
                    is JSONObject -> if (v.has("id")) add(v, hint) else v.keys().forEach { walk(v.opt(it), it.toIntOrNull()) }
                    is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), hint)
                }
            }
            walk(raw, null)
            return out.values.toList()
        }

        /** Aus "Serie - S01E03 - Der Fund" wird "Der Fund", ohne eigenen Namen bleibt es leer, siehe [Episode.label]. */
        internal fun episodeName(raw: String?): String {
            val s = raw.orEmpty()
            val m = Regex("S\\d{1,3}\\s*E\\d{1,4}", RegexOption.IGNORE_CASE).findAll(s).lastOrNull()
            val rest = if (m != null) s.substring(m.range.last + 1).trim(' ', '-', ':', '.', '|') else Names.clean(s).name
            return rest
        }
    }
}

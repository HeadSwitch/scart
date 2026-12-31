package de.scart.tv.data

import de.scart.tv.R
import de.scart.tv.msg
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * Ein Speicher mit eigenem Bereich im Menue. Alle laufen unabhaengig voneinander, mit eigenem Zugang und eigenen Titeln.
 * [mark] steht vor den Schluesseln der Titel, damit dieselbe Datei in zweien nicht zusammenfaellt.
 */
enum class Storage(
    val movie: Int, val series: Int, internal val mark: String,
    internal val loading: Int, internal val failed: Int, internal val wrong: Int, internal val refused: Int,
) {
    /** TorBox oder ein anderer Speicher mit WebDAV. */
    Own(OWN_MOVIE, OWN_SERIES, "", R.string.loading_own, R.string.own_failed, R.string.login_wrong, R.string.dav_refused),
    /** Real-Debrid, AllDebrid oder Premiumize, immer eins davon. */
    Debrid(DEBRID_MOVIE, DEBRID_SERIES, "r", R.string.loading_debrid, R.string.debrid_failed, R.string.debrid_wrong, R.string.debrid_refused),
    /** Jellyfin, Emby oder Plex. Dort setzt [ServerAccount.mark] die Schluessel. */
    Server(SERVER_MOVIE, SERVER_SERIES, "", R.string.loading_debrid, R.string.debrid_failed, R.string.login_wrong, R.string.server_expired),
    /** Aus Torrents, siehe [de.scart.tv.torrent.Torrents]. Eingeschaltet werden sie auf einer eigenen Seite. */
    Torrent(TORRENT_MOVIE, TORRENT_SERIES, "t", R.string.loading_debrid, R.string.debrid_failed, R.string.login_wrong, R.string.dav_refused),
    /** Was Scart in Google Drive gespeichert hat, siehe [Drive]. */
    Drive(DRIVE_MOVIE, DRIVE_SERIES, "g", R.string.loading_debrid, R.string.debrid_failed, R.string.drive_expired, R.string.drive_expired);

    companion object {
        /** Die Speicher, mit denen man sich verbindet. */
        val services = listOf(Own, Debrid, Server)
    }
}

/** Die Titel eines [Storage]: aus, bis der Nutzer den Bereich einschaltet, und getrennt von der Quelle. */
class OwnMedia(
    val storage: Storage,
    private val library: Library,
    private val db: ScartDb,
    private val http: OkHttpClient,
    private val auth: DavAuth,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    data class State(val on: Boolean, val account: OwnAccount?) {
        /** Nur dann gibt es den Bereich im Menue. */
        val visible get() = on && account != null
    }

    private val dao = db.dao()
    private val saved = prefs.storage(storage)
    private val _state = MutableStateFlow(State(saved.on, saved.account))
    val state: StateFlow<State> = _state
    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val sync: StateFlow<SyncState> = _sync
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    private var job: Job? = null

    init {
        apply(_state.value)
    }

    /** Ausgeschaltet gehen auch keine Zugangsdaten mehr hinaus. */
    private fun apply(s: State) {
        auth[storage] = s.account.takeIf { s.on }
        _state.value = s
    }

    /** Prueft den Zugang und speichert ihn nur bei Erfolg. */
    /** Der verbundene Medienserver, null bei den anderen Speichern und solange der Bereich aus ist. */
    val server get() = _state.value.takeIf { it.visible }?.let { (it.account as? ServerAccount)?.let { a -> MediaServer(http, a) } }

    /** Zugriff auf Google Drive, null, solange nichts verbunden ist. */
    val drive get() = _state.value.takeIf { it.visible }?.let { (it.account as? DriveAccount)?.let { a -> Drive(http, a) } }

    /** Anmeldung bei Google. Nur Tests melden sich woanders an. */
    fun google(client: String, secret: String) = DriveLogin(http, client, secret, googleSite)
    internal var googleSite = GoogleSite()

    suspend fun signIn(kind: ServerKind, address: HttpUrl, user: String, pass: String) =
        connect(MediaServer.signIn(http, kind, address, user, pass, prefs.serverDevice()))

    fun plex() = PlexLogin(http, prefs.serverDevice(), plexSite)

    /** Nur Tests melden sich woanders an. */
    internal var plexSite = PlexLogin.SITE

    suspend fun connect(account: OwnAccount) {
        val old = _state.value
        stop()
        auth[storage] = account
        try {
            when (account) {
                is DavAccount -> Dav(http, account, storage).check()
                is ServerAccount -> MediaServer(http, account).check()
                is DriveAccount -> Drive(http, account).free()
                TorrentAccount -> Unit
            }
        } catch (e: Exception) {
            apply(old)
            throw e
        }
        withContext(Dispatchers.IO) { clear() }
        saved.account = account
        saved.on = true
        if (account is ServerAccount) prefs.serverProfile = dao.me()
        apply(State(true, account))
        refresh()
    }

    /** Aus nimmt den Bereich samt Titeln weg. Zugang, Verlauf und Favoriten bleiben fuer spaeter. */
    suspend fun setOn(on: Boolean) {
        saved.on = on
        if (!on) {
            stop()
            withContext(Dispatchers.IO) { clear() }
        }
        apply(_state.value.copy(on = on))
        if (_state.value.visible) refresh()
    }

    suspend fun forget() {
        setOn(false)
        saved.account = null
        apply(State(false, null))
    }

    fun refreshIfOld() {
        if (now() - saved.sync > MAX_AGE) refresh()
    }

    fun refresh() {
        val account = _state.value.account
        if (!_state.value.visible || account == null || job?.isActive == true) return
        job = scope.launch {
            try {
                when (account) {
                    is DavAccount -> load(account)
                    is ServerAccount -> load(account)
                    is DriveAccount -> store(Drive(http, account).videos())
                    TorrentAccount -> store(library.torrents?.entries().orEmpty())
                }
                saved.sync = now()
                _sync.value = SyncState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                _sync.value = SyncState.Failed(e.text)
            } catch (e: Exception) {
                _sync.value = SyncState.Failed(msg(storage.failed, account.name))
            }
        }
    }

    /** Liest neu, auch wenn gerade schon gelesen wird. */
    suspend fun reload() {
        stop()
        refresh()
    }

    private suspend fun stop() {
        job?.cancelAndJoin()
        _sync.value = SyncState.Idle
    }

    private fun clear() {
        db.runInTransaction {
            for (kind in listOf(storage.movie, storage.series)) {
                dao.dropEpisodesOf(kind)
                dao.dropTwins(kind)
                dao.dropOldTitles(kind, -1)
            }
        }
        saved.sync = 0
        _version.update { it + 1 }
    }

    private suspend fun load(account: DavAccount) {
        val what = msg(storage.loading, account.name)
        _sync.value = SyncState.Running(what)
        store(Dav(http, account, storage).videos { if (it > 0) _sync.value = SyncState.Running(msg(R.string.loading_count, what, it)) })
    }

    private suspend fun store(files: List<DavEntry>) {
        val (titles, episodes) = withContext(Dispatchers.Default) { sort(if (storage == Storage.Debrid) once(files) else files, now(), storage) }
        // Poster aus frueheren Durchlaeufen gleich mitnehmen, sonst sind sie bei jedem Auffrischen kurz weg.
        val dressed = titles.chunked(400).flatMap { batch ->
            val pictures = dao.pictures(batch.map { it.key }).associateBy { it.titleKey }
            batch.map { t -> pictures[t.key]?.let { t.copy(poster = it.poster, backdrop = it.backdrop) } ?: t }
        }
        withContext(Dispatchers.IO) {
            val gen = dressed.firstOrNull()?.gen ?: -1
            db.runInTransaction {
                dao.dropEpisodesOf(storage.series)
                dressed.chunked(500).forEach(dao::putTitles)
                episodes.chunked(500).forEach(dao::putEpisodes)
                dao.dropOldTitles(storage.movie, gen)
                dao.dropOldTitles(storage.series, gen)
            }
        }
        library.regroup(storage.movie)
        _version.update { it + 1 }
    }

    private suspend fun load(account: ServerAccount) {
        val what = msg(storage.loading, account.name)
        _sync.value = SyncState.Running(what)
        val gen = now()
        val count = { n: Int -> if (n > 0) _sync.value = SyncState.Running(msg(R.string.loading_count, what, n)) }
        var server = MediaServer(http, account)
        val (titles, films) = try {
            server.titles(storage, gen, count)
        } catch (e: SourceException) {
            server = MediaServer(http, moved(account) ?: throw e)
            server.titles(storage, gen, count)
        }
        withContext(Dispatchers.IO) {
            db.runInTransaction {
                titles.chunked(500).forEach(dao::putTitles)
                dao.dropOldTitles(storage.movie, gen)
                dao.dropOldTitles(storage.series, gen)
            }
        }
        library.regroup(storage.movie)
        // Ohne den Stand vom Server ist die Sammlung trotzdem brauchbar.
        val episodes = try {
            server.recent()
        } catch (e: SourceException) {
            emptyList()
        }
        library.learn(films + episodes)
        _version.update { it + 1 }
    }

    /** Plex-Server wechseln oft die Adresse, zum Beispiel, wenn der Router eine neue vergibt. null, wenn es daran nicht liegt. */
    private suspend fun moved(account: ServerAccount): ServerAccount? {
        if (account.kind != ServerKind.Plex || account.login.isEmpty()) return null
        return try {
            val login = plex()
            val found = login.servers(account.login).find { it.id == account.server } ?: return null
            login.reach(found, account.login).also {
                saved.account = it
                apply(_state.value.copy(account = it))
            }
        } catch (e: SourceException) {
            null
        }
    }

    companion object {
        private const val MAX_AGE = 30 * 60 * 1000L

        private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

        /**
         * Dieselbe Datei kann bei Debrid-Diensten in mehreren Ordnern stehen. Es bleibt die mit den meisten Ordnern darueber:
         * Deren Namen helfen beim Erkennen.
         */
        internal fun once(files: List<DavEntry>): List<DavEntry> =
            files.sortedWith(compareByDescending<DavEntry> { f -> f.path.count { it == '/' } }.thenBy { it.path })
                .distinctBy { if (it.size > 0) it.path.substringAfterLast('/') to it.size else it.path }

        /** Teilt Dateien in Filme und Serien. Der Schluessel haengt nur am Pfad, damit der Verlauf ein Auffrischen uebersteht. */
        internal fun sort(files: List<DavEntry>, gen: Long, storage: Storage = Storage.Own): Pair<List<Title>, List<Episode>> {
            val parsed = files.map { it to OwnNames.parse(it.path) }
            val movies = parsed.filter { it.second.season == null }.map { (f, n) -> title(storage.movie, storage.mark + "w" + hash(f.path), n, f, gen).copy(path = f.url.toString()) }
            val episodes = ArrayList<Episode>()
            val shows = parsed.filter { it.second.season != null }.groupBy { (_, n) -> Names.fold(n.name).ifEmpty { n.name.lowercase() } }.map { (fold, list) ->
                val key = storage.mark + "v" + hash(fold)
                // Gleiche Folge mehrfach: die groesste Datei ist meist die beste.
                list.groupBy { (_, n) -> n.season to n.number }.values.forEach { same ->
                    val (f, n) = same.maxBy { it.first.size }
                    episodes += Episode(
                        storage.mark + "f" + hash(f.path), key, 0, n.season!!, n.number!!, n.episode.orEmpty(), null, null, null, "", f.url.toString(),
                    )
                }
                val (newest, _) = list.maxBy { it.first.modified }
                // Ordner heissen oft "Dark", Dateien "dark": der schoener geschriebene Name gewinnt.
                val best = list.map { it.second }.maxBy { n -> n.name.count(Char::isUpperCase) }
                title(storage.series, key, best.copy(year = list.firstNotNullOfOrNull { it.second.year }), newest, gen)
            }
            return movies + shows to episodes
        }

        private fun title(kind: Int, key: String, n: OwnFile, f: DavEntry, gen: Long) = Title(
            key, kind, 0, n.name, Names.fold(n.name), n.year, null, null, null, null, null, added = f.modified / 1000, categoryId = "", ext = "",
            tmdbId = null, gen = gen, raw = if (n.tags.isEmpty()) n.name else "${n.name} [${n.tags}]",
        )
    }
}

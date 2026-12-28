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
import okhttp3.OkHttpClient

/** Der Bereich "Eigene Medien": aus, bis der Nutzer ihn einschaltet, und getrennt von der Quelle. */
class OwnMedia(
    private val library: Library,
    private val db: ScartDb,
    private val http: OkHttpClient,
    private val auth: DavAuth,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    data class State(val on: Boolean, val account: DavAccount?) {
        /** Nur dann gibt es den Bereich im Menue. */
        val visible get() = on && account != null
    }

    private val dao = db.dao()
    private val _state = MutableStateFlow(State(prefs.ownOn, prefs.dav))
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
        auth.account = s.account.takeIf { s.on }
        _state.value = s
    }

    /** Prueft den Zugang und speichert ihn nur bei Erfolg. */
    suspend fun connect(account: DavAccount) {
        val old = _state.value
        stop()
        auth.account = account
        try {
            Dav(http, account.base).check()
        } catch (e: Exception) {
            apply(old)
            throw e
        }
        withContext(Dispatchers.IO) { clear() }
        prefs.dav = account
        prefs.ownOn = true
        apply(State(true, account))
        refresh()
    }

    /** Aus nimmt den Bereich samt Titeln weg. Zugang, Verlauf und Favoriten bleiben fuer spaeter. */
    suspend fun setOn(on: Boolean) {
        prefs.ownOn = on
        if (!on) {
            stop()
            withContext(Dispatchers.IO) { clear() }
        }
        apply(_state.value.copy(on = on))
        if (_state.value.visible) refresh()
    }

    suspend fun forget() {
        setOn(false)
        prefs.dav = null
        apply(State(false, null))
    }

    fun refreshIfOld() {
        if (now() - prefs.ownSync > MAX_AGE) refresh()
    }

    fun refresh() {
        val account = _state.value.account
        if (!_state.value.visible || account == null || job?.isActive == true) return
        job = scope.launch {
            try {
                load(account)
                prefs.ownSync = now()
                _sync.value = SyncState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                _sync.value = SyncState.Failed(e.text)
            } catch (e: Exception) {
                _sync.value = SyncState.Failed(msg(R.string.own_failed))
            }
        }
    }

    private suspend fun stop() {
        job?.cancelAndJoin()
        _sync.value = SyncState.Idle
    }

    private fun clear() {
        db.runInTransaction {
            for (kind in listOf(OWN_MOVIE, OWN_SERIES)) {
                dao.dropEpisodesOf(kind)
                dao.dropTwins(kind)
                dao.dropOldTitles(kind, -1)
            }
        }
        prefs.ownSync = 0
        _version.update { it + 1 }
    }

    private suspend fun load(account: DavAccount) {
        _sync.value = SyncState.Running(msg(R.string.loading_own))
        val files = Dav(http, account.base).videos { if (it > 0) _sync.value = SyncState.Running(msg(R.string.loading_count, msg(R.string.loading_own), it)) }
        val (titles, episodes) = withContext(Dispatchers.Default) { sort(files, now()) }
        // Poster aus frueheren Durchlaeufen gleich mitnehmen, sonst sind sie bei jedem Auffrischen kurz weg.
        val dressed = titles.chunked(400).flatMap { batch ->
            val pictures = dao.pictures(batch.map { it.key }).associateBy { it.titleKey }
            batch.map { t -> pictures[t.key]?.let { t.copy(poster = it.poster, backdrop = it.backdrop) } ?: t }
        }
        withContext(Dispatchers.IO) {
            val gen = dressed.firstOrNull()?.gen ?: -1
            db.runInTransaction {
                dao.dropEpisodesOf(OWN_SERIES)
                dressed.chunked(500).forEach(dao::putTitles)
                episodes.chunked(500).forEach(dao::putEpisodes)
                dao.dropOldTitles(OWN_MOVIE, gen)
                dao.dropOldTitles(OWN_SERIES, gen)
            }
        }
        library.regroup(OWN_MOVIE)
        _version.update { it + 1 }
    }

    companion object {
        private const val MAX_AGE = 30 * 60 * 1000L

        private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

        /** Teilt Dateien in Filme und Serien. Der Schluessel haengt nur am Pfad, damit der Verlauf ein Auffrischen uebersteht. */
        internal fun sort(files: List<DavEntry>, gen: Long): Pair<List<Title>, List<Episode>> {
            val parsed = files.map { it to OwnNames.parse(it.path) }
            val movies = parsed.filter { it.second.season == null }.map { (f, n) -> title(OWN_MOVIE, "w" + hash(f.path), n, f, gen).copy(path = f.url.toString()) }
            val episodes = ArrayList<Episode>()
            val shows = parsed.filter { it.second.season != null }.groupBy { (_, n) -> Names.fold(n.name).ifEmpty { n.name.lowercase() } }.map { (fold, list) ->
                val key = "v" + hash(fold)
                // Gleiche Folge mehrfach: die groesste Datei ist meist die beste.
                list.groupBy { (_, n) -> n.season to n.number }.values.forEach { same ->
                    val (f, n) = same.maxBy { it.first.size }
                    episodes += Episode(
                        "f" + hash(f.path), key, 0, n.season!!, n.number!!, n.episode.orEmpty(), null, null, null, "", f.url.toString(),
                    )
                }
                val (newest, _) = list.maxBy { it.first.modified }
                // Ordner heissen oft "Dark", Dateien "dark": der schoener geschriebene Name gewinnt.
                val best = list.map { it.second }.maxBy { n -> n.name.count(Char::isUpperCase) }
                title(OWN_SERIES, key, best.copy(year = list.firstNotNullOfOrNull { it.second.year }), newest, gen)
            }
            return movies + shows to episodes
        }

        private fun title(kind: Int, key: String, n: OwnFile, f: DavEntry, gen: Long) = Title(
            key, kind, 0, n.name, Names.fold(n.name), n.year, null, null, null, null, null, added = f.modified / 1000, categoryId = "", ext = "",
            tmdbId = null, gen = gen, raw = if (n.tags.isEmpty()) n.name else "${n.name} [${n.tags}]",
        )
    }
}

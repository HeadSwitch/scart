package de.scart.tv.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import de.scart.tv.R
import de.scart.tv.tr
import kotlinx.coroutines.flow.Flow

const val MOVIE = 0
const val SERIES = 1
const val LIVE = 2
/** Aus dem eigenen WebDAV-Speicher, getrennt von der Quelle. */
const val OWN_MOVIE = 3
const val OWN_SERIES = 4
/** Aus dem Konto bei einem Debrid-Dienst, mit eigenem Bereich neben den eigenen Medien. */
const val DEBRID_MOVIE = 5
const val DEBRID_SERIES = 6
/** Von einem Medienserver: Jellyfin, Emby oder Plex. */
const val SERVER_MOVIE = 7
const val SERVER_SERIES = 8
/** Aus Torrents, die jemand selbst hinzugefuegt hat. */
const val TORRENT_MOVIE = 9
const val TORRENT_SERIES = 10
/** In Google Drive gespeicherte Torrents. */
const val DRIVE_MOVIE = 11
const val DRIVE_SERIES = 12

/**
 * Film, Serie oder Sender. [key] ist bei der Quelle "m", "s" oder "l" plus deren Nummer, bei eigenen Medien
 * "w" oder "v" plus Pruefsumme, bei Debrid-Diensten mit einem "r" davor, bei
 * Medienservern "j" plus Pruefsumme des Servers, Art und dessen Nummer, bei der eigenen M3U-Liste "p" plus Art und Pruefsumme.
 */
@Entity(indices = [Index("kind", "categoryId", "added"), Index("kind", "added"), Index("fold"), Index("tmdbId")])
data class Title(
    @PrimaryKey val key: String,
    val kind: Int,
    val sourceId: Long,
    val name: String,
    val fold: String,
    val year: Int?,
    val poster: String?,
    val backdrop: String?,
    val plot: String?,
    val genre: String?,
    val rating: Double?,
    val added: Long,
    val categoryId: String,
    val ext: String,
    val tmdbId: Int?,
    /** Nummer des Abrufs. Was der letzte Abruf nicht mehr enthielt, wird danach geloescht. */
    val gen: Long,
    /** Name, wie ihn die Quelle schreibt. Darin stehen Sprache und Qualitaet. */
    val raw: String = "",
    /** Adresse der Datei, nur bei eigenen Filmen und Eintraegen einer M3U-Liste, bei M3U verschluesselt. */
    val path: String = "",
    /** Kennung in Programmdaten, nur bei Sendern. */
    val epg: String = "",
    /** Wie viele Tage lang der Anbieter Sendungen aufhebt, nur bei Sendern. */
    val archive: Int = 0,
) {
    val series get() = kind == SERIES || Storage.entries.any { kind == it.series }
    /** Aus einem eigenen Speicher, siehe [Storage]. */
    val own get() = Storage.entries.any { kind == it.movie || kind == it.series }
    /** Von einem Medienserver. */
    val served get() = kind == SERVER_MOVIE || kind == SERVER_SERIES
    /** Aus einer eigenen M3U-Liste. */
    val listed get() = key.startsWith("p")
}

@Entity(primaryKeys = ["kind", "id"])
data class Category(val kind: Int, val id: String, val name: String, val position: Int, val gen: Long, val raw: String = "")

/** Was der Nutzer mit einer Kategorie gemacht hat. Bleibt erhalten, wenn die Quelle neu geladen wird. */
@Entity(primaryKeys = ["kind", "id"])
data class CategoryRule(val kind: Int, val id: String, val hidden: Boolean, val place: Int?)

/**
 * Steht mehrfach in der Quelle. Alle Fassungen eines Titels teilen sich [head], das ist die mit [rank] 0.
 * [shadowed]: In derselben Kategorie gibt es schon eine bessere.
 */
@Entity(indices = [Index("head")])
data class Twin(@PrimaryKey val key: String, val kind: Int, val head: String, val rank: Int, val shadowed: Boolean)

/** Welche Fassung zuletzt gewaehlt oder gesehen wurde. Sie gilt beim naechsten Mal als Standard. */
@Entity(primaryKeys = ["profile", "titleKey"])
data class Choice(val titleKey: String, val at: Long, val profile: Int = 1)

/** Zuletzt gewaehlter Ton und Untertitel eines Titels. [textOn] ist null, solange nichts gewaehlt wurde. */
@Entity(primaryKeys = ["profile", "titleKey"])
data class Voice(
    val titleKey: String,
    val audio: String? = null, val audioLabel: String? = null,
    val textOn: Boolean? = null, val text: String? = null, val textLabel: String? = null,
    val at: Long = 0,
    val profile: Int = 1,
)

data class CategoryRow(val id: String, val name: String, val raw: String, val hidden: Boolean, val count: Int)

/** Nachgeladene Angaben aus Quelle und TMDB. */
@Entity
data class Extra(
    @PrimaryKey val titleKey: String,
    val plot: String? = null,
    val genre: String? = null,
    val cast: List<Person> = emptyList(),
    val logo: String? = null,
    val backdrop: String? = null,
    val poster: String? = null,
    val minutes: Int? = null,
    val year: Int? = null,
    val rating: Double? = null,
    val tmdbId: Int? = null,
    val sourceAt: Long = 0,
    val tmdbAt: Long = 0,
)

data class Person(val name: String, val role: String?, val photo: String?)

@Entity(indices = [Index("titleKey")])
data class Episode(
    @PrimaryKey val key: String,
    val titleKey: String,
    val sourceId: Long,
    val season: Int,
    val number: Int,
    val name: String,
    val plot: String?,
    val image: String?,
    val minutes: Int?,
    val ext: String,
    /** Adresse der Datei, nur bei eigenen Serien. */
    val path: String = "",
) {
    /** Ohne eigenen Namen "Folge 3". Bis Version 1.11 stand das so in der Datenbank. */
    val label get() = if (name.isEmpty() || name == "Folge $number") tr(R.string.episode, number) else name
}

/** Fortschritt je Film oder Folge. Bleibt erhalten, auch wenn die Quelle neu geladen wird. */
@Entity(primaryKeys = ["profile", "key"], indices = [Index("titleKey", "updated")])
data class Progress(
    val key: String,
    val titleKey: String,
    val position: Long,
    val duration: Long,
    val updated: Long,
    val finished: Boolean,
    val season: Int?,
    val number: Int?,
    val profile: Int = 1,
) {
    val fraction get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

@Entity(primaryKeys = ["profile", "titleKey"])
data class Favorite(val titleKey: String, val added: Long, val profile: Int = 1)

/** Platz in den Top 10. Es zaehlen nur Titel, die es in der Quelle gibt und die das Profil sehen darf. */
@Entity(primaryKeys = ["profile", "kind", "place"])
data class Chart(val kind: Int, val place: Int, val titleKey: String, val at: Long, val profile: Int = 1)

/** Eine Sendung aus eigenen Programmdaten. */
@Entity(primaryKeys = ["channel", "start"])
data class Show(val channel: String, val start: Long, val stop: Long, val title: String, val gen: Long)

/** Welche Kennung in den Programmdaten zu einem Sendernamen gehoert, siehe [Names.channelKey]. */
@Entity
data class EpgName(@PrimaryKey val name: String, val channel: String)

data class Pictures(val titleKey: String, val poster: String?, val backdrop: String?)

data class ListedSeries(val key: String, val categoryId: String)

data class ChannelName(val name: String, val epg: String)

data class Continue(@Embedded val title: Title, @Embedded(prefix = "p_") val progress: Progress)

data class KindCount(val kind: Int, val count: Int)

/** Das Profil, das gerade schaut. Steht in jeder Abfrage selbst, so kann es keine Ansicht vergessen. */
private const val ME = "COALESCE((SELECT id FROM Profile WHERE active LIMIT 1), 1)"
private const val KIDS = "EXISTS (SELECT 1 FROM Profile WHERE active AND kids)"

/** Ein Kinderprofil sieht nur, was freigegeben ist. t ist jeweils der Titel. */
private const val ALLOWED = "(NOT $KIDS OR EXISTS (SELECT 1 FROM Allowed a WHERE a.profile = $ME AND a.kind = t.kind AND a.id = t.categoryId))"

/**
 * Fuer Listen, in denen ein Titel nur einmal stehen soll. Kinder bekommen die beste freigegebene Fassung: Die beste
 * ueberhaupt steht vielleicht in einer gesperrten Kategorie.
 */
private const val BEST = "(CASE WHEN $KIDS THEN NOT EXISTS (SELECT 1 FROM Twin w JOIN Twin b ON b.head = w.head AND b.rank < w.rank " +
    "JOIN Title o ON o.key = b.key JOIN Allowed a ON a.profile = $ME AND a.kind = o.kind AND a.id = o.categoryId WHERE w.key = t.key AND NOT EXISTS (SELECT 1 FROM CategoryRule r WHERE r.kind = o.kind AND r.id = o.categoryId AND r.hidden)) " +
    "ELSE NOT EXISTS (SELECT 1 FROM Twin w WHERE w.key = t.key AND w.rank > 0) END)"
private const val BEST_HERE = "NOT EXISTS (SELECT 1 FROM Twin w WHERE w.key = t.key AND w.shadowed)"
private const val VISIBLE = "NOT EXISTS (SELECT 1 FROM CategoryRule r WHERE r.kind = t.kind AND r.id = t.categoryId AND r.hidden) AND $ALLOWED"

/** Je Titel der letzte Stand, egal in welcher Fassung, und nur, wenn er nicht zu Ende ist. */
private const val GOING = "SELECT t.*, p.key AS p_key, p.titleKey AS p_titleKey, p.position AS p_position, p.duration AS p_duration, " +
    "p.updated AS p_updated, p.finished AS p_finished, p.season AS p_season, p.number AS p_number, p.profile AS p_profile " +
    "FROM (SELECT x.key AS latest, MAX(x.updated) FROM Progress x LEFT JOIN Twin w ON w.key = x.titleKey " +
    "WHERE x.profile = $ME GROUP BY COALESCE(w.head, x.titleKey)) JOIN Progress p ON p.key = latest AND p.profile = $ME JOIN Title t ON t.key = p.titleKey " +
    "WHERE p.finished = 0 AND $VISIBLE"

@Dao
interface LibraryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putTitles(items: List<Title>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putCategories(items: List<Category>)

    @Query("DELETE FROM Title WHERE kind = :kind AND gen != :gen AND key NOT LIKE 'p%'")
    fun dropOldTitles(kind: Int, gen: Long)

    /** Dasselbe fuer die M3U-Liste. Quelle und Liste raeumen nur hinter sich selbst auf. */
    @Query("DELETE FROM Title WHERE kind = :kind AND gen != :gen AND key LIKE 'p%'")
    fun dropOldListed(kind: Int, gen: Long)

    @Query("DELETE FROM Category WHERE kind = :kind AND gen != :gen AND id LIKE 'p:%'")
    fun dropOldGroups(kind: Int, gen: Long)

    /** Folgen aus der Liste tragen in sourceId die Nummer des Abrufs. */
    @Query("DELETE FROM Episode WHERE key LIKE 'pe%' AND sourceId != :gen")
    fun dropOldParts(gen: Long)

    @Query("SELECT kind, COUNT(*) AS count FROM Title WHERE key LIKE 'p%' GROUP BY kind")
    suspend fun listedCounts(): List<KindCount>

    // Alte Adressen duerfen auch bei einem fehlgeschlagenen ersten Abruf nicht liegen bleiben.
    @Query("UPDATE Title SET path = '' WHERE key LIKE 'p%' AND path != '' AND path NOT LIKE 'v2:%'")
    fun clearOldPaths()

    @Query("DELETE FROM Episode WHERE key LIKE 'pe%' AND path NOT LIKE 'v2:%'")
    fun clearOldParts()

    @Query("SELECT key, categoryId FROM Title WHERE kind = 1 AND key LIKE 'ps%'")
    fun listedSeries(): List<ListedSeries>

    @Query("SELECT name, epg FROM Title WHERE kind = 2")
    fun channels(): List<ChannelName>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putShows(items: List<Show>)

    @Query("DELETE FROM Show WHERE gen != :gen")
    fun dropOldShows(gen: Long)

    @Query("SELECT * FROM Show WHERE channel = :channel AND stop > :now ORDER BY start")
    suspend fun shows(channel: String, now: Long): List<Show>

    @Query("SELECT channel FROM EpgName WHERE name = :name")
    suspend fun epgChannel(name: String): String?

    @Query("SELECT COUNT(DISTINCT channel) FROM Show")
    suspend fun guideCount(): Int

    @Query("DELETE FROM EpgName")
    fun dropEpgNames()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putEpgNames(items: List<EpgName>)

    @Transaction
    fun replaceEpgNames(items: List<EpgName>) {
        dropEpgNames()
        items.chunked(500).forEach(::putEpgNames)
    }

    @Query("DELETE FROM Category WHERE kind = :kind AND gen != :gen AND id NOT LIKE 'p:%'")
    fun dropOldCategories(kind: Int, gen: Long)

    @Query(
        "SELECT c.* FROM Category c LEFT JOIN CategoryRule r ON r.kind = c.kind AND r.id = c.id " +
            "WHERE c.kind = :kind AND COALESCE(r.hidden, 0) = 0 AND EXISTS " +
            "(SELECT 1 FROM Title t WHERE t.kind = c.kind AND t.categoryId = c.id AND $ALLOWED) ORDER BY r.place IS NULL, r.place, c.position"
    )
    suspend fun categories(kind: Int): List<Category>

    /** Alle Kategorien samt ausgeblendeten, fuer die Einstellungen. */
    @Query(
        "SELECT c.id, c.name, c.raw, COALESCE(r.hidden, 0) AS hidden, " +
            "(SELECT COUNT(*) FROM Title t WHERE t.kind = c.kind AND t.categoryId = c.id) AS count " +
            "FROM Category c LEFT JOIN CategoryRule r ON r.kind = c.kind AND r.id = c.id " +
            "WHERE c.kind = :kind ORDER BY r.place IS NULL, r.place, c.position"
    )
    suspend fun categoryRows(kind: Int): List<CategoryRow>

    @Query("SELECT * FROM Category WHERE kind = :kind")
    fun rawCategories(kind: Int): List<Category>

    @Query("SELECT * FROM CategoryRule WHERE kind = :kind")
    fun rules(kind: Int): List<CategoryRule>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putRules(items: List<CategoryRule>)

    @Query("SELECT `key`, name, fold, year, tmdbId, categoryId, raw, added FROM Title WHERE kind = :kind")
    fun slim(kind: Int): List<Slim>

    @Query("DELETE FROM Twin WHERE kind = :kind")
    fun dropTwins(kind: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putTwins(items: List<Twin>)

    @Transaction
    fun replaceTwins(kind: Int, items: List<Twin>) {
        dropTwins(kind)
        items.chunked(500).forEach(::putTwins)
    }

    /** Alle Fassungen eines Titels, die beste zuerst. Leer, wenn es nur eine gibt. */
    @Query("SELECT t.* FROM Twin a JOIN Twin b ON b.head = a.head JOIN Title t ON t.key = b.key WHERE a.key = :key AND $VISIBLE ORDER BY b.rank")
    suspend fun copies(key: String): List<Title>

    @Query("SELECT b.key FROM Twin a JOIN Twin b ON b.head = a.head WHERE a.key = :key")
    suspend fun family(key: String): List<String>

    /** Der Titel, der in Listen fuer [key] steht. null, wenn alles davon ausgeblendet ist. */
    @Query(
        "SELECT * FROM Title t WHERE (t.key = :key OR t.key IN (SELECT b.key FROM Twin a JOIN Twin b ON b.head = a.head WHERE a.key = :key)) " +
            "AND $BEST AND $VISIBLE LIMIT 1"
    )
    suspend fun shown(key: String): Title?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putChoice(choice: Choice)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putVoice(voice: Voice)

    @Query("SELECT * FROM Voice WHERE titleKey IN (:keys) AND profile = $ME ORDER BY at DESC LIMIT 1")
    suspend fun voice(keys: List<String>): Voice?

    @Query("SELECT titleKey FROM Choice WHERE titleKey IN (:keys) AND profile = $ME ORDER BY at DESC LIMIT 1")
    suspend fun choice(keys: List<String>): String?

    @Query("SELECT titleKey FROM Choice WHERE titleKey IN (:keys) AND profile = $ME ORDER BY at DESC LIMIT 1")
    fun choiceOf(keys: List<String>): Flow<String?>

    @Query("SELECT * FROM Title t WHERE kind = :kind AND categoryId = :category AND $BEST_HERE AND $VISIBLE ORDER BY added DESC, key LIMIT :limit OFFSET :offset")
    suspend fun inCategory(kind: Int, category: String, limit: Int, offset: Int): List<Title>

    @Query("SELECT * FROM Title WHERE path = :path LIMIT 1")
    suspend fun titleAt(path: String): Title?

    @Query("SELECT * FROM Episode WHERE path = :path LIMIT 1")
    suspend fun episodeAt(path: String): Episode?

    @Query("SELECT * FROM Title t WHERE kind = :kind AND $BEST AND $VISIBLE ORDER BY added DESC, key LIMIT :limit OFFSET :offset")
    suspend fun newest(kind: Int, limit: Int, offset: Int): List<Title>

    @Query(
        "SELECT * FROM Title t WHERE kind = :kind AND categoryId = :category AND key NOT IN (:except) AND $BEST_HERE AND $VISIBLE " +
            "ORDER BY rating DESC, key LIMIT :limit"
    )
    suspend fun similar(kind: Int, category: String, except: List<String>, limit: Int): List<Title>

    /** Beim Umschalten nur den Nachbarn laden, am Ende wieder vorne anfangen. */
    @Query("SELECT * FROM Title t WHERE kind = 2 AND categoryId = :category AND " +
        "(added < :time OR (added = :time AND key > :key)) AND $VISIBLE ORDER BY added DESC, key LIMIT 1")
    suspend fun afterChannel(category: String, time: Long, key: String): Title?

    @Query("SELECT * FROM Title t WHERE kind = 2 AND categoryId = :category AND " +
        "(added > :time OR (added = :time AND key < :key)) AND $VISIBLE ORDER BY added, key DESC LIMIT 1")
    suspend fun beforeChannel(category: String, time: Long, key: String): Title?

    @Query("SELECT * FROM Title t WHERE key = :key AND $VISIBLE")
    suspend fun title(key: String): Title?

    /**
     * Der Bereich auf dem fold-Index deckt alle normalisierten Titel mit diesem Anfang ab. Kurze zuerst: Sie sind dem Getippten
     * am naechsten, und mit der Fernbedienung zaehlt jeder Schritt. Ausserdem fallen sie so bei vielen Treffern nicht heraus.
     */
    @Query("SELECT * FROM Title t WHERE fold >= :q AND fold < :end AND $BEST AND $VISIBLE ORDER BY LENGTH(fold), fold, key LIMIT :limit")
    suspend fun startingWith(q: String, end: String, limit: Int): List<Title>

    /** Danach Wortanfaenge und Teiltreffer, auch Namen anderer Fassungen. */
    @Query(
        "SELECT * FROM Title t WHERE t.key IN (SELECT COALESCE(w.head, h.key) FROM Title h LEFT JOIN Twin w ON w.key = h.key " +
            "WHERE instr(h.fold, :q) > 0) AND instr(t.fold, :q) != 1 AND $VISIBLE ORDER BY " +
            "CASE WHEN instr(fold, ' ' || :q) > 0 THEN 0 ELSE 1 END, " +
            "LENGTH(fold), key LIMIT :limit"
    )
    suspend fun search(q: String, limit: Int): List<Title>

    /** Dasselbe fuer Kinderprofile. Gesucht wird direkt in den freigegebenen Fassungen. */
    @Query(
        "SELECT * FROM Title t WHERE instr(fold, :q) > 1 AND $BEST AND $VISIBLE ORDER BY " +
            "CASE WHEN instr(fold, ' ' || :q) > 0 THEN 0 ELSE 1 END, " +
            "LENGTH(fold), key LIMIT :limit"
    )
    suspend fun searchAllowed(q: String, limit: Int): List<Title>

    @Query("SELECT * FROM Title WHERE kind = :kind AND (tmdbId = :tmdbId OR fold IN (:names)) ORDER BY added DESC, key")
    suspend fun candidates(kind: Int, tmdbId: Int, names: List<String>): List<Title>

    @Query("SELECT t.* FROM Chart c JOIN Title t ON t.key = c.titleKey WHERE c.kind = :kind AND c.profile = $ME AND $VISIBLE ORDER BY c.place")
    fun chart(kind: Int): Flow<List<Title>>

    @Query("SELECT MIN(at) FROM Chart WHERE kind = :kind AND profile = $ME")
    suspend fun chartAge(kind: Int): Long?

    @Query("DELETE FROM Chart WHERE kind = :kind AND profile = :profile")
    fun dropChart(kind: Int, profile: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putChart(items: List<Chart>)

    @Transaction
    fun replaceChart(kind: Int, profile: Int, items: List<Chart>) {
        dropChart(kind, profile)
        putChart(items)
    }

    @Query("SELECT EXISTS (SELECT 1 FROM Title t WHERE kind = :kind AND $BEST AND $VISIBLE)")
    suspend fun hasTitles(kind: Int): Boolean

    @Query("SELECT kind, COUNT(*) AS count FROM Title t WHERE $BEST AND $VISIBLE GROUP BY kind")
    suspend fun counts(): List<KindCount>

    /** Laesst die Angaben von TMDB beim naechsten Ansehen neu holen. */
    @Query("UPDATE Extra SET tmdbAt = 0")
    fun forgetTmdb()

    @Query("SELECT titleKey, poster, backdrop FROM Extra WHERE titleKey IN (:keys)")
    suspend fun pictures(keys: List<String>): List<Pictures>

    @Query("SELECT * FROM Extra WHERE titleKey = :key")
    suspend fun extra(key: String): Extra?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putExtra(extra: Extra)

    @Query("SELECT * FROM Episode WHERE titleKey = :titleKey AND (key NOT LIKE 'pe%' OR path LIKE 'v2:%') " +
        "AND EXISTS (SELECT 1 FROM Title t WHERE t.key = :titleKey AND $VISIBLE) ORDER BY season = 0, season, number, sourceId")
    suspend fun episodes(titleKey: String): List<Episode>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putEpisodes(items: List<Episode>)

    @Query("DELETE FROM Episode WHERE titleKey IN (SELECT `key` FROM Title WHERE kind = :kind)")
    fun dropEpisodesOf(kind: Int)

    @Query("DELETE FROM Episode WHERE titleKey = :titleKey")
    fun dropEpisodes(titleKey: String)

    @Transaction
    fun replaceEpisodes(titleKey: String, items: List<Episode>) {
        dropEpisodes(titleKey)
        putEpisodes(items)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putProgress(progress: Progress)

    @Query("SELECT * FROM Progress WHERE key = :key AND profile = $ME")
    suspend fun progress(key: String): Progress?

    @Query("SELECT * FROM Progress WHERE titleKey IN (:titleKeys) AND profile = $ME ORDER BY updated DESC, key")
    fun progressOf(titleKeys: List<String>): Flow<List<Progress>>

    @Query("SELECT * FROM Progress WHERE titleKey IN (:titleKeys) AND profile = $ME ORDER BY updated DESC, key")
    suspend fun progressNow(titleKeys: List<String>): List<Progress>

    /** Raeumt den Stand anderer Fassungen weg. Bei Filmen sind Staffel und Folge null. */
    @Query("DELETE FROM Progress WHERE titleKey IN (:titleKeys) AND season IS :season AND number IS :number AND profile = :profile")
    suspend fun forgetProgress(titleKeys: List<String>, season: Int?, number: Int?, profile: Int)

    @Query("$GOING ORDER BY p.updated DESC LIMIT 30")
    fun continueWatching(): Flow<List<Continue>>

    /** Dasselbe fuer einen einzelnen Bereich. */
    @Query("$GOING AND t.kind IN (:kinds) ORDER BY p.updated DESC LIMIT 30")
    fun continueWatching(kinds: List<Int>): Flow<List<Continue>>

    /** Vergisst angefangene Stellen. Was zu Ende ist, bleibt gesehen. */
    @Query("DELETE FROM Progress WHERE titleKey IN (:titleKeys) AND finished = 0 AND profile = :profile")
    suspend fun forgetOpen(titleKeys: List<String>, profile: Int)

    @Query("SELECT t.* FROM Favorite f JOIN Title t ON t.key = f.titleKey LEFT JOIN Twin w ON w.key = t.key WHERE f.profile = $ME AND $VISIBLE GROUP BY COALESCE(w.head, t.key) ORDER BY MAX(f.added) DESC")
    fun favorites(): Flow<List<Title>>

    @Query("SELECT EXISTS (SELECT 1 FROM Favorite WHERE titleKey IN (:keys) AND profile = $ME)")
    fun isFavorite(keys: List<String>): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(favorite: Favorite)

    @Query("DELETE FROM Favorite WHERE titleKey IN (:keys) AND profile = $ME")
    suspend fun removeFavorite(keys: List<String>): Int

    /** Nummer des aktiven Profils, fuer alles, was gespeichert wird. */
    @Query("SELECT $ME")
    suspend fun me(): Int

    @Query("SELECT * FROM Profile ORDER BY id")
    fun profiles(): Flow<List<Profile>>

    @Query("SELECT * FROM Profile ORDER BY id")
    suspend fun profilesNow(): List<Profile>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putProfile(profile: Profile)

    @Query("UPDATE Profile SET active = (id = :id)")
    suspend fun setActive(id: Int)

    @Query("DELETE FROM Profile WHERE id = :id")
    suspend fun dropProfileRow(id: Int)

    @Query("DELETE FROM Progress WHERE profile = :id")
    suspend fun dropProgressOf(id: Int)

    @Query("DELETE FROM Favorite WHERE profile = :id")
    suspend fun dropFavoritesOf(id: Int)

    @Query("DELETE FROM Choice WHERE profile = :id")
    suspend fun dropChoicesOf(id: Int)

    @Query("DELETE FROM Voice WHERE profile = :id")
    suspend fun dropVoicesOf(id: Int)

    @Query("DELETE FROM Allowed WHERE profile = :id")
    suspend fun dropAllowedOf(id: Int)

    @Query("DELETE FROM Chart WHERE profile = :id")
    suspend fun dropChartsOf(id: Int)

    @Transaction
    suspend fun dropProfile(id: Int) {
        dropProfileRow(id)
        dropProgressOf(id)
        dropFavoritesOf(id)
        dropChoicesOf(id)
        dropVoicesOf(id)
        dropAllowedOf(id)
        dropChartsOf(id)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAllowed(items: List<Allowed>)

    @androidx.room.Delete
    suspend fun dropAllowed(items: List<Allowed>)

    @Query("SELECT * FROM Allowed WHERE profile = :profile")
    fun allowed(profile: Int): Flow<List<Allowed>>

    /** Alle sichtbaren Kategorien fuer die Freigabe. Was allgemein ausgeblendet ist, steht nicht zur Wahl. */
    @Query(
        "SELECT c.id, c.name, c.raw, EXISTS (SELECT 1 FROM Allowed a WHERE a.profile = :profile AND a.kind = c.kind AND a.id = c.id) AS allowed, " +
            "(SELECT COUNT(*) FROM Title t WHERE t.kind = c.kind AND t.categoryId = c.id) AS count " +
            "FROM Category c LEFT JOIN CategoryRule r ON r.kind = c.kind AND r.id = c.id " +
            "WHERE c.kind = :kind AND COALESCE(r.hidden, 0) = 0 ORDER BY r.place IS NULL, r.place, c.position"
    )
    suspend fun allowedRows(profile: Int, kind: Int): List<AllowedRow>
}

class Converters {
    @androidx.room.TypeConverter
    fun fromPeople(people: List<Person>): String = org.json.JSONArray(
        people.map { org.json.JSONArray(listOf(it.name, it.role ?: "", it.photo ?: "")) }
    ).toString()

    @androidx.room.TypeConverter
    fun toPeople(text: String): List<Person> {
        val all = org.json.JSONArray(text)
        return List(all.length()) { i ->
            val p = all.getJSONArray(i)
            Person(p.getString(0), p.getString(1).ifEmpty { null }, p.getString(2).ifEmpty { null })
        }
    }
}

@Database(
    entities = [
        Title::class, Category::class, Extra::class, Episode::class, Progress::class, Favorite::class, Chart::class,
        CategoryRule::class, Twin::class, Choice::class, Voice::class, Profile::class, Allowed::class, Show::class, EpgName::class,
    ],
    version = 6,
    exportSchema = false,
)
@androidx.room.TypeConverters(Converters::class)
abstract class ScartDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        /** Verlauf und Favoriten bleiben. Die Rohnamen fehlen noch, deshalb laedt [Library.refreshIfOld] danach neu. */
        val TO_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = listOf(
                "ALTER TABLE Title ADD COLUMN raw TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE Category ADD COLUMN raw TEXT NOT NULL DEFAULT ''",
                "CREATE TABLE CategoryRule (kind INTEGER NOT NULL, id TEXT NOT NULL, hidden INTEGER NOT NULL, place INTEGER, PRIMARY KEY(kind, id))",
                "CREATE TABLE Twin (`key` TEXT NOT NULL, kind INTEGER NOT NULL, head TEXT NOT NULL, rank INTEGER NOT NULL, shadowed INTEGER NOT NULL, PRIMARY KEY(`key`))",
                "CREATE INDEX index_Twin_head ON Twin (head)",
                "CREATE TABLE Choice (titleKey TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(titleKey))",
            ).forEach(db::execSQL)
        }

        val TO_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = listOf(
                "ALTER TABLE Title ADD COLUMN path TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE Episode ADD COLUMN path TEXT NOT NULL DEFAULT ''",
                "CREATE TABLE Voice (titleKey TEXT NOT NULL, audio TEXT, audioLabel TEXT, textOn INTEGER, text TEXT, textLabel TEXT, " +
                    "at INTEGER NOT NULL, PRIMARY KEY(titleKey))",
            ).forEach(db::execSQL)
        }

        /** Profile. Was bisher gesehen und gemerkt wurde, gehoert danach dem ersten. */
        val TO_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun owned(table: String, columns: String, key: String) {
                    val names = columns.split(", ").joinToString(", ") { it.substringBefore(' ') }
                    db.execSQL("CREATE TABLE New$table ($columns, profile INTEGER NOT NULL, PRIMARY KEY(profile, $key))")
                    db.execSQL("INSERT INTO New$table ($names, profile) SELECT $names, 1 FROM $table")
                    db.execSQL("DROP TABLE $table")
                    db.execSQL("ALTER TABLE New$table RENAME TO $table")
                }
                owned(
                    "Progress",
                    "`key` TEXT NOT NULL, titleKey TEXT NOT NULL, position INTEGER NOT NULL, duration INTEGER NOT NULL, updated INTEGER NOT NULL, " +
                        "finished INTEGER NOT NULL, season INTEGER, number INTEGER",
                    "`key`",
                )
                db.execSQL("CREATE INDEX index_Progress_titleKey_updated ON Progress (titleKey, updated)")
                owned("Favorite", "titleKey TEXT NOT NULL, added INTEGER NOT NULL", "titleKey")
                owned("Choice", "titleKey TEXT NOT NULL, at INTEGER NOT NULL", "titleKey")
                owned("Voice", "titleKey TEXT NOT NULL, audio TEXT, audioLabel TEXT, textOn INTEGER, text TEXT, textLabel TEXT, at INTEGER NOT NULL", "titleKey")
                owned("Chart", "kind INTEGER NOT NULL, place INTEGER NOT NULL, titleKey TEXT NOT NULL, at INTEGER NOT NULL", "kind, place")
                db.execSQL("CREATE TABLE Profile (id INTEGER NOT NULL, name TEXT NOT NULL, kids INTEGER NOT NULL, pin TEXT, active INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE Allowed (profile INTEGER NOT NULL, kind INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY(profile, kind, id))")
            }
        }

        /** Eigene Programmdaten. */
        val TO_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) = listOf(
                "ALTER TABLE Title ADD COLUMN epg TEXT NOT NULL DEFAULT ''",
                "CREATE TABLE Show (channel TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT NOT NULL, gen INTEGER NOT NULL, " +
                    "PRIMARY KEY(channel, start))",
                "CREATE TABLE EpgName (name TEXT NOT NULL, channel TEXT NOT NULL, PRIMARY KEY(name))",
            ).forEach(db::execSQL)
        }

        /** Sendungen nachholen. */
        val TO_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Title ADD COLUMN archive INTEGER NOT NULL DEFAULT 0")
        }
    }
}

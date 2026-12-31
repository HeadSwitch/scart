package de.scart.tv

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.scart.tv.data.Account
import de.scart.tv.data.Crypto
import de.scart.tv.data.DavAuth
import de.scart.tv.data.Library
import de.scart.tv.data.ScartDb
import de.scart.tv.data.Prefs
import de.scart.tv.data.SourceWatch
import de.scart.tv.data.Tmdb
import de.scart.tv.net.Apk
import de.scart.tv.net.Engine
import de.scart.tv.net.Guard
import de.scart.tv.net.Releases
import de.scart.tv.net.Route
import de.scart.tv.net.Updater
import de.scart.tv.net.Vpn
import de.scart.tv.net.VpnApp
import de.scart.tv.net.VpnException
import de.scart.tv.torrent.TorrentEngine
import de.scart.tv.torrent.TorrentException
import de.scart.tv.torrent.TorrentPart
import de.scart.tv.torrent.Torrents
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject

/** Vertauscht nur die Bits: Der echte Android Keystore existiert auf dem Rechner nicht. */
object FlipCrypto : Crypto {
    override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x55).toByte() }
    override fun open(sealed: ByteArray) = seal(sealed)
}

/** Zaehlt mit, was ueber das "VPN" laeuft, und verbindet dann direkt. */
class CountingRoute : Route {
    val sockets = AtomicInteger()
    val names: MutableList<String> = Collections.synchronizedList(mutableListOf())
    override fun socket() = Socket(Proxy.NO_PROXY).also { sockets.incrementAndGet() }
    override fun lookup(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList().also { names += host }
}

/** Tut so, als stuende der Tunnel. */
class FakeEngine(private val guard: Guard) : Engine {
    var problem: String? = null
    @Volatile var last: String? = null
    @Volatile var downs = 0
    override fun permission() = null
    override fun up(config: String) {
        last = config
        problem?.let { throw VpnException(Msg.plain(it)) }
        guard.setRoute(CountingRoute())
    }
    override fun down() {
        downs++
        guard.setRoute(null)
    }
}

class FakeMovie(val id: Int, val raw: String, val category: Int, val rating: Double, val tmdb: Int = 0)

/** Die Tests laufen auf Deutsch. Was auf Englisch gilt, prueft LanguageTest. */
class TestApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        Language.use(this, "de")
    }
}

fun jar(name: String, content: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
    java.util.zip.ZipOutputStream(out).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("META-INF/MANIFEST.MF"))
        zip.putNextEntry(java.util.zip.ZipEntry(name))
        zip.write(content)
    }
}.toByteArray()

/** Statt einer echten APK reicht im Test eine Textzeile: Paket, Nummer, Signatur. */
fun fakeApk(code: Int, app: String = "de.lumen.tv", signer: String = "eigen") = "$app;$code;$signer".toByteArray()

fun sha256(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

fun readFakeApk(file: File?): Apk? = readFakeApk(file?.readBytes() ?: fakeApk(5))

fun readFakeApk(bytes: ByteArray): Apk? = String(bytes).split(";").takeIf { it.size == 3 }
    ?.let { (app, code, signer) -> Apk(app, code.toLong(), "1.$code", setOf(signer).filter { it.isNotEmpty() }.toSet()) }

/** Spielt Xtream-Server, TMDB und Bildserver in einem. */
class Fake(
    /** Aus, damit nicht in jedem Test nebenbei nach Updates gefragt wird. */
    autoUpdate: Boolean = false,
) : AutoCloseable {
    val movies = mutableListOf(
        FakeMovie(1, "DE - Metropolis (1927)", 1, 8.1, 19), FakeMovie(2, "DE - Nosferatu (1922)", 2, 7.7, 653),
        FakeMovie(3, "|DE| Der General (1926) [HD]", 3, 8.0), FakeMovie(4, "DE - Das Cabinet des Dr. Caligari (1920)", 2, 7.9),
        FakeMovie(5, "Die Reise zum Mond (1902)", 1, 8.0), FakeMovie(6, "DE - Sherlock Jr. (1924)", 3, 8.1),
        FakeMovie(7, "DE - Faust (1926)", 2, 7.9), FakeMovie(8, "DE - Frau im Mond (1929)", 1, 7.2),
        FakeMovie(9, "DE - Der Golem (1920)", 2, 7.2), FakeMovie(10, "DE - Safety Last! (1923)", 3, 8.0),
        FakeMovie(11, "DE - Der müde Tod (1921)", 2, 7.6), FakeMovie(12, "DE - Die Nibelungen (1924)", 1, 8.0),
    )
    var categories = """[{"category_id":"1","category_name":"DE | Science-Fiction"},{"category_id":"2","category_name":"DE | Horror"},{"category_id":"3","category_name":"DE | Komödie"},{"category_id":"4","category_name":"Leer"}]"""
    val shows = mutableListOf("DE - Les Vampires (1915)", "DE - Fantômas (1913)", "DE - Judex (1916)")
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    /** Sprache und gewuenschte Logos je Anfrage an TMDB. */
    val tmdbLanguages: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var broken = false

    private var english = false

    /** Eigene Sender mit Sendungen und deren Laenge in Minuten. Die erste Sendung laeuft schon eine Weile. */
    var stations: List<Pair<String, List<Pair<String, Int>>>>? = null
    /** Was auf [stations] vorher lief, das juengste zuerst. Laesst sich nachholen. */
    var earlier: List<List<Pair<String, Int>>> = emptyList()

    /** Beispieldaten auf Englisch, fuer die Bilder der Repo-Seite. Vor [connected] aufrufen. */
    fun english(): Fake {
        english = true
        val names = listOf("Metropolis", "Nosferatu", "The General", "The Cabinet of Dr. Caligari", "A Trip to the Moon", "Sherlock Jr.", "Faust",
            "Woman in the Moon", "The Golem", "Safety Last!", "Destiny", "Die Nibelungen")
        movies.replaceAll { m -> FakeMovie(m.id, "EN - ${names[m.id - 1]} " + m.raw.substring(m.raw.lastIndexOf('(', m.raw.indexOf(')'))), m.category, m.rating, m.tmdb) }
        categories = """[{"category_id":"1","category_name":"EN | Science Fiction"},{"category_id":"2","category_name":"EN | Horror"},{"category_id":"3","category_name":"EN | Comedy"}]"""
        shows.replaceAll { it.replace("DE", "EN") }
        return this
    }
    /** Bremst die Listen, damit das Laden sichtbar dauert. */
    var slow = 0L
    var tmdbKeyOk = true
    /** Wohin Filme umgeleitet werden. */
    var redirect: String? = null

    val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        start()
    }
    private val base get() = server.url("/").toString().trimEnd('/')
    val account get() = Account.parse(base, "nutzer", "geheim")!!

    val context: Context = ApplicationProvider.getApplicationContext()
    val guard = Guard(false)
    val engine = FakeEngine(guard)
    private val davAuth = DavAuth()
    val watch = SourceWatch()
    val http = guard.protect(OkHttpClient.Builder()).addInterceptor(davAuth).eventListener(watch).build()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = Room.inMemoryDatabaseBuilder(context, ScartDb::class.java).allowMainThreadQueries().build()
    var time = 1_800_000_000_000L
    /** Woher der Zusatz fuer Torrents kommt, und wer ihn dann spielt. */
    val part get() = TorrentPart.Source(server.url("/part.jar").toString(), partFile.size.toLong(), sha256(partFile), "lib/baustein.so")
    var partFile = jar("lib/baustein.so", "Baustein".toByteArray())
    var startTorrents: (File) -> TorrentEngine = { throw TorrentException(msg(R.string.torrent_failed)) }
    var torrentFile: ByteArray? = null
    /** So oft ist der Zusatz erst einmal nicht zu bekommen. */
    @Volatile var partBusy = 0
    @Volatile var free = 100_000_000_000L
    @Volatile var holes = true
    val library = Library(
        context, db, http, Prefs(context, FlipCrypto), scope, { Tmdb(http, it, server.url("/tmdb/3/"), "$base/tmdbimg/") }, { time += 10; time }, "$base/ip", davAuth, watch, { InetAddress.getByName("127.0.0.1") },
        Torrents(context.noBackupFilesDir.resolve("torrents"), context.cacheDir.resolve("torrent"), http, guard, scope, TorrentPart(context.noBackupFilesDir.resolve("part"), http, part, listOf(10, 10)), { startTorrents(it) }, 10_000, { free }, { holes }, 50_000_000, Prefs(context, FlipCrypto)),
    )
    init { library.prefs.autoUpdate = autoUpdate }
    var vpnApps = listOf(VpnApp("vpn.beispiel", "Beispiel VPN", Intent("beispiel")))
    val vpn = Vpn(library.prefs, guard, engine, scope, { vpnApps }, { InetAddress.getByName("127.0.0.1") })

    @Volatile var mayInstall = true
    val updater = Updater(context.cacheDir.resolve("update"), scope, ::readFakeApk, { InetAddress.getByName("127.0.0.1") }, { _, file ->
        // FileProvider vergleicht Pfade mit "/" und findet unter Windows nichts. Geprueft wird er auf dem Stick.
        android.net.Uri.parse("content://test/${file.name}")
    }, { mayInstall }, library.prefs, Releases(http, server.url("/github/")))

    suspend fun connected(tmdb: Boolean = true): Fake {
        if (tmdb) library.prefs.tmdbKey = "k"
        val before = library.version.value
        library.connect(account)
        withTimeout(20_000) { library.version.first { it > before } }
        // Der Abruf meldet sich fertig, kurz bevor er es ist. Bis dahin ginge ein neuer verloren.
        withTimeoutOrNull(2_000) { scope.coroutineContext.job.children.forEach { it.join() } }
        return this
    }

    override fun close() {
        // Was im Hintergrund noch laeuft, darf die Datenbank nicht unter den Fuessen verlieren.
        runBlocking { withTimeout(10_000) { scope.coroutineContext.job.cancelAndJoin() } }
        context.getSharedPreferences("lumen", 0).edit().clear().commit()
        server.close()
        db.close()
    }

    private fun answer(r: RecordedRequest): MockResponse {
        val path = r.url.encodedPath
        requests += path + (r.url.queryParameter("action")?.let { "?$it" } ?: "")
        if (slow > 0 && r.url.queryParameter("action") != null) Thread.sleep(slow)
        if (broken) return MockResponse(code = 500)
        return when {
            path == "/player_api.php" -> xtream(r)
            path == "/ip" -> json(JSONObject("""{"IP":"203.0.113.7","Country":"CH","ISP":"${if (english) "Example network" else "Beispielnetz"}","Lat":47.37,"Long":8.54}"""))
            path.startsWith("/tmdb/3/") -> tmdb(path.removePrefix("/tmdb/3/"), r)
            path.startsWith("/github/HeadSwitch/scart/app/") -> github(path.substringAfter("scart/app/"))
            path == "/part.jar" && partBusy-- > 0 -> MockResponse(code = 429)
            path == "/part.jar" -> MockResponse.Builder().body(Buffer().write(partFile)).build()
            path == "/film.torrent" || path == "/feed" -> torrentFile?.let { MockResponse.Builder().body(Buffer().write(it)).build() } ?: MockResponse(code = 404)
            path == "/liste.m3u" -> m3u?.let { MockResponse(body = it) } ?: MockResponse(code = 404)
            path == "/epg.xml.gz" -> epg?.let { MockResponse.Builder().body(Buffer().write(it)).build() } ?: MockResponse(code = 404)
            path.startsWith("/movie/") -> redirect?.let { MockResponse.Builder().code(302).addHeader("Location", it).build() } ?: MockResponse(code = 404)
            path.startsWith("/img/") || path.startsWith("/tmdbimg/") -> picture(path)
            else -> MockResponse(code = 404)
        }
    }

    /** Eigene M3U-Liste und Programmdaten. */
    var m3u: String? = null
    var epg: ByteArray? = null

    /** Was im Repo mit der fertigen App liegt, null fuer ein leeres. */
    var release: ByteArray? = null
    var releaseSum: String? = null

    private fun github(name: String): MockResponse {
        val file = release ?: return MockResponse(code = 404)
        val code = readFakeApk(file)?.code ?: 9
        return when (name) {
            "latest.json" ->
                json(JSONObject().put("code", code).put("name", "1.$code").put("size", file.size).put("sha256", releaseSum ?: sha256(file)))
            "scart.apk" -> MockResponse.Builder().body(Buffer().write(file)).build()
            else -> MockResponse(code = 404)
        }
    }

    private fun json(v: Any) = MockResponse(body = v.toString())

    private fun xtream(r: RecordedRequest): MockResponse {
        val q = r.url
        if (q.queryParameter("username") != "nutzer" || q.queryParameter("password") != "geheim") {
            return json(JSONObject("""{"user_info":{"auth":0}}"""))
        }
        return when (q.queryParameter("action")) {
            null -> json(JSONObject("""{"user_info":{"auth":1,"status":"Active","exp_date":"1893456000"}}"""))
            "get_vod_categories" -> json(JSONArray(categories))
            "get_series_categories" -> json(JSONArray("""[{"category_id":"10","category_name":"DE | Klassiker"}]"""))
            "get_vod_streams" -> json(JSONArray(movies.map {
                JSONObject().put("stream_id", it.id).put("name", it.raw).put("stream_icon", "$base/img/p/${it.id}.png")
                    .put("rating", it.rating).put("added", "${1700000000 - it.id}").put("category_id", "${it.category}")
                    .put("container_extension", "mkv").put("tmdb", it.tmdb)
            }))
            "get_series" -> json(JSONArray(shows.mapIndexed { i, n ->
                JSONObject().put("series_id", i + 1).put("name", n).put("cover", "$base/img/p/${20 + i}.png").put("rating", "7.2")
                    .put("last_modified", "1700000000").put("category_id", "10").put("genre", if (english) "Crime / Drama" else "Krimi / Drama")
                    .put("plot", if (english) "A reporter hunts a criminal gang through Paris at night." else "Ein Reporter jagt eine Verbrecherbande durch das nächtliche Paris.")
                    .put("backdrop_path", JSONArray(listOf("$base/img/b/${20 + i}.png")))
            }))
            "get_live_categories" -> json(JSONArray(if (stations != null) """[{"category_id":"20","category_name":"All channels"}]""" else """[{"category_id":"20","category_name":"DE | Vollprogramm"},{"category_id":"21","category_name":"DE | Nachrichten"}]"""))
            "get_live_streams" -> stations?.let { own ->
                json(JSONArray(own.mapIndexed { i, s -> JSONObject().put("num", i).put("stream_id", 300 + i).put("name", s.first).put("category_id", "20").put("stream_icon", "")
                    .apply { if (i < earlier.size) put("tv_archive", 1).put("tv_archive_duration", "3") } }))
            } ?: json(JSONArray(listOf("##### DEUTSCHLAND #####" to 20, "DE: Das Erste HD" to 20, "DE: ZDF HD" to 20, "|DE| 3SAT" to 20, "DE: Phoenix" to 21, "DE: Tagesschau24" to 21).mapIndexed { i, (n, c) ->
                JSONObject().put("num", i).put("stream_id", 300 + i).put("name", n).put("category_id", "$c").put("stream_icon", if (i == 3) "" else "$base/img/logo/$i.png")
                    .apply { if (i == 1) put("tv_archive", 1).put("tv_archive_duration", "3") }
            }))
            "get_short_epg" -> stations?.let { own ->
                val n = q.queryParameter("stream_id")!!.toInt() - 300
                var at = time / 1800_000 * 1800 - listOf(0, 30, 0, 60, 30, 0)[n % 6] * 60
                json(JSONObject().put("epg_listings", JSONArray(own[n].second.map { (title, minutes) ->
                    JSONObject().put("title", android.util.Base64.encodeToString(title.toByteArray(), android.util.Base64.NO_WRAP))
                        .put("start_timestamp", "$at").also { at += minutes * 60 }.put("stop_timestamp", "$at")
                })))
            } ?: json(JSONObject().put("epg_listings", JSONArray(if (q.queryParameter("stream_id") == "303") emptyList() else listOf((if (english) "The Evening Show" else "Jetzt läuft das") to -30L, (if (english) "Late News" else "Und danach dies") to 30L).map { (n, m) ->
                JSONObject().put("title", android.util.Base64.encodeToString(n.toByteArray(), android.util.Base64.NO_WRAP))
                    .put("start_timestamp", "${time / 1000 + m * 60}").put("stop_timestamp", "${time / 1000 + (m + 60) * 60}")
            })))
            // Vergangenes samt dem, was laeuft. Der Server steht zwei Stunden vor der Weltzeit.
            "get_simple_data_table" -> stations?.let {
                val n = q.queryParameter("stream_id")!!.toInt() - 300
                var at = time / 1800_000 * 1800 - listOf(0, 30, 0, 60, 30, 0)[n % 6] * 60
                json(JSONObject().put("epg_listings", JSONArray(earlier[n].map { (title, minutes) ->
                    JSONObject().put("title", android.util.Base64.encodeToString(title.toByteArray(), android.util.Base64.NO_WRAP)).put("has_archive", 1)
                        .put("stop_timestamp", "$at").also { at -= minutes * 60 }.put("start_timestamp", "$at")
                        .put("start", java.time.LocalDateTime.ofEpochSecond(at, 0, java.time.ZoneOffset.UTC).toString())
                })))
            } ?: json(JSONObject().put("epg_listings", JSONArray(listOf(Triple("Uralt", -7200L, 1), Triple("Gelöscht", -210L, 0), Triple("Der alte Krimi", -120L, 1), Triple("Jetzt läuft das", -30L, 1)).map { (n, m, kept) ->
                val at = time / 1000 + m * 60
                JSONObject().put("title", android.util.Base64.encodeToString(n.toByteArray(), android.util.Base64.NO_WRAP)).put("has_archive", kept)
                    .put("start", java.time.LocalDateTime.ofEpochSecond(at + 7200, 0, java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                    .put("start_timestamp", "$at").put("stop_timestamp", "${at + 90 * 60}")
            })))
            "get_vod_info" -> json(JSONObject("""{"info":{"plot":"Handlung aus der Quelle.","genre":"Drama","duration_secs":5400,"cast":"Erste Person, Zweite Person","bitrate":8200,"video":{"width":1920,"height":800},"backdrop_path":["$base/img/b/${q.queryParameter("vod_id")}.png"]}}"""))
            "get_series_info" -> json(JSONObject().put("episodes", JSONObject().apply {
                // Eine weitere Fassung hat eigene Nummern fuer dieselben Folgen.
                val first = (q.queryParameter("series_id")!!.toInt() - 3).coerceAtLeast(0) * 1000
                for (s in 1..2) put("$s", JSONArray((1..6).map { n ->
                    JSONObject().put("id", "${first + s * 100 + n}").put("episode_num", n).put("season", s).put("container_extension", "mp4")
                        .put("title", "Les Vampires - S0${s}E0$n - ${(if (english) listOf("The Head", "The Ring", "The Red Book", "The Ghost", "The Escape", "Eyes") else listOf("Der Kopf", "Der Ring", "Das rote Buch", "Das Gespenst", "Die Flucht", "Augen"))[n - 1]}")
                        .put("info", JSONObject().put("duration_secs", 2400).put("movie_image", "$base/img/e/${s * 100 + n}.png"))
                }))
            }))
            else -> json(JSONArray())
        }
    }

    private fun tmdb(path: String, r: RecordedRequest): MockResponse {
        if (!tmdbKeyOk) return MockResponse(code = 401, body = "{}")
        val language = r.url.queryParameter("language").orEmpty()
        tmdbLanguages += "$path $language ${r.url.queryParameter("include_image_language")}"
        return when {
            path.startsWith("trending/") -> json(JSONObject().put("results", JSONArray(trends(path, r.url.queryParameter("page")))))
            path == "configuration" -> json(JSONObject())
            path == "search/movie" && r.url.queryParameter("query") == "Faust" ->
                json(JSONObject("""{"results":[{"id":1,"title":"Faust","release_date":"1994-01-01"},{"id":10728,"title":"Faust","release_date":"1926-10-14"}]}"""))
            path == "search/movie" -> json(JSONObject("""{"results":[{"id":5,"title":"Etwas ganz anderes","release_date":"1926-01-01"}]}"""))
            path == "movie/19" && language == "en-US" -> json(film("Metropolis", 1927, 153, "Science Fiction", "In the city of the future, the rich live in towers of light while workers keep the machines running far below. Freder, the ruler's son, follows a stranger down and sees what his world is built on."))
            path == "movie/19" -> json(film("Metropolis", 1927, 153, "Science-Fiction", "In der Stadt der Zukunft leben die Reichen in Türmen aus Licht, tief darunter halten Arbeiter die Maschinen am Laufen. Freder, der Sohn des Herrschers, folgt einer Unbekannten hinab und sieht, worauf seine Welt gebaut ist."))
            path == "movie/653" -> json(film("Nosferatu", 1922, 94, "Horror", "Ein junger Makler reist in die Karpaten, um einem Grafen ein Haus zu verkaufen."))
            path == "movie/10728" -> json(film("Faust", 1926, 107, "Drama", "Mephisto wettet um die Seele eines Gelehrten."))
            else -> MockResponse(code = 404)
        }
    }

    /** Mischt Fremdes darunter: falsches Jahr, Unbekanntes und Doppeltes duerfen nicht erscheinen. */
    private fun trends(path: String, page: String?): List<JSONObject> {
        fun t(id: Int, name: String, year: Int) = JSONObject().put("id", id).put("title", name).put("release_date", "$year-05-05")
        if ("tv" in path) return if (page == "1") listOf(t(901, "Unbekannte Serie", 2026), t(902, "Fantômas", 1913), t(903, "Judex", 1963)) else emptyList()
        return when (page) {
            "1" -> listOf(t(800, "Gibt es hier nicht", 2026), t(653, "Nosferatu - Eine Symphonie des Grauens", 1922), t(801, "Faust", 1994), t(802, "Faust", 1926), t(19, "Metropolis", 1927), t(802, "Faust", 1926))
            "2" -> listOf(t(803, "Der General", 1926), t(804, "Die Reise zum Mond", 1902), t(805, "Sherlock Jr.", 1924), t(806, "Frau im Mond", 1929), t(811, "Woman in the Moon", 1929))
            "3" -> listOf(t(807, "Der Golem", 1920), t(808, "Safety Last!", 1923), t(809, "Der müde Tod", 1921), t(810, "Die Nibelungen", 1924))
            else -> emptyList()
        }
    }

    private fun film(name: String, year: Int, minutes: Int, genre: String, plot: String) = JSONObject()
        .put("title", name).put("release_date", "$year-01-10").put("runtime", minutes).put("overview", plot)
        .put("vote_average", 8.13).put("vote_count", 2500).put("backdrop_path", "/b-$name.png").put("poster_path", "/p-$name.png")
        .put("genres", JSONArray(listOf(JSONObject().put("name", genre), JSONObject().put("name", "Drama"))))
        .put("images", JSONObject().put("logos", JSONArray(listOf(
            JSONObject().put("file_path", "/l-falsch.svg").put("iso_639_1", "de"), JSONObject().put("file_path", "/l-$name.png").put("iso_639_1", "en"),
        ))))
        .put("credits", JSONObject().put("cast", JSONArray(listOf("Brigitte Helm" to "Maria", "Alfred Abel" to "Joh Fredersen", "Gustav Fröhlich" to "Freder", "Rudolf Klein-Rogge" to "Rotwang", "Heinrich George" to "Grot").mapIndexed { i, (n, c) ->
            JSONObject().put("name", n).put("character", c).put("profile_path", if (i < 3) "/c-$i.png" else JSONObject.NULL)
        })))

    /** Gemalte Beispielbilder aus tools/web/art.js. Wofuer es keins gibt, das zeichnet [picture]. */
    private fun painted(path: String): File? {
        val name = path.substringAfterLast('/').removeSuffix(".png")
        val poster = "/p/" in path || name.startsWith("p-")
        val id = when {
            "/e/" in path -> listOf(20, 21, 6, 9, 4, 12)[(name.toInt() % 100 - 1).mod(6)]
            "/b/" in path || "/p/" in path -> name.toInt()
            else -> mapOf("Metropolis" to 1, "Nosferatu" to 2, "Faust" to 7)[name.substring(minOf(2, name.length))]?.takeIf { poster || name.startsWith("b-") }
        } ?: return null
        val names = if (poster) listOf("p-$id", if (english) "p-$id-en" else "p-$id-de") else listOf("b-$id")
        return names.map { File("src/test/art/$it.jpg") }.firstOrNull { it.exists() }
    }

    private fun picture(path: String): MockResponse {
        painted(path)?.let { return MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(it.readBytes())).build() }
        val name = path.substringAfterLast('/')
        val (w, h) = when {
            "/w500/" in path -> 500 to 150
            "/logo/" in path -> 300 to 120
            "/p/" in path || "/p-" in path -> 216 to 324
            "/c-" in path -> 185 to 185
            else -> 960 to 540
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        if ("/w500/" in path) {
            val text = name.substringAfter('-').substringBefore('.').uppercase()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 82f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); letterSpacing = .04f }
            paint.textSize *= minOf(1f, (w - 8) / paint.measureText(text))
            c.drawText(text, 0f, 120f, paint)
        } else {
            val hue = (name.hashCode() and 0xffff) % 360f
            fun tone(dh: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf((hue + dh) % 360, s, v))
            c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, w * .6f, h.toFloat(), tone(0f, .5f, .55f), tone(50f, .7f, .12f), Shader.TileMode.CLAMP) })
            c.drawCircle(w * .7f, h * .32f, w * .3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(w * .66f, h * .28f, w * .34f, tone(20f, .25f, .98f), tone(35f, .6f, .5f), Shader.TileMode.CLAMP)
            })
            for (i in 0..5) c.drawRect(w * (i / 6f), h * (.62f + (i * 37 % 5) * .05f), w * ((i + .8f) / 6f), h.toFloat(), Paint().apply { color = tone(200f, .5f, .16f + i * .02f) })
        }
        val out = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return MockResponse.Builder().addHeader("Content-Type", "image/png").body(Buffer().write(out.toByteArray())).build()
    }
}

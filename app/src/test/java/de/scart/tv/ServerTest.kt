package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import de.scart.tv.data.DavAuth
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.Playable
import de.scart.tv.data.SERVER_MOVIE
import de.scart.tv.data.SERVER_SERIES
import de.scart.tv.data.ServerAccount
import de.scart.tv.data.ServerKind
import de.scart.tv.data.MediaServer
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.SyncState
import de.scart.tv.data.Watching
import de.scart.tv.net.Route
import de.scart.tv.ui.Screen
import java.time.Instant
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Antwortet wie Jellyfin 12.4, Emby 4.10 und Plex 1.43. Die Formen stammen von echten Servern. */
class FakeMedia(val kind: ServerKind, val number: String = "eins") : AutoCloseable {
    class Item(val id: String, val name: String, val year: Int?, val season: Int = 0, val index: Int = 0) {
        var position = 0L
        var played = false
        var at = 0L
    }

    private val plex = kind == ServerKind.Plex
    val films = listOf(Item("11", if (kind == ServerKind.Jellyfin) "Metropolis (1927)" else "Metropolis", 1927), Item("12", "Nosferatu", null))
    val parts = listOf(
        Item("31", "Les Vampires (1915) - S01E01", null, 1, 1), Item("32", if (plex) "Episode 2" else "Der Ring", null, 1, 2), Item("33", "Teil 3 - Das Buch", null, 1, 3), Item("34", "Folge 1", null, 2, 1),
    )
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var token = "schluessel"
    /** Wann der Code auf plex.tv eingegeben ist. */
    var claimed = false
    var servers = 1
    var clock = 1_800_000_000_000L
    val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        start()
    }
    val base get() = server.url("/")
    override fun close() = server.close()

    private fun json(text: Any) = MockResponse(code = 200, body = "$text")
    private fun item(i: Item): JSONObject = if (plex) JSONObject().put("ratingKey", i.id).put("title", i.name).put("duration", LONG).put("thumb", "/library/metadata/${i.id}/thumb/1")
        .put("Media", JSONArray().put(JSONObject().put("Part", JSONArray().put(JSONObject().put("key", "/library/parts/${i.id}/file.mkv")))))
        .apply {
            i.year?.let { put("year", it) }
            if (i.index > 0) put("type", "episode").put("grandparentRatingKey", "20").put("parentIndex", i.season).put("index", i.index)
            else put("type", "movie").put("addedAt", 1_790_000_000L).put("Guid", JSONArray().put(JSONObject().put("id", "imdb://tt0017136")).put(JSONObject().put("id", "tmdb://19")))
            if (i.position > 0) put("viewOffset", i.position)
            if (i.played) put("viewCount", 1)
            if (i.at > 0) put("lastViewedAt", i.at / 1000)
        }
    else JSONObject().put("Id", i.id).put("Name", i.name).put("RunTimeTicks", LONG * 10_000).put("ImageTags", JSONObject().put("Primary", "x")).put("BackdropImageTags", JSONArray())
        .put("UserData", JSONObject().put("PlaybackPositionTicks", i.position * 10_000).put("Played", i.played).apply { if (i.at > 0) put("LastPlayedDate", Instant.ofEpochMilli(i.at).toString()) })
        .apply {
            i.year?.let { put("ProductionYear", it) }
            if (i.index > 0) put("Type", "Episode").put("SeriesId", "20").put("ParentIndexNumber", i.season).put("IndexNumber", i.index)
            else put("Type", "Movie").put("DateCreated", "2026-12-29T20:23:01.0197092Z").put("ProviderIds", JSONObject().put("Tmdb", "19")).put("Genres", JSONArray(listOf("Drama", "Sci-Fi")))
        }

    private fun list(all: List<JSONObject>) = json(if (plex) JSONObject().put("MediaContainer", JSONObject().put("Metadata", JSONArray(all))) else JSONObject().put("Items", JSONArray(all)).put("TotalRecordCount", all.size))
    private fun find(id: String?) = (films + parts).first { it.id == id }
    private fun Item.stop(ms: Long) {
        at = clock
        if (ms >= LONG * .9) { played = true; position = 0 } else position = ms
    }

    private fun answer(r: RecordedRequest): MockResponse {
        val path = r.url.encodedPath
        seen += "${r.method} $path"
        val q = r.url::queryParameter
        if (path == "/api/v2/pins" && r.method == "POST") return json("""{"id":77,"code":"AB12","authToken":null}""")
        if (path == "/api/v2/pins/77") return json("""{"id":77,"code":"AB12","authToken":${if (claimed) "\"konto\"" else "null"}}""")
        if (path == "/api/v2/resources") return if (q("X-Plex-Token") != "konto") MockResponse(code = 401) else json(JSONArray((1..servers).map { n ->
            JSONObject().put("name", "Keller $n").put("provides", "server").put("clientIdentifier", if (n == 1) number else "anderer").put("accessToken", token).put("connections", JSONArray()
                .put(JSONObject().put("uri", "http://127.0.0.1:9/").put("local", true).put("relay", false).put("address", "127.0.0.1").put("port", 9))
                .put(JSONObject().put("uri", base.toString()).put("local", false).put("relay", false).put("address", "x").put("port", 1)))
        } + JSONObject().put("name", "Handy").put("provides", "client,player")))
        if (path == "/identity") return json("""{"MediaContainer":{"machineIdentifier":"$number"}}""")
        if (path == "/Users/AuthenticateByName") {
            val body = JSONObject(r.body!!.utf8())
            if ("DeviceId=" !in r.headers["Authorization"].orEmpty() || body.getString("Username") != "ich" || body.getString("Pw") != "geheim2") return MockResponse(code = 401)
            return json("""{"User":{"Id":"u1"},"AccessToken":"$token","ServerId":"$number"}""")
        }
        val right = if (plex) q("X-Plex-Token") == token else "Token=\"$token\"" in r.headers["Authorization"].orEmpty()
        if (!right) return MockResponse(code = 401)
        val series = if (plex) JSONObject().put("ratingKey", "20").put("type", "show").put("title", "Les Vampires").put("year", 1915) else JSONObject().put("Id", "20").put("Type", "Series").put("Name", "Les Vampires").put("ProductionYear", 1915)
        val recent = parts.filter { it.at > 0 }.sortedByDescending { it.at }.map(::item)
        return when {
            path == "/library/sections" -> json("""{"MediaContainer":{"Directory":[{"key":"1","type":"movie"},{"key":"2","type":"show"},{"key":"3","type":"artist"}]}}""")
            path == "/library/sections/1/all" -> list(films.map(::item))
            path == "/library/sections/2/all" -> list(if (q("type") == "4") recent else listOf(series))
            path == "/library/metadata/20/allLeaves" || path == "/Shows/20/Episodes" ->
                list(parts.map(::item) + if (plex) emptyList() else listOf(item(Item("99", "Fehlt", null, 2, 2)).put("LocationType", "Virtual")))
            path == "/:/timeline" -> json("{}").also { find(q("ratingKey")).stop(q("time")!!.toLong()) }
            path == "/:/scrobble" -> json("").also { find(q("key")).apply { played = true; position = 0; at = clock } }
            path == "/:/unscrobble" -> json("").also { find(q("key")).apply { played = false; position = 0; at = 0 } }
            path == "/Users/u1/Items/Resume" -> list(recent.filter { it.getJSONObject("UserData").getLong("PlaybackPositionTicks") > 0 })
            path == "/Users/u1/Items" -> list(if (q("IncludeItemTypes") == "Episode") recent.filter { it.getJSONObject("UserData").getBoolean("Played") } else if (q("Limit") == "0") emptyList() else listOf(series) + films.map(::item))
            path.startsWith("/Sessions/Playing") -> {
                val b = JSONObject(r.body!!.utf8())
                // Emby lehnt Meldungen ohne Sitzung ab.
                if (path != "/Sessions/Playing/Stopped" && !b.has("PlaySessionId")) return MockResponse(code = 400)
                if (path != "/Sessions/Playing") find(b.getString("ItemId")).stop(b.getLong("PositionTicks") / 10_000)
                MockResponse(code = 204)
            }
            path.startsWith("/Users/u1/PlayedItems/") -> json("{}").also { find(path.substringAfterLast('/')).apply { played = r.method == "POST"; position = 0; at = if (played) clock else 0 } }
            else -> MockResponse(code = 404)
        }
    }

    companion object { const val LONG = 1_200_000L }
}

suspend fun Fake.join(media: FakeMedia) {
    val own = library.server
    val v = own.version.value
    if (media.kind == ServerKind.Plex) own.connect(ServerAccount(ServerKind.Plex, media.base, media.token, "", media.number, library.prefs.serverDevice(), "konto"))
    else own.signIn(media.kind, media.base, "ich", "geheim2")
    withTimeout(10_000) { own.version.first { it >= v + 2 } }
    withTimeout(10_000) { own.sync.first { it == SyncState.Idle } }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class ServerTest {
    private fun each(block: suspend (Fake, FakeMedia) -> Unit) = ServerKind.entries.forEach { kind ->
        FakeMedia(kind).use { media -> Fake().use { fake -> runBlocking { try { fake.connected(); block(fake, media) } catch (e: Throwable) { throw AssertionError("$kind: ${e.message}", e) } } } }
    }
    private suspend fun Fake.going() = library.dao.continueWatching().first().map { it.progress.key.takeLast(3) + "@" + it.progress.position / 1000 }
    private suspend fun Fake.again() {
        val v = library.server.version.value
        library.server.refresh()
        withTimeout(10_000) { library.server.version.first { it > v } }
        withTimeout(10_000) { library.server.sync.first { it == SyncState.Idle } }
    }

    @Test fun sammlungFolgenUndAdressen() = each { fake, media ->
        fake.join(media)
        val lib = fake.library
        val films = lib.dao.newest(SERVER_MOVIE, 50, 0).sortedBy { it.name }
        assertEquals("ohne Jahr im Namen", listOf("Metropolis" to 1927, "Nosferatu" to null), films.map { it.name to it.year })
        assertEquals("genaue Zuordnung zu TMDB", 19, films[0].tmdbId)
        val show = lib.dao.newest(SERVER_SERIES, 50, 0).single()
        assertTrue(show.series && show.served && show.own)
        val eps = lib.loadEpisodes(show)
        assertEquals("fehlende Folgen und Dateinamen zaehlen nicht", listOf("1/1 Folge 1", if (media.kind == ServerKind.Plex) "1/2 Folge 2" else "1/2 Der Ring", "1/3 Teil 3 - Das Buch", "2/1 Folge 1"), eps.map { "${it.season}/${it.number} ${it.label}" })
        val url = lib.url(Playable(films[0], null))
        assertTrue(url, url.startsWith(media.base.toString()))
        assertFalse("der Schluessel steht nicht in der Adresse", media.token in url || media.token in films[0].poster!! || films[0].path.startsWith("http"))
        val raw = fake.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse("verschluesselt gespeichert", media.token in raw)
        assertEquals("die Quelle bleibt", 12, lib.dao.counts().first { it.kind == 0 }.count)
        assertEquals(listOf("Metropolis"), lib.search("metrop").map { it.name }.distinct())
        lib.server.setOn(false)
        assertThrows(SourceException::class.java) { lib.url(Playable(films[0], null)) }
        assertTrue(lib.dao.newest(SERVER_MOVIE, 1, 0).isEmpty())
    }

    @Test fun derSchluesselGehtNurAnDenServer() = each { fake, media ->
        MockWebServer().use { other ->
            other.start()
            fake.join(media)
            other.enqueue(MockResponse(body = "x"))
            fake.http.newCall(Request.Builder().url(other.url("/Videos/11/stream")).build()).execute().close()
            val r = other.takeRequest()
            assertNull(r.headers["Authorization"])
            assertNull(r.url.queryParameter("X-Plex-Token"))
            // Umleitung auf einen Dritten.
            val lost = fake.library.server.state.value.account as ServerAccount
            MockWebServer().use { store ->
                store.start()
                store.enqueue(MockResponse.Builder().code(302).addHeader("Location", other.url("/ziel.mkv").toString()).build())
                other.enqueue(MockResponse(body = "x"))
                val moved = lost.copy(base = store.url("/"))
                fake.http.newCall(moved.sign(Request.Builder().url(store.url("/film")).build())).execute().close()
                val at = store.takeRequest()
                assertTrue("Gegenprobe", media.token in at.headers["Authorization"].orEmpty() + at.url)
                val end = other.takeRequest()
                assertFalse(media.token in end.headers.toString() + end.url)
            }
            assertFalse(media.token in lost.toString())
        }
    }

    @Test fun standGehtHinUndHer() = each { fake, media ->
        fake.join(media)
        val lib = fake.library
        val show = lib.dao.newest(SERVER_SERIES, 1, 0).single()
        val eps = lib.loadEpisodes(show)
        val p = Playable(show, eps[1])
        // Hier geschaut: Der Server weiss es.
        lib.report(p, 0, FakeMedia.LONG, Watching.Start, "a")
        lib.report(p, 400_000, FakeMedia.LONG, Watching.Stop, "a")
        assertEquals(400_000L, media.parts[1].position)
        // Am Handy weitergeschaut und den Film angefangen.
        media.parts[1].apply { position = 700_000; at = fake.time + 60_000 }
        media.films[0].apply { position = 300_000; at = fake.time + 120_000 }
        fake.again()
        assertEquals(listOf("m11@300", "e32@700"), fake.going())
        // Dort zu Ende gesehen: Hier rueckt die naechste Folge nach.
        media.parts[1].apply { position = 0; played = true; at = fake.time + 180_000 }
        fake.again()
        assertEquals(listOf("e33@0", "m11@300"), fake.going())
        // Was hier spaeter lief, ueberschreibt ein alter Stand vom Server nicht.
        fake.time += 600_000
        lib.saveProgress(Playable(lib.dao.newest(SERVER_MOVIE, 9, 0).first { it.name == "Metropolis" }, null), 900_000, FakeMedia.LONG)
        fake.again()
        assertEquals("m11@900", fake.going().first())
        // Von Hand gesetzt, und aus der Reihe genommen: Beides gilt auch dort, sonst kaeme es wieder.
        lib.setWatched(show, listOf(eps[2]), true)
        assertTrue(media.parts[2].played)
        lib.leave(lib.dao.newest(SERVER_MOVIE, 9, 0).first { it.name == "Metropolis" })
        assertEquals(0L, media.films[0].position)
        fake.again()
        assertEquals(listOf("e34@0"), fake.going())
    }

    @Test fun nurEinProfilGleichtAb() = each { fake, media ->
        fake.join(media)
        val lib = fake.library
        val other = lib.profiles.add(kids = false)
        lib.profiles.activate(other.id)
        media.films[0].apply { position = 300_000; at = fake.time + 60_000 }
        fake.again()
        assertEquals("das andere Profil bekommt nichts", emptyList<String>(), fake.going())
        media.seen.clear()
        lib.report(Playable(lib.dao.newest(SERVER_MOVIE, 9, 0)[0], null), 100_000, FakeMedia.LONG, Watching.Stop, "b")
        assertEquals("und verraet nichts", emptyList<String>(), media.seen)
    }

    @Test fun andererServerAndereTitel() = runBlocking {
        Fake().use { fake ->
            FakeMedia(ServerKind.Emby, "eins").use { a -> FakeMedia(ServerKind.Emby, "zwei").use { b ->
                fake.join(a)
                val first = fake.library.dao.newest(SERVER_MOVIE, 9, 0).first { it.name == "Metropolis" }
                fake.library.saveProgress(Playable(first, null), 600_000, FakeMedia.LONG)
                fake.join(b)
                val second = fake.library.dao.newest(SERVER_MOVIE, 9, 0).first { it.name == "Metropolis" }
                assertNotEquals("dieselbe Nummer, aber ein anderer Server", first.key, second.key)
                assertNull(fake.library.dao.progress(second.key))
                val device = fake.library.prefs.serverDevice()
                assertTrue(device.matches(Regex("[0-9a-f]{16}")))
                fake.library.signOut()
                assertNull(fake.library.prefs.storage(Storage.Server).account)
                assertNotEquals("nach dem Abmelden eine neue Zufallszahl", device, fake.library.prefs.serverDevice())
            } }
        }
    }

    @Test fun meldungenDieWeiterhelfen() = runBlocking {
        Fake().use { fake -> FakeMedia(ServerKind.Jellyfin).use { media ->
            val own = fake.library.server
            fun fails(block: suspend () -> Unit) = assertThrows(SourceException::class.java) { runBlocking { block() } }.message
            assertEquals("Benutzername oder Passwort ist falsch.", fails { own.signIn(ServerKind.Jellyfin, media.base, "ich", "falsch") })
            assertEquals("Unter dieser Adresse gibt es keinen Server mit Emby.", fails { own.signIn(ServerKind.Emby, fake.server.url("/"), "ich", "x") })
            assertEquals("Jellyfin ist nicht erreichbar. Läuft der Server, und ist er im selben Netz?", fails { own.signIn(ServerKind.Jellyfin, "http://127.0.0.1:9/".toHttpUrl(), "ich", "x") })
            assertFalse(own.state.value.visible)
            fake.join(media)
            media.token = "neu"
            // refresh() taete nichts, solange das Laden vom Verbinden noch auslaeuft.
            own.reload()
            withTimeout(10_000) { own.sync.first { it is SyncState.Failed } }
            assertTrue((own.sync.value as SyncState.Failed).message.startsWith("Jellyfin nimmt diese Anmeldung nicht mehr an"))
            assertEquals("eine Stoerung loescht nichts", 2, fake.library.dao.newest(SERVER_MOVIE, 9, 0).size)
        } }
    }

    @Test fun plexFindetSeinenServerWieder() = runBlocking<Unit> {
        Fake().use { fake -> FakeMedia(ServerKind.Plex).use { media ->
            fake.library.server.plexSite = media.base
            val login = fake.library.server.plex()
            val (id, code) = login.code()
            assertEquals("AB12", code)
            assertNull("noch nicht eingegeben", login.token(id))
            media.claimed = true
            val found = login.servers(login.token(id)!!).single()
            val account = login.reach(found, "konto")
            assertEquals("die erste Adresse antwortet nicht, die zweite schon", media.base, account.base)
            // Der Router hat dem Server eine neue Adresse gegeben.
            fake.library.server.connect(account)
            withTimeout(10_000) { fake.library.server.version.first { it >= 2 } }
            withTimeout(10_000) { fake.library.server.sync.first { it == SyncState.Idle } }
            prefsMove(fake, account.copy(base = "http://127.0.0.1:9/".toHttpUrl()))
        } }
    }

    private suspend fun prefsMove(fake: Fake, old: ServerAccount) {
        fake.library.prefs.storage(Storage.Server).account = old
        // Mit eigener Verbindung: Hier liegen plex.tv und der Server auf demselben Rechner, sonst nie.
        val auth = DavAuth()
        val again = OwnMedia(Storage.Server, fake.library, fake.db, OkHttpClient.Builder().addInterceptor(auth).build(), auth, fake.library.prefs, fake.scope) { fake.time }
        again.plexSite = fake.library.server.plexSite
        again.refresh()
        withTimeout(20_000) { again.sync.first { it is SyncState.Running } }
        withTimeout(20_000) { again.sync.first { it !is SyncState.Running } }
        assertEquals(SyncState.Idle, again.sync.value)
        assertEquals(fake.library.server.plexSite, again.state.value.account!!.base)
        assertEquals("auch gespeichert", fake.library.server.plexSite, fake.library.prefs.storage(Storage.Server).account!!.base)
    }

    /** Kill-Switch: Ohne VPN erfaehrt der Server nichts, auch nicht, was gerade laeuft. */
    @Test fun ohneVpnErfaehrtDerServerNichts() = each { fake, media ->
        fake.join(media)
        val lib = fake.library
        val film = lib.dao.newest(SERVER_MOVIE, 9, 0).first()
        val show = lib.dao.newest(SERVER_SERIES, 9, 0).first()
        suspend fun everything() {
            lib.report(Playable(film, null), 300_000, 1_200_000, Watching.Playing, "a")
            lib.setWatched(film, emptyList(), true)
            runCatching { lib.loadEpisodes(show) }
            lib.server.refresh()
            withTimeout(10_000) { lib.server.sync.first { it !is SyncState.Running } }
            lib.server.plexSite = media.base
            runCatching { lib.server.plex().code() }
        }
        fake.guard.setRequired(true)
        media.seen.clear()
        everything()
        assertThrows(SourceException::class.java) { runBlocking { fake.join(media) } }
        assertEquals("nichts kommt an", emptyList<String>(), media.seen.toList())
        // Gegenprobe: Mit VPN geht dasselbe wieder, und zwar nur ueber dessen Weg.
        val route = CountingRoute()
        fake.guard.setRoute(route)
        everything()
        assertTrue("wieder da", media.seen.size > 3)
        assertTrue("ueber das VPN", route.sockets.get() > 0)
    }

    /** Steht das VPN, der Server aber im Heimnetz, liegt es am Kill-Switch. Das soll auch dastehen, und durchlassen darf er trotzdem nichts. */
    @Test fun killSwitchWirdAlsGrundGenannt() = each { fake, media ->
        fun fails(block: suspend () -> Unit) = assertThrows(SourceException::class.java) { runBlocking { block() } }.message!!
        fun blocked(name: String) = tr(R.string.server_blocked, name)
        val name = media.kind.name
        fake.join(media)
        val away = object : Route {
            val tried = AtomicInteger()
            // Ueber ein VPN fuehrt kein Weg ins Heimnetz.
            override fun socket() = object : java.net.Socket() {
                override fun connect(to: java.net.SocketAddress, timeout: Int) { tried.incrementAndGet(); throw java.net.ConnectException("Netz nicht erreichbar") }
            }
            override fun lookup(host: String) = if (host == "localhost") listOf(java.net.InetAddress.getLoopbackAddress()) else throw java.net.UnknownHostException(host)
        }
        fake.guard.setRequired(true)
        fake.guard.setRoute(away)
        media.seen.clear()
        val account = fake.library.server.state.value.account as ServerAccount
        assertEquals(blocked(name), fails { MediaServer(fake.http, account).check() })
        assertEquals("auch beim Aktualisieren", blocked(name), fake.library.server.run {
            reload()
            withTimeout(20_000) { (sync.first { it is SyncState.Failed } as SyncState.Failed).message }
        })
        assertEquals("ein Name im Heimnetz", blocked(name), fails { MediaServer(fake.http, account.copy(base = "http://nas.fritz.box:8096/".toHttpUrl())).check() })
        assertTrue("nur ueber den Weg des VPN versucht", away.tried.get() > 0)
        assertEquals("nichts kommt am Kill-Switch vorbei", emptyList<String>(), media.seen.toList())
        assertEquals("ein Server im Internet ist wirklich nicht erreichbar", tr(R.string.server_down, name), fails { MediaServer(fake.http, account.copy(base = "http://film.example.com/".toHttpUrl())).check() })
        for ((language, words) in listOf("de" to "Kill-Switch", "en" to "kill switch")) {
            Language.use(fake.context, language)
            assertTrue(fails { MediaServer(fake.http, account).check() }.let { it.startsWith(name) && words in it })
        }
        Language.use(fake.context, "de")
        // Ohne VPN bleibt es bei der bisherigen Meldung, ohne Kill-Switch auch.
        fake.guard.setRoute(null)
        assertEquals(tr(R.string.no_vpn), fails { MediaServer(fake.http, account).check() })
        fake.guard.setRequired(false)
        assertEquals(tr(R.string.server_down, name), fails { MediaServer(fake.http, account.copy(base = "http://127.0.0.1:9/".toHttpUrl())).check() })
        MediaServer(fake.http, account).check()
    }

    @Test fun adressenWieManSieTippt() {
        fun at(s: String) = ServerAccount.address(s)?.toString()
        assertEquals("http://192.168.0.10:8096/", at("192.168.0.10"))
        assertEquals("http://nas:8920/", at(" nas:8920 "))
        assertEquals("http://nas.fritz.box:8096/", at("nas.fritz.box"))
        assertEquals("aus dem Browser kopiert", "http://192.168.0.10:8096/", at("http://192.168.0.10:8096/web/index.html#!/home"))
        assertEquals("draussen nur verschluesselt", "https://film.beispiel.de/", at("film.beispiel.de"))
        assertEquals("https://beispiel.de/jellyfin/", at("beispiel.de/jellyfin/"))
        assertEquals("http://beispiel.de:8096/", at("http://beispiel.de:8096"))
        assertEquals("https://172.40.1.1/", at("172.40.1.1"))
        assertNull(at("  "))
        assertEquals(listOf("", "", "Der Fund", "Teil 1 - Anfang"), listOf("Folge 4", "Serie - S01E03", "Serie - S01E03 - Der Fund", "Teil 1 - Anfang").map { MediaServer.name(it) })
    }
}

class ServerScreenTest : UiBase() {
    private val media = FakeMedia(ServerKind.Jellyfin)
    private val plex = FakeMedia(ServerKind.Plex)
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @After fun closeMedia() {
        media.close()
        plex.close()
    }

    private fun toServers() {
        runBlocking { fake.connected() }
        app.switch(Screen.OwnSetup)
        show()
        until("Seite") { focused == "Eigene Medien, aus" }
        press(UP)
        repeat(3) { if (focused != "Medienserver") press(RIGHT) }
        press(OK)
        until("Reiter") { shown("Jellyfin, Emby oder Plex") && focused == "Medienserver" }
        press(DOWN)
        assertEquals("Medienserver, aus", focused)
        press(OK)
        until("Formular") { shown("Benutzername") && shown("Verbinden") }
    }

    @Test fun jellyfinVerbindenUndSchauen() {
        toServers()
        shot("80-server-formular")
        rule.onNodeWithTag("Adresse").performTextReplacement(media.base.toString())
        rule.onNodeWithTag("Benutzername").performTextReplacement("ich")
        rule.onNodeWithTag("Passwort").performTextReplacement("geheim2")
        settle()
        repeat(6) { if (focused != "Verbinden") press(DOWN) }
        press(OK)
        until("verbunden") { shown("2 Filme  ·  1 Serien") }
        assertEquals("Jellyfin, an", focused)
        shot("81-server-verbunden")
        rule.runOnUiThread { app.switch(Screen.Server) }
        until("Bereich") { shown("Serien") && focused != "(kein Fokus)" }
        press(DOWN)
        until("Serie") { focused == "Les Vampires" }
        shot("82-server")
        press(OK)
        until("Serienseite") { focused == "Abspielen  S1 F1" }
        press(OK)
        until("spielt vom Server") { player.opened.lastOrNull()?.endsWith("/Videos/31/stream?static=true") == true && player.isPlaying }
        rule.runOnUiThread { player.move(600_000) }
        until("der Server erfaehrt es schon waehrenddessen") { media.parts[0].position == 600_000L }
        rule.runOnUiThread { player.move(660_000) }
        press(BACK, BACK)
        until("und am Ende genau") { media.parts[0].position == 660_000L && "POST /Sessions/Playing/Stopped" in media.seen }
    }

    @Test fun plexMitCode() {
        fake.library.server.plexSite = plex.base
        plex.servers = 2
        toServers()
        press(DOWN)
        repeat(3) { if (focused != "Plex") press(RIGHT) }
        press(OK)
        until("Plex") { shown("Mit Plex verbinden") && !shown("Benutzername") }
        press(DOWN, OK)
        until("Code") { shown("AB12") && focused == "Abbrechen" }
        shot("83-plex-code")
        plex.claimed = true
        until("Auswahl") { focused == "Keller 1" && shown("Keller 2") && !shown("Handy") }
        shot("84-plex-auswahl")
        press(OK)
        until("verbunden") { shown("2 Filme  ·  1 Serien") && focused == "Plex, an" }
    }

    @Test fun plexAbbrechenUndFehler() {
        fake.library.server.plexSite = "http://127.0.0.1:9/".toHttpUrl()
        toServers()
        press(DOWN)
        repeat(3) { if (focused != "Plex") press(RIGHT) }
        press(OK)
        until("Plex") { shown("Mit Plex verbinden") }
        press(DOWN, OK)
        until("erklaert") { shown("Plex ist nicht erreichbar") && focused == "Erneut versuchen" }
        fake.library.server.plexSite = plex.base
        press(OK)
        until("neuer Versuch") { shown("AB12") }
        press(BACK)
        until("zurueck") { !shown("AB12") && focused == "Medienserver, an" }
        assertEquals(Screen.OwnSetup, app.place.screen)
    }
}

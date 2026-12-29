package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.C
import de.scart.tv.data.DavAccount
import de.scart.tv.data.DEBRID_MOVIE
import de.scart.tv.data.DEBRID_SERIES
import de.scart.tv.data.DavAuth
import de.scart.tv.data.DavEntry
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.OWN_MOVIE
import de.scart.tv.data.OWN_SERIES
import de.scart.tv.data.OwnFile
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.OwnNames
import de.scart.tv.data.Playable
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.SyncState
import de.scart.tv.ui.Mode
import de.scart.tv.ui.RateMeter
import de.scart.tv.ui.Rates
import de.scart.tv.ui.Screen
import de.scart.tv.ui.Service
import java.util.Collections
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Kleiner WebDAV-Speicher unter /dav/ mit Anmeldung ich / geheim2. */
class FakeDav : AutoCloseable {
    val files = mutableListOf(
        "Filme/Metropolis.1927.German.1080p.BluRay.x264-GRP.mkv", "Filme/Metropolis (1927) 2160p/Metropolis (1927) 2160p.mkv",
        "Filme/Nosferatu (1922)/film.mkv", "Filme/Nosferatu (1922)/Sample/sample.mkv", "Filme/liesmich.txt",
        "Serien/Dark/Staffel 1/01 - Geheimnisse.mkv", "Serien/Dark/Staffel 1/02 - Lügen.mkv", "Serien/dark.s02e01.german.1080p.web.h264.mkv",
        "Privat/Urlaub/clip.mp4", "Privat/Feier/clip.mp4",
    )
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var broken = false
    val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        start()
    }
    val address get() = server.url("/dav").toString()
    val account get() = DavAccount.parse(address, "ich", "geheim2")!!

    override fun close() = server.close()

    private fun answer(r: RecordedRequest): MockResponse {
        seen += "${r.method} ${r.url.encodedPath}"
        if (r.headers["Authorization"] != Credentials.basic("ich", "geheim2", Charsets.UTF_8)) return MockResponse(code = 401)
        if (broken) return MockResponse(code = 500)
        if (r.method != "PROPFIND" || r.headers["Depth"] != "1") return MockResponse(code = 405)
        val at = r.url.pathSegments.drop(1).filter { it.isNotEmpty() }.joinToString("/")
        val under = files.filter { at.isEmpty() || it.startsWith("$at/") }.map { it.removePrefix(at).trimStart('/') }
        if (under.isEmpty() && at.isNotEmpty()) return MockResponse(code = 404)
        val children = under.map { it.substringBefore('/') to ('/' in it) }.distinct()
        fun row(name: String, folder: Boolean): String {
            val url = server.url("/dav/").newBuilder().apply { listOf(at, name).filter { it.isNotEmpty() }.forEach { addPathSegments(it) } }.build()
            val path = url.encodedPath + if (folder) "/" else ""
            // Mal nur der Pfad, mal eine ganze Adresse mit fremdem Namen, wie hinter einem Proxy.
            val href = if (folder) path else "http://innen:9000$path"
            return "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                (if (folder) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/><D:getcontentlength>${1000 + name.length}</D:getcontentlength>") +
                "<D:getlastmodified>Sat, 26 Dec 2026 10:00:00 GMT</D:getlastmodified></D:prop></D:propstat></D:response>"
        }
        val xml = """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">""" + row("", true) + children.joinToString("") { (n, f) -> row(n, f) } + "</D:multistatus>"
        return MockResponse(code = 207, body = xml)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class OwnTest {
    private val dav = FakeDav()
    private val fake = Fake()
    private val lib get() = fake.library
    private val dao get() = lib.dao

    @After fun close() {
        fake.close()
        dav.close()
    }

    @Test fun dateinamen() {
        fun film(name: String, year: Int?, tags: String = "") = OwnFile(name, year, null, null, null, tags)
        val cases = mapOf(
            "Filme/Dune.2021.German.DL.2160p.UHD.BluRay.x265-GRP.mkv" to film("Dune", 2021, "German DL 2160p UHD"),
            "Dune (2021)/film.mkv" to film("Dune", 2021),
            "Blade.Runner.2049.2017.1080p.mkv" to film("Blade Runner 2049", 2017, "1080p"),
            "Blade Runner 2049 1080p.mkv" to film("Blade Runner 2049", null, "1080p"),
            "1917.2019.1080p.mkv" to film("1917", 2019, "1080p"),
            "Dr. Seltsam (1964).mkv" to film("Dr. Seltsam", 1964),
            "The.German.Doctor.2013.mkv" to film("The German Doctor", 2013),
            "Urlaub 2019 Kroatien.mp4" to film("Urlaub 2019 Kroatien", null),
            "Dark.S01E03.Gestern.und.Heute.1080p.WEB-DL.mkv" to OwnFile("Dark", null, 1, 3, "Gestern und Heute", "1080p"),
            "Serien/Dark/Staffel 2/05 - Verloren.mkv" to OwnFile("Dark", null, 2, 5, "Verloren", ""),
            "The.Office.3x07.mkv" to OwnFile("The Office", null, 3, 7, null, ""),
            "dark.s01.german.1080p.web/dark.s01e01.german.1080p.web.h264.mkv" to OwnFile("Dark", null, 1, 1, null, "german 1080p"),
        )
        cases.forEach { (path, want) -> assertEquals(path, want, OwnNames.parse(path)) }
        assertTrue(OwnNames.isVideo("a/Film.MKV"))
        listOf("a/film.srt", "a/film", "a/film-sample.mkv", "a/Trailer.mp4").forEach { assertFalse(it, OwnNames.isVideo(it)) }
    }

    /** Nur der eigene Speicher darf die Zugangsdaten sehen. */
    @Test fun passwortGehtNurAnDenSpeicher() {
        val other = MockWebServer().apply { start() }
        val auth = DavAuth().apply { set(Storage.Own, dav.account) }
        val client = OkHttpClient.Builder().addInterceptor(auth).build()
        fun get(url: okhttp3.HttpUrl) = client.newCall(Request.Builder().url(url).build()).execute().close()
        try {
            other.enqueue(MockResponse(body = "x"))
            get(other.url("/dav/film.mkv"))
            assertNull("anderer Rechner", other.takeRequest().headers["Authorization"])
            assertFalse("anderer Ordner auf demselben", dav.account.covers(dav.server.url("/sonstwo/film.mkv")))
            assertFalse("kein Vertrauen in aehnliche Namen", dav.account.covers(dav.server.url("/davor/film.mkv")))
            assertTrue("Gegenprobe", dav.account.covers(dav.server.url("/dav/film.mkv")))

            // Umleitung des Speichers auf einen Dritten.
            val store = MockWebServer().apply { start() }
            auth[Storage.Own] = DavAccount.parse(store.url("/dav/").toString(), "ich", "geheim2")
            store.enqueue(MockResponse.Builder().code(302).addHeader("Location", other.url("/ziel.mkv").toString()).build())
            other.enqueue(MockResponse(body = "x"))
            get(store.url("/dav/film.mkv"))
            assertEquals("Gegenprobe: der Speicher bekommt sie", Credentials.basic("ich", "geheim2", Charsets.UTF_8), store.takeRequest().headers["Authorization"])
            assertNull(other.takeRequest().headers["Authorization"])
            store.close()
        } finally {
            other.close()
        }
        assertFalse("geheim2" in dav.account.toString())
    }

    private suspend fun connect() {
        lib.own.connect(dav.account)
        withTimeout(10_000) { lib.own.version.first { it >= 2 } }
        withTimeout(10_000) { lib.own.sync.first { it == SyncState.Idle } }
    }

    @Test fun eigeneMedienStehenGetrennt() = runBlocking {
        fake.connected()
        val before = dao.counts().associate { it.kind to it.count }
        assertFalse("aus, bis man es will", lib.own.state.value.visible)
        val beforeTmdb = fake.requests.count { it.startsWith("/tmdb/") }
        connect()
        assertEquals(beforeTmdb, fake.requests.count { it.startsWith("/tmdb/") })
        val counts = dao.counts().associate { it.kind to it.count }
        listOf(MOVIE, SERIES, LIVE).forEach { assertEquals("die Quelle bleibt unberuehrt", before[it], counts[it]) }
        assertEquals(
            "Kopien einmal, gleichnamige Videos ohne Jahr einzeln", listOf("Clip", "Clip", "Metropolis", "Nosferatu"),
            dao.newest(OWN_MOVIE, 50, 0).map { it.name }.sorted(),
        )
        assertTrue(dao.newest(MOVIE, 50, 0).none { it.own })
        val film = dao.newest(OWN_MOVIE, 50, 0).first { it.name == "Metropolis" }
        assertEquals(listOf("4K", "1080p, Deutsch").sorted(), lib.copies(film.key).map { it.label }.sorted())
        val url = lib.url(Playable(dao.newest(OWN_MOVIE, 50, 0).first { it.name == "Nosferatu" }, null))
        assertEquals("fester Rechner, egal was der Server angibt", dav.server.url("/dav/Filme/Nosferatu%20(1922)/film.mkv").toString(), url)
        assertFalse("Zugangsdaten stehen nicht in der Adresse", "geheim2" in url)
        assertTrue("Beiwerk wird nicht einmal geoeffnet", dav.seen.none { "Sample" in it })

        val dark = dao.newest(OWN_SERIES, 50, 0).single()
        assertEquals("Dark", dark.name)
        val episodes = lib.loadEpisodes(dark)
        assertEquals(listOf("1/1 Geheimnisse", "1/2 Lügen", "2/1 Folge 1"), episodes.map { "${it.season}/${it.number} ${it.label}" })
        assertEquals("in der Suche dabei", listOf("Dark"), lib.search("dark").map { it.name })
        val raw = fake.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse("Passwort verschluesselt gespeichert", "geheim2" in raw)
    }

    @Test fun ausschaltenNimmtAllesWegVerlaufBleibt() = runBlocking {
        fake.connected()
        connect()
        val dark = dao.newest(OWN_SERIES, 1, 0).single()
        lib.saveProgress(Playable(dark, lib.loadEpisodes(dark)[1]), 600_000, 3_000_000)
        lib.own.setOn(false)
        assertEquals(emptyList<Any>(), dao.newest(OWN_SERIES, 1, 0) + dao.newest(OWN_MOVIE, 1, 0) + dao.continueWatching().first())
        val asked = dav.seen.size
        lib.own.refresh()
        lib.own.refreshIfOld()
        Thread.sleep(200)
        assertEquals("ausgeschaltet keine Anfragen", asked, dav.seen.size)

        val v = lib.own.version.value
        lib.own.setOn(true)
        withTimeout(10_000) { lib.own.version.first { it > v } }
        assertEquals("ohne neue Anmeldung wieder da, samt Stand", 2, dao.continueWatching().first().single().progress.number)
        lib.own.forget()
        assertNull(lib.prefs.storage(Storage.Own).account)
    }

    @Test fun falscherZugangUndStoerung() = runBlocking {
        fake.connected()
        val wrong = DavAccount.parse(dav.address, "ich", "falsch")!!
        val e = assertThrows(SourceException::class.java) { runBlocking { lib.own.connect(wrong) } }
        assertEquals("Benutzername oder Passwort ist falsch.", e.message)
        assertNull(lib.prefs.storage(Storage.Own).account)
        assertFalse(lib.own.state.value.visible)

        connect()
        val before = dao.newest(OWN_MOVIE, 50, 0).size
        dav.broken = true
        lib.own.refresh()
        withTimeout(10_000) { lib.own.sync.first { it is SyncState.Failed } }
        assertEquals("eine Stoerung loescht nichts", before, dao.newest(OWN_MOVIE, 50, 0).size)
    }

    @Test fun keinWebdavWirdErklaert() = runBlocking {
        fake.connected()
        val web = MockWebServer().apply { start() }
        web.enqueue(MockResponse(body = "<html>Hallo</html>"))
        val e = assertThrows(SourceException::class.java) { runBlocking { lib.own.connect(DavAccount.parse(web.url("/").toString(), "", "")!!) } }
        assertEquals("Unter dieser Adresse gibt es kein WebDAV.", e.message)
        web.close()
    }

    private suspend fun connect(own: OwnMedia, account: DavAccount) {
        val v = own.version.value
        own.connect(account)
        // Einmal geleert, einmal gefuellt.
        withTimeout(10_000) { own.version.first { it >= v + 2 } }
        withTimeout(10_000) { own.sync.first { it == SyncState.Idle } }
    }

    /** Real-Debrid und der eigene Speicher laufen nebeneinander, keiner raeumt beim anderen auf. */
    @Test fun realDebridStehtDaneben() = runBlocking {
        FakeDav().use { cloud ->
            fake.connected()
            cloud.files.clear()
            cloud.files += listOf(
                "links/Metropolis.1927.1080p.mkv", "torrents/Metropolis.1927.1080p/Metropolis.1927.1080p.mkv",
                "torrents/Dark.S01.1080p/Dark.S01E01.1080p.mkv",
            )
            connect(lib.own, dav.account)
            connect(lib.debrid, cloud.account)
            assertEquals("aus zwei Ordnern nur einmal", listOf("Metropolis"), dao.newest(DEBRID_MOVIE, 50, 0).map { it.name })
            val film = dao.newest(DEBRID_MOVIE, 50, 0).single()
            assertTrue(film.own)
            assertEquals("keine Kopie aus dem anderen Speicher", 1, lib.copies(film.key).size)
            assertTrue(lib.url(Playable(film, null)).startsWith(cloud.server.url("/dav/torrents/").toString()))
            val dark = dao.newest(DEBRID_SERIES, 50, 0).single()
            assertTrue(dark.series)
            assertEquals(1, lib.loadEpisodes(dark).size)
            assertEquals("dieselbe Serie im anderen Speicher behaelt ihre Folgen", 3, lib.loadEpisodes(dao.newest(OWN_SERIES, 50, 0).single()).size)

            val mine = dao.newest(OWN_MOVIE, 50, 0).size
            lib.debrid.setOn(false)
            assertEquals(emptyList<Any>(), dao.newest(DEBRID_MOVIE, 1, 0) + dao.newest(DEBRID_SERIES, 1, 0))
            assertEquals(mine, dao.newest(OWN_MOVIE, 50, 0).size)
            assertTrue(lib.own.state.value.visible)
            lib.signOut()
            Storage.entries.forEach { assertNull(lib.prefs.storage(it).account) }
        }
    }

    @Test fun jederSpeicherBekommtNurSeineAnmeldung() {
        val servers = List(2) { MockWebServer().apply { start() } }
        val auth = DavAuth()
        Storage.entries.zip(servers).forEach { (s, web) -> auth[s] = DavAccount.parse(web.url("/").toString(), s.name, "wort") }
        val client = OkHttpClient.Builder().addInterceptor(auth).build()
        fun asked(web: MockWebServer): String? {
            web.enqueue(MockResponse(body = "x"))
            client.newCall(Request.Builder().url(web.url("/film.mkv")).build()).execute().close()
            return web.takeRequest().headers["Authorization"]
        }
        Storage.entries.zip(servers).forEach { (s, web) -> assertEquals(Credentials.basic(s.name, "wort", Charsets.UTF_8), asked(web)) }
        auth[Storage.Debrid] = null
        assertNull("abgeschaltet geht nichts mehr hinaus", asked(servers[1]))
        servers.forEach { it.close() }
    }

    @Test fun debridDiensteMitIhrenZugaengen() = runBlocking {
        fake.connected()
        val e = assertThrows(SourceException::class.java) { runBlocking { lib.debrid.connect(DavAccount.parse(dav.address, "ich", "falsch")!!) } }
        assertEquals("localhost nimmt diese Angaben nicht an. Bitte vergleiche sie mit deinem Konto dort.", e.message)
        assertFalse(lib.debrid.state.value.visible)
        for (s in Service.entries) if (s != Service.AllDebrid) assertThrows(s.label, SourceException::class.java) { s.account("", "ich", "") }
        assertThrows(SourceException::class.java) { Service.AllDebrid.account("", " ", "") }
        for (s in Service.entries.filter { it.fixed }) assertEquals("der Name kommt aus der Adresse", s.label, s.account("", "ich", "wort").service)
        assertNull(dav.account.service)
        val key = Service.AllDebrid.account("", "schluessel", "")
        assertEquals("schluessel", key.user)
        assertTrue("ohne Passwort lehnt AllDebrid ab", key.pass.isNotEmpty())
    }

    @Test fun nurGleicheDateienFallenZusammen() {
        fun file(path: String, size: Long) = DavEntry(dav.server.url("/$path"), path, false, size, 0)
        val got = OwnMedia.once(listOf(file("a/film.mkv", 5), file("b/film.mkv", 6), file("c/film.mkv", 0), file("d/film.mkv", 0), file("film.mkv", 5)))
        assertEquals("andere Groesse oder unbekannte bleibt", listOf("a/film.mkv", "b/film.mkv", "c/film.mkv", "d/film.mkv"), got.map { it.path })
    }

    @Test fun mitKillSwitchNurUeberDasVpn() = runBlocking {
        fake.connected()
        fake.guard.setRequired(true)
        assertThrows(SourceException::class.java) { runBlocking { lib.own.connect(dav.account) } }
        assertEquals("nichts kommt an", emptyList<Any>(), dav.seen)
    }
}

class RateTest {
    private val modes = listOf(60f, 59.94f, 50f, 30f, 29.97f, 25f, 24f, 23.976f).mapIndexed { i, hz -> Mode(i, 1920, 1080, hz) } +
        Mode(20, 3840, 2160, 23.976f)
    private fun pick(now: Float, fps: Double) = Rates.pick(modes, modes.first { it.hz == now }, Rates.usual(fps)!!)

    @Test fun passenderModus() {
        assertEquals("Kinofilm, ohne die Aufloesung zu wechseln", Mode(7, 1920, 1080, 23.976f), pick(60f, 23.976))
        assertEquals("25 Bilder laufen auf 50 Hertz", 50f, pick(60f, 25.0)!!.hz)
        assertEquals(59.94f, pick(60f, 29.97)!!.hz)
        assertNull("50 Hertz passt schon", pick(50f, 25.0))
        assertNull(pick(60f, 30.0))
        assertEquals("ein Promille daneben ruckelt alle 40 Sekunden", 23.976f, pick(24f, 23.976)!!.hz)
        assertNull("kann der Fernseher nicht", Rates.pick(modes.take(1), modes[0], 25.0))
        assertNull("unbrauchbare Messung", Rates.usual(17.0))
    }

    @Test fun messungTrotzGerundeterZeiten() {
        for (fps in listOf(24000 / 1001.0, 24.0, 25.0, 50.0, 60000 / 1001.0)) {
            val meter = RateMeter()
            var got: Double? = null
            var i = 0
            // MKV rundet auf Millisekunden.
            while (got == null && i < 1000) got = meter.add(Math.round(i++ * 1000 / fps) * 1000)
            assertEquals(fps, Rates.usual(got!!)!!, 1e-9)
        }
    }

    @Test fun sprungZaehltNichtMit() {
        val meter = RateMeter()
        repeat(100) { assertNull(meter.add(it * 40_000L)) }
        var got: Double? = null
        var i = 0
        while (got == null) got = meter.add(90_000_000L + i++ * 40_000L)
        assertEquals(120, i)
        assertEquals(25.0, got, .001)
    }
}

class OwnScreenTest : UiBase() {
    private val dav = FakeDav()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @After fun closeDav() = dav.close()

    @Test fun inDenEinstellungenBewusstEinschalten() {
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(LEFT)
        assertFalse("vorher nicht im Menue", shown("Eigene Medien") && focused == "Eigene Medien")
        rule.runOnUiThread { app.switch(Screen.Settings) }
        until("wieder da") { focused == "Jetzt aktualisieren" }
        press(DOWN)
        assertEquals("Bildrate anpassen: an", focused)
        press(RIGHT)
        assertEquals("Eigene Medien", focused)
        shot("50-einstellungen")
        press(OK)
        until("Seite") { focused == "Eigene Medien, aus" }
        assertFalse(shown("Verbinden"))
        press(OK)
        until("Formular") { shown("E-Mail bei TorBox") }
        shot("51-eigene-torbox")
        press(DOWN, RIGHT, OK)
        until("andere Speicher") { shown("Adresse") }
        rule.onNodeWithTag("Adresse").performTextReplacement(dav.address)
        rule.onNodeWithTag("Benutzername").performTextReplacement("ich")
        rule.onNodeWithTag("Passwort").performTextReplacement("geheim2")
        settle()
        assertTrue(shown("unverschlüsselt durchs Netz"))
        shot("52-eigene-webdav")
        press(DOWN, DOWN, DOWN, DOWN)
        assertEquals("Verbinden", focused)
        press(OK)
        until("verbunden") { shown("4 Filme  ·  1 Serien") }
        assertEquals("Eigene Medien, an", focused)
        shot("53-eigene-verbunden")

        rule.runOnUiThread { app.switch(Screen.Own) }
        until("Bereich") { shown("Eigene Serien") && focused != "(kein Fokus)" }
        press(DOWN)
        until("Serie") { focused == "Dark" }
        shot("54-eigene-medien")
        press(OK)
        until("Serienseite") { focused == "Abspielen  S1 F1" }
        press(OK)
        until("spielt vom Speicher") { player.opened.lastOrNull()?.contains("/dav/Serien/Dark/Staffel%201/01%20-%20Geheimnisse.mkv") == true }
    }
}

class DebridScreenTest : UiBase() {
    private val dav = FakeDav()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @After fun closeDav() = dav.close()

    private fun connect(own: OwnMedia) = runBlocking {
        val v = own.version.value
        own.connect(dav.account)
        withTimeout(10_000) { own.version.first { it >= v + 2 } }
    }

    @Test fun einrichtenUndEigenerBereich() {
        runBlocking { fake.connected() }
        app.switch(Screen.OwnSetup)
        show()
        until("Seite") { focused == "Eigene Medien, aus" }
        press(UP)
        assertEquals("Eigene Medien", focused)
        press(RIGHT, OK)
        until("Reiter") { shown("Real-Debrid, AllDebrid oder Premiumize") && focused == "Debrid" }
        press(DOWN)
        assertEquals("Debrid, aus", focused)
        press(OK)
        until("Formular") { shown("WebDAV-Passwort") }
        assertFalse("keine Adresse noetig", shown("Adresse"))
        press(DOWN)
        assertEquals("Real-Debrid", focused)
        press(RIGHT, OK)
        until("AllDebrid will nur einen Schluessel") { shown("API-Schlüssel") && !shown("WebDAV-Passwort") && shown("auf alldebrid.com") }
        shot("55-alldebrid-formular")
        press(RIGHT, OK)
        until("Premiumize") { shown("Kundennummer") && shown("PIN (API-Schlüssel)") }
        press(LEFT, LEFT, OK)
        until("wieder Real-Debrid") { shown("WebDAV-Passwort") }
        // Schluessel und Passwoerter tippt niemand gern mit der Fernbedienung.
        press(DOWN, DOWN)
        if (focused != "Verbinden") press(DOWN)
        assertEquals("Verbinden", focused)
        press(RIGHT, OK)
        until("QR-Code") { shown("Felder ausfüllen") && app.welcome.pairing != null }
        val page = OkHttpClient().newCall(Request.Builder().url(app.welcome.pairing!!.address!!).build()).execute().use { it.body.string() }
        assertTrue("https://real-debrid.com/account" in page && "Konto bei Real-Debrid öffnen" in page && "WebDAV-Passwort" in page)
        press(BACK)
        until("wieder in den Einstellungen") { app.welcome.pairing == null && focused == "Debrid, an" }
        assertEquals(Screen.OwnSetup, app.place.screen)
        shot("55-debrid-formular")

        connect(fake.library.debrid)
        // Die beiden gleich grossen clip.mp4 zaehlen hier als dieselbe Datei.
        until("verbunden") { shown("3 Filme  ·  1 Serien") }
        shot("56-debrid-verbunden")
        rule.runOnUiThread { app.switch(Screen.Debrid) }
        until("Bereich") { shown("Serien") && focused != "(kein Fokus)" }
        press(DOWN)
        until("Serie") { focused == "Dark" }
        shot("57-debrid")
        press(OK)
        until("Serienseite") { focused == "Abspielen  S1 F1" }
        press(OK)
        until("spielt von dort") { player.opened.lastOrNull()?.contains("/dav/Serien/Dark/") == true }
        runBlocking { fake.library.saveProgress(Playable(fake.library.dao.title("m1")!!, null), 600_000, 5_000_000) }
        rule.runOnUiThread { player.move(600_000); app.back() }
        until("gemerkt") { runBlocking { fake.library.dao.continueWatching().first().size == 2 } }
        rule.runOnUiThread { app.switch(Screen.Debrid) }
        until("Weiterschauen steht auch hier") { shown("Weiterschauen") && focused == "Dark" }
        assertFalse("nur mit den eigenen Titeln", shown("übrig") || shown("Noch 1 Std."))
        shot("59-debrid-weiter")
    }

    /** Mehr Bereiche gibt es nicht: Alle muessen auf den Schirm passen. */
    @Test fun vollesMenuePasst() {
        runBlocking {
            fake.connected()
            fake.library.profiles.add(kids = false)
        }
        connect(fake.library.own)
        connect(fake.library.debrid)
        connect(fake.library.server)
        app.chosen = true
        app.switch(Screen.Debrid)
        show()
        until("Bereich") { focused != "(kein Fokus)" }
        press(LEFT)
        until("Menue") { focused == "Debrid" }
        settle()
        shot("58-volles-menue")
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        for (name in listOf("Start", "Eigene Medien", "Debrid", "Medienserver", "Einstellungen")) {
            val b = rule.onNodeWithContentDescription(name).fetchSemanticsNode().let { it.positionInRoot.y to it.size.height }
            assertTrue("$name bei ${b.first}", b.first >= 0 && b.first + b.second <= screen.height)
        }
    }
}

class VoiceTest : UiBase() {
    private fun play(key: String, episode: String) {
        rule.runOnUiThread {
            app.switch(Screen.Home)
            app.open(Screen.Play(key, episode, false))
        }
        until("Player") { player.isPlaying }
    }

    private fun chosen(type: Int) = player.trackSelectionParameters.overrides.keys.filter { it.type == type }.map { it.id }

    @Test fun tonUndUntertitelGeltenFuerDieGanzeSerie() {
        runBlocking {
            fake.connected()
            listOf("s1", "s4").forEach { k -> fake.library.dao.title(k)?.let { fake.library.loadEpisodes(it) } }
        }
        show()
        play("s1", "e101")
        press(DOWN, OK)
        until("Tonspuren") { focused.startsWith("Deutsch") }
        press(DOWN, OK)
        until("Englisch") { chosen(C.TRACK_TYPE_AUDIO) == listOf("aen") }
        press(DOWN, RIGHT, OK)
        until("Untertitel") { focused == "Aus" }
        press(DOWN, OK)
        until("an") { chosen(C.TRACK_TYPE_TEXT) == listOf("tde") }

        rule.runOnUiThread { player.finish() }
        until("naechste Folge") { player.opened.last().endsWith("/102.mp4") && player.isPlaying }
        assertEquals(listOf("aen"), chosen(C.TRACK_TYPE_AUDIO))
        assertEquals(listOf("tde"), chosen(C.TRACK_TYPE_TEXT))
        until("gespeichert") { runBlocking { fake.library.dao.voice(listOf("s1")) }?.let { it.audio == "en" && it.textOn == true && it.text == "de" } == true }
        assertNull("nur fuer diese Serie", runBlocking { fake.library.dao.voice(listOf("s2")) })
    }

    @Test fun untertitelAusBleibtAus() {
        runBlocking {
            fake.connected()
            val s = fake.library.dao.title("s1")!!
            fake.library.loadEpisodes(s)
            fake.library.saveVoice(s, de.scart.tv.data.Voice("s1", textOn = false))
        }
        show()
        play("s1", "e101")
        assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
        assertEquals("Ton wurde nie gewaehlt, also der uebliche", emptyList<Any>(), chosen(C.TRACK_TYPE_AUDIO))
    }
}

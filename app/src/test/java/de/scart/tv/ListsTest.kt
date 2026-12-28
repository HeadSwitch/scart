package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import de.scart.tv.data.LIVE
import de.scart.tv.data.Lists
import de.scart.tv.data.M3u
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.data.PinResult
import de.scart.tv.data.Playable
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.SyncState
import de.scart.tv.data.Xmltv
import de.scart.tv.ui.Screen
import de.scart.tv.ui.WelcomeStep
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val LOGIN = "username=listenmensch&password=streng77geheim&type=m3u_plus"

/** Zwei Sender, ein Film, den es in der Quelle auch gibt, und eine Serie. */
private fun sample(host: String) = """
    #EXTM3U url-tvg="${host}epg.xml.gz"
    #EXTINF:-1 tvg-id="Arte.de" tvg-logo="${host}img/logo/9.png" group-title="DE | Kultur",DE: ARTE HD
    http://sender.beispiel/live/listenmensch/streng77geheim/77.ts
    #EXTINF:-1 tvg-id="" group-title="DE | Musik",Deluxe, Musik
    http://sender.beispiel/live/listenmensch/streng77geheim/78.m3u8
    #EXTINF:-1 group-title="DE | Filme",DE - Metropolis (1927) [4K]
    http://sender.beispiel/movie/listenmensch/streng77geheim/5.mkv
    #EXTINF:-1 group-title="DE | Serien",Dark (2017) S01 E01 - Geheimnisse
    http://sender.beispiel/series/listenmensch/streng77geheim/61.mkv
    #EXTINF:-1 group-title="DE | Serien",Dark (2017) S01 E02
    http://sender.beispiel/series/listenmensch/streng77geheim/62.mkv
""".trimIndent()

private fun stamp(ms: Long) = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+1") }.format(Date(ms))

private fun guide(now: Long, without: String = "-"): ByteArray {
    fun show(id: String, from: Int, to: Int, title: String) =
        "<programme start=\"${stamp(now + from * 60_000L)}\" stop=\"${stamp(now + to * 60_000L)}\" channel=\"$id\"><title lang=\"de\">$title</title><desc>egal</desc></programme>"
    val xml = """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE tv SYSTEM "xmltv.dtd"><tv>
        <channel id="arte.DE"><display-name>arte</display-name></channel>
        <channel id="ds"><display-name>Dreisat</display-name><display-name>3sat HD</display-name><icon src="x"/></channel>
        <channel id="DasErste.de"><display-name>ARD</display-name></channel>
        <channel id="fremd"><display-name>Kennt keiner</display-name></channel>
        ${show("arte.DE", -30, 30, "Kunst &amp; Krempel")}${show("arte.DE", 30, 90, "Danach Oper")}${show("arte.DE", -300, -240, "Laengst vorbei")}
        ${show("ds", -10, 50, "Kulturzeit")}${show("DasErste.de", -10, 50, "Nicht gefragt")}${show("fremd", -10, 50, "Fremdes")}
        ${show("arte.DE", 5000, 5060, "Viel spaeter")}
        </tv>"""
    return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(xml.replace("channel=\"$without\"", "channel=\"fremd\"").toByteArray()) } }.toByteArray()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class ListsTest {
    private val fake = Fake()
    private val lib = fake.library
    private val lists = lib.lists
    private val dao = lib.dao
    private val host = fake.server.url("/").toString()
    private val link = "${host}liste.m3u?$LOGIN"

    @After fun close() = fake.close()

    private fun entries(text: String) = buildList { M3u.read(text.trimIndent().reader().buffered(), "http://liste.beispiel/ordner/liste.m3u".toHttpUrl()) { add(it) } }

    private suspend fun idle() = withTimeout(20_000) {
        while (lists.sync.value is SyncState.Running || lists.guide.value is SyncState.Running || fake.library.prefs.listSync == 0L && lists.state.value.m3u != null && lists.sync.value !is SyncState.Failed) delay(20)
        delay(60)
        while (lists.guide.value is SyncState.Running) delay(20)
    }

    private suspend fun load(text: String = sample(host), epg: Boolean = false) {
        fake.m3u = text
        if (epg) fake.epg = guide(fake.time)
        lists.set(link, if (epg) "${host}epg.xml.gz" else null)
        idle()
    }

    private suspend fun refused(m3u: String?, epg: String? = null): String = try {
        lists.set(m3u, epg)
        "angenommen"
    } catch (e: SourceException) {
        e.message
    }

    @Test fun liestEigenheitenVonM3u() {
        val all = entries(
            """
            ${"\uFEFF"}#EXTM3U
            #EXTINF:-1 tvg-id="a.b" group-title="Kino;Alt",Der Gute, der Böse, der "Dritte"
            #EXTVLCOPT:http-user-agent=x
            http://h/a.ts|User-Agent=Kodi

            #EXTINF:-1,Ohne Angaben
            #EXTGRP:Gruppe
            unten/b.m3u8
            /oben/c.mp4?x=1
            ftp://nein/d.ts
            """,
        )
        assertEquals(listOf("Der Gute, der Böse, der \"Dritte\"", "Ohne Angaben", "c.mp4"), all.map { it.name })
        assertEquals(listOf("Kino", "Gruppe", ""), all.map { it.group })
        assertEquals(listOf("http://h/a.ts", "http://liste.beispiel/ordner/unten/b.m3u8", "http://liste.beispiel/oben/c.mp4?x=1"), all.map { it.url })
        assertEquals("a.b", all[0].id)
        fun kind(name: String, url: String) = M3u.kind(M3u.Entry(name, "", null, "", url))
        assertEquals(LIVE, kind("Sender", "http://h/u/p/12"))
        assertEquals("S24 ist ein Sender", LIVE, kind("Sport S24 E1", "http://h/u/p/12.ts"))
        assertEquals(MOVIE, kind("Dune (2021)", "http://h/movie/u/p/1.mkv"))
        assertEquals(MOVIE, kind("Dune (2021)", "http://h/x/dune.MP4?t=1"))
        assertEquals(SERIES, kind("Dark S01E02", "http://h/series/u/p/1.mp4"))
        assertEquals("ohne Folgennummer ein einzelnes Video", MOVIE, kind("Making of", "http://h/series/u/p/1.mp4"))
        for (n in listOf("Dark (2017) S01 E02 - Lügen", "Dark (2017) - S01E02 - Lügen", "Dark (2017)_s1e2 Lügen", "Dark (2017) (S01E02) Lügen")) {
            assertEquals(n, M3u.Part("Dark (2017)", 1, 2, "Lügen"), M3u.part(M3u.Entry(n, "", null, "", "")))
        }
    }

    @Test fun zeitenUndNamenImProgramm() {
        assertEquals(1_798_398_900_000, Xmltv.time("20261227201500 +0100"))
        assertEquals("ohne Zone gilt UTC", 1_798_402_500_000, Xmltv.time("20261227201500"))
        assertEquals(1_798_402_500_000, Xmltv.time("202612272015"))
        assertNull(Xmltv.time("20261350000000"))
        assertNull(Xmltv.time("bald"))
        for (n in listOf("DE: Das Erste HD", "|DE| Das Erste FHD", "Das Erste", "DasErste")) assertEquals(n, "daserste", Names.channelKey(n))
        assertEquals("nur aus Zusaetzen", "hd", Names.channelKey("HD"))
    }

    @Test fun listeStehtBeiDenAnderen() = runBlocking {
        fake.connected()
        load()
        assertEquals(mapOf(MOVIE to 1, SERIES to 1, LIVE to 2), dao.listedCounts().associate { it.kind to it.count })
        assertEquals("Gruppen hinter den Kategorien der Quelle", listOf("DE | Vollprogramm", "DE | Nachrichten", "DE | Kultur", "DE | Musik"), dao.categories(LIVE).map { it.name })
        assertEquals("ARTE HD", lib.search("arte").single().name)

        val film = lib.copies("m1")
        assertEquals("derselbe Film ist eine weitere Kopie", 2, film.size)
        val listed = film.first { it.title.listed }.title
        assertEquals("http://sender.beispiel/movie/listenmensch/streng77geheim/5.mkv", lib.url(Playable(listed, null)))
        fake.db.openHelper.readableDatabase.query("SELECT path FROM Title UNION SELECT path FROM Episode").use { c ->
            while (c.moveToNext()) assertFalse("keine Zugangsdaten in der Datenbank", "geheim" in c.getString(0) || "listenmensch" in c.getString(0))
        }
        assertFalse("streng77geheim" in fake.context.getSharedPreferences("lumen", 0).all.values.joinToString())
        assertTrue("nichts bleibt liegen", fake.context.cacheDir.resolve("listen").list().orEmpty().isEmpty())

        val dark = lib.search("dark").single()
        val parts = lib.loadEpisodes(dark)
        assertEquals(listOf("Geheimnisse", "Folge 2"), parts.map { it.label })
        assertEquals("http://sender.beispiel/series/listenmensch/streng77geheim/62.mkv", lib.url(Playable(dark, parts[1])))
        assertEquals(parts[1], lib.next(Playable(dark, parts[0]))!!.episode)
        lib.enrich(listed, full = true)
        assertTrue("die Quelle wird nicht nach Fremdem gefragt", fake.requests.none { "get_vod_info" in it })
    }

    @Test fun quelleUndListeRaeumenNurHinterSichAuf() = runBlocking {
        fake.connected()
        load()
        lib.toggleFavorite(lib.search("arte").single().key)
        val before = lib.version.value
        lib.refresh()
        withTimeout(20_000) { lib.version.first { it >= before + 2 } }
        idle()
        assertEquals(5 + 2, dao.counts().first { it.kind == LIVE }.count)
        assertEquals(1, lib.search("arte").size)

        // Beim naechsten Mal fehlt der zweite Sender und eine Folge.
        fake.m3u = sample(host).lines().filterIndexed { i, _ -> i !in listOf(3, 4, 9, 10) }.joinToString("\n")
        lists.refresh()
        delay(100)
        idle()
        assertEquals(1, dao.listedCounts().first { it.kind == LIVE }.count)
        assertEquals(1, lib.loadEpisodes(lib.search("dark").single()).size)
        assertEquals("Favorit bleibt", "ARTE HD", dao.favorites().first().single().name)

        // Eine Stoerung loescht nichts.
        fake.m3u = "#EXTM3U\n"
        lists.refresh()
        delay(100)
        idle()
        assertTrue(lists.sync.value is SyncState.Failed)
        assertEquals(1, lib.search("arte").size)

        lists.removeList()
        assertEquals(emptyList<Any>(), dao.listedCounts())
        assertEquals("die Quelle bleibt ganz", 12 + 3 + 5, dao.counts().sumOf { it.count })
        assertEquals(1, lib.copies("m1").size)
        assertNull(lib.prefs.m3u)
    }

    @Test fun programmFuerEigeneUndFremdeSender() = runBlocking {
        fake.connected()
        load(epg = true)
        assertEquals(SyncState.Idle, lists.guide.value)
        assertEquals("nur bekannte Sender", 3, dao.guideCount())
        suspend fun on(name: String) = lib.guide(dao.inCategory(LIVE, "20", 50, 0).plus(lib.search("arte")).first { it.name == name }).map { it.title }
        assertEquals("ueber die Kennung, ohne Vergangenes und zu Fernes", listOf("Kunst & Krempel", "Danach Oper"), on("ARTE HD"))
        assertEquals("Sender der Quelle ohne Programm, ueber den Namen", listOf("Kulturzeit"), on("3SAT"))
        assertEquals("was die Quelle selbst liefert, geht vor", listOf("Jetzt läuft das", "Und danach dies"), on("Das Erste HD"))
        lists.removeGuide()
        assertEquals(emptyList<String>(), on("3SAT"))
    }

    @Test fun sagtWasNichtStimmt() = runBlocking {
        fake.connected()
        assertEquals("Das ist kein gültiger Link.", refused("quatsch"))
        assertEquals("Der Link meldet einen Fehler (404).", refused(link))
        fake.m3u = "<html>Bitte anmelden</html>"
        assertEquals("Unter diesem Link liegt keine M3U-Liste.", refused(link))
        assertEquals("Unter diesem Link liegen keine Programmdaten im Format XMLTV.", refused(null, link))
        assertEquals("Das ist derselbe Zugang wie deine Quelle, die Sender hast du schon.", refused("${host}get.php?username=nutzer&password=geheim&type=m3u_plus"))
        assertEquals("nichts davon ist gespeichert", Lists.State(null, null, null), lists.state.value)
        fake.m3u = sample(host)
        fake.guard.setRequired(true)
        val before = fake.requests.size
        assertTrue("Kill-Switch" in refused(link))
        assertEquals("nichts geht am VPN vorbei", before, fake.requests.size)
    }

    @Test fun gleicheSerieInZweiGruppenBleibtGetrennt() = runBlocking {
        val a = "#EXTINF:-1 group-title=\"Familie\",Probe (2024) S01E01\n${host}series/1.mp4"
        val b = "#EXTINF:-1 group-title=\"Andere\",Probe (2024) S01E02\n${host}series/2.mp4"
        load("#EXTM3U\n$a\n$b")
        val group = dao.categories(SERIES).first { it.name == "Familie" }
        val kid = lib.profiles.add(true)
        lib.profiles.allow(kid.id, SERIES, listOf(group.id), true)
        lib.profiles.activate(kid.id)
        val t = lib.search("probe").single()
        assertEquals(listOf(1), lib.loadEpisodes(t).map { it.number })
        assertEquals(listOf(t), lib.copies(t.key).map { it.title })
        lib.toggleFavorite(t.key)
        load("#EXTM3U\n$b\n$a")
        assertEquals(t.key, dao.favorites().first().single().key)
        assertEquals(listOf(1), dao.episodes(t.key).map { it.number })
        lib.profiles.allow(kid.id, SERIES, listOf(group.id), false)
        assertNull(dao.title(t.key))
        assertTrue(dao.episodes(t.key).isEmpty())
    }

    @Test fun wechselUndFehlgeschlagenerImport() = runBlocking {
        load()
        val previous = lib.search("arte").single()
        fake.m3u = "#EXTM3U\n"
        val other = "${host}liste.m3u?password=abc"
        assertNotEquals("angenommen", refused(other))
        assertEquals(link, lists.state.value.m3u.toString())
        assertTrue(lists.url(previous.path).endsWith("77.ts"))
        fake.m3u = "#EXTM3U\n#EXTINF:-1,Probe\n${host}live/abc/42.ts"
        lists.set(other, null)
        assertThrows(SourceException::class.java) { lists.url(previous.path) }
        val path = lib.search("probe").single().path
        assertFalse("/abc/" in path)
        assertEquals("${host}live/abc/42.ts", lists.url(path))
    }

    @Test fun reichtAuchOhneAnmeldung() = runBlocking {
        lib.prefs.tmdbKey = "k"
        load()
        assertNull(lib.account.value)
        assertEquals(listOf("DE | Kultur", "DE | Musik"), dao.categories(LIVE).map { it.name })
        assertEquals(SyncState.Idle, lib.sync.value)
        assertEquals("EPG aus der Liste wird angeboten, nicht einfach genommen", "${host}epg.xml.gz", lists.state.value.offered)
        assertNull(lists.state.value.epg)
        lib.profiles.setPin(1, "1234")
        assertEquals("ohne Login hilft der Link der Liste", PinResult.Ok, lib.profiles.reset(lib.profiles.active(), link))

        val kid = lib.profiles.add(kids = true).id
        lib.profiles.activate(kid)
        assertEquals("Gruppen der Liste sind fuer Kinder erst gesperrt", emptyList<Any>(), dao.categories(LIVE) + lib.search("arte"))

        lib.signOut()
        assertEquals(Lists.State(null, null, null), lists.state.value)
        assertEquals(emptyList<Any>(), dao.listedCounts())
    }
}

class ListsScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private val host get() = fake.server.url("/").toString()

    @Test fun nurMitM3uVomHandy() {
        fake.m3u = sample(host)
        fake.epg = guide(fake.time)
        show()
        until("Hallo") { focused == "Los geht's" }
        press(OK)
        until("VPN") { focused == "VPN einrichten" }
        press(DOWN, OK)
        until("Quelle") { focused == "Login vom Anbieter" }
        press(DOWN)
        assertEquals("M3U-Link", focused)
        press(OK)
        until("Seite") { focused == "Am Handy eingeben" }
        shot("81-m3u-leer")
        press(OK)
        until("QR-Code") { shown("Links einfügen") }
        var open: de.scart.tv.net.Pairing? = null
        rule.runOnUiThread { open = fake.library.lists.pairing }
        val pairing = open!!
        val phone = OkHttpClient()
        val page = phone.newCall(Request.Builder().url(pairing.address!!).build()).execute().use { it.body.string() }
        assertTrue("Link zum EPG" in page && "function seal" in page && "{{" !in page)
        fun post(text: String) = phone.newCall(Request.Builder().url(pairing.address + "send").post(sealLikePhone(pairing.code, text).toRequestBody()).build())
            .execute().use { it.code to it.body.string() }
        assertEquals(422 to "Das ist kein gültiger Link.", post("m3u=quatsch\nepg="))
        assertEquals("die Antwort kommt an, obwohl die Seite verschwindet", 200 to "Übernommen. Schau auf den Fernseher.", post("m3u=${host}liste.m3u?$LOGIN\nepg=${host}epg.xml.gz"))
        until("gleich weiter mit den Bildern") { app.welcome.step == WelcomeStep.Pictures && focused == "Am Handy eintippen" }
        press(DOWN, DOWN, OK)
        until("eigene Dateien") { focused == "Nein, danke" }
        press(OK)
        until("fertig") { focused == "Jetzt schauen" }
        press(OK)
        until("die Startseite") { shown("Neue Filme") && app.place.screen == Screen.Home }
        rule.runOnUiThread { app.switch(Screen.Live) }
        until("Sender mit Programm") { shown("ARTE HD") && shown("Kunst & Krempel") }
        shot("82-live-m3u")
        rule.runOnUiThread { app.switch(Screen.Settings) }
        until("Einstellungen") { shown("M3U") && focused == "Jetzt aktualisieren" }
        shot("83-einstellungen-m3u")
    }

    /** Zwischen zwei Bildern ist ein kleines Programm schon fertig geladen. Die Zahl muss trotzdem stimmen. */
    @Test fun programmDasSofortDaIst() {
        val lists = fake.library.lists
        val dao = fake.library.dao
        fun load(change: suspend () -> Unit, done: suspend () -> Boolean) = runBlocking {
            change()
            kotlinx.coroutines.withTimeout(10_000) { while (!done()) kotlinx.coroutines.delay(5) }
        }
        fake.epg = guide(fake.time, without = "ds")
        runBlocking { fake.connected() }
        load({ lists.set(null, "${host}epg.xml.gz") }) { fake.library.prefs.guideSync > 0 && lists.guide.value == SyncState.Idle }
        app.switch(Screen.Lists)
        show()
        until("erst einer") { shown("Programm für 1 Sender") }
        fake.epg = guide(fake.time)
        // Der Test haelt dabei den Hauptfaden an, die Seite sieht vom Laden also nichts.
        load({ lists.refresh() }) { dao.guideCount() == 2 && lists.guide.value == SyncState.Idle }
        until("die neue Zahl") { shown("Programm für 2 Sender") }
    }

    @Test fun zusaetzlichInDenEinstellungen() {
        runBlocking { fake.connected() }
        fake.m3u = sample(host)
        fake.epg = guide(fake.time)
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(RIGHT, RIGHT)
        assertEquals("M3U und EPG", focused)
        press(OK)
        until("Seite") { focused == "Am Handy eingeben" }
        rule.onNodeWithTag("M3U-Link").performTextReplacement("${host}liste.m3u?$LOGIN")
        until("Knopf") { shown("Speichern") }
        shot("84-m3u-eintippen")
        press(DOWN, DOWN)
        assertEquals("Speichern", focused)
        press(OK)
        until("geladen") { shown("1 Filme  ·  1 Serien  ·  2 Sender") && shown("EPG aus der M3U nutzen") }
        assertFalse("der Link selbst steht nie auf dem Schirm", shown("streng77geheim"))
        assertEquals("Am Handy eingeben", focused)
        press(DOWN)
        assertEquals("Liste entfernen", focused)
        press(DOWN, DOWN)
        assertEquals("EPG aus der M3U nutzen", focused)
        press(OK)
        until("Programm da") { shown("Programm für 3 Sender") }
        shot("85-m3u-epg")
        press(DOWN, OK)
        until("Liste weg") { fake.library.lists.state.value.m3u == null && shown("M3U-Link") }
        assertEquals("Am Handy eingeben", focused)
        press(BACK)
        until("zurueck am selben Knopf") { focused == "M3U und EPG" }
    }
}

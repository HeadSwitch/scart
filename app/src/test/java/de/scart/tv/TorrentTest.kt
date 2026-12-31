package de.scart.tv

import android.net.Uri
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import de.scart.tv.data.Playable
import de.scart.tv.data.TORRENT_MOVIE
import de.scart.tv.data.TORRENT_SERIES
import de.scart.tv.data.TorrentAccount
import de.scart.tv.torrent.FeedItem
import de.scart.tv.torrent.Feeds
import de.scart.tv.torrent.Metainfo
import de.scart.tv.torrent.TorrentCore
import de.scart.tv.torrent.TorrentDataSource
import de.scart.tv.torrent.TorrentEngine
import de.scart.tv.torrent.TorrentException
import de.scart.tv.torrent.TorrentFile
import de.scart.tv.torrent.TorrentPart
import de.scart.tv.torrent.TorrentStatus
import de.scart.tv.ui.Screen
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bencode aus Kotlin-Werten, fuer .torrent-Dateien im Test. */
fun bencode(v: Any): ByteArray = when (v) {
    is Int, is Long -> "i${v}e".toByteArray()
    is String -> v.toByteArray().let { "${it.size}:".toByteArray() + it }
    is ByteArray -> "${v.size}:".toByteArray() + v
    is List<*> -> v.fold("l".toByteArray()) { a, b -> a + bencode(b!!) } + "e".toByteArray()
    is Map<*, *> -> v.toSortedMap(compareBy { it as String }).entries.fold("d".toByteArray()) { a, (k, x) -> a + bencode(k!!) + bencode(x!!) } + "e".toByteArray()
    else -> error("$v")
}

fun fakeTorrent(name: String, vararg files: Pair<String, Long>) = bencode(mapOf(
    "announce" to "http://tracker.invalid/", "info" to mapOf(
        "name" to name, "piece length" to 65536, "pieces" to ByteArray(20),
        "files" to files.map { (path, size) -> mapOf("length" to size, "path" to path.split("/")) },
    ),
))

class MetainfoTest {
    @Test fun dateienUndVideos() {
        val m = Metainfo.read(fakeTorrent(
            "Der General (1926)", "general.mp4" to 700L, "general_512kb.mp4" to 300L, "general.ogv" to 900L, "bild.jpg" to 5L, "Sample/sample.mkv" to 50L, "teil2/Ende.avi" to 80L,
        ))!!
        assertEquals("Der General (1926)", m.name)
        assertEquals(6, m.files.size)
        assertEquals("von jedem Film nur eine Fassung", listOf("Der General (1926)/general.mp4", "Der General (1926)/teil2/Ende.avi"), m.videos.map { it.path })
        val single = Metainfo.read(bencode(mapOf("info" to mapOf("name" to "Nosferatu.mkv", "length" to 12, "pieces" to ByteArray(20)))))!!
        assertEquals(listOf(TorrentFile("Nosferatu.mkv", 12)), single.videos)
    }

    @Test fun kaputtesWirdAbgelehnt() {
        val good = fakeTorrent("A", "a.mp4" to 1L)
        for (n in good.indices) Metainfo.read(good.copyOf(n)).let { assertNull("abgeschnitten bei $n", it) }
        for (bad in listOf("", "x", "i5e", "le", "d4:infoi1ee", "d4:infod4:name1:aee", "99999999999:a", "-1:a", "l".repeat(5000), "d".repeat(5000), "i99999999999999999999999999e", "<html>"))
            assertNull(bad.take(20), Metainfo.read(bad.toByteArray()))
        assertNull("nur neue Fassung", Metainfo.read(bencode(mapOf("info" to mapOf("name" to "a", "meta version" to 2, "file tree" to mapOf("a" to 1))))))
    }
}

/** Der Torrent-Teil, hier im selben Prozess statt als Dienst. */
class LocalEngine(swarm: Swarm, private val peers: () -> Unit = {}) : TorrentEngine {
    val core = TorrentCore(swarm::local, Swarm::punch)
    var budget = -1L
    var gone = false
    private fun check() { if (gone) throw TorrentException(msg(R.string.torrent_failed)) }
    override fun metadata(magnet: String, seconds: Int, into: File): Boolean = core.metadata(magnet, seconds, into.parentFile!!)?.let { into.writeBytes(it) } != null
    override fun open(torrent: File, file: TorrentFile, folder: File, budget: Long) = core.open(torrent.readBytes(), file, folder, budget).also { this.budget = budget; peers() }
    override fun leave() = core.leave()
    override fun page(url: String) = okhttp3.OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
    override fun seenAs() = core.seenAs()
    override fun ready(at: Long, wait: Int): Long { check(); return core.ready(at, wait.toLong()) }
    /** Weiter ist fuer das Speichern noch nichts da. */
    @Volatile var most = Long.MAX_VALUE
    override fun have(at: Long): Long { check(); return minOf(core.have(at), most - at).coerceAtLeast(0) }
    override fun status(): TorrentStatus { check(); return core.status() }
    override fun close() = core.close()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class TorrentTest {
    private val fake = Fake()
    private val lib = fake.library
    private val torrents = lib.torrents!!

    @After fun end() = fake.close()

    private fun text(id: Int, vararg args: Any) = tr(id, *args)
    private fun fails(block: suspend () -> Unit) = assertThrows(TorrentException::class.java) { runBlocking { block() } }.message

    private fun on() = runBlocking {
        torrents.part.load {}
        lib.torrent.connect(TorrentAccount)
        fake.guard.setRoute(CountingRoute())
    }

    private suspend fun titles(kind: Int, count: Int) = withTimeout(10_000) {
        while (lib.dao.newest(kind, 50, 0).size != count) kotlinx.coroutines.delay(20)
        lib.dao.newest(kind, 50, 0)
    }

    @Test fun zusatzNurMitRichtigerPruefsumme() = runBlocking {
        val good = fake.partFile
        assertFalse("ab Werk ist nichts da", torrents.part.ready)
        fake.partFile = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertEquals(text(R.string.torrent_part_wrong), fails { torrents.part.load {} })
        fake.partFile = good + 1
        assertEquals("zu gross", text(R.string.torrent_part_wrong), fails { torrents.part.load {} })
        fake.partFile = good.copyOf(good.size - 1)
        assertEquals("zu klein", text(R.string.torrent_part_wrong), fails { torrents.part.load {} })
        assertFalse(torrents.part.ready)
        assertEquals("nichts bleibt liegen", 0, torrents.part.file.parentFile!!.list()!!.size)
        fake.partFile = good
        fake.partBusy = 9
        assertEquals(text(R.string.torrent_part_failed), fails { torrents.part.load {} })
        fake.partBusy = 2
        val seen = ArrayList<Int>()
        torrents.part.load { seen += it }
        assertTrue(torrents.part.ready && seen.last() == 100)
        assertEquals("Baustein", torrents.part.file.readText())
        assertFalse("kann niemand mehr aendern", torrents.part.file.canWrite() && System.getProperty("user.name") != "root")
        assertEquals(listOf(torrents.part.file.name), torrents.part.file.parentFile!!.list()!!.toList())
        // Die echten Angaben: von Maven Central, verschluesselt, mit fester Pruefsumme.
        for (s in listOf(TorrentPart.ARM, TorrentPart.ARM64)) {
            assertTrue(s.url.startsWith("https://repo1.maven.org/maven2/org/libtorrent4j/") && s.url.endsWith("-${TorrentPart.VERSION}.jar"))
            assertEquals(64, s.sha256.length)
        }
        assertTrue("Java-Teil und Zusatz passen zusammen", "org.libtorrent4j:libtorrent4j:${TorrentPart.VERSION}" in File("build.gradle.kts").readText())
    }

    @Test fun kommtInDieMediathekUndWiederWeg() = runBlocking {
        on()
        fake.torrentFile = fakeTorrent("Der General (1926)", "Der General (1926).mp4" to 700_000_000L, "cover.jpg" to 5L)
        assertEquals("Der General (1926)", torrents.add(fake.server.url("/film.torrent").toString(), null).name)
        torrents.add("", fakeTorrent("Les Vampires", "Les Vampires S01E01.mkv" to 5L, "Les Vampires S01E02.mkv" to 6L))
        lib.torrent.reload()
        val film = titles(TORRENT_MOVIE, 1).single().let { lib.dao.title(it.key)!! }
        assertEquals("Der General" to 1926, film.name to film.year)
        val url = lib.url(Playable(film, null))
        assertTrue(url, url.matches(Regex("https://torrent\\.invalid/[0-9a-f]{40}/Der%20General%20\\(1926\\)/Der%20General%20\\(1926\\)\\.mp4")))
        val show = titles(TORRENT_SERIES, 1).single()
        assertEquals(2, lib.dao.episodes(show.key).size)
        // Doppelt hinzugefuegt ist nicht doppelt da.
        torrents.add("", fake.torrentFile)
        assertEquals(2, torrents.list.value.size)

        fake.torrentFile = null
        assertEquals(text(R.string.torrent_link_failed), fails { torrents.add(fake.server.url("/film.torrent").toString(), null) })
        assertEquals(text(R.string.torrent_bad), fails { torrents.add("irgendwas", null) })
        assertEquals(text(R.string.torrent_bad), fails { torrents.add("", "<html>".toByteArray()) })
        assertEquals(text(R.string.torrent_no_video), fails { torrents.add("", fakeTorrent("Buch", "a.pdf" to 1L)) })

        torrents.remove(torrents.list.value.first { it.name == "Les Vampires" })
        lib.torrent.reload()
        titles(TORRENT_SERIES, 0)
        titles(TORRENT_MOVIE, 1)
        lib.torrent.forget()
        torrents.wipe()
        titles(TORRENT_MOVIE, 0)
        assertFalse(torrents.part.ready)
        assertTrue(torrents.list.value.isEmpty())
        assertFalse("nichts bleibt", fake.context.noBackupFilesDir.resolve("torrents/list").exists())
    }

    @Test fun ohneVpnStartetNichts() = runBlocking {
        on()
        val starts = AtomicInteger()
        fake.startTorrents = { starts.incrementAndGet(); throw TorrentException(msg(R.string.torrent_failed)) }
        torrents.add("", fakeTorrent("Der General (1926)", "general.mp4" to 700L))
        val url = torrents.entries().single().url.toString()
        fake.guard.setRoute(null)
        assertFalse("auch ohne Kill-Switch", fake.guard.state.value.required)
        assertEquals(text(R.string.torrent_need_vpn), fails { torrents.open(url) })
        assertEquals(text(R.string.torrent_need_vpn), fails { torrents.add("magnet:?xt=urn:btih:" + "a".repeat(40), null) })
        assertEquals(0, starts.get())
        // Gegenprobe: Mit VPN wird es versucht.
        fake.guard.setRoute(CountingRoute())
        assertEquals(text(R.string.torrent_failed), fails { torrents.open(url) })
        assertEquals(1, starts.get())
    }

    @Test fun derPlayerLiestWaehrendEsLaedt(): Unit = Swarm().use { swarm ->
        on()
        val torrent = swarm.torrent()
        val seeder = swarm.seeder(torrent)
        val engines = ArrayList<LocalEngine>()
        fake.startTorrents = { file ->
            assertEquals(torrents.part.file, file)
            lateinit var e: LocalEngine
            e = LocalEngine(swarm) { e.core.handleForTest!!.swig().connect_peer(swarm.peer(seeder)) }
            e.also { engines += it }
        }
        // Als Magnet-Link hinzugefuegt, abgespielt aus der Mediathek.
        val link = "magnet:?xt=urn:btih:${Metainfo.read(torrent)!!.hash}&x.pe=127.0.0.1:${swarm.port(seeder)}"
        runBlocking { assertEquals("Metropolis (1927)", torrents.add(link, null).name) }
        val url = runBlocking { torrents.entries().single().url.toString() }
        val film = swarm.film
        val temp = fake.context.cacheDir.resolve("torrent")

        fun read(at: Long, most: Int = Int.MAX_VALUE): ByteArray {
            val source = TorrentDataSource(torrents)
            val left = source.open(DataSpec(Uri.parse(url), at, C.LENGTH_UNSET.toLong()))
            assertEquals(film.size - at, left)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(70_000)
            while (out.size() < most) out.write(buffer, 0, source.read(buffer, 0, buffer.size).also { if (it == C.RESULT_END_OF_INPUT) { source.close(); return out.toByteArray() } })
            source.close()
            return out.toByteArray()
        }
        torrents.keep(url)
        read(0, 300_000).let { assertArrayEquals(film.copyOf(it.size), it) }
        read(8_000_000, 100_000).let { assertArrayEquals(film.copyOfRange(8_000_000, 8_000_000 + it.size), it) }
        assertEquals("ein Durchlauf fuer alles", 2, engines.size)

        // Der Torrent-Teil bricht weg, weil das VPN weg ist.
        engines.last().gone = true
        fake.guard.setRoute(null)
        assertEquals(text(R.string.torrent_stopped), fails { read(0) })
        assertEquals("und ohne VPN geht es nicht weiter", text(R.string.torrent_need_vpn), fails { read(0) })
        assertTrue("Geladenes bleibt", temp.walk().any { it.name == "metropolis.mp4" })
        fake.guard.setRoute(CountingRoute())
        assertArrayEquals("danach laeuft es weiter bis zum Ende", film, read(0))
        assertEquals(3, engines.size)

        torrents.keep(null)
        for (i in 0 until 200) if (temp.exists()) Thread.sleep(25)
        assertFalse("nach dem Film ist alles weg", temp.exists())
        assertThrows("und nichts laeuft mehr", Exception::class.java) { engines.last().core.sessionForTest.swig().get_torrents() }
    }

    @Test fun platzUndNiemandDa(): Unit = Swarm().use { swarm ->
        on()
        runBlocking { torrents.add("", swarm.torrent()) }
        val url = runBlocking { torrents.entries().single().url.toString() }
        fake.startTorrents = { LocalEngine(swarm) }
        fake.free = 305_000_000
        assertEquals("Der Film ist 9 MB groß und passt nicht auf dein Gerät. Um ihn stückweise zu spielen, braucht Scart 50 MB freien Platz, nutzbar sind aber nur 5 MB.", fails { torrents.open(url) })
        fake.free = 400_000_000
        val stream = torrents.open(url)
        assertEquals("niemand verteilt ihn", text(R.string.torrent_nobody), fails { stream.await(0) })
        assertNull(runBlocking { torrents.status.first() })
    }
}

/** Was das Handy tut: Stand holen, Knoepfe druecken. */
class FakePhone(private val pairing: de.scart.tv.net.Pairing) {
    private val http = OkHttpClient()
    fun page() = http.newCall(Request.Builder().url(pairing.address + "state").build()).execute().use { org.json.JSONObject(de.scart.tv.net.Pairing.open(pairing.code, it.body.bytes())!!) }
    fun send(button: String, text: String = "", file: ByteArray? = null): Int {
        val body = "do=$button\ntext=$text\nfile=" + (file?.let { java.util.Base64.getEncoder().encodeToString(it) } ?: "")
        return http.newCall(Request.Builder().url(pairing.address + "send").post(sealLikePhone(pairing.code, body).toRequestBody()).build()).execute().use { it.code }
    }
    fun buttons() = page().getJSONArray("buttons").let { a -> List(a.length()) { a.getJSONObject(it).run { getString("id") to getString("name") } } }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class FeedTest {
    private fun read(xml: String) = Feeds.read(xml.toByteArray())

    @Test fun verschiedeneFeeds() {
        val (name, items) = read("""<?xml version="1.0"?><!DOCTYPE rss><rss version="2.0" xmlns:torrent="http://xmlns.ezrss.it/0.1/" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel><title>Alte <b>Filme</b></title>
            <item><title>Metropolis (1927)</title><link>https://filme.example.com/metropolis</link><enclosure url="https://filme.example.com/m.torrent" length="1400" type="application/x-bittorrent"/></item>
            <item><title><![CDATA[Nosferatu & Co]]></title><link>magnet:?xt=urn:btih:abc&amp;dn=N</link><torrent:contentLength>77</torrent:contentLength></item>
            <item><title>Faust</title><guid>https://filme.example.com/faust</guid><link>https://filme.example.com/faust.torrent?key=1</link></item>
            <item><title>Der Golem</title><link>https://filme.example.com/golem</link><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:def"/><torznab:attr name="size" value="5000000000"/></item>
            <item><title>Nur ein Artikel</title><link>https://filme.example.com/artikel</link><enclosure url="https://filme.example.com/bild.jpg" length="5" type="image/jpeg"/></item>
            </channel></rss>""")!!
        assertEquals("Alte Filme", name)
        assertEquals(listOf(
            FeedItem("Metropolis (1927)", "https://filme.example.com/m.torrent", 1400), FeedItem("Nosferatu & Co", "magnet:?xt=urn:btih:abc&dn=N", 77),
            FeedItem("Faust", "https://filme.example.com/faust.torrent?key=1", null), FeedItem("Der Golem", "magnet:?xt=urn:btih:def", 5_000_000_000),
        ), items)
        val atom = read("""<feed xmlns="http://www.w3.org/2005/Atom"><title>Atom</title><entry><title>Judex</title><link rel="enclosure" type="application/x-bittorrent" href="https://filme.example.com/judex"/></entry></feed>""")!!
        assertEquals("Atom" to listOf(FeedItem("Judex", "https://filme.example.com/judex", null)), atom)
        for (bad in listOf("", "<html><body>x</body></html>", "quatsch", "d4:infode")) assertNull(bad, read(bad))
        // Ein paar Zeilen, aus denen beim Lesen Gigabyte wuerden.
        val bomb = "<!DOCTYPE rss [<!ENTITY a \"" + "x".repeat(1000) + "\"><!ENTITY b \"" + "&a;".repeat(1000) + "\">]><rss><channel><title>" + "&b;".repeat(1000) + "</title></channel></rss>"
        assertNull(read(bomb))
        assertNull(Feeds.read(bomb.toByteArray(Charsets.UTF_16)))
    }
}

class TorrentScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun einschaltenHinzufuegenSchauen() {
        val torrents = fake.library.torrents!!
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        show()
        shot("90-einstellungen")
        assertFalse("ab Werk nicht im Menue", fake.library.torrent.state.value.visible)
        rule.runOnUiThread { app.open(Screen.TorrentSetup) }
        until("Seite") { focused == "Torrents nutzen, aus" }
        assertTrue(shown("Beim Einschalten lädt Scart einen Zusatz"))
        shot("91-torrents-aus")
        press(OK)
        until("an") { focused == "Torrents nutzen, an" && shown("Torrents gehen nur mit VPN") }
        shot("92-torrents-ohne-vpn")
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("mit VPN") { !shown("Torrents gehen nur mit VPN") }
        press(DOWN)
        assertEquals("Torrent hinzufügen", focused)
        press(OK)
        until("QR-Code") { shown("Mit dem Handy scannen") && app.place.screen == Screen.TorrentAdd }
        shot("93-torrent-hinzufuegen")
        val phone = FakePhone(lastPairing())
        assertEquals("Torrent hinzufügen", phone.page().getString("title"))
        until("der Fernseher merkt es") { shown("Dein Handy ist verbunden") }
        phone.send("send")
        until("erklaert") { shown("Bitte gib einen Link ein oder wähle eine Datei.") && "Bitte gib" in phone.page().getString("problem") }
        phone.send("send", file = "hallo".toByteArray())
        until("unlesbar") { shown("Diesen Torrent kann Scart nicht lesen.") }
        phone.send("send", file = fakeTorrent("Metropolis (1927)", "Metropolis (1927).mp4" to 1_400_000_000L))
        until("gefunden") { focused == "Jetzt abspielen" && shown("Metropolis (1927)") && shown("Videos: 1  ·  1,4 GB") }
        shot("93-torrent-gefunden")
        assertEquals(listOf("play0" to "Am Fernseher abspielen", "again" to "Noch einen hinzufügen"), phone.buttons())
        // Und vom Handy aus starten.
        phone.send("play0")
        until("spielt") { player.opened.lastOrNull()?.startsWith("https://torrent.invalid/") == true }
        until("zurueck") { if (app.place.screen is Screen.Play) press(BACK); app.place.screen == Screen.TorrentAdd }
        press(BACK)
        until("Liste") { app.place.screen == Screen.TorrentSetup && shown("Metropolis (1927)") }
        runBlocking { torrents.add("", fakeTorrent("Nosferatu (1922)", "Nosferatu (1922).mkv" to 900_000_000L)); fake.library.torrent.reload() }
        press(DOWN)
        until("Eintrag") { "Mit OK entfernen" in focused }
        shot("94-torrents-liste")
        rule.runOnUiThread { app.switch(Screen.Torrents) }
        until("Bereich") { shown("Filme") && focused != "(kein Fokus)" }
        until("Titel") { press(DOWN); focused.startsWith("Metropolis") || focused.startsWith("Nosferatu") }
        shot("95-torrents-bereich")
        press(UP)
        until("Knopf zum Hinzufuegen") { focused == "Torrent hinzufügen" }
        press(DOWN)
        press(OK)
        until("Filmseite") { focused.startsWith("Abspielen") }
        press(OK)
        until("spielt") { player.opened.lastOrNull()?.startsWith("https://torrent.invalid/") == true }

        press(BACK, BACK)
        rule.runOnUiThread { app.switch(Screen.TorrentSetup) }
        until("wieder da") { focused == "Torrent hinzufügen" }
        press(DOWN, OK)
        until("fragt nach") { "Zum Entfernen noch einmal" in focused }
        press(OK)
        until("eins weg") { torrents.list.value.size == 1 && focused == "Torrent hinzufügen" }
        press(UP, OK)
        until("fragt auch hier") { shown("Zum Ausschalten noch einmal drücken") }
        press(OK)
        until("aus") { focused == "Torrents nutzen, aus" && !torrents.part.ready && torrents.list.value.isEmpty() }
    }

    private fun lastPairing() = app.library.lastLineForTest!!.pairing

    /** Magnet-Link und Feed, bedient am Fernseher. Dazu der Leak-Test. */
    @Test fun feedSuchenUndLeakTest() {
        val torrents = fake.library.torrents!!
        val engine = object : TorrentEngine {
            val go = java.util.concurrent.CountDownLatch(1)
            override fun metadata(magnet: String, seconds: Int, into: File): Boolean {
                go.await(20, java.util.concurrent.TimeUnit.SECONDS)
                into.writeBytes(fakeTorrent("Nosferatu (1922)", "Nosferatu (1922).mkv" to 900_000_000L, "Bonus/Making of 1922.mkv" to 90_000_000L))
                return true
            }
            override fun open(torrent: File, file: TorrentFile, folder: File, budget: Long) = File(folder, "x")
            override fun ready(at: Long, wait: Int) = 0L
            override fun have(at: Long) = 0L
            override fun leave() = Unit
            var other = false
            override fun page(url: String) = OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }.let { if (other) it.replace("203.0.113.7", "198.51.100.9") else it }
            override fun seenAs() = listOf("203.0.113.7")
            override fun status() = TorrentStatus(5, 0, 0, 0)
            override fun close() = Unit
        }
        fake.startTorrents = { engine }
        runBlocking {
            fake.connected()
            torrents.part.load {}
            fake.guard.setRoute(CountingRoute())
            fake.library.torrent.connect(TorrentAccount)
        }
        fake.torrentFile = """<rss><channel><title>Alte Filme</title><item><title>Nosferatu (1922)</title><link>magnet:?xt=urn:btih:${"a".repeat(40)}</link><size>990000000</size></item>
            <item><title>Faust (1926)</title><link>magnet:?xt=urn:btih:${"b".repeat(40)}</link></item></channel></rss>""".toByteArray()
        app.switch(Screen.Torrents)
        show()
        until("leer heisst gleich hinzufuegen") { shown("Mit dem Handy scannen") }
        rule.onNodeWithTag(tr(R.string.add_link)).performTextReplacement(fake.server.url("/film.torrent").toString().replace("/film.torrent", "/feed"))
        rule.onNodeWithTag(tr(R.string.add_link)).performImeAction()
        until("Feed offen") { shown("Alte Filme") && focused.contains("Nosferatu (1922)") }
        shot("93-feed")
        assertEquals(1, torrents.feeds.value.size)
        press(OK)
        until("sucht") { shown("Suche den Film") && shown("Verbindungen: 5") }
        shot("93-torrent-suche")
        engine.go.countDown()
        until("gefunden") { focused.startsWith("Abspielen: Nosferatu") }
        assertEquals("nur Filme, kein Beiwerk ohne Namen", 2, torrents.list.value.single().videos.size)
        assertEquals("ueberlebt einen Neustart", torrents.feeds.value, fake.library.prefs.torrentFeeds)

        rule.runOnUiThread { app.switch(Screen.TorrentSetup) }
        until("Seite") { focused == "Torrent hinzufügen" }
        rule.runOnUiThread { app.open(Screen.TorrentLeak) }
        until("kein Leak") { shown("Kein Leak") && shown("203.0.113.7") && shown("Beispielnetz") }
        shot("93-leak-test")
        until("fertig") { fake.library.dao.let { focused == "Noch einmal testen" } }
        engine.other = true
        until("neue Messung") { press(OK); shown("Verschiedene Adressen") && shown("198.51.100.9") }
        rule.runOnUiThread { fake.guard.setRoute(null) }
        until("ohne VPN") { press(OK); shown("Nicht gemessen") && shown("Torrents gehen nur mit VPN") }
    }
}

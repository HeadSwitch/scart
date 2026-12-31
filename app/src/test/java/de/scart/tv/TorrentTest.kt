package de.scart.tv

import android.net.Uri
import androidx.compose.ui.test.onAllNodesWithText
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import de.scart.tv.data.Playable
import de.scart.tv.data.TORRENT_MOVIE
import de.scart.tv.data.TORRENT_SERIES
import de.scart.tv.data.TorrentAccount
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
        assertEquals("Der General (1926)", torrents.add(fake.server.url("/film.torrent").toString(), null))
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
        runBlocking { assertEquals("Metropolis (1927)", torrents.add(link, null)) }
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
        until("mit VPN") { shown("Noch nichts hinzugefügt") }
        press(DOWN)
        assertEquals("Vom Handy hinzufügen", focused)
        press(OK)
        until("QR-Code") { app.welcome.pairing?.address != null && shown("Torrent hinzufügen") }
        shot("93-torrents-handy")
        val file = java.util.Base64.getEncoder().encodeToString(fakeTorrent("Metropolis (1927)", "Metropolis (1927).mp4" to 1_400_000_000L))
        val pairing = app.welcome.pairing!!
        fun send(text: String) = OkHttpClient().newCall(Request.Builder().url(pairing.address + "send").post(sealLikePhone(pairing.code, text).toRequestBody()).build()).execute().use { it.code to it.body.string() }
        assertEquals(422 to "Bitte gib einen Link ein oder wähle eine Datei.", send("link=\nfile="))
        assertEquals(422 to "Diesen Torrent kann Scart nicht lesen.", send("link=\nfile=aGFsbG8="))
        assertEquals(200, send("link=\nfile=$file").first)
        until("in der Liste") { shown("Metropolis (1927)") && shown("Videos: 1  ·  1,4 GB") }
        runBlocking { torrents.add("", fakeTorrent("Nosferatu (1922)", "Nosferatu (1922).mkv" to 900_000_000L)); fake.library.torrent.reload() }
        press(DOWN)
        until("Eintrag") { "Mit OK entfernen" in focused }
        shot("94-torrents-liste")
        rule.runOnUiThread { app.switch(Screen.Torrents) }
        until("Bereich") { shown("Filme") && focused != "(kein Fokus)" }
        until("Titel") { press(DOWN); focused.startsWith("Metropolis") || focused.startsWith("Nosferatu") }
        shot("95-torrents-bereich")
        press(OK)
        until("Filmseite") { focused.startsWith("Abspielen") }
        press(OK)
        until("spielt") { player.opened.lastOrNull()?.startsWith("https://torrent.invalid/") == true }

        press(BACK, BACK)
        rule.runOnUiThread { app.switch(Screen.TorrentSetup) }
        until("wieder da") { focused == "Vom Handy hinzufügen" }
        press(DOWN, OK)
        until("fragt nach") { "Zum Entfernen noch einmal" in focused }
        press(OK)
        until("eins weg") { torrents.list.value.size == 1 && focused == "Vom Handy hinzufügen" }
        press(UP, OK)
        until("fragt auch hier") { shown("Zum Ausschalten noch einmal drücken") }
        press(OK)
        until("aus") { focused == "Torrents nutzen, aus" && !torrents.part.ready && torrents.list.value.isEmpty() }
    }
}

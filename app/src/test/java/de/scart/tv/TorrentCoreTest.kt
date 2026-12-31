package de.scart.tv

import de.scart.tv.Swarm.Companion.linux
import de.scart.tv.Swarm.Companion.punch
import de.scart.tv.data.Drive
import de.scart.tv.torrent.Metainfo
import de.scart.tv.torrent.Plan
import de.scart.tv.torrent.TorrentCore
import de.scart.tv.torrent.TorrentFile
import de.scart.tv.torrent.TorrentStatus
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.BitSet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.string_types

/** Verteilt echte Torrents mit demselben Baustein in der Fassung fuer den PC. Alles bleibt auf diesem Rechner. */
class Swarm(size: Int = 9_000_123) : AutoCloseable {
    val folder = Files.createTempDirectory("torrent").toFile()
    val closing = ArrayList<() -> Unit>()

    init {
        native()
    }

    override fun close() {
        closing.asReversed().forEach { it() }
        folder.deleteRecursively()
    }

    fun local(s: SettingsPack) {
        s.setBoolean(bool_types.enable_dht.swigValue(), false)
        s.setBoolean(bool_types.enable_lsd.swigValue(), false)
        s.setBoolean(bool_types.enable_upnp.swigValue(), false)
        s.setBoolean(bool_types.enable_natpmp.swigValue(), false)
        s.setString(string_types.listen_interfaces.swigValue(), "127.0.0.1:0")
    }

    val film = Random(7).nextBytes(size)

    /**
     * Ein Ordner mit Film und Beiwerk, dazu die .torrent-Datei. [hybrid] hat alte und neue Kennung zugleich und liegt fertig bei den Tests.
     *
     * Der Baustein koennte beide selbst erstellen. Dabei benutzt er aber Speicherabbilder und stoert Java, siehe [TorrentCore].
     */
    fun torrent(hybrid: Boolean = false): ByteArray {
        val at = File(folder, "quelle/Metropolis (1927)").apply { mkdirs() }
        val files = mapOf("Info.txt" to "gemeinfrei".repeat(3000).toByteArray(), "metropolis.mp4" to film, "zusatz.jpg" to Random(1).nextBytes(70_000))
        files.forEach { (name, content) -> File(at, name).writeBytes(content) }
        if (hybrid) return Swarm::class.java.classLoader!!.getResourceAsStream("hybrid.torrent")!!.use { it.readBytes() }
        val all = files.values.reduce(ByteArray::plus)
        val pieces = java.io.ByteArrayOutputStream().also { o -> for (i in all.indices step PIECE) o.write(MessageDigest.getInstance("SHA-1").digest(all.copyOfRange(i, minOf(i + PIECE, all.size)))) }.toByteArray()
        return bencode(mapOf("info" to mapOf(
            "name" to at.name, "piece length" to PIECE, "pieces" to pieces, "files" to files.map { (name, content) -> mapOf("length" to content.size, "path" to listOf(name)) },
        )))
    }

    fun seeder(torrent: ByteArray, rate: Int = 0): SessionManager {
        val s = SessionManager()
        s.start(SessionParams(SettingsPack().also(::local)).apply { setPosixDiskIO() })
        closing += { s.stop() }
        s.download(TorrentInfo.bdecode(torrent), File(folder, "quelle"), null, null, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        // Erst prueft er seine Dateien, dann verteilt er.
        for (i in 0 until 200) if (s.find(TorrentInfo.bdecode(torrent).infoHash())?.status()?.isSeeding != true) Thread.sleep(50)
        // Die Grenze der ganzen Sitzung gilt nicht fuer Verbindungen auf demselben Rechner.
        if (rate > 0) s.find(TorrentInfo.bdecode(torrent).infoHash()).setUploadLimit(rate)
        return s
    }

    fun core(free: (File, Long, Long) -> Boolean = { _, _, _ -> false }) = TorrentCore(::local, free).also { closing += { it.close() } }

    /** Kurz nach dem Start lauscht noch niemand. */
    fun port(s: SessionManager): Int {
        for (i in 0 until 100) if (s.swig().listen_port() == 0) Thread.sleep(50)
        return s.swig().listen_port().also { assertTrue(it > 0) }
    }

    fun peer(s: SessionManager) = TcpEndpoint("127.0.0.1", port(s)).swig()

    companion object {
        val linux = System.getProperty("os.name") == "Linux"

        /** Macht wie auf dem Stick ein Loch in die Datei. Wo es das nicht gibt, stehen dort danach wenigstens Nullen. */
        fun punch(file: File, from: Long, count: Long): Boolean {
            if (linux) return ProcessBuilder("fallocate", "--punch-hole", "-o", "$from", "-l", "$count", file.path).start().waitFor() == 0
            RandomAccessFile(file, "rw").use { it.seek(from); it.write(ByteArray(count.toInt())) }
            return true
        }

        private const val PIECE = 64 * 1024

        /** Legt den Baustein fuer den PC aus dem Testpaket ab und meldet ihn an. */
        fun native() {
            if (System.getProperty("libtorrent4j.jni.path") != null) return
            val windows = System.getProperty("os.name")!!.startsWith("Windows")
            val name = if (windows) "lib/x86_64/libtorrent4j.dll" else "lib/x86_64/libtorrent4j.so"
            val to = File.createTempFile("libtorrent4j", if (windows) ".dll" else ".so").apply { deleteOnExit() }
            Swarm::class.java.classLoader!!.getResourceAsStream(name)!!.use { i -> to.outputStream().use { i.copyTo(it) } }
            System.setProperty("libtorrent4j.jni.path", to.absolutePath)
        }
    }
}

/** Laedt echte Torrents, siehe [Swarm]. */
class TorrentCoreTest {
    private val swarm = Swarm()

    @After fun end() = swarm.close()

    @Test fun laedtWasGebrauchtWirdUndGibtNichtsWeiter(): Unit = with(swarm) {
        val torrent = torrent()
        val seeder = seeder(torrent, rate = 3_000_000)
        val meta = Metainfo.read(torrent)!!
        assertEquals("Metropolis (1927)", meta.name)
        assertEquals(TorrentInfo.bdecode(torrent).swig().info_hashes().getV1().to_hex(), meta.hash)
        val video = meta.videos.single()
        assertEquals(TorrentFile("Metropolis (1927)/metropolis.mp4", film.size.toLong()), video)

        val core = core()
        val into = File(folder, "ziel").apply { mkdirs() }
        val file = core.open(torrent, video, into)
        val session = core.sessionForTest
        val handle = session.find(TorrentInfo.bdecode(torrent).infoHash())
        handle.swig().connect_peer(peer(seeder))

        fun read(at: Long, ready: Long) = ByteArray(minOf(ready, 200_000).toInt()).also { b -> RandomAccessFile(file, "r").use { it.seek(at); it.readFully(b) } }
        fun check(at: Long) {
            val ready = core.ready(at, 20_000)
            assertTrue("ab $at", ready > 0 && at + ready <= film.size)
            assertArrayEquals("ab $at", film.copyOfRange(at.toInt(), (at + minOf(ready, 200_000)).toInt()), read(at, ready))
        }
        check(0)
        // Weit nach vorn: Das geht, lange bevor alles davor da ist.
        check(7_000_000)
        assertTrue("dazwischen fehlt noch etwas: ${core.status()}", core.status().done < film.size)
        check(film.size - 5L)
        check(3_000_000)
        assertEquals("hinter dem Ende ist nichts", 0L, core.ready(film.size.toLong(), 0))

        // Bis zum Schluss, wie der Player es liest.
        var at = 0L
        while (at < film.size) at += core.ready(at, 20_000).also { assertTrue("haengt bei $at", it > 0) }
        assertArrayEquals(film, file.readBytes())
        assertTrue("nur der Film, kein Beiwerk", into.walk().none { it.name == "zusatz.jpg" || it.name == "Info.txt" })

        // Jetzt will ein Dritter etwas haben, und nur Scart koennte es ihm geben.
        val third = SessionManager()
        third.start(SessionParams(SettingsPack().also(::local)).apply { setPosixDiskIO() })
        closing += { third.stop() }
        third.download(TorrentInfo.bdecode(torrent), File(folder, "dritter").apply { mkdirs() }, null, null, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        Thread.sleep(300)
        val wants = third.find(TorrentInfo.bdecode(torrent).infoHash())
        handle.resume()
        wants.swig().connect_peer(peer(session))
        var met = false
        for (i in 0 until 60) {
            met = met || wants.status().numPeers() > 0
            Thread.sleep(100)
        }
        assertTrue("Gegenprobe: Sie waren verbunden", met)
        assertEquals("Scart gibt nichts weiter", 0L, wants.status().totalPayloadDownload())
        assertEquals(0L, core.status().uploaded)
        // Und dass es bei jemandem, der verteilt, geklappt haette:
        wants.swig().connect_peer(peer(seeder))
        for (i in 0 until 100) if (wants.status().totalPayloadDownload() == 0L) Thread.sleep(100)
        assertTrue("Gegenprobe: vom Verteiler kommt etwas", wants.status().totalPayloadDownload() > 0)
    }

    /** Der Film ist fast dreimal so gross wie der erlaubte Platz, und trotzdem kommt jedes Byte richtig an. */
    @Test fun grosserFilmInStuecken(): Unit = Swarm(160_000_321).use { swarm ->
        val torrent = swarm.torrent()
        val seeder = swarm.seeder(torrent)
        val holes = AtomicInteger()
        val core = swarm.core { file, from, count -> holes.incrementAndGet(); punch(file, from, count) }
        val budget = 58_000_000L
        val video = Metainfo.read(torrent)!!.videos.single()
        val file = core.open(torrent, video, File(swarm.folder, "ziel").apply { mkdirs() }, budget)
        core.handleForTest!!.swig().connect_peer(swarm.peer(seeder))
        var most = 0L
        fun used() { if (linux && file.exists()) most = maxOf(most, Runtime.getRuntime().exec(arrayOf("stat", "-c", "%b", file.path)).inputStream.bufferedReader().readText().trim().toLong() * 512) }
        val buffer = ByteArray(8 * 1024 * 1024)
        fun check(what: String, at: Long, count: Int) {
            RandomAccessFile(file, "r").use { it.seek(at); it.readFully(buffer, 0, count) }
            val same = java.util.Arrays.equals(buffer, 0, count, swarm.film, at.toInt(), at.toInt() + count)
            assertTrue("$what bei $at", same)
        }
        fun watch(from: Long, to: Long) {
            var at = from
            while (at < to) {
                val n = core.ready(at, 30_000)
                assertTrue("haengt bei $at: ${core.status()}", n > 0)
                val count = minOf(n, buffer.size.toLong()).toInt()
                check("Bild", at, count)
                at += count
            }
        }
        fun save(from: Long, to: Long): Long {
            var at = from
            while (at < to) {
                val count = minOf(buffer.size.toLong(), video.size - at)
                for (i in 0 until 600) if (core.have(at) < count) Thread.sleep(50)
                assertTrue("Speichern haengt bei $at", core.have(at) >= count)
                check("Speichern", at, count.toInt())
                at += count
                used()
            }
            return at
        }
        // Der Player liest erst das Ende, dann von vorn. Das Speichern kommt kaum hinterher.
        watch(video.size - 1000, video.size)
        watch(0, 12_000_000)
        var saved = save(0, 8_388_608)
        watch(12_000_000, 95_000_000)
        used()
        assertTrue("es wurde etwas geloescht", holes.get() > 0)
        // Weit zurueck: Das liegt nicht mehr da und kommt neu.
        watch(1_000_000, 6_000_000)
        // Und ganz nach vorn.
        watch(150_000_000, video.size)
        used()
        // Niemand schaut mehr, der Rest wird gespeichert, auch was laengst geloescht war.
        core.leave()
        saved = save(saved, video.size)
        assertEquals(video.size, saved)
        assertTrue("belegt hoechstens $most", !linux || most in 1..budget + 3_000_000)
        assertEquals(0L, core.status().uploaded)
    }

    @Test fun standGehtHeilDurchDieLeitung() {
        val s = TorrentStatus(3, 4, 5_000_000_000, 6, true, 7, 8_000_000_000, true, List(TorrentStatus.CELLS) { it % 7 == 0 || it > 110 })
        assertEquals(s, TorrentStatus.unpack(s.pack()))
        assertEquals(TorrentStatus(0, 0, 0, 0).copy(map = List(TorrentStatus.CELLS) { false }), TorrentStatus.unpack(TorrentStatus(0, 0, 0, 0).pack()))
    }

    @Test fun planHaeltDenPlatzEin() {
        val random = Random(5)
        for ((size, budget) in listOf(4L shl 20 to 1_000_000_000L, 16L shl 20 to 1_000_000_000L, 1L shl 20 to 700_000_000L)) {
            val last = (20_000_000_000 / size).toInt()
            val plan = Plan(0, last, size, budget)
            assertTrue(plan.works)
            val have = BitSet()
            repeat(2000) {
                val play = random.nextInt(-1, last + 1)
                val save = random.nextInt(-1, last + 1)
                val wanted = plan.wanted(play, save)
                plan.drop(have, wanted, play, save).forEach { p -> assertFalse("nie etwas, was gebraucht wird", wanted[p]); have.clear(p) }
                have.or(wanted)
                assertTrue("${have.cardinality()} von ${plan.room}", have.cardinality() <= plan.room)
                if (play >= 0) assertTrue(have[play])
                // Ein ganzes Stueck fuer Drive am Stueck.
                if (save >= 0) assertTrue((save..minOf(last, save + (Drive.CHUNK / size).toInt() + 1)).all { have[it] })
            }
        }
        // Zuerst weg: angeschaut und gespeichert. Dann, was das Speichern am spaetesten braucht.
        val plan = Plan(0, 999, 1L shl 20, 100L shl 20)
        val have = BitSet().apply { set(0, 100) }
        val drop = plan.drop(have, plan.wanted(80, 0), 80, 0)
        assertTrue("$drop", drop.isNotEmpty() && drop.all { it < 80 } && drop == drop.sortedDescending())
        assertEquals("zuerst der Anfang", (0 until 10).toList(), plan.drop(have, plan.wanted(80, 30), 80, 30).take(10))
        // Wer ganz normal schaut, braucht nie etwas zweimal, auch wenn das Speichern hinterherhinkt.
        for (lag in listOf(0, 3, 7)) {
            val long = Plan(0, 5000, 4L shl 20, 1_000_000_000)
            val there = BitSet()
            val gone = BitSet()
            for (play in 0..5000) {
                val save = if (lag == 0) -1 else play / lag
                val wanted = long.wanted(play, save)
                if (lag == 0) assertFalse("bei $play", wanted.intersects(gone))
                val ahead = BitSet().apply { set(play, 5001); and(wanted) }
                assertFalse("vor dem Player bei $play", ahead.intersects(gone))
                long.drop(there, wanted, play, save).forEach { there.clear(it); gone.set(it) }
                there.or(wanted)
                there.or(long.spare(there, wanted, play, save))
                gone.andNot(there)
                assertTrue(there.cardinality() <= long.room)
            }
        }
        assertFalse("zu wenig Platz fuer grosse Teile", Plan(0, 500, 32L shl 20, 200_000_000).works)
    }

    @Test fun magnetLinkHoltDieDatei(): Unit = with(swarm) {
        // Die uebliche Fassung und eine mit alter und neuer Kennung zugleich.
        for (hybrid in listOf(false, true)) {
            val torrent = torrent(hybrid)
            val seeder = seeder(torrent)
            val hash = Metainfo.read(torrent)!!.hash
            val core = core()
            val got = core.metadata("magnet:?xt=urn:btih:$hash&tr=udp%3A%2F%2Ftracker.invalid%3A80&x.pe=127.0.0.1:${port(seeder)}", 20, folder)
            assertNotNull(got)
            val meta = Metainfo.read(got!!)!!
            assertEquals(hash, meta.hash)
            assertEquals("Metropolis (1927)/metropolis.mp4", meta.videos.single().path)
            assertTrue("der Tracker aus dem Link kommt mit", "tracker.invalid" in String(got, Charsets.ISO_8859_1))
            assertNull("kein Link", core.metadata("quatsch", 1, folder))
            assertNull("niemand da", core.metadata("magnet:?xt=urn:btih:" + "0123456789".repeat(4), 1, folder))
            assertEquals("nichts bleibt haengen", 0, core.sessionForTest.swig().get_torrents().size)
            // Und damit laesst sich der Film laden, wie in der App in einem neuen Durchlauf.
            val next = core()
            val file = next.open(got, meta.videos.single(), File(folder, "magnet${meta.hash}").apply { mkdirs() })
            next.sessionForTest.find(TorrentInfo.bdecode(torrent).infoHash()).swig().connect_peer(peer(seeder))
            var at = 0L
            while (at < film.size) at += next.ready(at, 20_000).also { assertTrue("haengt bei $at", it > 0) }
            assertArrayEquals(film, file.readBytes())
        }
    }
}

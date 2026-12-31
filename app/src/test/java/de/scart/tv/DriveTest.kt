package de.scart.tv

import android.net.Uri
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import de.scart.tv.data.DRIVE_MOVIE
import de.scart.tv.data.DavAccount
import de.scart.tv.data.Drive
import de.scart.tv.data.DriveAccount
import de.scart.tv.data.DriveTalk
import de.scart.tv.data.GoogleSite
import de.scart.tv.data.Playable
import de.scart.tv.data.Prefs
import de.scart.tv.data.ServerAccount
import de.scart.tv.data.ServerKind
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.TORRENT_MOVIE
import de.scart.tv.data.TorrentAccount
import de.scart.tv.torrent.TorrentDataSource
import de.scart.tv.torrent.TorrentStatus
import de.scart.tv.torrent.Torrents.Saving
import de.scart.tv.ui.Screen
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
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

/** Verhaelt sich wie Anmeldung und Drive bei Google, so wie es dort dokumentiert ist. */
class FakeGoogle : AutoCloseable {
    class Stored(val id: String, val name: String, val type: String, val parent: String?, val size: Long) {
        val content = ByteArrayOutputStream()
        val done get() = content.size().toLong() == size
    }

    val stored: MutableList<Stored> = Collections.synchronizedList(mutableListOf())
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    /** Naechste Antworten auf hochgeladene Stuecke, danach geht es normal weiter. */
    val trouble: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    /** Nach so vielen Fragen hat der Nutzer zugestimmt. */
    var pending = 2
    var answer: String? = null
    var scope = "https://www.googleapis.com/auth/drive.file"
    var refresh = "dauerhaft"
    @Volatile var token = "schluessel1"
    var full = false
    private val open = HashMap<String, Stored>()
    private var count = 0

    val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = synchronized(this@FakeGoogle) { answer(request) }
        }
        start()
    }
    val site = GoogleSite(server.url("/"), server.url("/"))
    val account get() = DriveAccount("123-meine.apps.googleusercontent.com", "GOCSPX-geheim", refresh, site)

    private fun json(j: JSONObject, code: Int = 200) = MockResponse(code = code, body = j.toString())
    private fun error(code: Int, reason: String) = json(JSONObject().put("error", JSONObject().put("code", code).put("errors", JSONArray().put(JSONObject().put("reason", reason)))), code)

    private fun answer(r: RecordedRequest): MockResponse {
        val path = r.url.encodedPath
        val body = r.body ?: okio.ByteString.EMPTY
        seen += "${r.method} $path" + (r.headers["Content-Range"]?.let { " $it" } ?: "")
        if (path == "/device/code" || path == "/token") {
            val f = body.utf8().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            if (f["client_id"] != "123-meine.apps.googleusercontent.com") return json(JSONObject().put("error", "invalid_client"), 401)
            if (path == "/device/code") return json(JSONObject().put("device_code", "geraet").put("user_code", "GQVQ-JKEC").put("verification_url", "https://www.google.com/device").put("expires_in", 1800).put("interval", 1))
            if (f["client_secret"] != "GOCSPX-geheim") return json(JSONObject().put("error", "invalid_client"), 401)
            if (f["grant_type"] == "refresh_token") return if (f["refresh_token"] != refresh) json(JSONObject().put("error", "invalid_grant"), 400)
            else json(JSONObject().put("access_token", token).put("expires_in", 3599))
            answer?.let { return json(JSONObject().put("error", it), 403) }
            if (pending-- > 0) return json(JSONObject().put("error", "authorization_pending"), 428)
            return json(JSONObject().put("access_token", token).put("refresh_token", refresh).put("scope", scope).put("expires_in", 3599))
        }
        if (r.headers["Authorization"] != "Bearer $token") return error(401, "authError")
        return when {
            path == "/drive/v3/about" -> json(JSONObject().put("storageQuota", JSONObject().put("limit", "5000000000000").put("usage", "1200000000000")))
            path == "/drive/v3/files" && r.method == "GET" -> {
                val q = r.url.queryParameter("q")!!
                val name = Regex("name = '((?:[^'\\\\]|\\\\.)*)'").find(q)?.groupValues?.get(1)?.replace("\\'", "'")
                val folder = "vnd.google-apps.folder" in q
                json(JSONObject().put("files", JSONArray(stored.filter { (it.type.endsWith("folder")) == folder && (folder || it.done) && (name == null || it.name == name) }.map {
                    JSONObject().put("id", it.id).put("name", it.name).put("size", "${it.size}").put("modifiedTime", "2026-12-31T12:00:00.000Z")
                })))
            }
            path == "/drive/v3/files" -> JSONObject(body.utf8()).let { j -> Stored("ordner${++count}", j.getString("name"), j.getString("mimeType"), null, 0) }.let { stored += it; json(JSONObject().put("id", it.id)) }
            path == "/upload/drive/v3/files" && r.method == "POST" -> {
                if (full) return error(403, "storageQuotaExceeded")
                val j = JSONObject(body.utf8())
                val f = Stored("film${++count}", j.getString("name"), j.getString("mimeType"), j.getJSONArray("parents").getString(0), r.headers["X-Upload-Content-Length"]!!.toLong())
                open["$count"] = f
                MockResponse.Builder().setHeader("Location", server.url("/upload/drive/v3/files?uploadType=resumable&upload_id=$count").toString()).build()
            }
            path == "/upload/drive/v3/files" -> put(r, body)
            path.startsWith("/drive/v3/files/") -> {
                val f = stored.first { it.id == path.substringAfterLast('/') }
                val from = r.headers["Range"]?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                MockResponse.Builder().code(206).body(Buffer().write(f.content.toByteArray(), from, (f.size - from).toInt())).build()
            }
            else -> MockResponse(code = 404)
        }
    }

    private fun put(r: RecordedRequest, body: okio.ByteString): MockResponse {
        val f = open[r.url.queryParameter("upload_id")] ?: return MockResponse(code = 404)
        val range = r.headers["Content-Range"]!!.removePrefix("bytes ")
        if (!range.startsWith("*")) {
            when (val t = trouble.removeFirstOrNull()) {
                null -> Unit
                // Google hat nur einen Teil behalten.
                308 -> body.toByteArray().let { f.content.write(it, 0, 256 * 1024) }.also { return more(f) }
                404 -> { open.clear(); return MockResponse(code = 404) }
                else -> return MockResponse(code = t)
            }
            assertEquals("lueckenlos", f.content.size().toLong(), range.substringBefore('-').toLong())
            assertTrue("Vielfaches von 256 KB oder das Ende", body.size % (256 * 1024) == 0 || range.substringAfter('-').substringBefore('/').toLong() == f.size - 1)
            f.content.write(body.toByteArray())
        }
        if (!f.done) return more(f)
        if (f !in stored) stored += f
        return json(JSONObject().put("id", f.id))
    }

    private fun more(f: Stored) = MockResponse.Builder().code(308).apply { if (f.content.size() > 0) setHeader("Range", "bytes=0-${f.content.size() - 1}") }.build()

    override fun close() = server.close()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class DriveTest {
    private val fake = Fake()
    private val google = FakeGoogle()
    private val own = fake.library.drive.also { it.googleSite = google.site }

    @After fun end() {
        fake.close()
        google.close()
    }

    private fun fails(block: suspend () -> Unit) = assertThrows(SourceException::class.java) { runBlocking { block() } }.message

    @Test fun anmeldungMitCode() = runBlocking {
        assertEquals(tr(R.string.drive_client_wrong), fails { own.google("falsch", "GOCSPX-geheim").code() })
        val login = own.google("123-meine.apps.googleusercontent.com", "GOCSPX-geheim")
        val code = login.code()
        assertEquals("GQVQ-JKEC" to "https://www.google.com/device", code.text to code.page)
        assertNull(login.account(code))
        assertNull(login.account(code))
        google.scope = "openid"
        assertEquals("Haken vergessen", tr(R.string.drive_no_right), fails { login.account(code) })
        google.scope = "email https://www.googleapis.com/auth/drive.file"
        val account = login.account(code)!!
        google.answer = "access_denied"
        assertEquals(tr(R.string.drive_denied), fails { login.account(code) })
        google.answer = "expired_token"
        assertEquals(tr(R.string.drive_late), fails { login.account(code) })
        assertEquals("falscher Schluessel", tr(R.string.drive_client_wrong), fails { google.answer = null; own.google("123-meine.apps.googleusercontent.com", "x").account(code) })

        own.connect(account)
        assertTrue(own.state.value.visible)
        assertEquals("uebersteht einen Neustart", account, fake.library.prefs.storage(own.storage).account)
        assertFalse("nicht im Klartext", "GOCSPX-geheim" in account.toString())
        assertEquals(3_800_000_000_000L, own.drive!!.free())
        // Google tauscht den kurzlebigen Schluessel vorzeitig aus: Das merkt niemand.
        google.token = "schluessel2"
        assertEquals(3_800_000_000_000L, own.drive!!.free())
        // Zugang bei Google entfernt.
        google.token = "schluessel3"
        google.refresh = "anders"
        assertEquals(tr(R.string.drive_expired), fails { own.drive!!.free() })
    }

    private class Whole(override val file: File) : Drive.Supply {
        override val size = file.length()
        override suspend fun ready(at: Long, count: Long) = Unit
    }

    @Test fun hochladenUebersteht() = runBlocking {
        own.connect(google.account)
        val drive = own.drive!!.apply { pause = 1 }
        val film = Random(3).nextBytes(20_000_001)
        val file = File(fake.context.cacheDir, "film.mp4").apply { writeBytes(film) }
        val sessions = ArrayList<String>()
        val steps = ArrayList<Long>()
        // Aussetzer, halb angekommenes Stueck, zu viele Anfragen, und der kurzlebige Schluessel laeuft ab.
        google.trouble += listOf(503, 308, 429, 500)
        drive.upload("Der General (1926).mp4", Whole(file), null, { sessions += it }) { steps += it; if (steps.size == 3) google.token = "neu" }
        val got = google.stored.last()
        assertArrayEquals(film, got.content.toByteArray())
        assertEquals(1, sessions.size)
        assertEquals("video/mp4" to google.stored.single { it.name == "Scart" }.id, got.type to got.parent)
        assertEquals(steps.sorted(), steps)

        // Noch einmal dasselbe: Es liegt schon da.
        google.seen.clear()
        drive.upload("Der General (1926).mp4", Whole(file), null, {}) {}
        assertEquals(listOf("GET /drive/v3/files"), google.seen.toList())

        // Eine angefangene Uebertragung geht an derselben Stelle weiter, auch nach einem Neustart.
        var session: String? = null
        val cut = launch { drive.upload("Zwei.mkv", object : Drive.Supply by Whole(file) {
            override suspend fun ready(at: Long, count: Long) { if (at >= Drive.CHUNK) delay(60_000) }
        }, null, { session = it }) {} }
        withTimeout(10_000) { while (google.seen.none { it.endsWith("bytes 0-${Drive.CHUNK - 1}/${film.size}") }) delay(10) }
        delay(100)
        cut.cancel()
        cut.join()
        google.seen.clear()
        drive.upload("Zwei.mkv", Whole(file), session, {}) {}
        assertArrayEquals(film, google.stored.last().content.toByteArray())
        assertTrue("nichts doppelt: ${google.seen}", google.seen.none { "bytes 0-" in it } && google.seen.first().endsWith("bytes */${film.size}"))

        // Google kennt sie nicht mehr: von vorn.
        google.trouble += 404
        drive.upload("Drei.mkv", Whole(file), null, { sessions += it }) {}
        assertEquals(3, sessions.size)
        assertArrayEquals(film, google.stored.last().content.toByteArray())
        assertEquals("ein Ordner fuer alles", 1, google.stored.count { it.name == "Scart" })

        google.full = true
        assertEquals(tr(R.string.drive_full), fails { drive.upload("Vier.mkv", Whole(file), null, {}) {} })
    }

    @Test fun zugangAusAllemMoeglichen() {
        val want = "123-ab.apps.googleusercontent.com" to "GOCSPX-x_Y-1"
        assertEquals(want, DriveTalk.find("Client-ID 123-ab.apps.googleusercontent.com Clientschlüssel GOCSPX-x_Y-1"))
        assertEquals(want, DriveTalk.find("GOCSPX-x_Y-1123-ab.apps.googleusercontent.com".replace("-1123", "-1 123")))
        assertEquals("123-ab.apps.googleusercontent.com" to "alt", DriveTalk.find("""{"client_id":"123-ab.apps.googleusercontent.com","client_secret" : "alt"}"""))
        for (bad in listOf("", "GOCSPX-x", "123-ab.apps.googleusercontent.com")) assertNull(DriveTalk.find(bad))
    }

    @Test fun namen() {
        for ((path, name) in listOf(
            "Metropolis (1927)/metropolis.mp4" to "Metropolis (1927).mp4", "der.general.1926.1080p.mkv" to "Der General (1926) 1080p.mkv",
            "Les Vampires/Les Vampires S01E03 - Das rote Buch.AVI" to "Les Vampires S01E03 - Das rote Buch.avi",
        )) assertEquals(name, Drive.name(path))
    }

    @Test fun torrentLandetBeimSchauenInDrive(): Unit = Swarm().use { swarm ->
        val torrents = fake.library.torrents!!
        runBlocking {
            torrents.part.load {}
            fake.library.torrent.connect(TorrentAccount)
            fake.guard.setRoute(CountingRoute())
            own.connect(google.account)
        }
        val torrent = swarm.torrent()
        val seeder = swarm.seeder(torrent, rate = 2_500_000)
        val engines = ArrayList<LocalEngine>()
        fake.startTorrents = {
            lateinit var e: LocalEngine
            e = LocalEngine(swarm) { e.core.handleForTest!!.swig().connect_peer(swarm.peer(seeder)) }
            // Der erste kommt nur bis zum Ende des ersten Stuecks.
            if (engines.isEmpty()) e.most = Drive.CHUNK
            e.also { engines += it }
        }
        runBlocking { torrents.add("", torrent) }
        val entry = torrents.list.value.single()
        val url = runBlocking { torrents.entries().single().url.toString() }
        assertTrue("ohne Haken passiert nichts", torrents.saving.value.isEmpty())
        runBlocking { torrents.setSaving(entry, true) }
        assertEquals(Saving.Waiting, torrents.saving.value[entry.hash])
        val temp = fake.context.cacheDir.resolve("torrent")
        fun wait(what: String, check: () -> Boolean) { for (i in 0 until 600) if (!check()) Thread.sleep(50); assertTrue("$what: ${torrents.saving.value} ${google.seen.takeLast(4)}", check()) }
        fun uploads() = google.seen.filter { it.startsWith("PUT") && "bytes *" !in it }

        // Kurz angeschaut, dann ist das VPN weg.
        torrents.keep(url)
        val source = TorrentDataSource(torrents)
        source.open(DataSpec(Uri.parse(url), 0, C.LENGTH_UNSET.toLong()))
        val start = ByteArray(1000).also { source.read(it, 0, it.size) }
        assertArrayEquals(swarm.film.copyOf(1000), start)
        source.close()
        wait("speichert") { torrents.saving.value[entry.hash] is Saving.Running }
        wait("erstes Stueck oben") { uploads().isNotEmpty() }
        engines.last().gone = true
        wait("angehalten") { torrents.saving.value[entry.hash] == Saving.Waiting }
        val before = uploads().size

        // Wieder angeschaut und gleich beendet: Das Speichern laeuft trotzdem zu Ende.
        val again = TorrentDataSource(torrents)
        again.open(DataSpec(Uri.parse(url), 8_500_000, C.LENGTH_UNSET.toLong()))
        again.read(start, 0, start.size)
        assertArrayEquals(swarm.film.copyOfRange(8_500_000, 8_501_000), start)
        again.close()
        torrents.keep(null)
        wait("fertig") { torrents.saving.value[entry.hash] == Saving.Done }
        val got = google.stored.last()
        assertEquals("Metropolis (1927).mp4", got.name)
        assertArrayEquals(swarm.film, got.content.toByteArray())
        assertEquals("ohne etwas doppelt zu schicken", 2, uploads().size)
        assertEquals(1, before)
        wait("danach ist der Stick wieder leer") { !temp.exists() }

        // Und jetzt steht der Film im eigenen Bereich und laeuft von dort.
        val lib = fake.library
        val film = runBlocking { withTimeout(10_000) { while (lib.dao.newest(DRIVE_MOVIE, 9, 0).isEmpty()) delay(20) }; lib.dao.title(lib.dao.newest(DRIVE_MOVIE, 9, 0).single().key)!! }
        assertEquals("Metropolis" to 1927, film.name to film.year)
        val from = lib.url(Playable(film, null))
        fake.http.newCall(Request.Builder().url(from).header("Range", "bytes=9000000-").build()).execute().use { assertArrayEquals(swarm.film.copyOfRange(9_000_000, swarm.film.size), it.body.bytes()) }
        assertTrue("der Schluessel geht nur an Google", fake.requests.none { "schluessel" in it })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class BigMovieTest {
    /** Player und Google Drive wandern gemeinsam durch einen Film, fuer den das Geraet nie genug Platz haette. */
    @Test fun grosserFilmDirektNachDrive(): Unit = Swarm(150_000_777).use { swarm -> FakeGoogle().use { google -> Fake().use { fake ->
        val torrents = fake.library.torrents!!
        fake.library.drive.googleSite = google.site
        runBlocking {
            torrents.part.load {}
            fake.library.torrent.connect(TorrentAccount)
            fake.guard.setRoute(CountingRoute())
            fake.library.drive.connect(google.account)
            torrents.add("", swarm.torrent())
        }
        val seeder = swarm.seeder(swarm.torrent())
        val engines = ArrayList<LocalEngine>()
        fake.startTorrents = {
            lateinit var e: LocalEngine
            e = LocalEngine(swarm) { e.core.handleForTest!!.swig().connect_peer(swarm.peer(seeder)) }
            e.also { engines += it }
        }
        val entry = torrents.list.value.single()
        runBlocking { torrents.setSaving(entry, true) }
        val url = runBlocking { torrents.entries().single().url.toString() }
        fake.free = 300_000_000 + 60_000_000
        fake.holes = false
        assertThrows("ohne Loecher geht es nicht", de.scart.tv.torrent.TorrentException::class.java) { torrents.open(url) }
        fake.holes = true
        val temp = fake.context.cacheDir.resolve("torrent")
        var most = 0L
        fun used() {
            val f = temp.walk().find { it.extension == "mp4" } ?: return
            if (Swarm.linux) most = maxOf(most, Runtime.getRuntime().exec(arrayOf("stat", "-c", "%b", f.path)).inputStream.bufferedReader().readText().trim().toLong() * 512)
        }
        torrents.keep(url)
        val source = TorrentDataSource(torrents)
        source.open(DataSpec(Uri.parse(url), 0, C.LENGTH_UNSET.toLong()))
        val buffer = ByteArray(1024 * 1024)
        var at = 0
        while (at < 110_000_000) {
            val n = source.read(buffer, 0, buffer.size)
            assertTrue("bei $at", n > 0 && java.util.Arrays.equals(buffer, 0, n, swarm.film, at, at + n))
            at += n
            if (at / 20_000_000 != (at - n) / 20_000_000) used()
        }
        source.close()
        assertEquals("nur ein Fenster", 60_000_000L, engines.single().budget)
        // Vor dem Ende aufgehoert: Gespeichert wird trotzdem alles.
        torrents.keep(null)
        for (i in 0 until 1200) if (torrents.saving.value[entry.hash] !is Saving.Done) { Thread.sleep(100); if (i % 20 == 0) used() }
        assertEquals(Saving.Done, torrents.saving.value[entry.hash])
        assertArrayEquals(swarm.film, google.stored.last().content.toByteArray())
        assertTrue("belegt hoechstens $most", !Swarm.linux || most in 1..68_000_000)
        for (i in 0 until 100) if (temp.exists()) Thread.sleep(50)
        assertFalse(temp.exists())
    } } }
}

class DriveScreenTest : UiBase() {
    private val google = FakeGoogle()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @After fun closeGoogle() = google.close()

    @Test fun verbindenUndVormerken() {
        val lib = fake.library
        val torrents = lib.torrents!!
        lib.drive.googleSite = google.site
        runBlocking {
            fake.connected()
            torrents.part.load {}
            fake.guard.setRoute(CountingRoute())
            lib.torrent.connect(TorrentAccount)
            torrents.add("", fakeTorrent("Metropolis (1927)", "Metropolis (1927).mp4" to 1_400_000_000L))
            torrents.add("", fakeTorrent("Nosferatu (1922)", "Nosferatu (1922).mkv" to 900_000_000L))
            lib.torrent.reload()
        }
        app.switch(Screen.TorrentSetup)
        show()
        until("Seite") { focused == "Torrent hinzufügen" && shown("Nosferatu") }
        press(RIGHT)
        assertEquals("Google Drive", focused)
        press(OK)
        until("Einrichten") { focused == "Vom Handy einrichten" }
        shot("96-drive-einrichten")
        press(OK)
        until("QR-Code") { focused == "Abbrechen" && shown("Mit dem Handy scannen") }
        shot("96-drive-scannen")
        val phone = FakePhone(lib.lastLineForTest!!.pairing)
        assertEquals("Schritt 1 von 5", phone.page().getString("above"))
        assertEquals("https://console.cloud.google.com/projectcreate", phone.page().getJSONArray("links").getJSONArray(0).getString(1))
        until("der Fernseher geht mit") { shown("Schritt 1 von 5") && shown("Projekt anlegen") }
        repeat(2) { phone.send("next") }
        phone.send("back")
        until("Schritt 2") { shown("Schritt 2 von 5") && shown("Google Drive einschalten") }
        shot("96-drive-schritt")
        repeat(9) { phone.send("next") }
        assertEquals("am Ende ist Schluss", "Schritt 5 von 5", phone.page().getString("above"))
        phone.send("send", "irgendwas")
        until("fehlt etwas") { shown("Darin steckt kein vollständiger Zugang") }
        phone.send("send", "123-falsch.apps.googleusercontent.com GOCSPX-geheim")
        until("Google kennt ihn nicht") { shown("Google kennt diese Angaben nicht") && phone.page().getString("problem").isNotEmpty() }
        google.pending = 100
        phone.send("send", file = """{"installed":{"client_id":"123-meine.apps.googleusercontent.com","client_secret":"GOCSPX-geheim","redirect_uris":[]}}""".toByteArray())
        until("Code") { shown("GQVQ-JKEC") && focused == "Abbrechen" }
        assertEquals("GQVQ-JKEC", phone.page().getString("code"))
        shot("97-drive-code")
        google.pending = 0
        until("verbunden") { focused == "Trennen" && shown("3,8 TB frei") }
        until("auch am Handy") { runCatching { phone.page().getString("title") }.getOrDefault("Verbunden") == "Verbunden" }
        shot("98-drive-verbunden")
        press(BACK)
        until("zurueck") { shown("Nosferatu") && focused != "(kein Fokus)" }
        for (i in 0 until 4) if (!focused.startsWith("Nosferatu") && !focused.startsWith("Metropolis")) press(DOWN)
        val name = focused.substringBefore(',')
        assertTrue(focused, "OK für Optionen" in focused)
        press(OK)
        until("Auswahl") { shown("In Google Drive speichern") }
        shot("99-torrent-optionen")
        press(DOWN, UP, OK)
        until("vorgemerkt") { shown("Kommt beim Abspielen in Google Drive") && focused.startsWith(name) }
        shot("99-torrent-vorgemerkt")
        press(OK)
        until("Auswahl") { shown("Nicht in Google Drive speichern") }
        press(DOWN, OK)
        until("weg") { torrents.list.value.size == 1 && focused == "Torrent hinzufügen" }
    }

    /** Ein Torrent, der gerade laeuft, ohne dass wirklich etwas laedt. */
    private class Shown : de.scart.tv.torrent.TorrentEngine {
        var n = 0
        var now = TorrentStatus(0, 0, 0, 0)
        override fun metadata(magnet: String, seconds: Int, into: File) = false
        override fun open(torrent: File, file: de.scart.tv.torrent.TorrentFile, folder: File, budget: Long) = File(folder, "x")
        override fun ready(at: Long, wait: Int) = 0L
        override fun have(at: Long) = 0L
        override fun leave() = Unit
        override fun page(url: String) = ""
        override fun seenAs() = emptyList<String>()
        override fun status() = TorrentStatus.unpack(now.copy(rate = if (now.rate == 0) 0 else now.rate + (kotlin.math.sin(n++ / 2.0) * 1_500_000).toInt()).pack())
        override fun close() = Unit
    }

    @Test fun anzeigeWaehrendDesFilms() {
        val lib = fake.library
        val torrents = lib.torrents!!
        val engine = Shown()
        fake.startTorrents = { engine }
        lib.drive.googleSite = google.site
        runBlocking {
            fake.connected()
            torrents.part.load {}
            fake.guard.setRoute(CountingRoute())
            lib.torrent.connect(TorrentAccount)
            torrents.add("", fakeTorrent("Metropolis (1927)", "Metropolis (1927).mp4" to 20_000_000_000L))
            lib.torrent.reload()
            withTimeout(10_000) { while (lib.dao.newest(TORRENT_MOVIE, 9, 0).isEmpty()) delay(20) }
        }
        val film = runBlocking { lib.dao.newest(TORRENT_MOVIE, 9, 0).single() }
        show()
        rule.runOnUiThread { app.open(Screen.Play(film.key, null, true)) }
        until("spielt") { player.opened.lastOrNull()?.startsWith("https://torrent.invalid/") == true }
        assertFalse("vorher ist nichts zu sehen", shown("Seeder"))
        kotlin.concurrent.thread { torrents.open(player.opened.last()) }.join()
        press(UP)
        until("sucht") { shown("Suche Verbindungen") && shown("Seeder: 0  ·  Verbindungen: 0") }
        engine.now = TorrentStatus(31, 5_200_000, 4_000_000_000, 0, false, 14, 1_900_000_000, false, List(TorrentStatus.CELLS) { it in 30..52 || it == 119 })
        rule.runOnUiThread { player.move(620_000) }
        until("laedt") { press(UP); shown("Seeder: 14  ·  Verbindungen: 31") && shown("Im Voraus: 3 Min.") && (torrents.live.value?.rates?.size ?: 0) > 8 }
        shot("99-anzeige")
        until("geht mit den Tasten weg") { !shown("Seeder") }
        press(BACK)
        until("und mit dem Film") { torrents.live.value == null }
    }

    @Test fun allesPasstInsMenue() {
        val prefs = Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext(), FlipCrypto)
        for (s in Storage.entries) prefs.storage(s).run {
            account = when (s) {
                Storage.Torrent -> TorrentAccount
                Storage.Drive -> google.account
                Storage.Server -> ServerAccount(ServerKind.Jellyfin, google.site.api, "t", "u", "s", "g")
                else -> DavAccount.parse("http://127.0.0.1:9/", "a", "b")
            }
            on = true
            sync = 1_900_000_000_000
        }
        runBlocking {
            fake.connected()
            fake.library.profiles.add(false)
        }
        show()
        until("Wer schaut") { focused.startsWith("Profil 1") }
        press(OK)
        rule.runOnUiThread { app.switch(Screen.Torrents) }
        until("Menue") { rule.onAllNodesWithContentDescription("Einstellungen").fetchSemanticsNodes().isNotEmpty() }
        shot("99-menue-voll")
        val high = rule.onRoot().fetchSemanticsNode().boundsInRoot.height
        val names = listOf("Start", "Eigene Medien", "Torrents", "Google Drive", "Profile", "Einstellungen")
        for (n in names) rule.onAllNodesWithContentDescription(n).fetchSemanticsNodes().first().let { assertTrue("$n ${it.boundsInRoot}", it.positionInRoot.y >= 8 && it.positionInRoot.y + it.size.height <= high - 8) }
    }
}

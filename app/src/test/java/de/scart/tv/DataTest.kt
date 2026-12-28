package de.scart.tv

import de.scart.tv.data.Account
import de.scart.tv.data.CleanName
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.data.Playable
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.SyncState
import de.scart.tv.data.Xtream
import de.scart.tv.data.imageUrl
import de.scart.tv.ui.resumeEpisode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class DataTest {
    private val fake by lazy { Fake() }

    @After fun close() = fake.close()

    @Test fun namen() {
        val cases = mapOf(
            "DE - Metropolis (1927)" to CleanName("Metropolis", 1927),
            "|DE| Der General (1926) [HD]" to CleanName("Der General", 1926),
            "[DE] Faust" to CleanName("Faust", null),
            "4K-DE - Dune (2021) (MULTI)" to CleanName("Dune", 2021),
            "DE: Das Boot - 1981" to CleanName("Das Boot", 1981),
            "2001: Odyssee im Weltraum (1968)" to CleanName("2001: Odyssee im Weltraum", 1968),
            "1917 (2019)" to CleanName("1917", 2019),
            "IT (2017)" to CleanName("IT", 2017),
            "WALL-E (2008)" to CleanName("WALL-E", 2008),
            "X-Men: Apocalypse (2016) 4K" to CleanName("X-Men: Apocalypse", 2016),
            "Blade Runner 2049 (2017)" to CleanName("Blade Runner 2049", 2017),
            "Wonder Woman 1984" to CleanName("Wonder Woman 1984", null),
            "EN" to CleanName("EN", null),
            "In the Mood for Love (2000)" to CleanName("In the Mood for Love", 2000),
        )
        cases.forEach { (raw, want) -> assertEquals(raw, want, Names.clean(raw)) }
        assertEquals("fantomas uber strasse", Names.fold("Fantômas: Über-Straße!"))
    }

    @Test fun kontoAusEingaben() {
        assertEquals("https://beispiel.de:8080/", Account.parse(" beispiel.de:8080 ", "a", "b")!!.base.toString())
        val link = Account.parse("http://x.tv:80/get.php?username=u1&password=p%201&type=m3u_plus", "", "")!!
        assertEquals("http://x.tv/", link.base.toString())
        assertEquals("u1" to "p 1", link.user to link.pass)
        assertNull(Account.parse("x.tv", "", ""))
        assertNull(Account.parse("ht tp://", "a", "b"))
        assertFalse("geheim" in Account.parse("x.tv", "a", "geheim").toString())
    }

    @Test fun sonderzeichenInZugangsdatenBleibenEinPfadteil() {
        val a = Account.parse("http://x.tv", "a/b", "c?d#e")!!
        assertEquals("http://x.tv/movie/a%2Fb/c%3Fd%23e/7.mkv", Xtream(fake.http, a).streamUrl(MOVIE, 7, "mkv"))
    }

    @Test fun listenformate() {
        val keys = setOf("id", "b")
        val want = listOf(mapOf("id" to "1", "b" to "x"), mapOf("id" to "2"))
        assertEquals(want, Xtream.readList("""[{"id":1,"b":["x","y"],"c":{"d":1}},{"id":"2","b":null}]""", keys))
        assertEquals(want, Xtream.readList("""{"0":{"id":1,"b":"x"},"1":{"id":"2","b":[]}}""", keys))
        assertEquals(emptyList<Any>(), Xtream.readList("false", keys))
    }

    @Test fun nurNetzbilder() {
        assertEquals("https://a.b/c.jpg", imageUrl(" https://a.b/c.jpg "))
        listOf("file:///data/x", "content://x/y", "", null, "http://").forEach { assertNull(it, imageUrl(it)) }
    }

    @Test fun folgenformate() {
        val e = """{"id":"%d","episode_num":%d,"title":"X - S01E0%d - Name %d"}"""
        fun ep(n: Int) = e.format(n, n, n, n)
        val shapes = listOf(JSONObject("""{"1":[${ep(1)},${ep(2)}]}"""), JSONArray("[[${ep(1)},${ep(2)}]]"), JSONArray("[${ep(1)},${ep(2)}]"))
        shapes.forEach { s ->
            val list = Library.toEpisodes("s1", s)
            assertEquals(s.toString(), listOf("Name 1", "Name 2"), list.map { it.name })
            assertEquals(listOf(1, 1), list.map { it.season })
        }
        assertEquals("", Library.episodeName("Serie S02E04"))
        assertEquals(emptyList<Any>(), Library.toEpisodes("s1", null))
    }

    @Test fun abrufFuelltBibliothek() = runBlocking {
        fake.connected()
        val dao = fake.library.dao
        assertEquals(mapOf(MOVIE to 12, SERIES to 3, LIVE to 5), dao.counts().associate { it.kind to it.count })
        assertEquals(listOf("Science-Fiction", "Horror", "Komödie"), dao.categories(MOVIE).map { it.name })
        assertEquals("Metropolis", dao.newest(MOVIE, 1, 0).single().name)
        assertEquals("s2", fake.library.search("FANTOMAS").single().key)
        assertEquals("Der müde Tod", fake.library.search("mude t").single().name)
        assertEquals(emptyList<Any>(), fake.library.search("%"))
    }

    @Test fun kurzeTitelStehenInDerSucheVorn() = runBlocking {
        fake.connected()
        val lib = fake.library
        assertEquals(listOf("Faust", "Fantômas"), lib.search("fa").map { it.name })
        // Mehr Treffer, als die Suche zeigt: Der kurze Titel steht im Alphabet ganz hinten und muss trotzdem vorn sein.
        val m = lib.dao.title("m1")!!
        fun film(n: Int, name: String) = m.copy(key = "m9$n", sourceId = 9000L + n, name = name, fold = Names.fold(name), tmdbId = null)
        lib.dao.run { putTitles((100..179).map { film(it, "Zoo Abenteuer $it") } + film(1, "Zoo Zug")) }
        val hits = lib.search("zoo")
        assertEquals(60, hits.size)
        assertEquals("Zoo Zug", hits.first().name)
    }

    @Test fun falscheAnmeldungWirdNichtGespeichert() = runBlocking {
        val wrong = Account.parse(fake.server.url("/").toString(), "nutzer", "falsch")!!
        val e = assertThrows(SourceException::class.java) { runBlocking { fake.library.connect(wrong) } }
        assertEquals("Benutzername oder Passwort ist falsch.", e.message)
        assertNull(fake.library.prefs.account)
        assertNull(fake.library.account.value)
    }

    @Test fun zugangsdatenLiegenNichtImKlartext() = runBlocking {
        fake.connected()
        val raw = fake.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse(raw, "geheim" in raw || "nutzer" in raw)
        assertEquals("geheim", fake.library.prefs.account!!.pass)
    }

    @Test fun entfernteTitelVerschwindenVerlaufBleibt() = runBlocking {
        fake.connected()
        val lib = fake.library
        val film = lib.dao.title("m2")!!
        lib.saveProgress(Playable(film, null), 600_000, 5_000_000)
        fake.movies.removeAll { it.id == 2 }
        resync()
        assertNull(lib.dao.title("m2"))
        assertEquals(emptyList<Any>(), lib.dao.continueWatching().first())
        fake.movies += FakeMovie(2, "DE - Nosferatu (1922)", 2, 7.7)
        resync()
        assertEquals("m2", lib.dao.continueWatching().first().single().title.key)
    }

    @Test fun serverfehlerLoeschtNichts() = runBlocking {
        fake.connected()
        fake.broken = true
        fake.library.refresh()
        val s = withTimeout(10_000) { fake.library.sync.first { it is SyncState.Failed } } as SyncState.Failed
        assertEquals("Der Server meldet einen Fehler (500).", s.message)
        assertEquals(20, fake.library.dao.counts().sumOf { it.count })
    }

    @Test fun leereAntwortLoeschtNichts() = runBlocking {
        fake.connected()
        fake.movies.clear()
        resync()
        assertEquals(12, fake.library.dao.counts().first { it.kind == MOVIE }.count)
    }

    @Test fun tmdbErgaenztUndWirdGemerkt() = runBlocking {
        fake.connected()
        val lib = fake.library
        val e = lib.enrich(lib.dao.title("m1")!!, full = true)
        assertTrue(e.logo, e.logo!!.endsWith("/w500/l-Metropolis.png"))
        assertEquals(153, e.minutes)
        assertEquals("Maria", e.cast.first().role)
        val before = fake.requests.size
        lib.enrich(lib.dao.title("m1")!!, full = true)
        assertEquals(before, fake.requests.size)
        assertEquals(e, lib.dao.extra("m1"))
    }

    @Test fun tmdbSucheNimmtNurSichereTreffer() = runBlocking {
        fake.connected()
        val lib = fake.library
        assertEquals("Jahr entscheidet", 10728, lib.enrich(lib.dao.title("m7")!!, full = false).tmdbId)
        val none = lib.enrich(lib.dao.title("m3")!!, full = true)
        assertNull("falscher Film darf nicht passen", none.tmdbId)
        assertNull(none.logo)
        assertEquals("Handlung aus der Quelle.", none.plot)
        assertEquals(listOf("Erste Person", "Zweite Person"), none.cast.map { it.name })
    }

    @Test fun ohneSchluesselKeineAnfrageAnTmdb() = runBlocking {
        fake.connected(tmdb = false)
        val lib = fake.library
        assertEquals("Handlung aus der Quelle.", lib.enrich(lib.dao.title("m1")!!, full = false).plot)
        assertTrue(fake.requests.none { "tmdb" in it })
        // Gegenprobe: mit Schluessel wird gefragt.
        lib.setTmdbKey("k")
        lib.enrich(lib.dao.title("m1")!!, full = false)
        assertTrue(fake.requests.any { "tmdb/3/movie/19" in it })
    }

    @Test fun abgelehnterTmdbSchluesselWirdNichtGespeichert() = runBlocking {
        fake.tmdbKeyOk = false
        assertFalse(fake.library.setTmdbKey("falsch"))
        assertNull(fake.library.prefs.tmdbKey)
    }

    @Test fun senderNamen() {
        assertEquals("Das Erste HD", Names.channel("DE: Das Erste HD"))
        assertEquals("3SAT", Names.channel("|DE| 3SAT"))
        assertEquals("ZDF", Names.channel(" ZDF "))
        listOf("##### SPORT #####", "--- DE ---", "== HD ==", "").forEach { assertNull(it, Names.channel(it)) }
    }

    @Test fun senderInDerReihenfolgeDerQuelleMitProgramm() = runBlocking {
        fake.connected()
        val lib = fake.library
        assertEquals(listOf("DE | Vollprogramm", "DE | Nachrichten"), lib.dao.categories(LIVE).map { it.name })
        val all = lib.dao.inCategory(LIVE, "20", 50, 0)
        assertEquals(listOf("Das Erste HD", "ZDF HD", "3SAT"), all.map { it.name })
        assertTrue(lib.url(Playable(all[0], null)).endsWith("/live/nutzer/geheim/301.ts"))
        assertEquals("l302", lib.search("zdf").single().key)
        assertEquals(listOf("Jetzt läuft das", "Und danach dies"), lib.guide(all[0]).map { it.title })
        val before = fake.requests.size
        lib.guide(all[0])
        assertEquals("fuenf Minuten gemerkt", before, fake.requests.size)
        assertEquals(emptyList<Any>(), lib.guide(all[2]))
    }

    @Test fun programmtexteAuchOhneBase64() {
        val list = Library.toPrograms(JSONObject("""{"epg_listings":[{"title":"Tatort: Köln!","start_timestamp":"200","stop_timestamp":"300"},{"title":"VGF0b3J0","start_timestamp":"100","stop_timestamp":"200"},{"title":"kaputt","start_timestamp":"9","stop_timestamp":"1"}]}"""))
        assertEquals(listOf("Tatort", "Tatort: Köln!"), list.map { it.title })
        assertEquals(emptyList<Any>(), Library.toPrograms(JSONObject()))
    }

    @Test fun senderLandenNichtInWeiterschauenAberInFavoriten() = runBlocking {
        fake.connected()
        val lib = fake.library
        lib.saveProgress(Playable(lib.dao.title("l301")!!, null), 600_000, 5_000_000)
        assertEquals(emptyList<Any>(), lib.dao.continueWatching().first())
        lib.toggleFavorite("l301")
        assertEquals("l301", lib.dao.favorites().first().single().key)
    }

    @Test fun vorhandeneInstallationLaedtNachEinemUpdateNeu() = runBlocking {
        fake.connected()
        val lib = fake.library
        val before = lib.version.value
        lib.refreshIfOld()
        assertEquals("frisch geladen, nichts zu tun", before, lib.version.value)
        lib.prefs.format = 1
        lib.refreshIfOld()
        withTimeout(10_000) { lib.version.first { it > before } }
        val done = lib.version.value
        lib.refreshIfOld()
        assertEquals("nur einmal", done, lib.version.value)
    }

    @Test fun fortsetzenUndNaechsteFolge() = runBlocking {
        fake.connected()
        val lib = fake.library
        val serie = lib.dao.title("s1")!!
        val eps = lib.loadEpisodes(serie)
        assertEquals(12, eps.size)
        assertEquals("Der Kopf", eps.first().name)
        assertEquals(eps[0], resumeEpisode(eps, emptyList()))

        lib.saveProgress(Playable(serie, eps[0]), 10_000, 2_400_000)
        assertEquals("kurz hineingesehen zaehlt nicht", emptyList<Any>(), lib.dao.progressOf(listOf("s1")).first())
        lib.saveProgress(Playable(serie, eps[0]), 900_000, 2_400_000)
        assertEquals(eps[0], resumeEpisode(eps, lib.dao.progressOf(listOf("s1")).first()))

        lib.saveProgress(Playable(serie, eps[5]), 2_390_000, 2_400_000)
        val c = lib.dao.continueWatching().first().single()
        assertEquals("nach dem Staffelende geht es mit Staffel 2 weiter", 2 to 1, c.progress.season to c.progress.number)
        assertEquals(eps[6], resumeEpisode(eps, lib.dao.progressOf(listOf("s1")).first()))

        lib.saveProgress(Playable(serie, eps[11]), 2_400_000, 2_400_000)
        assertEquals("nach der letzten Folge ist Schluss", emptyList<Any>(), lib.dao.continueWatching().first())
        assertNull(lib.next(Playable(serie, eps[11])))
    }

    @Test fun zuEndeGesehenerFilmVerschwindet() = runBlocking {
        fake.connected()
        val lib = fake.library
        val film = Playable(lib.dao.title("m1")!!, null)
        lib.saveProgress(film, 3_000_000, 9_000_000)
        assertNotNull(lib.dao.continueWatching().first().singleOrNull())
        lib.saveProgress(film, 8_900_000, 9_000_000)
        assertEquals(emptyList<Any>(), lib.dao.continueWatching().first())
    }

    @Test fun abmeldenLoeschtAlles() = runBlocking {
        fake.connected()
        fake.library.toggleFavorite("m1")
        fake.library.signOut()
        assertNull(fake.library.account.value)
        assertNull(fake.library.prefs.account)
        assertEquals(emptyList<Any>(), fake.library.dao.counts())
        assertFalse(fake.library.dao.isFavorite(listOf("m1")).first())
    }

    private suspend fun resync() {
        val v = fake.library.version.value
        fake.library.refresh()
        withTimeout(10_000) { fake.library.version.first { it > v } }
    }
}

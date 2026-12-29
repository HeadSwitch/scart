package de.scart.tv

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.view.KeyEvent
import androidx.compose.ui.test.onAllNodesWithText
import androidx.media3.common.PlaybackException
import androidx.room.Room
import de.scart.tv.data.Copies
import de.scart.tv.data.Library
import de.scart.tv.data.LIVE
import de.scart.tv.data.ScartDb
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Marks
import de.scart.tv.data.Names
import de.scart.tv.data.Playable
import de.scart.tv.data.SERIES
import de.scart.tv.data.Slim
import de.scart.tv.data.Title
import de.scart.tv.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Metropolis dreimal in zwei Kategorien, eine Serie doppelt. */
private fun Fake.withCopies() = apply {
    movies += FakeMovie(21, "4K-DE - Metropolis (1927)", 2, 8.1, 19)
    movies += FakeMovie(22, "EN - Metropolis (1927) [1080p]", 1, 8.1)
    shows += "4K-DE - Les Vampires (1915)"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class CopiesTest {
    private var opened: Fake? = null
    private val fake by lazy { Fake().also { opened = it } }
    private val lib get() = fake.library
    private val dao get() = lib.dao

    @After fun close() { opened?.close() }

    private fun slim(key: String, raw: String, tmdb: Int? = null, category: String = "1", added: Long = 0): Slim {
        val c = Names.clean(raw)
        return Slim(key, c.name, Names.fold(c.name), c.year, tmdb, category, raw, added)
    }

    private fun groups(vararg items: Slim) = Copies.group(items.toList()).map { g -> g.map { it.key }.sorted().joinToString("") }.sorted()

    @Test fun gleicheTitelFindenSich() {
        assertEquals("Name und Jahr", listOf("ab"), groups(slim("a", "DE - Dune (2021)"), slim("b", "4K-DE - Dune (2021) (MULTI)"), slim("c", "DE - Dune (1984)")))
        assertEquals("TMDB-Nummer bei anderem Namen", listOf("ab"), groups(slim("a", "DE - Krieg der Sterne (1977)", 11), slim("b", "EN - Star Wars (1977)", 11)))
        assertEquals("ohne Jahr, wenn es nur einen gibt", listOf("ab"), groups(slim("a", "DE - Dune (2021)"), slim("b", "DE - Dune")))
        assertEquals("eine Kopie kennt die Nummer nicht", listOf("ab"), groups(slim("a", "DE - Dune (2021)", 5), slim("b", "EN - Dune (2021)")))
    }

    @Test fun verschiedeneTitelBleibenGetrennt() {
        val none = emptyList<String>()
        assertEquals("anderes Jahr", none, groups(slim("a", "Dune (1984)"), slim("b", "Dune (2021)")))
        assertEquals("andere TMDB-Nummer", none, groups(slim("a", "Faust (1926)", 1), slim("b", "Faust (1926)", 2)))
        assertEquals("falsch vergebene Nummer", none, groups(slim("a", "Alien (1979)", 7), slim("b", "Titanic (1997)", 7)))
        assertEquals("ohne Jahr bei mehreren Moeglichen", none, groups(slim("a", "Dune (1984)"), slim("b", "Dune (2021)"), slim("c", "Dune")))
        assertEquals("fremde Schrift, nur die Ziffer gleich", none, groups(slim("a", "فيلم الرحلة 2 (2020)"), slim("b", "الليل 2 (2020)")))
        // Ueber die Fassung ohne Nummer duerfen zwei verschiedene Filme nicht zusammenfinden.
        assertEquals(none, groups(slim("a", "Faust (1926)", 1), slim("b", "Faust (1926)", 2), slim("c", "Faust (1926)")))
    }

    @Test fun fassungAusDemRohnamen() {
        val cases = mapOf(
            "4K-DE - Dune (2021) (MULTI)" to Marks("4K", "de"),
            "|EN| Dune (2021) [1080p]" to Marks("1080p", "en"),
            "DE - Dune (2021) [HDCAM]" to Marks("cam", "de"),
            "Dune (2021) [Extended Cut]" to Marks(null, null, "Extended Cut"),
            "IT (2017)" to Marks(),
            "IT - Suburra (2015)" to Marks(null, "it"),
            "Dune (2021)" to Marks(),
        )
        cases.forEach { (raw, want) -> assertEquals(raw, want, Names.marks(raw)) }
        assertEquals("en", Names.categoryMarks("|EN| ACTION").language)
        assertEquals("de", Names.categoryMarks("NETFLIX 4K DE").language)
        assertEquals("4K", Names.categoryMarks("NETFLIX 4K DE").quality)
        assertNull("kein Indisch", Names.categoryMarks("MADE IN HOLLYWOOD").language)
    }

    @Test fun aufloesungNachBreite() {
        fun text(s: String) = Library.videoText(JSONObject(s))
        assertEquals("1080p, 8,2 Mbit/s", text("""{"bitrate":8200,"video":{"width":1920,"height":800}}"""))
        assertEquals("4K", text("""{"bitrate":0,"video":{"width":3840,"height":1600}}"""))
        assertEquals("576p", text("""{"video":{"width":720,"height":576}}"""))
        assertEquals("", text("""{"video":[]}"""))
        assertEquals("", Library.videoText(null))
    }

    @Test fun jederTitelNurEinmal() = runBlocking {
        fake.withCopies().connected()
        assertEquals("die 4K-Fassung steht vorn", listOf("m21"), lib.search("metropolis").map { it.key })
        assertEquals(1, dao.newest(MOVIE, 50, 0).count { it.name == "Metropolis" })
        assertEquals("in ihrer Kategorie je einmal", listOf("m1"), dao.inCategory(MOVIE, "1", 50, 0).filter { it.name == "Metropolis" }.map { it.key })
        assertEquals(listOf("m21"), dao.inCategory(MOVIE, "2", 50, 0).filter { it.name == "Metropolis" }.map { it.key })
        assertEquals(mapOf(MOVIE to 12, SERIES to 3, LIVE to 5), dao.counts().associate { it.kind to it.count })

        val copies = lib.copies("m1")
        assertEquals(listOf("4K, Deutsch", "Deutsch", "1080p, Englisch"), copies.map { it.label })
        assertEquals(listOf("Horror", "Science-Fiction", "Science-Fiction"), copies.map { it.place })
        assertEquals("Gegenprobe: einzelne Titel haben nur sich", listOf("m2"), lib.copies("m2").map { it.title.key })
        assertEquals("1080p, 8,2 Mbit/s", lib.quality(copies[0].title))
        lib.refreshCharts()
        assertEquals(1, dao.chart(MOVIE).first().count { it.name == "Metropolis" })
    }

    @Test fun verlaufUndFavoritGeltenFuerAlleFassungen() = runBlocking {
        fake.withCopies().connected()
        suspend fun film(k: String) = Playable(dao.title(k)!!, null)
        lib.saveProgress(film("m1"), 3_000_000, 9_000_000)
        assertEquals(3_000_000, lib.progress(film("m21"))!!.position)
        lib.saveProgress(film("m21"), 4_000_000, 9_000_000)
        val going = dao.continueWatching().first()
        assertEquals("nur einmal, in der zuletzt gesehenen", listOf("m21" to 4_000_000L), going.map { it.title.key to it.progress.position })
        lib.saveProgress(film("m22"), 8_990_000, 9_000_000)
        assertEquals("in einer Fassung zu Ende ist ganz zu Ende", emptyList<Any>(), dao.continueWatching().first())

        lib.toggleFavorite("m1")
        assertTrue(dao.isFavorite(lib.copies("m21").map { it.title.key }).first())
        lib.toggleFavorite("m22")
        assertEquals(emptyList<Any>(), dao.favorites().first())
    }

    @Test fun merktSichDieFassung() = runBlocking {
        fake.withCopies().connected()
        val copies = lib.copies("m21")
        assertEquals("zuerst die gedrueckte", "m21", lib.chosen(copies, "m21")!!.title.key)
        lib.choose(dao.title("m22")!!)
        assertEquals("m22", lib.chosen(copies, "m21")!!.title.key)
        lib.saveProgress(Playable(dao.title("m1")!!, null), 600_000, 9_000_000)
        assertEquals("was lief, wird Standard", "m1", lib.chosen(copies, "m21")!!.title.key)
        resync()
        assertEquals("auch nach neuem Laden", "m1", lib.chosen(lib.copies("m21"), "m21")!!.title.key)
    }

    @Test fun folgeInDerAnderenFassung() = runBlocking {
        fake.withCopies().connected()
        val one = dao.title("s1")!!
        val two = dao.title("s4")!!
        val eps = lib.loadEpisodes(one)
        lib.saveProgress(Playable(one, eps[2]), 1_500_000, 2_400_000)
        val there = lib.inCopy(two, Playable(one, eps[2]))!!
        assertEquals("s4" to "e1103", there.title.key to there.episode!!.key)
        assertEquals(1_500_000, lib.progress(there)!!.position)
        // Zu Ende gesehen in der zweiten: weiter geht es auch dort.
        lib.saveProgress(there, 2_390_000, 2_400_000)
        val next = dao.continueWatching().first().single()
        assertEquals("s4", next.title.key)
        assertEquals(1 to 4, next.progress.season to next.progress.number)
    }

    private suspend fun changed(block: suspend () -> Unit) {
        val v = lib.version.value
        block()
        withTimeout(10_000) { lib.version.first { it > v } }
    }

    private suspend fun resync() = changed { lib.refresh() }

    @Test fun ausgeblendetesVerschwindetUeberall() = runBlocking {
        fake.withCopies().connected()
        changed { lib.setHidden(MOVIE, listOf("2"), true) }
        assertEquals(listOf("Science-Fiction", "Komödie"), dao.categories(MOVIE).map { it.name })
        assertEquals(emptyList<Any>(), lib.search("nosferatu"))
        assertTrue(dao.newest(MOVIE, 50, 0).none { it.categoryId == "2" })
        assertEquals("die sichtbare Fassung uebernimmt", listOf("m1"), lib.search("metropolis").map { it.key })
        lib.refreshCharts(force = true)
        val chart = dao.chart(MOVIE).first().map { it.name }
        assertTrue("$chart", "Nosferatu" !in chart && "Metropolis" in chart)
        assertEquals("andere Arten bleiben", 1, dao.categories(SERIES).size)

        resync()
        assertEquals("bleibt nach neuem Laden", emptyList<Any>(), lib.search("nosferatu"))
        changed { lib.setHidden(MOVIE, listOf("2"), false) }
        assertEquals(listOf("m2"), lib.search("nosferatu").map { it.key })
        assertEquals(listOf("m21"), lib.search("metropolis").map { it.key })
    }

    @Test fun ausblendenGiltAuchFuerVerlaufUndDirektaufruf() = runBlocking {
        fake.connected()
        val t = dao.title("m2")!!
        lib.toggleFavorite(t.key)
        lib.saveProgress(Playable(t, null), 60_000, 6_000_000)
        changed { lib.setHidden(MOVIE, listOf("2"), true) }
        assertNull(dao.title(t.key))
        assertTrue(dao.favorites().first().isEmpty())
        assertTrue(dao.continueWatching().first().isEmpty())
        changed { lib.setHidden(MOVIE, listOf("2"), false) }
        assertEquals(t.key, dao.favorites().first().single().key)
        assertEquals(t.key, dao.continueWatching().first().single().title.key)
    }

    @Test fun eigeneReihenfolgeBleibt() = runBlocking {
        fake.connected()
        changed { lib.setOrder(MOVIE, listOf("3", "1", "2")) }
        assertEquals(listOf("Komödie", "Science-Fiction", "Horror"), dao.categories(MOVIE).map { it.name })
        changed { lib.setHidden(MOVIE, listOf("1"), true) }
        resync()
        assertEquals(listOf("Komödie", "Horror"), dao.categories(MOVIE).map { it.name })
        assertEquals("in den Einstellungen stehen alle, neue hinten", listOf("3", "1", "2", "4"), dao.categoryRows(MOVIE).map { it.id })
    }

    /** Die Tabellen der Version auf dem Stick, von Room damals so angelegt. */
    @Test fun verlaufUeberstehtDasUpdate() = runBlocking {
        val context = fake.context
        val file = context.getDatabasePath("alt.db").apply { parentFile!!.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { d ->
            OLD.trim().lines().forEach { d.execSQL(it.trim()) }
            d.execSQL("INSERT INTO Title VALUES('m1',0,1,'Metropolis','metropolis',1927,NULL,NULL,NULL,NULL,8.1,5,'1','mkv',19,1)")
            d.execSQL("INSERT INTO Progress VALUES('m1','m1',3000000,9000000,7,0,NULL,NULL)")
            d.execSQL("INSERT INTO Favorite VALUES('m1',7)")
            d.execSQL("INSERT INTO Category VALUES(0,'1','Science-Fiction',0,1)")
            d.version = 1
        }
        val db = Room.databaseBuilder(context, ScartDb::class.java, "alt.db").addMigrations(ScartDb.TO_2, ScartDb.TO_3, ScartDb.TO_4, ScartDb.TO_5, ScartDb.TO_6).build()
        try {
            assertEquals(3_000_000, db.dao().continueWatching().first().single().progress.position)
            assertEquals("m1", db.dao().favorites().first().single().key)
            assertEquals("Science-Fiction", db.dao().categories(MOVIE).single().name)
            assertEquals(emptyList<Title>(), db.dao().copies("m1"))
        } finally {
            db.close()
            context.deleteDatabase("alt.db")
        }
    }

    private companion object {
        const val OLD = """
            CREATE TABLE `Title` (`key` TEXT NOT NULL, `kind` INTEGER NOT NULL, `sourceId` INTEGER NOT NULL, `name` TEXT NOT NULL, `fold` TEXT NOT NULL, `year` INTEGER, `poster` TEXT, `backdrop` TEXT, `plot` TEXT, `genre` TEXT, `rating` REAL, `added` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `ext` TEXT NOT NULL, `tmdbId` INTEGER, `gen` INTEGER NOT NULL, PRIMARY KEY(`key`))
            CREATE INDEX `index_Title_kind_categoryId_added` ON `Title` (`kind`, `categoryId`, `added`)
            CREATE INDEX `index_Title_kind_added` ON `Title` (`kind`, `added`)
            CREATE INDEX `index_Title_fold` ON `Title` (`fold`)
            CREATE INDEX `index_Title_tmdbId` ON `Title` (`tmdbId`)
            CREATE TABLE `Category` (`kind` INTEGER NOT NULL, `id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `gen` INTEGER NOT NULL, PRIMARY KEY(`kind`, `id`))
            CREATE TABLE `Extra` (`titleKey` TEXT NOT NULL, `plot` TEXT, `genre` TEXT, `cast` TEXT NOT NULL, `logo` TEXT, `backdrop` TEXT, `poster` TEXT, `minutes` INTEGER, `year` INTEGER, `rating` REAL, `tmdbId` INTEGER, `sourceAt` INTEGER NOT NULL, `tmdbAt` INTEGER NOT NULL, PRIMARY KEY(`titleKey`))
            CREATE TABLE `Episode` (`key` TEXT NOT NULL, `titleKey` TEXT NOT NULL, `sourceId` INTEGER NOT NULL, `season` INTEGER NOT NULL, `number` INTEGER NOT NULL, `name` TEXT NOT NULL, `plot` TEXT, `image` TEXT, `minutes` INTEGER, `ext` TEXT NOT NULL, PRIMARY KEY(`key`))
            CREATE INDEX `index_Episode_titleKey` ON `Episode` (`titleKey`)
            CREATE TABLE `Progress` (`key` TEXT NOT NULL, `titleKey` TEXT NOT NULL, `position` INTEGER NOT NULL, `duration` INTEGER NOT NULL, `updated` INTEGER NOT NULL, `finished` INTEGER NOT NULL, `season` INTEGER, `number` INTEGER, PRIMARY KEY(`key`))
            CREATE INDEX `index_Progress_titleKey_updated` ON `Progress` (`titleKey`, `updated`)
            CREATE TABLE `Favorite` (`titleKey` TEXT NOT NULL, `added` INTEGER NOT NULL, PRIMARY KEY(`titleKey`))
            CREATE TABLE `Chart` (`kind` INTEGER NOT NULL, `place` INTEGER NOT NULL, `titleKey` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`kind`, `place`))
            CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)
            INSERT INTO room_master_table (id,identity_hash) VALUES(42, '4f2a612cb1fb39926931400fc09fac79')
        """
    }
}

class CopiesScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun kopieAufDerFilmseiteWaehlen() {
        runBlocking { fake.withCopies().connected() }
        app.open(Screen.Detail("m21"))
        show()
        until("Film") { focused == "Abspielen" }
        press(RIGHT, RIGHT)
        assertEquals("Kopie: 4K, Deutsch", focused)
        shot("40-kopie-knopf")
        press(OK)
        until("Auswahl mit echter Aufloesung") { focused.startsWith("4K, Deutsch") && shown("1080p, 8,2 Mbit/s") }
        shot("41-kopie-auswahl")
        press(LEFT, UP)
        assertTrue("Fokus bleibt in der Auswahl: $focused", focused.startsWith("4K, Deutsch"))
        press(BACK)
        assertEquals("Zurueck schliesst nur die Auswahl", "Kopie: 4K, Deutsch", focused)
        press(OK, DOWN, DOWN, OK)
        until("gewaehlt") { focused == "Kopie: 1080p, Englisch" }
        press(LEFT, LEFT, OK)
        until("spielt die gewaehlte") { player.opened.lastOrNull()?.endsWith("/movie/nutzer/geheim/22.mkv") == true }
    }

    @Test fun kopieImPlayerWechselnAnDerselbenStelle() {
        runBlocking {
            fake.withCopies().connected()
            val s = fake.library.dao.title("s1")!!
            fake.library.loadEpisodes(s)
        }
        app.open(Screen.Detail("s1"))
        app.open(Screen.Play("s1", "e103", false))
        show()
        until("Player") { player.isPlaying }
        rule.runOnUiThread { player.move(700_000) }
        press(DOWN, RIGHT, RIGHT)
        assertEquals("Kopie", focused)
        press(OK)
        until("Auswahl") { focused.startsWith("Deutsch") }
        shot("42-kopie-player")
        press(UP, OK)
        until("andere Fassung, gleiche Folge") { player.opened.last().endsWith("/series/nutzer/geheim/1103.mp4") }
        assertEquals("gleiche Stelle", 700_000, player.now)
        until("laeuft") { player.isPlaying }
        press(BACK, BACK)
        shot("46-serie-nach-wechsel")
        until("Serienseite mit der neuen Fassung") { app.place.screen is Screen.Detail && shown("Kopie: 4K, Deutsch") }
        until("macht mit derselben Folge weiter") { focused == "Fortsetzen  S1 F3" }
    }

    /** Der Player speichert die Wahl im Hintergrund, die Seite dahinter ist dann schon offen. */
    @Test fun spaetGespeicherteWahlKommtAufDerSeiteAn() {
        runBlocking { fake.withCopies().connected() }
        app.open(Screen.Detail("s1"))
        show()
        until("Serie") { shown("Kopie: Deutsch") && focused.startsWith("Abspielen") }
        runBlocking {
            val other = fake.library.copies("s1").first { it.label == "4K, Deutsch" }
            fake.library.choose(other.title)
        }
        until("neue Fassung") { shown("Kopie: 4K, Deutsch") }
        until("Folgen der neuen Fassung") { focused.startsWith("Abspielen") }
    }

    @Test fun kaputteKopieBietetDieNaechsteAn() {
        runBlocking { fake.withCopies().connected() }
        app.open(Screen.Detail("m21"))
        app.open(Screen.Play("m21", null, false))
        show()
        until("Player") { player.isPlaying }
        rule.runOnUiThread { player.move(500_000); player.break_(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) }
        until("Fehler") { focused == "Erneut versuchen" }
        press(RIGHT)
        assertEquals("Andere Kopie", focused)
        shot("43-kopie-fehler")
        press(OK)
        until("naechste Fassung") { player.opened.last().endsWith("/1.mkv") && player.isPlaying }
        assertEquals(500_000, player.now)
    }

    @Test fun ohneKopienKeinKnopf() {
        runBlocking { fake.withCopies().connected() }
        app.open(Screen.Detail("m2"))
        show()
        until("Film") { focused == "Abspielen" }
        assertTrue(!shown("Kopie:"))
    }

    private fun hold(code: Int) {
        rule.runOnUiThread { rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }
        rule.mainClock.advanceTimeBy(900)
        rule.runOnUiThread { rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
        settle()
    }

    @Test fun kategorienAusblendenUndVerschieben() {
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(RIGHT)
        assertEquals("Kategorien", focused)
        press(OK)
        until("Seite") { focused == "Filme" }
        press(DOWN)
        assertEquals("Science-Fiction", focused)
        press(DOWN, OK)
        assertEquals("Horror, ausgeblendet", focused)
        shot("44-kategorien")
        press(DOWN)
        hold(OK)
        assertTrue(shown("OK legt ab"))
        shot("45-kategorien-verschieben")
        press(UP, UP, UP)
        assertEquals("haengt noch an der Taste", "Komödie", focused)
        press(OK)
        assertTrue(shown("OK blendet aus"))
        press(DOWN)
        assertEquals("Science-Fiction", focused)
        val dao = fake.library.dao
        until("gespeichert") { runBlocking { dao.categories(MOVIE).map { it.name } } == listOf("Komödie", "Science-Fiction") }
        press(BACK)
        until("zurueck auf dem Knopf") { focused == "Kategorien" }
    }

    @Test fun nurDeutschUndAlleEinblenden() {
        fake.categories = """[{"category_id":"1","category_name":"DE | Drama"},{"category_id":"2","category_name":"EN | Drama"},{"category_id":"3","category_name":"FR | Drama"}]"""
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        app.open(Screen.Categories)
        show()
        until("Seite") { focused == "Filme" }
        assertTrue("gleiche Namen bleiben unterscheidbar", shown("EN | Drama") && shown("DE | Drama"))
        press(RIGHT, RIGHT, RIGHT)
        assertEquals("Nur Deutsch", focused)
        press(OK)
        val dao = fake.library.dao
        until("nur noch deutsche") { runBlocking { dao.categories(MOVIE).map { it.id } } == listOf("1") }
        settle()
        assertEquals("Fokus geht nicht verloren", "Alle einblenden", focused)
        press(OK)
        until("alle wieder da") { runBlocking { dao.categories(MOVIE).size } == 3 }
    }
}

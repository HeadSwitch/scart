package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Episode
import de.scart.tv.data.Playable
import de.scart.tv.data.Title
import de.scart.tv.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Von Hand als gesehen markieren, und was danach in "Weiterschauen" steht. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class SeenTest {
    private val fake = Fake()
    private val lib get() = fake.library
    private val dao get() = lib.dao
    private lateinit var show: Title
    private lateinit var all: List<Episode>

    @Before fun load() = runBlocking {
        fake.connected()
        show = dao.title("s1")!!
        all = lib.loadEpisodes(show)
    }

    @After fun close() = fake.close()

    private suspend fun going() = dao.continueWatching().first().singleOrNull()?.progress?.key
    private suspend fun done() = dao.progressNow(listOf("s1")).filter { it.finished }.map { it.key }.toSet()
    private suspend fun watch(i: Int, position: Long = 900_000) = lib.saveProgress(Playable(show, all[i]), position, 2_400_000)

    @Test fun filmHinUndZurueck() = runBlocking {
        val film = dao.title("m1")!!
        lib.saveProgress(Playable(film, null), 600_000, 5_000_000)
        lib.setWatched(film, emptyList(), true)
        assertNull("steht nicht mehr zum Weiterschauen", going())
        assertTrue(dao.progress("m1")!!.finished)
        lib.setWatched(film, emptyList(), false)
        assertNull(dao.progress("m1"))
    }

    @Test fun naechsteFolgeRuecktNach() = runBlocking {
        lib.setWatched(show, all.take(2), true)
        assertEquals(all[2].key, going())
        assertEquals(all.take(2).map { it.key }.toSet(), done())
        val season = all.filter { it.season == all[0].season }
        lib.setWatched(show, season, true)
        assertEquals("weiter mit der naechsten Staffel", all[season.size].key, going())
        lib.setWatched(show, all, true)
        assertNull("alles gesehen", going())
        assertEquals(all.size, done().size)
        lib.setWatched(show, all, false)
        assertNull(going())
        assertEquals(emptyList<Any>(), dao.progressNow(listOf("s1")))
    }

    @Test fun angefangeneFolgeBleibtVorn() = runBlocking {
        watch(3)
        lib.setWatched(show, all.take(2), true)
        assertEquals("eine aeltere nachgetragen", all[3].key, going())
        assertEquals("die Stelle ist noch da", 900_000L, dao.progress(all[3].key)!!.position)
    }

    @Test fun frueherAbgebrocheneFolgeDraengtSichNichtVor() = runBlocking {
        watch(0)
        watch(2)
        lib.setWatched(show, listOf(all[2]), true)
        assertEquals(all[3].key, going())
    }

    @Test fun zurueckgenommenGehtEsDortWeiter() = runBlocking {
        lib.setWatched(show, all.take(3), true)
        lib.setWatched(show, listOf(all[2]), false)
        assertEquals(all[2].key, going())
        assertEquals(all.take(2).map { it.key }.toSet(), done())
    }

    @Test fun ausDerReiheNehmen() = runBlocking {
        lib.setWatched(show, listOf(all[0]), true)
        watch(1)
        lib.leave(show)
        assertNull(going())
        assertEquals("gesehen bleibt gesehen", setOf(all[0].key), done())
    }

    @Test fun jedesProfilFuerSich() = runBlocking {
        val other = lib.profiles.add(kids = false)
        lib.setWatched(show, listOf(all[0]), true)
        lib.profiles.activate(other.id)
        assertEquals(emptySet<String>(), done())
        lib.setWatched(show, all, true)
        lib.setWatched(show, all, false)
        lib.profiles.activate(1)
        assertEquals("das andere Profil hat nichts geloescht", setOf(all[0].key), done())
    }
}

class SeenScreenTest : UiBase() {
    private val dao get() = fake.library.dao
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun done() = runBlocking { dao.progressNow(listOf("s1", "m1")).filter { it.finished }.map { it.key }.toSet() }

    private fun history() = runBlocking {
        fake.connected()
        val lib = fake.library
        val s = dao.title("s1")!!
        lib.saveProgress(Playable(s, lib.loadEpisodes(s)[1]), 900_000, 2_400_000)
        lib.saveProgress(Playable(dao.title("m1")!!, null), 3_200_000, 9_180_000)
    }

    @Test fun menueInWeiterschauen() {
        history()
        show()
        until("Startseite") { focused == "Metropolis" }
        holdOk()
        until("Menue") { focused.startsWith("Als gesehen markieren") }
        assertEquals("das lange OK waehlt nicht gleich mit aus", emptySet<String>(), done())
        shot("60-weiterschauen-menue")
        press(BACK)
        until("zu, Fokus zurueck") { !shown("Aus dieser Reihe entfernen") && focused == "Metropolis" }
        holdOk()
        until("Menue") { focused.startsWith("Als gesehen markieren") }
        press(DOWN, OK)
        until("weg, der Nachbar uebernimmt") { focused == "Les Vampires" }
        assertEquals(listOf("s1"), runBlocking { dao.continueWatching().first().map { it.title.key } })
        holdOk()
        until("Menue") { focused.startsWith("Als gesehen markieren") }
        press(OK)
        until("die naechste Folge ist dran") { shown("Staffel 1, Folge 3") && focused == "Les Vampires" }
    }

    @Test fun filmUndStaffelMarkieren() {
        runBlocking { fake.connected() }
        app.open(Screen.Detail("m1"))
        show()
        until("Film") { focused == "Abspielen" }
        press(RIGHT, RIGHT)
        assertEquals("Schon gesehen", focused)
        press(OK)
        until("gesehen") { focused == "Gesehen" && done() == setOf("m1") }
        shot("61-film-gesehen")
        press(OK)
        until("doch nicht") { focused == "Schon gesehen" && done().isEmpty() }

        rule.runOnUiThread { app.open(Screen.Detail("s1")) }
        until("Serie") { focused == "Abspielen  S1 F1" }
        press(DOWN, DOWN, RIGHT)
        assertTrue(focused, focused.startsWith("2. "))
        val at = focused
        holdOk()
        until("Auswahl") { shown("Alles bis Folge 2") }
        shot("62-serie-gesehen")
        press(DOWN, OK)
        until("zwei Folgen") { done().size == 2 && !shown("Alles bis Folge 2") }
        assertEquals("Fokus wieder auf der Folge", at, focused)
        press(UP, UP)
        until("es geht mit der dritten weiter") { shown("S1 F3") }
        assertFalse(app.place.screen is Screen.Play)
    }

    private fun play(key: String, episode: String?) {
        runBlocking {
            fake.connected()
            if (episode != null) fake.library.loadEpisodes(dao.title(key)!!)
        }
        app.open(Screen.Detail(key))
        app.open(Screen.Play(key, episode, false))
        show()
        until("Player") { player.isPlaying }
    }

    private fun openTimer() {
        press(DOWN)
        repeat(4) { if (focused != "Einschlafen") press(RIGHT) }
        assertEquals("Einschlafen", focused)
        press(OK)
    }

    @Test fun einschlafTimer() {
        play("m1", null)
        openTimer()
        until("Zeiten") { focused == "Aus" }
        assertFalse("beim Film ist danach ohnehin Schluss", shown("Nach dieser Folge"))
        shot("63-einschlafen")
        press(DOWN, OK)
        until("laeuft") { shown("Noch 15 min") }
        rule.mainClock.advanceTimeBy(14 * 60_000L + 35_000)
        until("Ankuendigung") { shown("Gute Nacht?") }
        press(OK)
        until("wach geblieben") { !shown("Gute Nacht?") && player.isPlaying }
        rule.mainClock.advanceTimeBy(60_000)
        settle()
        assertTrue(player.isPlaying)
        assertTrue(app.place.screen is Screen.Play)
    }

    @Test fun einschlafenBeendetDenPlayer() {
        play("m1", null)
        rule.runOnUiThread { player.move(1_000_000) }
        openTimer()
        until("Zeiten") { focused == "Aus" }
        press(DOWN, OK)
        until("laeuft") { shown("Noch 15 min") }
        rule.mainClock.advanceTimeBy(15 * 60_000L + 5_000)
        // Nur ausserhalb des Players darf der Fernseher von selbst ausgehen.
        until("Player ist zu") { app.place.screen is Screen.Detail && player.released }
        until("Stelle gemerkt") { runBlocking { dao.progress("m1")?.position == 1_000_000L } }
    }

    @Test fun schlussNachDerFolge() {
        play("s1", "e103")
        openTimer()
        until("Zeiten") { focused == "Aus" }
        repeat(6) { press(DOWN) }
        assertEquals("Nach dieser Folge", focused)
        press(OK)
        until("gewaehlt") { shown("Nach dieser Folge") }
        rule.runOnUiThread { player.finish() }
        until("Schluss") { app.place.screen is Screen.Detail }
        assertEquals("keine weitere geoeffnet", 1, player.opened.size)
        assertTrue("e103" in done())
    }
}

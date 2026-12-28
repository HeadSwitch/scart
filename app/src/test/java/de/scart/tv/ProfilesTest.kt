package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.PinResult
import de.scart.tv.data.Playable
import de.scart.tv.data.Profile
import de.scart.tv.data.Profiles
import de.scart.tv.data.SERIES
import de.scart.tv.data.Voice
import de.scart.tv.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class ProfilesTest {
    private val fake = Fake()
    private val lib = fake.library
    private val dao = lib.dao
    private val profiles = lib.profiles

    @After fun close() = fake.close()

    private suspend fun film(key: String) = Playable(dao.title(key)!!, null)
    private suspend fun going() = dao.continueWatching().first().map { it.title.key }
    private suspend fun favorites() = dao.favorites().first().map { it.key }

    @Test fun jedesProfilHatSeinEigenes() = runBlocking {
        fake.connected()
        assertEquals("ohne Zutun gibt es genau eins", listOf(Profile.FIRST), profiles.all.first())
        lib.saveProgress(film("m1"), 600_000, 9_000_000)
        lib.toggleFavorite("m2")
        lib.saveVoice(dao.title("m1")!!, Voice("", audio = "en"))

        val two = profiles.add(kids = false)
        assertEquals(listOf(1, 2), profiles.all.first().map { it.id })
        assertEquals("anlegen wechselt noch nicht", 1, profiles.active().id)
        profiles.activate(two.id)
        assertEquals(emptyList<String>(), going() + favorites())
        assertNull(lib.voice(dao.title("m1")!!))
        assertNull(lib.progress(film("m1")))
        assertFalse(dao.isFavorite(listOf("m2")).first())

        lib.saveProgress(film("m1"), 3_000_000, 9_000_000)
        lib.toggleFavorite("m3")
        assertEquals(listOf("m1") to listOf("m3"), going() to favorites())
        profiles.activate(1)
        assertEquals(listOf("m1") to listOf("m2"), going() to favorites())
        assertEquals("derselbe Film, eigener Stand", 600_000, lib.progress(film("m1"))!!.position)
        assertEquals("en", lib.voice(dao.title("m1")!!)!!.audio)

        profiles.activate(2)
        assertTrue(profiles.remove(2))
        assertEquals("das geloeschte war aktiv", 1, profiles.active().id)
        assertEquals("gleiche Nummer, aber nichts geerbt", 2, profiles.add(kids = false).id)
        profiles.activate(2)
        assertEquals(emptyList<String>(), going() + favorites())
    }

    @Test fun kinderSehenNurFreigegebenes() = runBlocking {
        fake.connected()
        lib.toggleFavorite("m2")
        val kid = profiles.add(kids = true).id
        profiles.activate(kid)
        suspend fun visible() = (0..4).flatMap { dao.newest(it, 100, 0) }.map { it.key }
        assertEquals("am Anfang ist alles gesperrt", emptyList<String>(), visible())
        for (kind in listOf(MOVIE, SERIES, LIVE)) assertEquals(emptyList<Any>(), dao.categories(kind))
        assertEquals(emptyList<Any>(), lib.search("a") + dao.counts())
        assertEquals("auch nicht auf direktem Weg", emptyList<Any>(), dao.inCategory(MOVIE, "2", 50, 0) + dao.similar(MOVIE, "2", emptyList(), 50))

        profiles.allow(kid, MOVIE, listOf("1"), true)
        assertEquals(listOf("m1", "m5", "m8", "m12"), visible())
        assertEquals(listOf("Science-Fiction"), dao.categories(MOVIE).map { it.name })
        assertEquals(listOf("Metropolis"), lib.search("metropolis").map { it.name })
        assertEquals("Horror bleibt gesperrt", emptyList<Any>(), lib.search("nosferatu"))
        lib.refreshCharts(force = true)
        val chart = dao.chart(MOVIE).first().map { it.key }
        assertTrue("$chart", chart.isNotEmpty() && chart.all { it in listOf("m1", "m5", "m8", "m12") })

        // Was schon gemerkt war, verschwindet mit der Freigabe.
        lib.toggleFavorite("m1")
        lib.saveProgress(film("m1"), 600_000, 9_000_000)
        assertEquals(listOf("m1", "m1"), going() + favorites())
        profiles.allow(kid, MOVIE, listOf("1"), false)
        assertEquals(emptyList<String>(), going() + favorites() + visible())

        // Eine neue Kategorie der Quelle ist erst einmal gesperrt, auch wenn vorher alles frei war.
        profiles.allow(kid, MOVIE, listOf("1", "2", "3", "4"), true)
        fake.categories = fake.categories.dropLast(1) + """,{"category_id":"9","category_name":"DE | Neu"}]"""
        fake.movies += FakeMovie(50, "DE - Ganz neu (2026)", 9, 5.0)
        val before = lib.version.value
        lib.refresh()
        withTimeout(20_000) { lib.version.first { it > before } }
        assertEquals(emptyList<Any>(), lib.search("ganz neu"))
        assertFalse("m50" in visible())

        profiles.activate(1)
        assertEquals("Gegenprobe", listOf("m50"), lib.search("ganz neu").map { it.key })
        assertEquals(listOf("m2"), favorites())
        lib.refreshCharts()
        assertTrue("die Top 10 der Erwachsenen sind ihre eigenen", "m2" in dao.chart(MOVIE).first().map { it.key })
    }

    @Test fun kinderBekommenDieBesteFreigegebeneKopie() = runBlocking {
        fake.movies += FakeMovie(21, "DE - Metropolis (1927) [4K]", 2, 8.1, 19)
        fake.connected()
        assertEquals("sonst steht die beste vorn", listOf("m21"), lib.search("metropolis").map { it.key })
        assertEquals(2, lib.copies("m1").size)
        val kid = profiles.add(kids = true).id
        profiles.allow(kid, MOVIE, listOf("1"), true)
        profiles.activate(kid)
        assertEquals(listOf("m1"), lib.search("metropolis").map { it.key })
        assertTrue("m1" in dao.newest(MOVIE, 100, 0).map { it.key })
        assertEquals("die gesperrte steht nicht zur Wahl", listOf("m1"), lib.copies("m1").map { it.title.key })
        assertEquals("m1", dao.shown("m21")!!.key)
    }

    @Test fun wannEsEineOderKeinePinBraucht() {
        val open = Profile(1, "", false, null, true)
        val locked = Profile(2, "", false, "x", false)
        val kid = Profile(3, "", true, null, false)
        val lockedKid = Profile(4, "", true, "y", false)
        fun lock(from: Profile, to: Profile, start: Boolean, vararg all: Profile) = profiles.lockFor(from, to, all.toList(), start)?.id
        assertEquals("normal zu geschuetzt", 2, lock(open, locked, false, open, locked))
        assertNull("geschuetzt zu offen", lock(locked, open, false, open, locked))
        assertNull("ins Kinderprofil immer frei", lock(locked, lockedKid, true, locked, lockedKid))
        assertNull("Kinderprofil ohne PIN ist offen", lock(kid, open, false, open, kid))
        assertEquals("heraus nur mit PIN", 4, lock(lockedKid, open, false, open, lockedKid))
        assertEquals("auch in ein anderes Kinderprofil", 4, lock(lockedKid, kid, false, kid, lockedKid))
        assertEquals("die eigene PIN des Ziels geht vor", 2, lock(lockedKid, locked, false, locked, lockedKid))
        assertEquals("beim Start auch das zuletzt genutzte", 2, lock(locked, locked, true, locked))
        assertNull("mittendrin nicht", lock(locked, locked, false, locked))
        assertEquals("Neustart ist kein Ausweg aus dem Kinderprofil", 4, lock(open, open, true, open, lockedKid))
        assertNull(lock(open, open, true, open, kid))
    }

    @Test fun pinPruefenSperrenUndZuruecksetzen() = runBlocking {
        fake.connected()
        profiles.setPin(1, "4711")
        val me = profiles.active()
        assertFalse("nicht im Klartext", "4711" in me.pin!!)
        assertEquals(PinResult.Ok, profiles.check(me, "4711"))
        repeat(Profiles.TRIES - 1) { assertEquals(PinResult.Wrong, profiles.check(me, "0000")) }
        assertEquals("einmal richtig setzt die Zaehlung zurueck", PinResult.Ok, profiles.check(me, "4711"))
        repeat(Profiles.TRIES - 1) { assertEquals(PinResult.Wrong, profiles.check(me, "0000")) }
        assertTrue(profiles.check(me, "0000") is PinResult.Wait)
        assertTrue("jetzt hilft auch die richtige nicht", profiles.check(me, "4711") is PinResult.Wait)
        assertTrue("und auch nicht das Passwort", profiles.reset(me, "geheim") is PinResult.Wait)
        fake.time += Profiles.PAUSE
        assertEquals(PinResult.Wrong, profiles.reset(me, "falsch"))
        assertEquals("1", "${profiles.active().id}")
        assertEquals(PinResult.Ok, profiles.reset(me, "geheim"))
        assertNull(profiles.active().pin)
    }

    @Test fun einNormalesProfilBleibtImmer() = runBlocking {
        fake.connected()
        val kid = profiles.add(kids = true).id
        assertFalse(profiles.remove(1))
        profiles.rename(1, "  Mama  ")
        assertEquals(listOf("Mama", "Kinder"), profiles.all.first().map { it.label })
        assertTrue(profiles.remove(kid))
        lib.signOut()
        assertEquals("Abmelden vergisst auch Profile", listOf(Profile.FIRST), profiles.all.first())
    }
}

class ProfilesScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private val profiles get() = fake.library.profiles

    private fun pin(four: String) {
        // Von der 5 in der Mitte aus: 5 = OK, 8 = Runter und OK.
        four.forEach { c -> if (c == '8') press(DOWN, OK, UP) else press(OK) }
    }

    /** Ein normales Profil und ein Kinderprofil mit Science-Fiction. */
    private fun family(kidPin: String? = null, myPin: String? = null) = runBlocking {
        fake.connected()
        profiles.rename(1, "Anna")
        val kid = profiles.add(kids = true).id
        profiles.allow(kid, MOVIE, listOf("1"), true)
        kidPin?.let { profiles.setPin(kid, it) }
        myPin?.let { profiles.setPin(1, it) }
        fake.library.refreshCharts(force = true)
    }

    @Test fun ohneZweitesProfilAendertSichNichts() {
        runBlocking { fake.connected() }
        show()
        until("Startseite ohne Umweg") { shown("Top 10 Filme heute") && focused != "(kein Fokus)" }
        assertFalse(shown("Wer schaut?"))
        press(LEFT)
        until("Menue") { focused == "Start" }
        assertFalse("kein Eintrag im Menue", shown("Profile"))
    }

    @Test fun kinderprofilEinrichten() {
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(DOWN, RIGHT, RIGHT, RIGHT)
        assertEquals("Profile", focused)
        press(OK)
        until("Verwaltung") { focused == "Profil 1" }
        shot("60-profile")
        press(DOWN, RIGHT)
        assertEquals("Neues Kinderprofil", focused)
        press(OK)
        until("neues Profil") { focused == "Kategorien freigeben" && shown("Noch keine") }
        assertFalse("mittendrin keine Auswahl", shown("Wer schaut?"))
        shot("61-kinderprofil")
        press(OK)
        until("Freigabe") { focused == "Filme" && shown("DE | Science-Fiction") }
        press(DOWN)
        assertEquals("Science-Fiction, gesperrt", focused)
        press(OK)
        assertEquals("Science-Fiction, freigegeben", focused)
        shot("62-freigabe")
        press(BACK)
        until("zurueck") { shown("1 freigegeben") }
        rule.onNodeWithTag("Name").performTextReplacement("Mia")
        until("Name gilt sofort in der Anzeige") { shown("Mia") }
        press(DOWN)
        assertEquals("PIN festlegen", focused)
        press(OK)
        until("Eingabe") { shown("Neue PIN") }
        pin("5585")
        until("noch einmal") { shown("PIN wiederholen") }
        pin("5555")
        until("verschieden") { shown("Neue PIN") && shown("Die beiden waren verschieden") }
        pin("5585")
        until("noch einmal") { shown("PIN wiederholen") }
        shot("63-pin-neu")
        pin("5585")
        until("gesetzt, Fokus am selben Knopf") { focused == "PIN ändern" }
        press(BACK)
        until("Liste") { focused == "Profil 1" && shown("Mia") && shown("Mit PIN") }
        shot("64-profile-liste")
        runBlocking {
            val kid = profiles.all.first().last()
            assertEquals("Mia" to true, kid.name to kid.kids)
            assertEquals(PinResult.Ok, profiles.check(kid, "5585"))
        }
    }

    @Test fun kindKommtNurMitPinHeraus() {
        family(kidPin = "5585")
        show()
        until("Auswahl beim Start") { shown("Wer schaut?") && focused == "Anna" }
        shot("65-wer-schaut")
        press(OK)
        until("auch das normale Profil ist beim Start gesperrt") { shown("PIN eingeben") }
        press(BACK)
        until("zurueck zur Auswahl") { shown("Wer schaut?") }
        press(RIGHT)
        assertEquals("Kinder", focused)
        press(OK)
        until("Startseite der Kinder") { shown("Neue Filme") && focused != "(kein Fokus)" }
        settle(20)
        assertFalse("nur Freigegebenes", shown("Nosferatu"))
        shot("66-start-kinder")

        rule.runOnUiThread { app.focusMenu() }
        until("Menue") { focused == "Start" }
        assertTrue(shown("Profile"))
        assertFalse("keine Einstellungen, kein VPN", shown("Einstellungen") || shown("VPN"))
        shot("67-menue-kinder")
        for (s in listOf(Screen.Settings, Screen.Vpn, Screen.Update, Screen.Categories, Screen.OwnSetup, Screen.ProfileSetup, Screen.ProfileEdit(1), Screen.Allowed(2))) {
            rule.runOnUiThread { app.open(s) }
            until("$s ist zu") { app.places.size == 1 && app.place.screen == Screen.Home }
        }

        rule.runOnUiThread { app.switch(Screen.Profiles) }
        until("Auswahl") { shown("Wer schaut?") && focused == "Kinder" }
        press(LEFT)
        assertEquals("Anna", focused)
        press(OK)
        until("PIN") { shown("PIN eingeben") }
        pin("5555")
        until("falsch") { shown("Falsche PIN.") }
        shot("68-pin-falsch")
        assertTrue(runBlocking { profiles.active().kids })
        pin("5585")
        until("wieder alles da") { runBlocking { profiles.active().id } == 1 && shown("Top 10 Filme heute") }
        press(LEFT)
        until("Menue") { shown("Einstellungen") }
    }

    @Test fun vergessenePinMitDemPasswort() {
        family(myPin = "5555")
        show()
        until("Auswahl") { focused == "Anna" }
        press(OK)
        until("PIN") { shown("PIN eingeben") }
        press(LEFT, LEFT, LEFT)
        until("Knopf") { focused == "PIN vergessen" || focused == "Abbrechen" }
        if (focused == "Abbrechen") press(RIGHT)
        assertEquals("PIN vergessen", focused)
        press(OK)
        until("Passwort") { shown("das vom Einrichten der App") }
        shot("69-pin-vergessen")
        rule.onNodeWithTag("Passwort").performTextReplacement("geheim")
        settle()
        press(DOWN)
        assertEquals("PIN entfernen", focused)
        press(OK)
        until("drin") { shown("Top 10 Filme heute") }
        assertNull(runBlocking { profiles.active().pin })
    }

    @Test fun kindKannDenKillSwitchNichtAusschalten() {
        family()
        fake.guard.setRequired(true)
        show()
        until("Auswahl") { focused == "Anna" }
        press(RIGHT, OK)
        until("blockiert") { shown("Bitte einen Erwachsenen um Hilfe") && focused == "Profil wechseln" }
        assertFalse(shown("Ohne VPN weitermachen") || shown("Kill-Switch"))
        shot("70-kinder-blockiert")
        press(OK)
        until("Auswahl geht auch ohne Netz") { shown("Wer schaut?") }
    }
}

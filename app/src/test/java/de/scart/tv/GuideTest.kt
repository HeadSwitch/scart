package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Library
import de.scart.tv.data.Playable
import de.scart.tv.data.Program
import de.scart.tv.data.StreamPaths
import de.scart.tv.ui.Screen
import de.scart.tv.ui.guideStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GuideStepTest {
    @Test fun streamBleibtAnListeGebunden() {
        val key = ByteArray(32) { it.toByte() }
        val a = StreamPaths(key, "A")
        val b = StreamPaths(key, "B")
        val url = "https://example.invalid/x/abc/123.ts"
        val sealed = a.seal(url)
        assertFalse(sealed.contains("/abc/"))
        assertNotEquals(sealed, a.seal(url))
        assertEquals(url, StreamPaths(key, "A").open(sealed))
        assertNull(b.open(sealed))
        assertNull(a.open(url))
        assertNull(a.open("v2:"))
    }

    @Test fun abspannHatEineObergrenze() {
        val min = 60_000L
        assertFalse(Library.isFinished(171 * min, 180 * min))
        assertTrue(Library.isFinished(177 * min, 180 * min))
        assertFalse(Library.isFinished(18 * min, 20 * min))
        assertTrue(Library.isFinished(19 * min, 20 * min))
        assertFalse(Library.isFinished(0, 0))
    }

    @Test fun programmOhneDoppelteSendungen() {
        val a = Program("A", 0, 30)
        val b = Program("B", 30, 60)
        val c = Program("C", 60, 120)
        assertEquals(listOf(a, b, c), Library.combinePrograms(listOf(b), listOf(a, Program("D", 10, 52), c)))
        assertEquals(30L, guideStep(listOf(a, b, c), 10, 1, 10))
        assertEquals(10L, guideStep(listOf(a, b, c), 30, -1, 10))
        assertEquals(1_800_010L, guideStep(emptyList(), 10, 1, 10))
        assertEquals(10L, guideStep(emptyList(), 10, -1, 10))
    }
}

class GuideScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun archivNurWoEsEinsGibt() = runBlocking {
        fake.connected()
        val lib = fake.library
        val first = lib.dao.title("l301")!!
        assertEquals(3, first.archive)
        val past = lib.archive(first)
        assertEquals("aelter als drei Tage und geloescht laesst sich nicht nachholen", listOf("Der alte Krimi", "Jetzt läuft das"), past.filter { it.archive != null }.map { it.title })
        val crime = past.first { it.title == "Der alte Krimi" }
        // Der Beginn geht so an den Server, wie er ihn genannt hat, nicht in der Zeit des Fernsehers.
        val start = java.time.LocalDateTime.ofEpochSecond(crime.start / 1000 + 7200, 0, java.time.ZoneOffset.UTC)
        val url = lib.url(Playable(first, null, crime))
        val want = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm")
        assertTrue(url, url.endsWith("/timeshift/nutzer/geheim/90/${want.format(start)}/301.ts"))
        val later = lib.url(Playable(first, null, crime), 20 * 60_000)
        assertTrue(later, later.endsWith("/70/${want.format(start.plusMinutes(20))}/301.ts"))

        fake.requests.clear()
        assertEquals(emptyList<Any>(), lib.archive(lib.dao.title("l302")!!))
        assertEquals("ohne Archiv keine Anfrage", emptyList<Any>(), fake.requests)
        lib.saveProgress(Playable(first, null, crime), 600_000, 5_400_000)
        assertNull("ein Sender gehoert nicht zu Weiterschauen", lib.dao.progress("l301"))
    }

    @Test fun sendungNachholen() {
        runBlocking { fake.connected() }
        app.switch(Screen.Live)
        app.open(Screen.Guide)
        show()
        until("Programm") { shown("Jetzt läuft das") && shown("Links für vergangene") }
        press(LEFT)
        until("zurueckgeblaettert") { shown("Der alte Krimi") }
        repeat(3) { if (!shown("OK spielt die Sendung")) press(LEFT) }
        until("nachholbar") { shown("Nachholen") }
        shot("70-nachholen")
        press(OK)
        until("spielt") { player.opened.lastOrNull()?.contains("/timeshift/nutzer/geheim/90/") == true && player.isPlaying }
        assertTrue("der Name der Sendung", shown("Der alte Krimi"))
        assertFalse("nicht als live ausgegeben", shown("LIVE"))
        settle()
        shot("71-nachholen-player")
        press(BACK, BACK)
        until("zurueck im Programm") { app.place.screen == Screen.Guide && shown("Der alte Krimi") }
        // Wieder nach vorn, bis zu dem, was laeuft: OK ist dann wieder live.
        repeat(3) { if (!shown("Links für vergangene")) press(RIGHT) }
        press(OK)
        until("live") { (app.place.screen as? Screen.Play)?.program == null && shown("LIVE") }
    }

    @Test fun spulenImArchivOhneSpulbarenStream() {
        runBlocking { fake.connected() }
        val (channel, crime) = runBlocking { fake.library.dao.title("l301")!!.let { it to fake.library.archive(it).first { p -> p.title == "Der alte Krimi" } } }
        player.fixed = true
        app.open(Screen.Play(channel.key, null, true, crime))
        show()
        until("spielt") { player.isPlaying }
        repeat(9) { press(RIGHT) }
        until("beginnt an der neuen Stelle neu") { player.opened.size == 2 }
        assertTrue("110 Sekunden, aufgerundet auf Minuten: ${player.opened.last()}", player.opened.last().contains("/timeshift/nutzer/geheim/88/"))
        until("laeuft weiter") { player.isPlaying }
        press(LEFT)
        until("zurueck geht es auch") { player.opened.size == 3 }
        assertTrue(player.opened.last(), player.opened.last().contains("/timeshift/nutzer/geheim/89/"))
    }

    @Test fun vomSenderInsProgrammUndZurueck() {
        runBlocking { fake.connected() }
        app.switch(Screen.Live)
        show()
        until("Sender") { focused == "Das Erste HD" }
        press(UP)
        until("Programmknopf") { focused == "TV-Guide" }
        press(OK)
        until("Programm") { app.place.screen == Screen.Guide && shown("Jetzt läuft das") }
        press(RIGHT)
        until("Vorschau") { shown("Und danach dies") }
        press(DOWN, OK)
        until("Live") { player.opened.lastOrNull()?.endsWith("/302.ts") == true }
        press(BACK, BACK)
        until("Wieder im Programm") { app.place.screen == Screen.Guide }
        press(BACK)
        until("Wieder in Live-TV") { app.place.screen == Screen.Live }
    }
}

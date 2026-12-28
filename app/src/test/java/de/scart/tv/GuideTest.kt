package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Library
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

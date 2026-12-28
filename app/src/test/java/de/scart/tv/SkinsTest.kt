package de.scart.tv

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Playable
import de.scart.tv.ui.Screen
import de.scart.tv.ui.Skin
import de.scart.tv.ui.Skins
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinsTest {
    @Test fun automatischFolgtDerJahreszeit() {
        fun on(month: Int, day: Int, zone: String) = Skins.season(GregorianCalendar(2026, month, day), zone)
        assertEquals(Skin.Winter, on(Calendar.DECEMBER, 27, "Europe/Berlin"))
        assertEquals(Skin.Winter, on(Calendar.FEBRUARY, 28, "Europe/Berlin"))
        assertEquals(Skin.Spring, on(Calendar.MARCH, 1, "Europe/Berlin"))
        assertEquals(Skin.Summer, on(Calendar.JUNE, 1, "America/New_York"))
        assertEquals(Skin.Autumn, on(Calendar.NOVEMBER, 30, "Europe/Berlin"))
        assertEquals("andere Halbkugel", Skin.Summer, on(Calendar.DECEMBER, 27, "Australia/Sydney"))
        assertEquals(Skin.Spring, on(Calendar.OCTOBER, 1, "America/Sao_Paulo"))
        assertEquals(Skins.season(), Skins.of(Skins.AUTO))
        assertEquals("Unbekanntes schadet nicht", Skin.Standard, Skins.of("Karneval"))
        assertEquals(Skin.Standard, Skins.of(null))
    }

    /** Vom Sofa aus muss jede Schrift lesbar bleiben. 4,5 ist die uebliche Grenze fuer Fliesstext. */
    @Test fun jedeSchriftHatGenugKontrast() {
        fun contrast(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05) / (minOf(a.luminance(), b.luminance()) + .05)
        for (s in Skin.entries) {
            for (ground in listOf(s.ink, s.panel, s.tile)) for (text in listOf(s.paper, s.soft, s.dim)) {
                assertTrue("$s ${contrast(text, ground)}", contrast(text, ground) >= 4.5)
            }
            assertTrue("$s Hinweise", contrast(s.faded, s.ink) >= 3.5)
            assertTrue("$s Schrift auf dem angesteuerten Knopf", contrast(s.ink, s.accent) >= 9)
        }
    }

    /** Eine feste Farbe an anderer Stelle wuerde den Skin nicht mitmachen. */
    @Test fun keineFestenGrautoene() {
        val hits = File("src/main/java/de/scart/tv/ui").walk().filter { it.extension == "kt" && it.name != "Skins.kt" }
            .flatMap { f -> Regex("Color\\(0x(?:FF|FD)[0-9A-F]{6}\\)").findAll(f.readText()).map { "${f.name}: ${it.value}" } }.distinct().toList()
        // Das Licht der Begruessung ist keine Farbe der Oberflaeche, es gehoert zum Logo und bleibt in jedem Skin gleich.
        val light = listOf("0xFF1E8096", "0xFFD67A3A", "0xFFFAE2BE").map { "Welcome.kt: Color($it)" }
        assertEquals(listOf("ChoicePanel.kt: Color(0xFF52525B)", "Ui.kt: Color(0xFFB4B4BB)") + light, hits.sorted())
    }
}

class SkinsScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun library() = runBlocking {
        fake.connected()
        val s = fake.library.dao.title("s1")!!
        fake.library.saveProgress(Playable(s, fake.library.loadEpisodes(s)[2]), 1_500_000, 2_400_000)
        fake.library.saveProgress(Playable(fake.library.dao.title("m1")!!, null), 3_200_000, 9_180_000)
    }

    @Test fun ansteuernZeigtUndOkBehaelt() {
        library()
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(DOWN, RIGHT, RIGHT, RIGHT, RIGHT)
        assertEquals("Aussehen", focused)
        press(OK)
        until("Auswahl") { focused == "Standard" }
        press(RIGHT, RIGHT, RIGHT)
        assertEquals("Herbst", focused)
        assertEquals("sofort zu sehen", Skin.Autumn, Skins.now)
        assertNull("aber noch nicht gespeichert", fake.library.prefs.skin)
        press(BACK)
        until("zurueck am selben Knopf") { focused == "Aussehen" }
        assertEquals("ohne OK bleibt alles beim Alten", Skin.Standard, Skins.now)

        press(OK)
        until("Auswahl") { focused == "Standard" }
        press(RIGHT, RIGHT, RIGHT, RIGHT, OK)
        press(LEFT)
        assertEquals(Skin.Autumn, Skins.now)
        press(DOWN)
        assertTrue(focused, focused.startsWith("Bewegung"))
        assertEquals("abseits der Auswahl gilt wieder der gespeicherte", Skin.Winter, Skins.now)
        press(OK)
        assertEquals("Bewegung: aus", focused)
        assertFalse(fake.library.prefs.skinMotion)
        press(BACK)
        until("Einstellungen") { focused == "Aussehen" }
        assertEquals("Winter" to Skin.Winter, fake.library.prefs.skin to Skins.now)
    }

    /** Bilder zum Ansehen: jede Jahreszeit auf drei Seiten. */
    @Test fun jederSkinImBild() {
        library()
        show()
        until("Start") { focused == "Metropolis" }
        until("Hintergrund geladen") { fake.requests.any { "b-Metropolis" in it } }
        settle(20)
        for (s in Skin.entries.drop(1)) {
            fake.library.prefs.skin = s.name
            rule.runOnUiThread { Skins.load(fake.library.prefs) }
            shot("90-${s.name}-start")
        }
        rule.runOnUiThread { app.switch(Screen.Settings) }
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        for (s in Skin.entries.drop(1)) {
            rule.runOnUiThread { Skins.preview(s.name) }
            shot("91-${s.name}-einstellungen")
        }
        rule.runOnUiThread { app.switch(Screen.Skins) }
        until("Auswahl") { focused == "Winter" }
        shot("92-auswahl")
        rule.runOnUiThread { app.switch(Screen.Vpn); fake.guard.setRequired(true); fake.guard.setRoute(CountingRoute()) }
        until("geschuetzt") { shown("Geschützt") }
        askAddress()
        rule.runOnUiThread { Skins.preview("Autumn") }
        shot("93-Autumn-vpn")
    }
}

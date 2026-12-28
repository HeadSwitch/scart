package de.scart.tv

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import de.scart.tv.data.Playable
import de.scart.tv.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseTest : UiBase() {

    private fun withHistory() = runBlocking {
        fake.connected()
        val lib = fake.library
        listOf("m1", "m2").forEach { lib.enrich(lib.dao.title(it)!!, full = true) }
        val s = lib.dao.title("s1")!!
        lib.saveProgress(Playable(s, lib.loadEpisodes(s)[2]), 1_500_000, 2_400_000)
        lib.saveProgress(Playable(lib.dao.title("m1")!!, null), 3_200_000, 9_180_000)
        listOf("m6", "s2", "m2").forEach { lib.toggleFavorite(it) }
        lib.refreshCharts()
    }

    @Test fun einrichtung() {
        show()
        shot("01-einrichtung")
        press(BACK)
        assertEquals("Zurueck schliesst nur die Tastatur", "beispiel.de:8080", focused)
        press(DOWN)
        assertEquals("das leere Namensfeld", "", focused)
        rule.onNodeWithTag("Serveradresse").performTextReplacement(fake.server.url("/").toString())
        settle()
        rule.onNodeWithText("unverschlüsselt durchs Netz", substring = true).assertExists()
        rule.onNodeWithTag("Benutzername").performTextReplacement("nutzer")
        rule.onNodeWithTag("Passwort").performTextReplacement("falsch")
        press(DOWN, DOWN, DOWN)
        assertEquals("Verbinden", focused)
        press(OK)
        until("Meldung zum falschen Passwort") {
            rule.onAllNodesWithText("Benutzername oder Passwort ist falsch.").fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(fake.library.account.value)
        rule.onNodeWithTag("Passwort").performTextReplacement("geheim")
        press(DOWN, OK)
        until("Startseite mit Filmen") { focused == "Metropolis" }
    }

    @Test fun ersteAnmeldungMitLangsamemServer() {
        fake.slow = 300
        show()
        rule.runOnUiThread { app.reset() }
        runBlocking { fake.library.connect(fake.account) }
        until("Ladeanzeige") { rule.onAllNodesWithText("werden geladen", substring = true).fetchSemanticsNodes().isNotEmpty() }
        until("Fokus auf dem ersten Film, nicht im Menue") { focused == "Metropolis" }
    }

    @Test fun ausDemMenueInDenInhaltAuchOhneVorherigenFokus() {
        withHistory()
        show()
        until("Start") { focused == "Metropolis" }
        rule.runOnUiThread {
            app.lastFocus.at = null
            app.focusMenu()
        }
        settle()
        assertEquals("Start", focused)
        press(RIGHT)
        assertEquals("Metropolis", focused)
    }

    @Test fun aktualisierenNimmtDenFokusNichtWeg() {
        withHistory()
        app.switch(Screen.Movies)
        show()
        until("Fokus") { focused == "Platz 1: Nosferatu" }
        press(DOWN)
        press(DOWN, RIGHT)
        val here = focused
        val before = fake.library.version.value
        rule.runOnUiThread { fake.library.refresh() }
        until("neu geladen") { fake.library.version.value > before }
        settle(12)
        assertEquals(here, focused)

        // Verschwindet der Titel selbst, geht es in derselben Reihe weiter statt nirgends.
        fake.movies.removeAll { it.raw.contains(here) }
        val again = fake.library.version.value
        rule.runOnUiThread { fake.library.refresh() }
        until("noch einmal neu geladen") { fake.library.version.value > again }
        until("Fokus auf dem Nachbarn") { focused == "Metropolis" }
        assertEquals("in derselben Reihe", "c1" to "m1", (app.place.memory as de.scart.tv.ui.ShelfMemory).focus)
    }

    @Test fun startseite() {
        withHistory()
        show()
        until("Fokus auf Weiterschauen") { focused == "Metropolis" }
        until("Hintergrund geladen") { fake.requests.any { "b-Metropolis" in it } }
        shot("02-start")
        press(RIGHT)
        assertEquals("Les Vampires", focused)
        press(DOWN)
        assertEquals("Platz 1: Nosferatu", focused)
        press(RIGHT, RIGHT)
        assertEquals("Platz 3: Metropolis", focused)
        shot("19-top10")
        press(DOWN)
        assertEquals("Platz 1: Fantômas", focused)
        press(DOWN)
        assertEquals("zuletzt gemerkter Favorit zuerst", "Nosferatu", focused)
        shot("03-start-favoriten")
        press(DOWN)
        assertEquals("Metropolis", focused)
        press(LEFT)
        assertEquals("Start", focused)
        shot("04-menue")
        press(RIGHT)
        assertEquals("zurueck an dieselbe Stelle", "Metropolis", focused)
    }

    @Test fun zurueckVonDerDetailseiteAnDieselbeStelle() {
        withHistory()
        app.switch(Screen.Movies)
        show()
        until("Fokus auf Platz 1") { focused == "Platz 1: Nosferatu" }
        press(DOWN)
        assertEquals("Metropolis", focused)
        press(DOWN)
        press(DOWN, RIGHT)
        val here = focused
        assertEquals("zweiter Titel der Reihe Horror", "Das Cabinet des Dr. Caligari", here)
        shot("05-filme")
        press(OK)
        until("Detailseite") { app.place.screen is Screen.Detail && focused == "Abspielen" }
        press(BACK)
        until("Fokus wieder auf $here") { app.place.screen == Screen.Movies && focused == here }
        press(BACK)
        assertEquals(Screen.Home, app.place.screen)
    }

    @Test fun filmDetail() {
        withHistory()
        app.open(Screen.Detail("m1"))
        show()
        until("Fortsetzen") { focused == "Fortsetzen" }
        shot("06-film")
        press(RIGHT)
        assertEquals("Von vorn", focused)
        press(RIGHT, OK)
        until("Favorit gesetzt") { runBlocking { fake.library.dao.isFavorite(listOf("m1")).first() } }
        press(DOWN)
        assertTrue(focused, listOf("Brigitte Helm", "Alfred Abel", "Gustav Fröhlich", "Rudolf Klein-Rogge", "Heinrich George").any { it in focused })
        press(DOWN)
        shot("07-film-unten")
        assertTrue("aehnliche Titel erreichbar: $focused", focused in listOf("Die Reise zum Mond", "Die Nibelungen", "Frau im Mond"))
        press(UP, UP)
        assertTrue(focused, focused in listOf("Fortsetzen", "Von vorn", "In Favoriten"))
    }

    @Test fun serienDetail() {
        withHistory()
        app.open(Screen.Detail("s1"))
        show()
        until("angefangene Folge") { focused == "Fortsetzen  S1 F3" }
        shot("08-serie")
        press(DOWN)
        assertEquals("Staffel 1", focused)
        press(RIGHT)
        assertEquals("Staffel 2", focused)
        press(DOWN)
        assertTrue(focused, focused.startsWith("1. Der Kopf"))
        shot("09-serie-folgen")
        press(OK)
        until("Player") { player.opened.isNotEmpty() }
        assertTrue(player.opened.single(), player.opened.single().endsWith("/series/nutzer/geheim/201.mp4"))
    }

    @Test fun rasterFavoritenUndEinstellungen() {
        withHistory()
        app.switch(Screen.Favorites)
        show()
        until("Favoriten") { focused == "Nosferatu" }
        shot("10-favoriten")
        rule.runOnUiThread { app.switch(Screen.Home); app.open(Screen.Grid(0, null, "Neue Filme")) }
        until("Raster") { focused == "Metropolis" }
        press(DOWN)
        assertEquals("Frau im Mond", focused)
        shot("11-raster")
        rule.runOnUiThread { app.switch(Screen.Settings) }
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        shot("12-einstellungen")
        press(RIGHT, RIGHT, RIGHT, OK)
        assertEquals("erst nachfragen", fake.account, fake.library.account.value)
        press(OK)
        until("abgemeldet") { fake.library.account.value == null }
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun schutzMitFremderVpnApp() {
        withHistory()
        show()
        until("Start") { focused == "Metropolis" }
        rule.runOnUiThread { app.switch(Screen.Vpn) }
        until("VPN-Seite, das eingebaute zuerst") { focused == "VPN einrichten" }
        assertTrue(shown("Nicht geschützt"))
        shot("20-vpn-aus")

        press(DOWN, DOWN)
        assertEquals("Server, wählen", focused)
        press(OK)
        until("Auswahl") { focused.startsWith("Server hinzufügen") }
        press(DOWN)
        assertTrue(focused, focused.startsWith("Beispiel VPN öffnen"))
        press(OK)
        assertEquals("beispiel", org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity.action)
        assertEquals("Server, wählen", focused)
        press(UP, UP)
        assertEquals("Schutz einschalten", focused)
        press(OK)
        assertTrue("Kill-Switch sofort an, noch bevor das VPN verbunden ist", fake.guard.state.value.blocked)
        assertEquals("beispiel", org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity.action)
        assertEquals("Fokus bleibt auf dem Hauptknopf", "Beispiel VPN öffnen", focused)
        until("blockiert") { shown("Blockiert") && shown("verborgen") }
        shot("21-vpn-blockiert")

        // Die App verbindet sich, waehrend Scart im Hintergrund wartet.
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("geschuetzt") { shown("Geschützt") }
        settle(45)
        assertTrue("von selbst fragt Scart niemanden nach der Adresse", shown("nicht geprüft") && fake.requests.none { it.startsWith("/ip") })
        shot("22-vpn-ungeprueft")
        askAddress()
        assertTrue(shown("Schweiz") && shown("Beispielnetz"))
        shot("22-vpn-geschuetzt")

        press(DOWN)
        assertEquals("Kill-Switch, an", focused)
        press(OK)
        assertEquals("Fokus bleibt beim Umschalten", "Kill-Switch, aus", focused)
        press(OK, UP)
        assertEquals("Beispiel VPN öffnen", focused)
        press(LEFT)
        assertEquals("VPN", focused)
    }

    @Test fun killSwitchHaeltAufUndGibtFrei() {
        withHistory()
        rule.runOnUiThread { fake.vpn.setKillSwitch(true) }
        show()
        until("statt der Startseite der Grund") { focused == "VPN einrichten" }
        assertFalse(shown("Weiterschauen"))
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("Startseite mit Fokus") { focused == "Metropolis" }

        rule.runOnUiThread { fake.guard.setRoute(null) }
        until("VPN weg, wieder aufgehalten") { focused == "VPN einrichten" }
        press(DOWN)
        assertEquals("Ohne VPN weitermachen", focused)
        press(OK)
        until("bewusst ohne VPN weiter") { shown("Weiterschauen") }
        assertFalse(fake.guard.state.value.required)
    }

    @Test fun eingebautesVpnMitDemHandy() {
        withHistory()
        app.switch(Screen.Vpn)
        show()
        until("VPN-Seite") { focused == "VPN einrichten" }
        press(OK)
        until("Einrichtung offen") { focused == "Abbrechen" }
        val first = fake.vpn.pairing!!
        assertTrue(shown(first.code.chunked(4).joinToString(" ")))
        shot("23-handy")
        press(BACK)
        assertEquals("Zurueck schliesst die Einrichtung", "VPN einrichten", focused)
        assertEquals("und den Server", null, fake.vpn.pairing)

        press(OK)
        until("neu geoeffnet") { fake.vpn.pairing != null }
        val pairing = fake.vpn.pairing!!
        assertTrue(first.code != pairing.code)
        val answer = okhttp3.OkHttpClient().newCall(
            okhttp3.Request.Builder().url(pairing.address + "send")
                .post(sealLikePhone(pairing.code, "# Scart: wg-DE-12.conf\n" + wireGuard()).toRequestBody()).build(),
        ).execute().use { it.body.string() }
        assertTrue(answer, "Fernseher" in answer)
        until("verbindet sich von selbst") { shown("Geschützt") && focused == "Trennen" }
        assertTrue("Name aus der Datei", shown("DE 12"))
        askAddress()
        rule.runOnUiThread { fake.watch.follow("xtream.beispiel", "193.0.6.139") }
        settle(20)
        shot("24-eigener-tunnel")
        press(RIGHT)
        assertEquals("Zuhause", focused)
        until("Werte dazu") { shown("Zeitzone") }
        press(RIGHT)
        assertEquals("DE 12", focused)
        shot("28-hop-vpn")
        press(RIGHT)
        assertEquals("Quelle", focused)
        until("Werte der Quelle") { shown("Niederlande") && shown("xtream.beispiel") }
        settle(20)
        shot("29-hop-quelle")
        press(LEFT, OK)
        until("OK auf dem VPN oeffnet die Server") { focused.startsWith("DE 12") && shown("Server wählen") }
        press(BACK, UP, UP)
        assertEquals("Trennen", focused)
        press(DOWN, DOWN, OK)
        until("Auswahl") { focused.startsWith("DE 12") }
        shot("27-server-waehlen")
        press(BACK, UP, UP, OK)
        until("getrennt und blockiert") { focused == "Verbinden" && fake.guard.state.value.blocked }
    }

    @Test fun liveTv() {
        withHistory()
        runBlocking { fake.library.toggleFavorite("l304") }
        app.switch(Screen.Live)
        show()
        until("Lieblingssender zuerst") { focused == "Phoenix" }
        press(DOWN)
        assertEquals("Das Erste HD", focused)
        until("Programm") { shown("Jetzt läuft das") && shown("Und danach dies") }
        shot("25-live")
        press(OK)
        until("Sender laeuft sofort") { player.opened.isNotEmpty() }
        assertTrue(player.opened.last(), player.opened.last().endsWith("/live/nutzer/geheim/301.ts"))
        press(BACK, BACK)
        until("zurueck auf demselben Sender") { app.place.screen == Screen.Live && focused == "Das Erste HD" }
        rule.runOnUiThread { app.switch(Screen.Home) }
        until("Startseite") { focused == "Metropolis" }
        press(DOWN, DOWN, DOWN)
        assertEquals("Lieblingssender auch auf der Startseite", "Phoenix", focused)
    }

    @Test fun suche() {
        withHistory()
        app.switch(Screen.Search)
        show()
        until("Tastatur") { focused == "a" }
        // f, a
        press(RIGHT, RIGHT, RIGHT, RIGHT, RIGHT, OK)
        press(LEFT, LEFT, LEFT, LEFT, LEFT, OK)
        until("Treffer") { rule.onAllNodesWithText("fa").fetchSemanticsNodes().isNotEmpty() && fakeHits() > 0 }
        press(RIGHT, RIGHT, RIGHT, RIGHT, RIGHT, RIGHT)
        assertEquals("Faust", focused)
        shot("13-suche")
        press(OK)
        until("Detailseite") { focused == "Abspielen" }
        press(BACK)
        until("zurueck bei den Treffern") { focused == "Faust" }
    }

    private fun fakeHits() = (app.place.memory as? de.scart.tv.ui.SearchMemory)?.hits?.size ?: 0

    @Test fun ohneTmdbUndOhneBilder() {
        runBlocking { fake.connected(tmdb = false) }
        runBlocking { fake.library.dao.run { putTitles(newest(0, 50, 0).map { it.copy(poster = null) }) } }
        show()
        until("Start") { focused == "Metropolis" }
        shot("14-ohne-bilder")
        rule.onAllNodesWithText("Weiterschauen").assertCountEquals(0)
        press(OK)
        until("Detail") { focused == "Abspielen" }
        shot("15-film-ohne-tmdb")
    }
}

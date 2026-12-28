package de.scart.tv

import android.view.KeyEvent
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import de.scart.tv.data.Playable
import de.scart.tv.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTest : UiBase() {
    private val dao get() = fake.library.dao

    private fun play(episode: String? = "e103", before: Long = 0, restart: Boolean = false) {
        runBlocking {
            fake.connected()
            val s = dao.title("s1")!!
            val eps = fake.library.loadEpisodes(s)
            if (before > 0) fake.library.saveProgress(Playable(s, eps.first { it.key == episode }), before, player.length)
        }
        app.open(Screen.Detail("s1"))
        app.open(Screen.Play("s1", episode, restart))
        show()
        until("Player") { player.opened.isNotEmpty() && player.isPlaying }
    }

    @Test fun setztFortUndSichertDenStand() {
        play(before = 600_000)
        assertEquals("drei Sekunden vor der gemerkten Stelle", 597_000, player.now)
        settle()
        shot("16-player")
        rule.runOnUiThread { player.move(1_000_000) }
        settle()
        rule.runOnUiThread { player.pause() }
        press(BACK)
        until("Detailseite") { app.place.screen is Screen.Detail }
        assertTrue("Player freigegeben", player.released)
        until("gesichert") { runBlocking { dao.progress("e103")!!.position } == 1_000_000L }
    }

    @Test fun vonVorn() {
        play(before = 600_000, restart = true)
        assertEquals(0, player.now)
    }

    @Test fun spulen() {
        play(before = 600_000)
        settle()
        press(RIGHT)
        until("ein Druck sind 10 Sekunden") { player.now == 607_000L }
        press(LEFT, LEFT)
        until("zwei Druecke zusammen") { player.now == 587_000L }
    }

    @Test fun bedienungBlendetAusUndZurueckVerlaesst() {
        play()
        fun visible() = rule.onAllNodesWithText("Nächste Folge").fetchSemanticsNodes().isNotEmpty()
        assertTrue(visible())
        rule.mainClock.advanceTimeBy(5000)
        settle()
        assertFalse("nach 4 Sekunden weg", visible())
        press(OK)
        assertFalse("OK haelt an", player.playWhenReady)
        assertTrue(visible())
        press(OK)
        assertTrue(player.playWhenReady)
        press(BACK)
        settle(12)
        assertFalse("Leiste weg (Fokus: $focused, laeuft: ${player.isPlaying}, ${app.place.screen})", visible())
        assertTrue(app.place.screen is Screen.Play)
        press(BACK)
        assertTrue(app.place.screen is Screen.Detail)
    }

    @Test fun naechsteFolgeAutomatischUndEnde() {
        play("e106")
        rule.runOnUiThread { player.finish() }
        until("Staffel 2 startet") { player.opened.size == 2 }
        assertTrue(player.opened.last(), player.opened.last().endsWith("/201.mp4"))
        until("laeuft") { player.isPlaying }
        rule.onNodeWithText("Staffel 2, Folge 1", substring = true).assertExists()
        assertTrue(runBlocking { dao.progress("e106")!!.finished })
    }

    @Test fun nachDerLetztenFolgeZurueck() {
        play("e206")
        rule.runOnUiThread { player.finish() }
        until("Detailseite") { app.place.screen is Screen.Detail }
        assertEquals(1, player.opened.size)
        assertEquals(emptyList<Any>(), runBlocking { dao.continueWatching().first() })
    }

    @Test fun tonspurWaehlen() {
        play()
        press(DOWN)
        assertEquals("Tonspur", focused)
        press(OK)
        until("Auswahl offen") { focused.startsWith("Deutsch") }
        shot("17-tonspur")
        press(DOWN, OK)
        assertTrue(player.trackSelectionParameters.overrides.keys.any { it.id == "aen" && it.type == C.TRACK_TYPE_AUDIO })
        assertTrue(app.place.screen is Screen.Play)
    }

    @Test fun kurzerAussetzerVerbindetNeuFehlerWirdGezeigt() {
        play()
        rule.runOnUiThread { player.break_(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
        settle()
        assertTrue("still neu verbunden", player.isPlaying)
        rule.runOnUiThread { player.break_(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) }
        until("Fehler") { focused == "Erneut versuchen" }
        shot("18-fehler")
        press(OK)
        until("laeuft wieder") { player.isPlaying }
    }

    @Test fun vpnAusfallImFilm() {
        play()
        rule.runOnUiThread { player.break_(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, de.scart.tv.net.NoVpnException()) }
        until("Fehler") { focused == "Erneut versuchen" }
        rule.onNodeWithText("Kein VPN: Der Kill-Switch hat die Verbindung blockiert.").assertExists()
    }

    private fun watch(channel: String) {
        runBlocking { fake.connected() }
        app.switch(Screen.Live)
        app.open(Screen.Play(channel, null, false))
        show()
        until("Sender") { player.opened.isNotEmpty() && player.isPlaying }
    }

    @Test fun umschaltenMitHochUndRunter() {
        watch("l301")
        rule.mainClock.advanceTimeBy(5000)
        settle()
        press(KeyEvent.KEYCODE_DPAD_UP)
        until("naechster Sender") { player.opened.last().endsWith("/302.ts") }
        rule.mainClock.advanceTimeBy(5000)
        settle()
        press(OK)
        until("Programm im Player") { rule.onAllNodesWithText("Jetzt läuft das").fetchSemanticsNodes().isNotEmpty() }
        shot("26-live-player")
        rule.mainClock.advanceTimeBy(5000)
        settle()
        press(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
        until("ueber das Ende wieder zum ersten") { player.opened.last().endsWith("/301.ts") }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        until("rueckwaerts zum letzten der Kategorie") { player.opened.last().endsWith("/303.ts") }
        assertFalse("Phoenix gehoert zu einer anderen Kategorie", player.opened.any { it.endsWith("/304.ts") })
    }

    @Test fun okZeigtBeimSenderErstNurAn() {
        watch("l301")
        rule.mainClock.advanceTimeBy(5000)
        settle()
        press(OK)
        assertTrue("laeuft weiter", player.playWhenReady)
        press(OK)
        assertFalse("erst das zweite haelt an", player.playWhenReady)
    }

    @Test fun senderVerbindetSichNeuStattZuEnden() {
        watch("l301")
        rule.runOnUiThread { player.finish() }
        until("laeuft wieder") { player.isPlaying }
        assertTrue(app.place.screen is Screen.Play)
        repeat(3) {
            rule.runOnUiThread { player.move(0); player.break_(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
            settle()
            assertTrue("Aussetzer ${it + 1}", player.isPlaying)
        }
        rule.runOnUiThread { player.break_(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) }
        until("Fehler") { focused == "Erneut versuchen" }
        press(KeyEvent.KEYCODE_DPAD_UP)
        until("vom kaputten Sender einfach weiterschalten") { player.opened.last().endsWith("/302.ts") && player.isPlaying }
    }

    @Test fun medientasten() {
        play()
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertFalse(player.playWhenReady)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertTrue(player.playWhenReady)
        press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        until("gespult") { player.now == 10_000L }
    }
}

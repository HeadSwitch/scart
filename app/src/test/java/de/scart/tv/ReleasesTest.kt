package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Prefs
import de.scart.tv.net.Updater
import de.scart.tv.ui.Screen
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class ReleasesTest {
    private val fake = Fake(autoUpdate = true)
    private val updater get() = fake.updater
    private val offer get() = updater.online.value
    private val asked get() = fake.requests.toList().filter { "github" in it }

    @After fun close() {
        updater.stop()
        fake.close()
    }

    private fun wait(what: String, check: () -> Boolean) {
        repeat(200) { if (check()) return else Thread.sleep(25) }
        throw AssertionError("Nicht eingetreten: $what ($offer)")
    }

    @Test fun holtNeueVersionOhneSchluessel() = runBlocking {
        fake.release = fakeApk(6)
        updater.checkIfOld()
        wait("Angebot beim Start") { offer is Updater.Online.Available }
        assertEquals("1.6", (offer as Updater.Online.Available).release.name)
        updater.checkIfOld()
        Thread.sleep(200)
        assertEquals("gleich danach nicht noch einmal", listOf("/github/HeadSwitch/scart/app/latest.json"), asked)
        updater.start()
        updater.download()
        val ready = updater.state.value as Updater.State.Ready
        assertEquals("1.6", ready.name)
        assertTrue(fakeApk(6).contentEquals(ready.file.readBytes()))
    }

    /** Abgeschaltet erfaehrt GitHub nichts, bis jemand den Knopf drueckt. */
    @Test fun abgeschaltetFragtNiemand() = runBlocking {
        fake.release = fakeApk(6)
        updater.setAuto(false)
        assertEquals(Updater.Online.None, offer)
        updater.checkIfOld()
        Thread.sleep(300)
        assertEquals(emptyList<String>(), asked)
        assertFalse("gemerkt", Prefs(fake.context, FlipCrypto).autoUpdate)
        fake.library.prefs.clear()
        assertFalse("auch nach dem Abmelden", Prefs(fake.context, FlipCrypto).autoUpdate)

        updater.check()
        assertTrue("von Hand geht es weiter", offer is Updater.Online.Available)
        assertEquals(1, asked.size)
        updater.setAuto(true)
        wait("eingeschaltet sucht es gleich") { asked.size == 2 }
    }

    @Test fun amAnfangAnUndAlterSchluesselWeg() {
        val store = fake.context.getSharedPreferences("lumen", 0)
        store.edit().clear().putString("updateToken", "alt").commit()
        assertTrue(Prefs(fake.context, FlipCrypto).autoUpdate)
        assertFalse(store.contains("updateToken"))
    }

    @Test fun gleicheVersionIstKeinUpdate() = runBlocking {
        fake.release = fakeApk(5)
        updater.check()
        assertEquals(Updater.Online.Current, offer)
    }

    /** Auch wer das Repo uebernimmt, kann nichts unterschieben. */
    @Test fun fremdesUndBeschaedigtesWirdNichtInstalliert() = runBlocking {
        updater.start()
        suspend fun load(file: ByteArray, sum: String? = null): String {
            fake.release = file
            fake.releaseSum = sum
            updater.check()
            updater.download()
            assertTrue("${updater.state.value}", updater.state.value is Updater.State.Waiting)
            assertFalse(File(fake.context.cacheDir, "update/scart.apk").exists())
            return (offer as Updater.Online.Failed).message
        }
        assertTrue("fremde Signatur" in load(fakeApk(6, signer = "fremd")))
        assertTrue("nicht Scart" in load(fakeApk(6, app = "de.anderes")))
        assertTrue("beschädigt" in load(fakeApk(6), "0".repeat(64)))
        fake.releaseSum = null
        updater.check()
        updater.download()
        assertTrue("Gegenprobe", updater.state.value is Updater.State.Ready)
    }

    @Test fun leeresRepoUndKillSwitch() = runBlocking {
        updater.check()
        assertTrue("noch keine Version" in (offer as Updater.Online.Failed).message)
        fake.release = fakeApk(6)
        fake.guard.setRequired(true)
        val before = fake.requests.size
        updater.check()
        assertTrue("Kill-Switch" in (offer as Updater.Online.Failed).message)
        assertEquals("nichts geht am VPN vorbei", before, fake.requests.size)
        fake.guard.setRoute(CountingRoute())
        updater.check()
        assertTrue("mit VPN geht es", offer is Updater.Online.Available)
    }
}

class ReleasesScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun vonHandSuchenLadenUndSchalter() {
        runBlocking { fake.connected() }
        fake.release = fakeApk(5)
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(RIGHT, RIGHT, RIGHT, RIGHT, OK)
        until("Update-Seite") { focused == "Nach Updates sehen" && shown("Automatische Updates sind aus") }
        assertTrue("abgeschaltet fragt auch die Seite nicht", fake.requests.toList().none { "github" in it })
        press(RIGHT)
        assertEquals("Automatisch suchen: aus", focused)
        press(OK)
        until("eingeschaltet, Fokus bleibt") { focused == "Automatisch suchen: an" && shown("Scart ist aktuell") }
        shot("36-github-an")
        press(OK)
        until("wieder aus") { focused == "Automatisch suchen: aus" && shown("Automatische Updates sind aus") }

        fake.release = fakeApk(6)
        press(LEFT, OK)
        until("Angebot") { shown("Version 1.6 ist da") && focused == "Jetzt laden" }
        shot("37-github-neu")
        press(OK)
        until("geladen, Fire OS fragt") { focused == "Installieren" }
        assertEquals("application/vnd.android.package-archive", shadowOf(rule.activity).nextStartedActivity.type)
        press(BACK)
        until("Hinweis in den Einstellungen") { focused == "Update" && shown("Version 1.6 ist da") }
        shot("38-github-hinweis")
    }
}

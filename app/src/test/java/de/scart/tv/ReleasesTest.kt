package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.net.UpdateException
import de.scart.tv.net.Updater
import de.scart.tv.ui.Screen
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val GOOD = "github_pat_nurLesen123"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class ReleasesTest {
    private val fake = Fake()
    private val updater get() = fake.updater
    private val offer get() = updater.online.value

    @After fun close() {
        updater.stop()
        fake.close()
    }

    private fun refused(token: String) = assertThrows(UpdateException::class.java) { runBlocking { updater.connect(token) } }.message!!

    @Test fun holtNeueVersionVonGithub() = runBlocking {
        assertEquals(Updater.Online.None, offer)
        updater.check()
        assertTrue("ohne Zugang keine Anfrage", fake.requests.none { "github" in it })
        fake.release = fakeApk(6)
        updater.connect(" $GOOD\n")
        assertEquals("1.6", (offer as Updater.Online.Available).release.name)
        updater.start()
        updater.download()
        val ready = updater.state.value as Updater.State.Ready
        assertEquals("1.6", ready.name)
        assertTrue(fakeApk(6).contentEquals(ready.file.readBytes()))

        val raw = fake.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse("Schluessel verschluesselt gespeichert", "github_pat" in raw)
        updater.disconnect()
        assertNull(fake.library.prefs.updateToken)
    }

    @Test fun gleicheVersionIstKeinUpdate() = runBlocking {
        fake.release = fakeApk(5)
        updater.connect(GOOD)
        assertEquals(Updater.Online.Current, offer)
    }

    @Test fun nurSchluesselFuerDiesesRepo() {
        assertTrue("darf zu viel" in refused("ghp_alterSchluessel1234567890"))
        assertTrue("kein Schlüssel" in refused("irgendwas"))
        assertTrue("ungültig oder abgelaufen" in refused("github_pat_abgelaufen99"))
        assertTrue("nicht lesen" in refused("github_pat_fremdesRepo1"))
        assertNull("nichts davon wird gespeichert", fake.library.prefs.updateToken)
    }

    /** Auch wer das Repo uebernimmt, kann nichts unterschieben. */
    @Test fun fremdesUndBeschaedigtesWirdNichtInstalliert() = runBlocking {
        updater.start()
        suspend fun load(file: ByteArray, sum: String? = null): String {
            fake.release = file
            fake.releaseSum = sum
            if (fake.library.prefs.updateToken == null) updater.connect(GOOD) else updater.check()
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
        updater.connect(GOOD)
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
    private val phone = OkHttpClient()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun zugangPerHandyUndLaden() {
        runBlocking { fake.connected() }
        fake.release = fakeApk(6)
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(RIGHT, RIGHT, RIGHT, RIGHT, OK)
        until("Update-Seite") { focused == "Abbrechen" }
        press(RIGHT)
        assertEquals("Automatisch von GitHub", focused)
        press(OK)
        until("QR-Code") { shown("Updates von GitHub") && focused == "Abbrechen" }
        shot("36-github-handy")
        val pairing = fake.updater.pairing!!
        val page = phone.newCall(Request.Builder().url(pairing.address!!).build()).execute().use { it.body.string() }
        assertTrue("Verschluesselung eingesetzt", "function seal" in page && "/*KRYPTO*/" !in page && "&quot;scart&quot;" in page)
        fun post(token: String) = phone.newCall(
            Request.Builder().url(pairing.address + "send").post(sealLikePhone(pairing.code, token).toRequestBody()).build(),
        ).execute().use { it.code }
        assertEquals(422, post("github_pat_abgelaufen99"))
        assertEquals(200, post(GOOD))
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

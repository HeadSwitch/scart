package de.scart.tv

import android.content.Intent
import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.net.Updater
import de.scart.tv.ui.Screen
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.Shadows.shadowOf

private val pc = OkHttpClient()

private fun send(address: String, body: ByteArray): Pair<Int, String> =
    pc.newCall(Request.Builder().url(address + "update").put(body.toRequestBody()).build()).execute().use { it.code to it.body.string() }

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [30], application = TestApp::class)
class UpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir by lazy { File(temp.root, "update") }
    private val home = InetAddress.getByName("127.0.0.1")
    private val updater by lazy { make() }

    private fun make(home: InetAddress? = this.home, read: (File?) -> de.scart.tv.net.Apk? = ::readFakeApk) =
        Updater(dir, CoroutineScope(SupervisorJob() + Dispatchers.IO), read, { home })

    @After fun close() = updater.stop()

    private fun open(): String {
        updater.start()
        return (updater.state.value as Updater.State.Waiting).address
    }

    private val problem get() = (updater.state.value as? Updater.State.Waiting)?.problem

    private fun wait(what: String, check: () -> Boolean) {
        repeat(200) { if (check()) return else Thread.sleep(20) }
        throw AssertionError("Nicht eingetreten: $what (${updater.state.value})")
    }

    @Test fun neuereVersionKommtUnveraendertAn() {
        val at = open()
        assertEquals("Scart 5", pc.newCall(Request.Builder().url(at).build()).execute().use { it.body.string() })
        assertEquals(200, send(at, fakeApk(6)).first)
        val ready = updater.state.value as Updater.State.Ready
        assertEquals("1.6", ready.name)
        assertTrue(fakeApk(6).contentEquals(ready.file.readBytes()))
    }

    @Test fun allesAndereWirdAbgelehntUndGeloescht() {
        val at = open()
        val cases = listOf(
            fakeApk(6, signer = "fremd") to "fremde Signatur",
            fakeApk(6, signer = "") to "fremde Signatur",
            fakeApk(6, app = "de.anderes") to "nicht Scart",
            fakeApk(5) to "nicht neuer",
            fakeApk(4) to "nicht neuer",
            "irgendwas".toByteArray() to "keine App-Datei",
        )
        cases.forEach { (file, why) ->
            val (code, text) = send(at, file)
            assertEquals(why, 422, code)
            assertTrue(text, why in text)
            assertEquals("steht auch auf dem Fernseher", text, problem)
            assertFalse(File(dir, "scart.apk").exists())
        }
        assertEquals(413, send(at, ByteArray(0)).first)
        // Gegenprobe: Danach geht das richtige noch.
        assertEquals(200, send(at, fakeApk(6)).first)
    }

    @Test fun ohneEigeneSignaturWirdNichtsAngenommen() {
        val blind = make(read = { f -> readFakeApk(f)?.copy(signers = emptySet()) })
        blind.start()
        val (code, _) = send((blind.state.value as Updater.State.Waiting).address, fakeApk(6))
        blind.stop()
        assertEquals(422, code)
    }

    @Test fun nurPutAufDieRichtigeAdresse() {
        val at = open()
        val post = Request.Builder().url(at + "update").post(fakeApk(6).toRequestBody()).build()
        assertEquals("fremde Webseiten duerfen POST ohne Rueckfrage", 404, pc.newCall(post).execute().use { it.code })
        assertTrue(updater.state.value is Updater.State.Waiting)
    }

    private fun half(at: String) = Socket(home, at.trimEnd('/').substringAfterLast(':').toInt()).apply {
        getOutputStream().write("PUT /update HTTP/1.1\r\nContent-Length: 1000\r\n\r\n".toByteArray() + ByteArray(500))
        getOutputStream().flush()
    }

    @Test fun abgerissenesLaesstSichWiederholen() {
        val at = open()
        half(at).use { wait("halb da") { updater.state.value == Updater.State.Receiving(50) } }
        wait("Abbruch gemeldet") { problem == "Die Übertragung ist abgebrochen." }
        assertFalse(File(dir, "scart.apk").exists())
        assertEquals(200, send(at, fakeApk(6)).first)
    }

    @Test fun zweiGleichzeitigStoerenSichNicht() {
        val at = open()
        half(at).use {
            wait("halb da") { updater.state.value == Updater.State.Receiving(50) }
            assertEquals(409, send(at, fakeApk(6)).first)
            assertEquals(Updater.State.Receiving(50), updater.state.value)
        }
    }

    @Test fun schliessenBeendetAuchLaufendes() {
        val at = open()
        half(at).use { s ->
            wait("halb da") { updater.state.value is Updater.State.Receiving }
            updater.stop()
            runCatching { s.getOutputStream().write(ByteArray(500)) }
            wait("Rest verworfen") { !File(dir, "scart.apk").exists() }
        }
        assertEquals(Updater.State.Off, updater.state.value)
        assertThrows(IOException::class.java) { send(at, fakeApk(6)) }
    }

    @Test fun alteDateiVerschwindetBeimStartUndOhneHeimnetzGehtNichts() {
        dir.mkdirs()
        File(dir, "scart.apk").writeText("alt")
        val u = make(home = null)
        assertFalse(dir.exists())
        u.start()
        assertEquals(Updater.State.NoNetwork, u.state.value)
    }
}

class UpdateScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun fragtErstNachDerErlaubnisUndMachtDannVonSelbstWeiter() {
        fake.mayInstall = false
        runBlocking { fake.connected() }
        app.open(Screen.Update)
        show()
        until("fragt nach der Erlaubnis") { focused == "Erlaubnis geben" }
        shot("34-update-erlaubnis")
        press(OK)
        val asked = shadowOf(rule.activity).nextStartedActivity
        assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", asked.action)
        assertEquals("package:" + rule.activity.packageName, asked.data.toString())

        // Kommt das Update vorher an, wartet es, bis die Erlaubnis da ist.
        assertEquals(200, send((fake.updater.state.value as Updater.State.Waiting).address, fakeApk(6)).first)
        settle()
        assertEquals(null, shadowOf(rule.activity).nextStartedActivity)
        assertEquals("Erlaubnis geben", focused)
        fake.mayInstall = true
        until("geht von selbst weiter") { focused == "Installieren" }
        settle()
        assertEquals("application/vnd.android.package-archive", shadowOf(rule.activity).nextStartedActivity.type)
    }

    @Test fun vonDenEinstellungenBisZurRueckfrage() {
        runBlocking { fake.connected() }
        app.switch(Screen.Settings)
        show()
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(RIGHT, RIGHT, RIGHT, RIGHT)
        assertEquals("Update", focused)
        shot("30-einstellungen-update")
        press(OK)
        until("Update-Seite") { focused == "Nach Updates sehen" }
        shot("31-update-wartet")

        assertFalse(shown("Kommt nichts an?"))
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("Hinweis bei laufendem VPN") { shown("Kommt nichts an?") }
        shot("35-update-vpn")
        rule.runOnUiThread { fake.guard.setRoute(null) }

        // Zurueck schliesst den Server und landet wieder auf dem Knopf.
        press(BACK)
        until("zurueck") { focused == "Update" }
        assertEquals(Updater.State.Off, fake.updater.state.value)
        press(OK)

        // Auch bei scharfem Kill-Switch ohne VPN bleibt die Seite stehen.
        rule.runOnUiThread { fake.vpn.setKillSwitch(true) }
        settle()
        assertTrue(shown("Automatische Updates sind aus"))
        val at = (fake.updater.state.value as Updater.State.Waiting).address
        assertEquals(422, send(at, fakeApk(5)).first)
        until("Ablehnung steht da") { shown("nicht neuer") }
        shot("32-update-abgelehnt")

        assertEquals(200, send(at, fakeApk(6)).first)
        until("fertig") { shown("Version 1.6 ist da") }
        val intent = shadowOf(rule.activity).nextStartedActivity
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content://test/scart.apk", intent.data.toString())
        assertTrue("nur lesen", intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("Installieren", focused)
        shot("33-update-da")
        press(OK)
        assertEquals("zweiter Anlauf", intent.data, shadowOf(rule.activity).nextStartedActivity.data)
        press(BACK)
        until("zurueck") { focused == "Update" }
    }
}

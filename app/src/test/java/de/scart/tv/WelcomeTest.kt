package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import de.scart.tv.net.Pairing
import de.scart.tv.ui.Screen
import de.scart.tv.ui.WelcomeStep
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Der erste Start: eine Frage je Seite, und man sieht immer, was man gerade eintippt. */
class WelcomeTest : UiBase() {
    private val phone = OkHttpClient()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun typing(label: String) = rule.onAllNodesWithTag(label).fetchSemanticsNodes().isNotEmpty()

    /** Steht auf der Zeile, oeffnet sie mit OK, tippt und geht mit "Runter" weiter. */
    private fun fill(label: String, text: String) {
        assertEquals(label, focused)
        assertFalse("Die Tastatur geht nicht von selbst auf", typing(label))
        press(OK)
        until("Feld $label offen") { typing(label) }
        rule.onNodeWithTag(label).performTextReplacement(text)
        press(DOWN)
        until("Feld $label zu") { !typing(label) }
    }

    private fun toLogin() {
        show()
        until("Hallo") { focused == "Los geht's" && shown("Hallo.") }
        press(OK)
        until("VPN") { focused == "VPN einrichten" }
        press(DOWN)
        assertEquals("Ohne VPN weiter", focused)
        press(OK)
        until("Quelle") { focused == "Login vom Anbieter" }
        press(OK)
        until("Login") { focused == "Am Handy eintippen" }
    }

    @Test fun ganzerWegMitDerFernbedienung() {
        show()
        until("Hallo") { focused == "Los geht's" }
        shot("01-hallo")
        press(OK)
        until("VPN") { focused == "VPN einrichten" }
        shot("01-schritt-vpn")
        press(DOWN, OK)
        until("Quelle") { focused == "Login vom Anbieter" }
        shot("01-schritt-quelle")
        press(OK)
        until("Login") { focused == "Am Handy eintippen" }
        shot("01-schritt-login")
        press(DOWN)
        fill("Serveradresse", fake.server.url("/").toString())
        assertTrue("steht lesbar da", shown(fake.server.url("/").toString()))
        assertTrue(shown("unverschlüsselt durchs Netz"))
        fill("Benutzername", "nutzer")
        fill("Passwort", "falsch")
        assertEquals("Verbinden", focused)
        assertFalse("Passwort verdeckt, sobald man es verlaesst", shown("falsch"))
        shot("01-schritt-login-voll")
        press(OK)
        until("Meldung") { shown("Benutzername oder Passwort ist falsch.") }
        assertNull(fake.library.account.value)
        press(UP)
        assertTrue("auf der Zeile lesbar", shown("falsch"))
        fill("Passwort", "geheim")
        press(OK)
        until("Bilder") { app.welcome.step == WelcomeStep.Pictures && focused == "Am Handy eintippen" }
        assertEquals("Passwort nicht laenger aufgehoben als noetig", "", app.welcome.pass)
        shot("01-schritt-bilder")
        press(DOWN, DOWN)
        assertEquals("Überspringen", focused)
        press(OK)
        until("Eigene Dateien") { focused == "Nein, danke" }
        shot("01-schritt-eigene")
        press(OK)
        until("fertig") { focused == "Jetzt schauen" && shown("12 Filme") }
        shot("01-schritt-fertig")
        press(OK)
        until("Startseite") { focused == "Metropolis" }
        assertNull(app.welcome.step)
    }

    private fun post(pairing: Pairing, text: String) = phone.newCall(
        Request.Builder().url(pairing.address + "send").post(sealLikePhone(pairing.code, text).toRequestBody()).build(),
    ).execute().use { it.code to it.body.string() }

    @Test fun loginUndSchluesselVomHandy() {
        toLogin()
        press(OK)
        until("QR-Code") { shown("Felder ausfüllen") && focused == "Abbrechen" }
        shot("01-schritt-handy")
        val login = app.welcome.pairing!!
        val page = phone.newCall(Request.Builder().url(login.address!!).build()).execute().use { it.body.string() }
        for (want in listOf("Serveradresse", "name=\"server\"", "Benutzername", "Passwort", "function seal")) assertTrue(want, want in page)
        assertFalse("{{" in page || "/*KRYPTO*/" in page)
        val server = fake.server.url("/")
        val (code, text) = post(login, "server=$server\nuser=nutzer\npass=falsch")
        assertEquals("Der Fehler steht am Handy", 422 to "Benutzername oder Passwort ist falsch.", code to text)
        assertEquals(200, post(login, "server=$server\nuser=nutzer\npass=geheim").first)
        until("Bilder") { app.welcome.step == WelcomeStep.Pictures && focused == "Am Handy eintippen" }

        press(OK)
        until("QR-Code") { shown("Felder ausfüllen") }
        val key = app.welcome.pairing!!
        assertTrue("themoviedb.org/settings/api" in phone.newCall(Request.Builder().url(key.address!!).build()).execute().use { it.body.string() })
        assertEquals(200, post(key, "key=k").first)
        until("weiter") { focused == "Nein, danke" }
        assertEquals("k", fake.library.prefs.tmdbKey)
        until("Seiten fuers Handy sind zu") { !login.open && !key.open }
    }

    @Test fun zurueckSpracheUndVpnSeite() {
        toLogin()
        press(DOWN)
        fill("Serveradresse", "tv.beispiel.de")
        press(BACK)
        until("zurueck zur Quelle") { focused == "Login vom Anbieter" }
        press(BACK)
        until("zurueck zum VPN") { focused == "VPN einrichten" }
        press(OK)
        until("VPN-Seite") { shown("Weiter einrichten") }
        press(BACK)
        until("wieder da") { focused == "VPN einrichten" }
        press(BACK)
        until("Hallo") { focused == "Los geht's" }
        press(RIGHT)
        assertEquals("English", focused)
        press(OK)
        until("englisch") { shown("Hello.") && focused == "Deutsch" }
        assertEquals("en", fake.library.prefs.language)
    }

    /** "Zurueck" schliesst beim Tippen nur die Tastatur. */
    @Test fun zurueckBeimTippen() {
        toLogin()
        press(DOWN, OK)
        until("offen") { typing("Serveradresse") }
        press(BACK)
        until("zu") { !typing("Serveradresse") && focused == "Serveradresse" }
        assertEquals(WelcomeStep.Login, app.welcome.step)
    }

    @Test fun nurEigeneDateien() {
        val dav = FakeDav()
        try {
            show()
            until("Hallo") { focused == "Los geht's" }
            press(OK)
            until("VPN") { focused == "VPN einrichten" }
            press(DOWN, OK)
            until("Quelle") { focused == "Login vom Anbieter" }
            press(DOWN, DOWN)
            assertEquals("Nur eigene Dateien", focused)
            press(OK)
            until("Speicher") { focused == "Am Handy eintippen" && shown("E-Mail bei TorBox") }
            shot("01-schritt-torbox")
            press(UP, RIGHT, OK)
            until("Real-Debrid") { shown("WebDAV-Passwort") && !shown("Adresse") }
            shot("01-schritt-debrid")
            press(RIGHT, OK)
            until("AllDebrid") { shown("API-Schlüssel") && !shown("WebDAV-Passwort") }
            press(RIGHT, OK)
            until("Premiumize") { shown("Kundennummer") }
            press(DOWN)
            repeat(3) { if (focused != "WebDAV") press(LEFT) }
            assertEquals("zweite Zeile", "WebDAV", focused)
            press(OK)
            until("WebDAV") { shown("Adresse") }
            press(DOWN, DOWN)
            fill("Adresse", dav.address)
            fill("Benutzername", "ich")
            fill("Passwort", "geheim2")
            press(OK)
            until("Bilder") { app.welcome.step == WelcomeStep.Pictures && focused == "Am Handy eintippen" }
            press(DOWN, DOWN, OK)
            until("ohne zweite Frage nach eigenen Dateien") { focused == "Jetzt schauen" && shown("4 Filme") }
            press(OK)
            until("beginnt bei den eigenen Dateien") { app.place.screen == Screen.Own && shown("Eigene Serien") }
        } finally {
            dav.close()
        }
    }

    @Test fun laufendesVpnWirdErkannt() {
        fake.guard.setRoute(CountingRoute())
        show()
        until("Hallo") { focused == "Los geht's" }
        press(OK)
        until("erkannt") { shown("Dein VPN läuft schon") && focused == "Weiter" }
        shot("01-schritt-vpn-an")
        press(OK)
        until("Quelle") { focused == "Login vom Anbieter" }
    }
}

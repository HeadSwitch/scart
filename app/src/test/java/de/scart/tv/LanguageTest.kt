package de.scart.tv

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextLayoutResult
import de.scart.tv.data.Copies
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.data.Playable
import de.scart.tv.data.Slim
import de.scart.tv.ui.Screen
import de.scart.tv.ui.Service
import de.scart.tv.ui.WelcomeStep
import de.scart.tv.ui.duration
import de.scart.tv.ui.phonePage
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class LanguageTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var fake: Fake? = null

    @After fun close() {
        fake?.close()
    }

    private fun texts(folder: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
        val all = doc.getElementsByTagName("string")
        return (0 until all.length).associate { all.item(it).attributes.getNamedItem("name").nodeValue to all.item(it).textContent }
    }

    @Test fun jederTextInBeidenSprachen() {
        val en = texts("values")
        val de = texts("values-de")
        assertTrue(en.size > 300)
        assertEquals(en.keys, de.keys)
        val holes = Regex("%\\d\\$[sd]")
        en.forEach { (name, text) ->
            assertTrue(name, text.isNotBlank() && de.getValue(name).isNotBlank())
            assertEquals("Platzhalter in $name", holes.findAll(text).map { it.value }.toSet(), holes.findAll(de.getValue(name)).map { it.value }.toSet())
            assertFalse("noch deutsch: $name", Regex("[äöüÄÖÜß]").containsMatchIn(text))
        }
    }

    /** Neuer Text gehoert in die Sprachdateien, sonst bliebe er in jeder Sprache deutsch. */
    @Test fun keinFesterTextImCode() {
        val literal = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
        val german = Regex("[äöüÄÖÜß]|\\b(?:der|die|das|ist|nicht|und|wird|kein|keine|mit|von)\\b")
        fun finds(text: String) = text.lines().filterNot { l -> l.trim().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }
            .flatMap { l -> literal.findAll(l).map { it.groupValues[1] } }.filter { german.containsMatchIn(it) }
        val hits = File("src/main/java/de/scart/tv").walk().filter { it.extension == "kt" }
            .flatMap { f -> finds(f.readText()).map { "${f.name}: $it" } }.toList()
        // Ein interner Fehler, der Buchstabe in Names.fold und das Kuerzel fuer eine unbekannte Sprache.
        assertEquals(listOf("Dav.kt: kein multistatus", "Names.kt: ß", "Player.kt: und"), hits.sorted())
        assertEquals("Gegenprobe", 2, finds("Txt(\"Der Server ist weg\")\nTxt(\"Zurück\")").size)
    }

    private fun on(device: String, choice: String? = null): String {
        RuntimeEnvironment.setQualifiers("+$device")
        Language.use(context, choice)
        return "${Language.code} ${tr(R.string.settings)}"
    }

    @Test fun spracheDesGeraetsOderEigeneWahl() {
        assertEquals("de Einstellungen", on("de-rAT"))
        assertEquals("AT", Language.locale.country)
        assertEquals("en Settings", on("en-rGB"))
        assertEquals("GB", Language.locale.country)
        assertEquals("sonst Englisch", "en Settings", on("fr-rFR"))
        assertEquals("de Einstellungen", on("fr-rFR", "de"))
        assertEquals("en Settings", on("de-rDE", "en"))
        assertEquals("unbekannte Wahl zaehlt nicht", "de Einstellungen", on("de-rDE", "xx"))
    }

    @Test fun zahlenDatumUndNamen() {
        Language.use(context, "en")
        assertEquals("1 hr 5 min", duration(65))
        assertEquals("2 hr", duration(120))
        assertEquals("German", Names.languageName("de"))
        assertEquals("Multi-language", Names.languageName("multi"))
        assertEquals("Jan 1, 2030", Language.date(1893499200000))
        val message = msg(R.string.loading_count, msg(R.string.loading_movies), 500)
        assertEquals("Loading movies: 500", "$message")
        Language.use(context, "de")
        assertEquals("1 Std. 5 Min.", duration(65))
        assertEquals("Deutsch", Names.languageName("de"))
        assertEquals("01.01.2030", Language.date(1893499200000))
        assertEquals("eine alte Meldung wechselt mit", "Filme werden geladen: 500", "$message")
    }

    @Test fun kopieInDerEigenenSpracheZuerst() {
        fun best(code: String): String {
            Language.use(context, code)
            val items = listOf("DE - Dune (2021)", "EN - Dune (2021)").mapIndexed { i, raw ->
                Slim("m$i", "Dune", "dune", 2021, null, "", raw, 0)
            }
            return Copies.twins(MOVIE, items, emptyMap(), emptySet()).first { it.rank == 0 }.key
        }
        assertEquals("m0", best("de"))
        assertEquals("m1", best("en"))
    }

    @Test fun wechselHoltBeschreibungenNeu() = runBlocking {
        val f = Fake().also { fake = it }.connected()
        val film = f.library.dao.title("m1")!!
        assertTrue(f.library.enrich(film, true).plot!!.startsWith("In der Stadt"))
        assertTrue("movie/19 de-DE de,en,null" in f.tmdbLanguages)
        val before = f.library.version.value
        f.library.prefs.language = "en"
        f.library.useLanguage()
        withTimeout(10_000) { f.library.version.first { it > before } }
        assertTrue(f.library.enrich(film, true).plot!!.startsWith("In the city"))
        assertTrue("movie/19 en-US en,null" in f.tmdbLanguages)
        val asked = f.tmdbLanguages.size
        f.library.useLanguage()
        f.library.enrich(film, true)
        assertEquals("ohne Wechsel keine neue Abfrage", asked, f.tmdbLanguages.size)
    }

    @Test fun handySeitenInDerSpracheDesFernsehers() {
        for ((code, vpn) in listOf("de" to "VPN einrichten", "en" to "Set up VPN")) {
            Language.use(context, code)
            val pages = listOf(R.raw.pairing to vpn, R.raw.link to if (code == "de") "Link zum EPG" else "Link to your EPG",
                R.raw.speak to if (code == "de") "Was suchst du?" else "What are you looking for?").map { (id, want) ->
                String(phonePage(context, id)).also { page ->
                    assertTrue(want, android.text.TextUtils.htmlEncode(want) in page && "<html lang=\"$code\">" in page)
                    assertFalse("alles eingesetzt", "{{" in page || "/*KRYPTO*/" in page)
                    assertTrue("function seal" in page)
                }
            }
            if (code == "en") pages.forEach { assertFalse(it, Regex("[äöüÄÖÜß]").containsMatchIn(it)) }
        }
    }
}

class EnglishScreenTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun english(first: Screen) {
        Language.use(fake.context, "en")
        fake.library.prefs.language = "en"
        fake.library.prefs.contentLanguage = "en"
        runBlocking {
            fake.english().connected()
            val lib = fake.library
            val s = lib.dao.title("s1")!!
            lib.saveProgress(Playable(s, lib.loadEpisodes(s)[2]), 1_500_000, 2_400_000)
            lib.saveProgress(Playable(lib.dao.title("m1")!!, null), 3_200_000, 9_180_000)
        }
        app.switch(first)
        show()
    }

    /** Bild der Seite. Text, der nicht hineinpasst, faellt hier auf, ausser er kommt aus der Quelle. */
    private fun page(name: String, vararg fromSource: String) {
        shot("en-$name")
        val cut = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n ->
            val out = mutableListOf<TextLayoutResult>()
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
            val r = out.firstOrNull() ?: return@mapNotNull null
            r.layoutInput.text.text.takeIf { r.lineCount > 0 && r.isLineEllipsized(r.lineCount - 1) && fromSource.none { s -> s in it } }
        }
        assertEquals("abgeschnitten auf $name", emptyList<String>(), cut)
        val german = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }.map { it.text }.filter { Regex("[äöüÄÖÜß]").containsMatchIn(it) && "Fantômas" !in it && it != "Gustav Fröhlich" }
        assertEquals("noch deutsch auf $name", emptyList<String>(), german)
    }

    @Test fun startUndFilme() {
        english(Screen.Home)
        until("Weiterschauen") { focused == "Metropolis" && shown("Continue watching") }
        until("Beschreibung") { shown("In the city of the future") }
        until("Hintergrund geladen") { fake.requests.any { "b-Metropolis" in it } }
        settle(30)
        page("start", "In the city")
        press(LEFT)
        assertEquals("Home", focused)
        page("menue", "In the city")
        rule.runOnUiThread { app.open(Screen.Detail("m1")) }
        until("Film") { focused == "Resume" }
        page("film", "In the city", "Metropolis")
        rule.runOnUiThread { app.open(Screen.Detail("s1")) }
        until("Serie") { focused == "Resume  S1 E3" }
        settle(30)
        page("serie")
        press(OK)
        until("Player") { shown("Season 1, Episode 3") }
        page("player")
        rule.runOnUiThread { app.switch(Screen.Live) }
        until("Sender") { shown("Next ") }
        page("live")
        rule.runOnUiThread { app.switch(Screen.Search) }
        until("Suche") { shown("Space") }
        page("suche")
        press(UP, OK)
        until("Diktat") { shown("Speak now") }
        page("sprechen")
        press(BACK)
        until("zurueck") { focused == "Speak" }
        press(RIGHT, OK)
        until("QR-Code") { shown("Search with your phone") }
        page("sprechen-handy")
    }

    @Test fun vpnSeiten() {
        english(Screen.Vpn)
        until("aus") { shown("Not protected") && focused == "Set up VPN" }
        page("vpn-aus")
        press(OK)
        until("QR-Code") { shown("Scan the QR code") }
        page("vpn-handy")
        press(OK, DOWN, DOWN, OK)
        until("Auswahl") { focused.startsWith("Add server") }
        page("vpn-server")
        press(BACK, UP, OK)
        until("blockiert") { shown("Blocked") }
        page("vpn-blockiert")
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("geschuetzt") { shown("Protected") }
        askAddress()
        assertTrue(shown("Switzerland"))
        page("vpn")
        press(OK)
        rule.runOnUiThread { fake.vpn.setKillSwitch(false) }
        until("offen") { shown("Without the kill switch") }
        page("vpn-offen")
    }

    @Test fun einstellungenUndUpdates() {
        english(Screen.Settings)
        until("Einstellungen") { focused == "Refresh now" }
        page("einstellungen")
        rule.runOnUiThread { app.open(Screen.Categories) }
        until("Kategorien") { shown("Hold OK to move") }
        page("kategorien")
        rule.runOnUiThread { app.open(Screen.Update) }
        until("Update") { shown("Automatic updates are off") }
        page("update-aus")
        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("Hinweis zum VPN") { shown("Nothing arriving?") }
        page("update-vpn")
        fake.release = fakeApk(6)
        runBlocking { fake.updater.check() }
        until("Angebot") { shown("Version 1.6 is here") }
        page("update-neu")
        fake.release = fakeApk(5)
        rule.runOnUiThread { fake.updater.setAuto(true) }
        until("aktuell") { shown("Scart is up to date") }
        page("update-aktuell")
        fake.mayInstall = false
        rule.runOnUiThread { app.back(); app.open(Screen.Update) }
        until("Erlaubnis") { shown("Allow it once") }
        page("update-erlaubnis")
        rule.runOnUiThread { app.open(Screen.OwnSetup) }
        until("eigene Medien") { focused == "My media, off" }
        press(OK)
        until("Formular") { shown("TorBox email") }
        page("eigene")
        press(UP, UP, UP, RIGHT, OK)
        until("Debrid") { focused == "Debrid" && shown("AllDebrid or Premiumize") }
        press(DOWN, OK)
        until("Formular") { shown("WebDAV password") }
        page("debrid")
    }

    @Test fun aussehen() {
        english(Screen.Skins)
        until("Auswahl") { focused == "Standard" }
        page("aussehen")
    }

    @Test fun listen() {
        val host = fake.server.url("/").toString()
        fake.m3u = "#EXTM3U url-tvg=\"${host}epg.xml.gz\"\n#EXTINF:-1 group-title=\"News\",World News\nhttp://a.example/1.ts\n"
        english(Screen.Lists)
        until("M3U") { focused == "Enter on your phone" }
        press(OK)
        until("QR-Code") { shown("Paste the links") }
        page("m3u-handy")
        press(OK)
        runBlocking { fake.library.lists.set("${host}liste.m3u", null) }
        until("geladen") { shown("1 channels") && shown("Use the EPG from the M3U") }
        page("m3u")
        fake.epg = "<?xml version=\"1.0\"?><tv></tv>".toByteArray()
        runBlocking { fake.library.lists.set(null, "${host}epg.xml.gz") }
        until("passt nicht") { shown("does not match any of your channels") }
        page("epg-fehler")
        rule.runOnUiThread { app.switch(Screen.Settings) }
        until("Einstellungen") { focused == "Refresh now" }
        press(RIGHT, RIGHT, RIGHT, OK)
        until("Nachfrage") { focused == "Yes, sign out" }
        page("abmelden")
    }

    @Test fun profile() {
        english(Screen.ProfileSetup)
        until("Verwaltung") { focused == "Profile 1" }
        page("profile")
        val kid = runBlocking { fake.library.profiles.add(kids = true).also { fake.library.profiles.setPin(it.id, "1234") } }
        rule.runOnUiThread { app.open(Screen.ProfileEdit(kid.id)) }
        until("Kinderprofil") { focused == "Choose categories" }
        page("kinderprofil")
        rule.runOnUiThread { app.open(Screen.Allowed(kid.id)) }
        until("Freigabe") { shown("EN | Comedy") }
        page("freigabe")
        rule.runOnUiThread { app.switch(Screen.Profiles) }
        until("Auswahl") { shown("Who's watching?") && focused == "Profile 1" }
        page("wer-schaut")
        press(RIGHT, OK)
        until("Startseite der Kinder") { shown("Nothing is allowed here yet") }
        page("kinder-leer")
        rule.runOnUiThread { app.switch(Screen.Profiles) }
        until("Auswahl") { focused == "Kids" }
        press(LEFT, OK)
        until("PIN") { shown("Enter PIN") }
        page("pin")
        repeat(5) { press(OK, OK, OK, OK); settle(6) }
        until("Pause") { shown("Too many attempts") }
        page("pin-pause")
    }

    @Test fun anmeldung() {
        Language.use(fake.context, "en")
        show()
        until("Hallo") { shown("Hello.") }
        page("hallo")
        for (s in WelcomeStep.entries.drop(1)) {
            rule.runOnUiThread { app.welcome.go(s) }
            settle()
            page("schritt-${s.name.lowercase()}")
        }
        rule.runOnUiThread { app.welcome.service = Service.WebDav; app.welcome.go(WelcomeStep.Storage) }
        settle()
        page("schritt-webdav")
        for (s in Service.entries) {
            rule.runOnUiThread { app.welcome.service = s }
            settle()
            page("schritt-${s.label.lowercase()}")
        }
        rule.runOnUiThread { app.showLists = true }
        until("M3U") { shown("Enter on your phone") }
        page("m3u-leer")
    }

    @Test fun spracheInDenEinstellungenWechseln() {
        runBlocking { fake.connected() }
        show()
        until("Start") { shown("Top 10 Filme heute") }
        rule.runOnUiThread { app.open(Screen.Settings) }
        until("Einstellungen") { focused == "Jetzt aktualisieren" }
        press(DOWN, RIGHT, RIGHT)
        assertEquals("Sprache: Wie das Gerät", focused)
        press(OK)
        assertEquals("sofort umgestellt, Fokus bleibt", "Language: English", focused)
        assertTrue(shown("Artwork and cast from TMDB"))
        assertEquals("en", fake.library.prefs.language)
        rule.runOnUiThread { app.back() }
        until("Reihen auf der Startseite heissen neu") { shown("Top 10 movies today") && !shown("Top 10 Filme heute") }
        rule.runOnUiThread { app.open(Screen.Settings) }
        until("Einstellungen") { focused == "Refresh now" }
        press(DOWN, RIGHT, RIGHT, OK)
        assertEquals("Sprache: Deutsch", focused)
        press(OK)
        // Das Geraet im Test ist auf Englisch gestellt.
        assertEquals("Language: Same as device", focused)
        assertEquals(Locale.US, Language.locale)
    }
}

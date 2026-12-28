package de.scart.tv

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.speech.RecognizerIntent
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.ui.Screen
import de.scart.tv.ui.SearchMemory
import java.io.IOException
import java.util.ArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** Suche per Sprache: ueber die Tastatur des Systems, die Spracherkennung des Geraets und das Handy. */
class SpeakTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private val memory get() = app.place.memory as SearchMemory

    private fun search() {
        runBlocking { fake.connected() }
        app.switch(Screen.Search)
        show()
        until("Tastatur") { focused == "a" }
        press(UP)
        assertEquals("Sprechen", focused)
    }

    /** Eine App, die sich als Spracherkennung meldet, wie auf Android TV. */
    private fun withRecognizer() {
        val pm = shadowOf(rule.activity.packageManager)
        val name = ComponentName("sprache", "sprache.Hoert")
        pm.addActivityIfNotPresent(name)
        pm.addIntentFilterForActivity(name, IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { addCategory(Intent.CATEGORY_DEFAULT) })
    }

    private fun answer(vararg texts: String) {
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, asked.intent.action)
        assertEquals("de", asked.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)!!.take(2))
        val data = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, ArrayList(texts.toList()))
        rule.runOnUiThread { shadowOf(rule.activity).receiveResult(asked.intent, if (texts.isEmpty()) Activity.RESULT_CANCELED else Activity.RESULT_OK, data) }
    }

    @Test fun gesprochenesWirdZumTitel() {
        assertEquals(listOf("Faust"), Names.spoken("  Faust. "))
        assertEquals(listOf("Suche nach Faust", "Faust"), Names.spoken("Suche nach Faust."))
        assertEquals(listOf("Zeig mir Der General", "Der General"), Names.spoken("Zeig mir  Der General"))
        assertEquals(listOf("Search for Dune", "Dune"), Names.spoken("Search for Dune"))
        assertEquals("Teil eines Wortes ist kein Befehl", listOf("Findet Nemo"), Names.spoken("Findet Nemo"))
        assertEquals("nur der Befehl bleibt, wie er ist", listOf("Suche"), Names.spoken("Suche"))
        assertEquals(emptyList<String>(), Names.spoken(" … ".replace("…", ".")))
        assertEquals(60, Names.spoken("a".repeat(500)).single().length)
    }

    @Test fun diktatUeberDieFernbedienung() {
        search()
        press(OK)
        until("wartet") { shown("Sprich jetzt") && shown("Mikrofontaste") }
        shot("14-sprechen")
        rule.onNode(hasSetTextAction()).performTextInput("Suche nach Faust.")
        settle(4)
        rule.onNode(hasSetTextAction()).performImeAction()
        until("springt zum Treffer") { focused == "Faust" }
        assertEquals("nur der Titel bleibt stehen", "Faust", memory.text)
        press(BACK)
        assertEquals(Screen.Home, app.place.screen)
    }

    @Test fun zurueckBrichtDasDiktatAb() {
        search()
        press(OK)
        until("wartet") { shown("Sprich jetzt") }
        press(BACK)
        until("Fokus bleibt in der Suche") { focused == "Sprechen" }
        assertEquals(Screen.Search, app.place.screen)
        assertEquals("" to null, memory.text to memory.hits)
        // Danach geht die eigene Tastatur wie immer.
        press(DOWN, OK)
        until("getippt") { memory.text.length == 1 }
    }

    @Test fun spracherkennungDesGeraets() {
        search()
        withRecognizer()
        press(OK)
        // Die erste Deutung passt zu nichts, die zweite schon.
        answer("Metro Police", "metropolis")
        until("Treffer der zweiten Deutung") { focused == "Metropolis" }
        assertEquals("metropolis", memory.text)
    }

    @Test fun spracherkennungOhneFundUndOhneFunktion() {
        search()
        withRecognizer()
        press(OK)
        answer("Gibt es nicht")
        until("nichts gefunden") { shown("Nichts gefunden") }
        assertEquals("Sprechen", focused)
        press(OK)
        // Geht sofort wieder zu: Dann bleibt der Weg ueber die Tastatur.
        answer()
        until("Tastatur") { shown("Gibt es nicht").not() && shown("Sprich jetzt") }
    }

    @Test fun mitDemHandy() {
        search()
        press(RIGHT)
        assertEquals("Handy", focused)
        press(OK)
        until("QR-Code") { shown("Mit dem Handy suchen") && shown("Code") }
        shot("14-sprechen-handy")
        val (address, code) = Regex("""(127\.0\.0\.1:\d+)[\s\S]*?Code:? ((?:[A-Z2-9]{4} ?){3})""").find(texts())!!.destructured
        val phone = OkHttpClient()
        fun say(text: String) = phone.newCall(Request.Builder().url("http://$address/send").post(sealLikePhone(code.replace(" ", ""), text).toRequestBody()).build())
            .execute().use { it.code to it.body.string() }
        val page = phone.newCall(Request.Builder().url("http://$address/").build()).execute().use { it.body.string() }
        assertTrue("Was suchst du?" in page && "function seal" in page)

        assertEquals(200 to "Übernommen. Schau auf den Fernseher.", say("Nosferatu"))
        until("Treffer") { focused == "Nosferatu" }
        assertEquals(200, say("Suche Metropolis").first)
        until("ohne neuen Code gleich weiter") { focused == "Metropolis" }
        assertEquals(200, say("Metropolis").first)
        settle(10)
        assertEquals("Metropolis", focused)
        press(OK)
        until("Film") { app.place.screen is Screen.Detail }
        assertThrows("nach dem Verlassen ist zu", IOException::class.java) { say("Faust") }
    }

    @Test fun kinderFindenAuchPerSpracheNurFreigegebenes() = runBlocking {
        fake.connected()
        val kid = fake.library.profiles.add(kids = true)
        fake.library.profiles.allow(kid.id, MOVIE, listOf("1"), true)
        assertEquals("Gegenprobe", 1, fake.library.searchHeard(listOf("Nosferatu")).second.size)
        fake.library.profiles.activate(kid.id)
        assertEquals("Nosferatu" to 0, fake.library.searchHeard(listOf("Nosferatu")).let { it.first to it.second.size })
        assertEquals("Metropolis", fake.library.searchHeard(listOf("Zeig mir Metropolis")).second.single().name)
    }

    private fun texts() = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes().joinToString("\n") { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text } }
}

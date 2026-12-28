package de.scart.tv

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import de.scart.tv.ui.PATIENCE
import de.scart.tv.ui.Picture
import de.scart.tv.ui.Screen
import de.scart.tv.ui.Target
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bewegung, die auf die Fernbedienung antwortet. Die Uhr steht dabei still und wird von Hand vorgerueckt. */
class MotionTest : UiBase() {
    private val clock get() = rule.mainClock
    private fun wide(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
    private fun send(action: Int, code: Int) = rule.runOnUiThread { rule.activity.dispatchKeyEvent(KeyEvent(action, code)); Unit }

    /** Zwei Elemente nebeneinander wie in einer Reihe, das erste mit Fokus. */
    private fun pair(width: Int, onClick: () -> Unit = {}) {
        rule.setContent {
            val first = remember { FocusRequester() }
            Column {
                Target(onClick, Modifier.width(width.dp).height(60.dp).focusRequester(first), grow = 1.1f) { Box(Modifier.fillMaxSize().testTag("a")) }
                Target({}, Modifier.width(width.dp).height(60.dp), grow = 1.1f) { Box(Modifier.fillMaxSize().testTag("b")) }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
        settle()
    }

    @Test fun okGibtNachSchonBeimDruecken() {
        var clicks = 0
        pair(108) { clicks++ }
        val rest = wide("a")
        clock.autoAdvance = false
        send(KeyEvent.ACTION_DOWN, OK)
        clock.advanceTimeBy(120)
        assertEquals("ausgeloest wird erst beim Loslassen", 0, clicks)
        assertTrue("gibt sichtbar nach: $rest -> ${wide("a")}", wide("a") < rest * .97f)
        send(KeyEvent.ACTION_UP, OK)
        clock.advanceTimeBy(300)
        assertEquals(1, clicks)
        assertEquals("steht danach wieder wie vorher", rest, wide("a"), .5f)
    }

    @Test fun breiteZeilenBleibenAmRandFastStehen() {
        pair(700)
        val rest = wide("a")
        clock.autoAdvance = false
        send(KeyEvent.ACTION_DOWN, OK)
        clock.advanceTimeBy(120)
        val lost = 1 - wide("a") / rest
        assertTrue("$lost", lost > .003f && lost < .02f)
        send(KeyEvent.ACTION_UP, OK)
    }

    @Test fun fokusIstNachWenigenBildernFastAmZiel() {
        pair(108)
        val small = wide("b")
        clock.autoAdvance = false
        press1(DOWN)
        // Ein Bild zum Anstossen, dann ein Drittel der Zeit.
        clock.advanceTimeByFrame()
        clock.advanceTimeBy(48)
        val early = wide("b") - small
        clock.advanceTimeBy(400)
        val whole = wide("b") - small
        assertTrue("$early von $whole", whole > 0 && early > whole * .7f)
    }

    private fun press1(code: Int) { send(KeyEvent.ACTION_DOWN, code); send(KeyEvent.ACTION_UP, code) }

    @Test fun titelWartetAufDasPosterStattAufzublitzen() {
        clock.autoAdvance = false
        fun texts() = rule.onAllNodesWithText("Metropolis").fetchSemanticsNodes().size
        rule.setContent {
            Column {
                // Diese Adresse antwortet nie: Der Anschluss 9 nimmt an, was kommt, oder lehnt ab.
                Picture("scart-test://nie", "Metropolis", Modifier.size(108.dp, 162.dp))
                Picture(null, "Ohne Bild", Modifier.size(108.dp, 162.dp))
            }
        }
        clock.advanceTimeByFrame()
        assertEquals("kein Aufblitzen im ersten Bild", 0, texts())
        assertEquals("ohne Bild steht der Titel sofort da", 1, rule.onAllNodesWithText("Ohne Bild").fetchSemanticsNodes().size)
        repeat(20) { Thread.sleep(10); clock.advanceTimeBy(PATIENCE / 10) }
        assertEquals("kommt kein Bild, steht der Titel da", 1, texts())
    }

    @Test fun titelVerschwindetUnterDemPoster() {
        runBlocking { fake.connected() }
        val url = fake.library.dao.let { runBlocking { it.title("m1")!!.poster!! } }
        rule.setContent { Picture(url, "Metropolis", Modifier.size(108.dp, 162.dp)) }
        // Der Server schreibt waehrenddessen weiter hinein, deshalb eine Kopie.
        until("Poster geladen") { fake.requests.toList().any { "/img/p/1" in it } }
        settle(20)
        assertEquals(0, rule.onAllNodesWithText("Metropolis").fetchSemanticsNodes().size)
    }

    private fun light(): Double {
        val b = rule.onRoot().captureToImage().asAndroidBitmap()
        var sum = 0L
        for (y in 0 until b.height step 12) for (x in 0 until b.width step 12) b.getPixel(x, y).let { sum += (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) }
        return sum.toDouble()
    }

    /** Helligkeit Bild fuer Bild, vom letzten Bild der alten Ansicht an. */
    private fun frames(name: String, count: Int, change: () -> Unit): List<Double> {
        clock.autoAdvance = false
        val all = mutableListOf(light())
        rule.runOnUiThread { change() }
        repeat(count) { n ->
            clock.advanceTimeByFrame()
            all += light()
            if (n % 2 == 0) rule.onRoot().captureRoboImage(java.io.File("build/shots/wechsel-$name-${"%02d".format(n)}.png"))
        }
        println("Helligkeit $name " + all.joinToString { "%.0f".format(it / 1000) })
        return all
    }

    @Test fun neueAnsichtWirdHellStattHartUmzuspringen() {
        runBlocking { fake.connected(tmdb = false) }
        show()
        until("Start") { focused == "Metropolis" }
        settle(10)
        val all = frames("einstellungen", 20) { app.switch(Screen.Settings) }
        val dark = all.drop(1).withIndex().minBy { it.value }
        val end = all.last()
        assertTrue("beginnt dunkler", dark.value < end * .8)
        assertTrue("nach sechs Bildern (100 ms) fast da", all.drop(1)[dark.index + 6] > end * .85)
        // Bedienbar ist sie ohne Warten.
        clock.autoAdvance = true
        settle()
        assertTrue(focused != "(kein Fokus)")
    }

    /** Zum Film gehoert oft dasselbe Hintergrundbild, da darf der Schirm nicht schwarz werden. */
    @Test fun vomStartZumFilmBlinktNichts() {
        runBlocking { fake.connected(tmdb = false) }
        show()
        until("Start") { focused == "Metropolis" }
        settle(20)
        val all = frames("film", 24) { app.open(Screen.Detail("m1")) }
        // Text und Poster gehen, das Bild bleibt. Mit leerem Schirm dazwischen waren es nur 39 Prozent der fertigen Seite.
        assertTrue("wird nie dunkel", all.min() > all.last() * .65)
        val back = frames("zurueck", 24) { app.back() }
        assertTrue("auch nicht auf dem Rueckweg", back.min() > back.first() * .65)
    }
}

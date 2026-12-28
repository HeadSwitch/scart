package de.scart.tv

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.ui.Cloud
import de.scart.tv.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Steckt die Quelle hinter Cloudflare, steht auf der Weltkugel eine Wolke statt eines Orts. */
class CloudTest : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun wolkeWeichtDenStationenAus() {
        val box = Size(400f, 280f)
        assertEquals("sonst oben rechts", Offset(342f, 44f), Cloud.place(box, 1f, emptyList()))
        assertEquals("dort steht schon etwas", Offset(58f, 44f), Cloud.place(box, 1f, listOf(Offset(330f, 60f))))
        val crowded = listOf(Offset(330f, 60f), Offset(60f, 60f), Offset(330f, 200f))
        assertEquals(Offset(58f, 218f), Cloud.place(box, 1f, crowded))
        val all = crowded + Offset(110f, 218f)
        assertTrue("immer im Bild", Cloud.place(box, 1f, all).let { it.x in 50f..350f && it.y in 40f..240f })
    }

    @Test fun wolkeSchlucktImTakt() {
        for (i in 0..400) {
            val (next, since) = Cloud.meal(i * .05f)
            assertTrue("bei ${i * .05f}: $next, $since", next in 0f..1.7f && since in 0f..1.7f)
            // Zwei Pakete im gleichen Abstand: Zwischen zwei Schlucken liegt immer ein halber Umlauf.
            assertEquals(1 / .3f / 2, next + since, .01f)
        }
    }

    @Test fun augenblicke() {
        runBlocking { fake.connected() }
        fake.watch.follow("xtream.beispiel", "104.21.7.7")
        fake.guard.setRequired(true)
        fake.guard.setRoute(CountingRoute())
        show()
        val times = (20..200).map { it * .05f }
        val moments = mapOf(
            "schaut" to times.first { t -> Cloud.meal(t).let { (n, s) -> n > .6f && s > .8f } && t % 3.7f > 1 },
            "schnappt" to times.first { t -> Cloud.meal(t).first in .05f..0.2f && t % 3.7f > 1 },
            "schluckt" to times.first { t -> Cloud.meal(t).second in .18f..0.27f },
        )
        try {
            for ((name, at) in moments) {
                Cloud.from = at
                rule.runOnUiThread { app.switch(Screen.Settings) }
                settle(5)
                rule.runOnUiThread { app.switch(Screen.Vpn) }
                until("Seite") { shown("Geschützt") }
                askAddress()
                settle(45)
                shot("26-wolke-$name")
            }
        } finally {
            Cloud.from = 0f
        }
    }

    @Test fun quelleHinterCloudflare() {
        runBlocking { fake.connected() }
        show()
        rule.runOnUiThread { app.switch(Screen.Vpn) }
        until("ohne Schutz") { shown("Nicht geschützt") }
        rule.runOnUiThread { fake.watch.follow("xtream.beispiel", "104.21.7.7") }
        settle(40)
        shot("25-wolke-ohne-vpn")

        rule.runOnUiThread { fake.guard.setRequired(true) }
        until("blockiert") { shown("Blockiert") }
        settle(40)
        shot("25-wolke-schlaeft")

        rule.runOnUiThread { fake.guard.setRoute(CountingRoute()) }
        until("geschuetzt") { shown("Geschützt") }
        settle(45)
        shot("25-wolke-ungeprueft")
        askAddress()
        settle(45)
        shot("25-wolke")
        settle(4)
        shot("25-wolke-spaeter")

        press(RIGHT, RIGHT, RIGHT)
        assertEquals("Quelle", focused)
        until("sie verraet nichts") { shown("Cloudflare") && shown("verborgen") }
        assertFalse(shown("USA") || shown("Vereinigte Staaten"))
        settle(20)
        shot("25-wolke-schweigt")

        // Gegenprobe: ein Server mit bekanntem Ort.
        rule.runOnUiThread { fake.watch.follow("xtream.beispiel", "193.0.6.139") }
        until("Ort bekannt") { shown("Niederlande") && !shown("Cloudflare") }
        rule.runOnUiThread { fake.guard.setRequired(false) }
        press(LEFT, LEFT, LEFT)
        settle(45)
        shot("25-ohne-wolke")
    }
}

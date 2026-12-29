package de.scart.tv

import androidx.compose.ui.test.onAllNodesWithText
import de.scart.tv.data.Playable
import de.scart.tv.ui.Cloud
import de.scart.tv.ui.Screen
import de.scart.tv.ui.Skins
import de.scart.tv.ui.WelcomeStep
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Kein Test: macht die Aufnahmen der echten App fuer die Repo-Seite (tools/web/repo.html). Sender und Sendungen sind erfunden. */
class SiteShots : UiBase() {
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun repoSeite() {
        assumeTrue(System.getProperty("scart.preview") == "seite")
        val lib = fake.library
        Language.use(fake.context, "en")
        lib.prefs.language = "en"
        lib.prefs.contentLanguage = "en"
        fake.time = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 28, 20, 12, 0) }.timeInMillis
        fake.stations = listOf(
            "Channel One" to listOf("Evening news" to 30, "The lighthouse keeper" to 90, "Late edition" to 30, "Night train" to 90),
            "City TV" to listOf("Around town" to 60, "Kitchen at eight" to 45, "Harbour stories" to 75, "Good night, city" to 60),
            "Nature" to listOf("Under the ice" to 90, "A year in the forest" to 60, "The great migration" to 90),
            "Arena" to listOf("Warm-up" to 90, "Match of the day" to 120, "Highlights" to 60),
            "Classic Film" to listOf("Shorts" to 60, "The silent hour" to 120, "Behind the camera" to 60),
            "Kids Club" to listOf("Moon mouse" to 60, "Good night, bear" to 30, "Music box" to 90, "Lullabies" to 60),
        )
        fake.earlier = listOf(
            listOf("Island doctors" to 60, "Home and garden" to 60, "Noon report" to 60),
            listOf("Street food" to 45, "The old bridge" to 60, "City walk" to 60),
            listOf("River of stones" to 60, "Night birds" to 90),
            listOf("Cycling, final stage" to 120, "Training day" to 60),
            listOf("The paper moon" to 90, "Newsreel" to 60),
            listOf("Little rocket" to 30, "Paint box" to 45, "Bear and fox" to 60),
        )
        runBlocking {
            fake.english().connected()
            val s = lib.dao.title("s1")!!
            lib.saveProgress(Playable(s, lib.loadEpisodes(s)[2]), 1_500_000, 2_400_000)
            lib.saveProgress(Playable(lib.dao.title("m8")!!, null), 5_100_000, 9_900_000)
            lib.saveProgress(Playable(lib.dao.title("m2")!!, null), 1_300_000, 5_640_000)
            lib.saveProgress(Playable(lib.dao.title("m1")!!, null), 3_200_000, 9_180_000)
            lib.refreshCharts(force = true)
        }
        show()
        until("Start") { focused == "Metropolis" }
        until("Hintergrund geladen") { fake.requests.toList().any { "b-Metropolis" in it } }
        settle(30)
        shot("repo-home")
        rule.runOnUiThread { Skins.preview("Autumn") }
        shot("repo-autumn")

        rule.runOnUiThread { Skins.preview(null); app.open(Screen.Detail("s1")) }
        until("Serie") { "3" in focused }
        settle(30)
        shot("repo-show")
        press(RIGHT, RIGHT, RIGHT)
        assertEquals("Already seen", focused)
        press(OK)
        until("Auswahl") { shown("Mark as watched") }
        settle(20)
        shot("repo-seen")
        press(BACK)

        rule.runOnUiThread { app.switch(Screen.Guide) }
        until("Programm") { shown("The lighthouse keeper") && shown("Moon mouse") }
        press(LEFT)
        until("Rueckblick") { shown("Watch again") && shown("Street food") }
        settle(20)
        shot("repo-guide")

        rule.runOnUiThread { app.switch(Screen.Home); app.welcome.go(WelcomeStep.Hello) }
        until("Hallo") { shown("Hello.") }
        settle(40)
        shot("repo-setup")
        rule.runOnUiThread { app.welcome.finish() }
        settle()

        // Die Quelle steckt hinter Cloudflare: Die Wolke verschluckt gerade ein Paket.
        fake.watch.follow("xtream.example", "104.21.7.7")
        Cloud.from = (20..200).map { it * .05f }.first { t -> Cloud.meal(t).let { (next, since) -> next > .6f && since > .8f } && t % 3.7f > 1 }
        try {
            rule.runOnUiThread { app.switch(Screen.Vpn); fake.guard.setRequired(true); fake.guard.setRoute(CountingRoute()) }
            until("geschuetzt") { shown("Protected") }
            askAddress()
            settle(45)
            shot("repo-vpn")
        } finally {
            Cloud.from = 0f
        }
    }
}

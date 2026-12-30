package de.scart.pc

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateSetOf

/** Beispiel aus dem Prototyp. Spaeter kommt hier dieselbe Bibliothek hinein, die auch der Fernseher benutzt. */
data class Title(
    val key: String, val name: String, val year: Int, val genre: String, val length: String, val plot: String,
    val wide: String, val poster: String, val series: Boolean, private val started: Float,
) {
    /** Wie weit man ist, 0 bis 1. */
    val progress get() = Library.progress[key] ?: started
}

data class Episode(val title: Title, val season: Int, val number: Int, val name: String, val wide: String) {
    val key get() = "${title.key}-$season-$number"
}

/** Was gerade laeuft oder laufen soll. */
data class Item(val name: String, val sub: String, val key: String, val path: String, val title: Title? = null, val episode: Episode? = null)

object Library {
    val progress = mutableStateMapOf<String, Float>()
    val seen = mutableStateSetOf("s1-1-1", "s1-1-2")
    val favorites = mutableStateSetOf("m6", "s2")

    val all = listOf(
        Title("m1", "Metropolis", 1927, "Science-Fiction", "2 Std. 33 Min.", "In der Stadt der Zukunft leben die Reichen in Türmen aus Licht, tief darunter halten Arbeiter die Maschinen am Laufen. Dann folgt der Sohn des Herrschers einer Unbekannten hinab.", "b-1.jpg", "p-1.jpg", false, 0.349f),
        Title("m2", "Nosferatu", 1922, "Horror", "1 Std. 34 Min.", "Ein junger Makler reist zu einem einsamen Schloss in den Bergen. Sein Gastgeber zeigt sich nur nachts, und er will in die Stadt ziehen.", "b-2.jpg", "p-2.jpg", false, 0.230f),
        Title("m8", "Frau im Mond", 1929, "Science-Fiction", "2 Std. 45 Min.", "Ein Professor ist sicher, dass es auf dem Mond Gold gibt. Eine Rakete startet, und nicht jeder an Bord meint es gut.", "b-8.jpg", "p-8-de.jpg", false, 0.515f),
        Title("m3", "Der General", 1926, "Komödie", "1 Std. 18 Min.", "Ein Lokführer liebt zwei Dinge: seine Lok und Annabelle. Als beide entführt werden, fährt er allein hinterher.", "b-3.jpg", "p-3-de.jpg", false, 0f),
        Title("m5", "Die Reise zum Mond", 1902, "Science-Fiction", "13 Min.", "Ein paar mutige Astronomen lassen sich zum Mond schießen. Der ist davon nicht begeistert.", "b-5.jpg", "p-5-de.jpg", false, 0f),
        Title("m6", "Sherlock Jr.", 1924, "Komödie", "45 Min.", "Ein Filmvorführer schläft bei der Arbeit ein und läuft geradewegs in den Film hinein.", "b-6.jpg", "p-6.jpg", false, 0f),
        Title("m10", "Safety Last!", 1923, "Komödie", "1 Std. 13 Min.", "Um seine Freundin zu beeindrucken, klettert ein Verkäufer an einem Hochhaus hinauf. Die Uhr ist im Weg.", "b-10.jpg", "p-10.jpg", false, 0f),
        Title("m12", "Die Nibelungen", 1924, "Fantasy", "", "Siegfried reitet durch den tiefen Wald, einem Drachen und seinem Schicksal entgegen.", "b-12.jpg", "p-12.jpg", false, 0f),
        Title("m4", "Das Cabinet des Dr. Caligari", 1920, "Horror", "1 Std. 16 Min.", "Ein Schausteller führt einen Schlafwandler vor, der die Zukunft kennt. Am nächsten Morgen ist ein Mann tot.", "b-4.jpg", "p-4-de.jpg", false, 0f),
        Title("m7", "Faust", 1926, "Horror", "1 Std. 47 Min.", "Ein alter Gelehrter unterschreibt einen Vertrag, den er besser genauer gelesen hätte.", "b-7.jpg", "p-7.jpg", false, 0f),
        Title("m9", "Der Golem", 1920, "Horror", "1 Std. 26 Min.", "Ein Rabbi erweckt einen Riesen aus Lehm zum Leben. Erst hilft er, dann hört er nicht mehr.", "b-9.jpg", "p-9-de.jpg", false, 0f),
        Title("m11", "Der müde Tod", 1921, "Fantasy", "1 Std. 45 Min.", "Drei Kerzen, drei Geschichten: Eine junge Frau verhandelt mit dem Tod um ihren Liebsten.", "b-11.jpg", "p-11-de.jpg", false, 0f),
        Title("s1", "Les Vampires", 1915, "Krimi", "2 Staffeln", "Ein Reporter jagt eine Verbrecherbande durch das nächtliche Paris.", "b-20.jpg", "p-20.jpg", true, 0.625f),
        Title("s2", "Fantômas", 1913, "Krimi", "1 Staffel", "Niemand kennt sein Gesicht. Der Kommissar kommt immer einen Moment zu spät.", "b-21.jpg", "p-21.jpg", true, 0f),
        Title("s3", "Judex", 1916, "Krimi", "1 Staffel", "Ein Mann im schwarzen Umhang bringt einen betrügerischen Bankier vor Gericht.", "b-22.jpg", "p-22.jpg", true, 0f),
    )
    private val names = listOf("Der Kopf" to "b-20.jpg", "Der Ring" to "b-21.jpg", "Das rote Buch" to "b-6.jpg", "Das Gespenst" to "b-9.jpg", "Die Flucht" to "b-4.jpg", "Augen" to "b-12.jpg")

    fun episodes(t: Title, season: Int) = names.mapIndexed { i, (name, wide) -> Episode(t, season, i + 1, if (season == 1) name else "", wide) }
    fun seasons(t: Title) = if (t.key == "s1") 2 else 1

    /** Mit welcher Folge es weitergeht. */
    fun current(t: Title): Episode = (1..seasons(t)).flatMap { episodes(t, it) }.let { all -> all.firstOrNull { it.key !in seen } ?: all.first() }

    val going get() = listOf("m1", "s1", "m2", "m8").map { k -> all.first { it.key == k } }.filter { it.progress in .001f.. .95f }

    fun find(text: String) = text.trim().lowercase().let { q -> all.filter { q in it.name.lowercase() || q in it.genre.lowercase() || q == "${it.year}" } }

    fun note(t: Title) = when {
        t.series -> current(t).let { "Staffel ${it.season}, Folge ${it.number}" }
        t.progress > 0 -> "Noch ${remaining(t)}"
        else -> "${t.year}"
    }

    private fun remaining(t: Title): String {
        val m = Regex("(?:(\\d+) Std\\. ?)?(?:(\\d+) Min\\.)?").find(t.length)!!.groupValues.let { (it[1].toIntOrNull() ?: 0) * 60 + (it[2].toIntOrNull() ?: 0) }
        val left = (m * (1 - t.progress)).toInt()
        return if (left >= 60) "${left / 60} Std. ${left % 60} Min." else "$left Min."
    }
}

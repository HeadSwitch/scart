package de.scart.tv.data

import de.scart.tv.R
import de.scart.tv.tr
import kotlin.math.abs

/** Das Noetigste eines Titels, um gleiche zu finden. Die ganze Bibliothek passt so in den Speicher. */
data class Slim(
    val key: String, val name: String, val fold: String, val year: Int?, val tmdbId: Int?,
    val categoryId: String, val raw: String, val added: Long,
)

/** Eine von mehreren Fassungen desselben Titels, so wie sie in der Auswahl steht. */
data class Copy(val title: Title, val label: String, val place: String?)

/**
 * Findet Titel, welche die Quelle mehrfach fuehrt. Im Zweifel bleiben sie getrennt: Ein doppeltes Poster
 * stoert weniger als ein Film, der hinter einem anderen verschwindet.
 */
object Copies {
    /** Gruppen mit mindestens zwei Titeln. */
    fun group(items: List<Slim>): List<List<Slim>> {
        val parent = IntArray(items.size) { it }
        val year = Array(items.size) { items[it].year }
        val tmdb = Array(items.size) { items[it].tmdbId }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        /** Verbindet nur, was sich nicht widerspricht. */
        fun join(a: Int, b: Int): Boolean {
            val x = root(a)
            val y = root(b)
            if (x == y) return true
            val (tx, ty) = tmdb[x] to tmdb[y]
            val (yx, yy) = year[x] to year[y]
            if (tx != null && ty != null && tx != ty) return false
            if (yx != null && yy != null && abs(yx - yy) > 1) return false
            parent[y] = x
            tmdb[x] = tx ?: ty
            year[x] = yx ?: yy
            return true
        }
        fun joinAll(list: List<Int>) {
            val first = ArrayList<Int>()
            for (i in list) if (first.none { join(it, i) }) first += i
        }
        /** Haengt [loose] an, wenn es nur ein Ziel gibt. Bei mehreren waere die Wahl geraten. */
        fun attach(loose: List<Int>, fixed: List<Int>) {
            val targets = fixed.map(::root).distinct()
            if (targets.size == 1) loose.forEach { join(targets[0], it) } else joinAll(loose)
        }

        val all = items.indices.toList()
        all.filter { items[it].tmdbId != null }.groupBy { items[it].tmdbId }.values.filter { it.size > 1 }
            .forEach { list -> joinAll(list.sortedBy { items[it].year ?: Int.MAX_VALUE }) }
        all.filter { nameOf(items[it]).isNotEmpty() }.groupBy { nameOf(items[it]) }.values.filter { it.size > 1 }.forEach { same ->
            same.filter { items[it].year != null }.groupBy { items[it].year }.values.forEach { list ->
                val (known, unknown) = list.partition { tmdb[root(it)] != null }
                joinAll(known)
                attach(unknown, known)
            }
            val (dated, undated) = same.partition { year[root(it)] != null }
            attach(undated, dated)
        }
        return all.groupBy(::root).values.filter { it.size > 1 }.map { list -> list.map { items[it] } }
    }

    /** Von fremden Schriften bliebe in [Slim.fold] fast nichts uebrig, dort zaehlt der Name selbst. */
    private fun nameOf(t: Slim) = if (t.name.any { it.isLetter() && it.code > 0x24F }) t.name.lowercase() else t.fold

    /** Die Eintraege fuer die Datenbank: je Gruppe die beste Fassung vorn. */
    fun twins(kind: Int, items: List<Slim>, categories: Map<String, Category>, hidden: Set<String>): List<Twin> {
        val marks = categories.mapValues { Names.categoryMarks(it.value.raw) }
        return group(items).flatMap { list ->
            val rated = list.map { it to (Names.marks(it.raw) + marks[it.categoryId]) }
            val sorted = rated.sortedWith(
                compareBy(
                    { (t, _) -> t.categoryId in hidden }, { (_, m) -> m.languageRank }, { (_, m) -> m.qualityRank },
                    { (t, _) -> -t.added }, { (t, _) -> t.key },
                ),
            ).map { it.first }
            val shown = HashSet<String>()
            sorted.mapIndexed { i, t -> Twin(t.key, kind, sorted[0].key, i, shadowed = !shown.add(t.categoryId)) }
        }
    }

    /** Beschriftet die Fassungen. Gleiche Beschriftungen bekommen eine Nummer. */
    fun label(titles: List<Title>, categories: Map<String, Category>): List<Copy> {
        val used = HashMap<String, Int>()
        return titles.map { t ->
            val category = categories[t.categoryId]
            val m = Names.marks(t.raw) + category?.let { Names.categoryMarks(it.raw) }
            val text = listOfNotNull(m.quality?.let(Names::qualityName), m.language?.let(Names::languageName), m.extra).joinToString(", ").ifEmpty { tr(R.string.copy_standard) }
            val n = used.merge(text, 1, Int::plus)!!
            Copy(t, if (n > 1) "$text ($n)" else text, category?.name)
        }
    }
}

/**
 * Bezieht den Verlauf aller Fassungen auf [episodes], also auf die Folgen der gewaehlten. Eine Folge ist
 * dieselbe, wenn Staffel und Nummer stimmen. Bei Filmen (null) zaehlt der letzte Stand.
 */
fun List<Progress>.inCopy(key: String, episodes: List<Episode>?): List<Progress> {
    if (episodes == null) return take(1).map { it.copy(key = key) }
    return map { p -> episodes.same(p.key, p.season, p.number)?.let { p.copy(key = it.key) } ?: p }.distinctBy { it.key }
}

fun List<Episode>.same(key: String, season: Int?, number: Int?): Episode? =
    find { it.key == key } ?: find { it.season == season && it.number == number }

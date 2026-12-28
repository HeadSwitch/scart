package de.scart.tv.data

/** Was ein Dateipfad verraet. [season] ist nur bei Serien gesetzt. */
data class OwnFile(val name: String, val year: Int?, val season: Int?, val number: Int?, val episode: String?, val tags: String)

/** Macht aus "Filme/Dune.2021.German.DL.2160p.UHD.BluRay.x265-GRP.mkv" den Film "Dune" von 2021. */
object OwnNames {
    private val videos = setOf("mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mpg", "mpeg")
    private val extra = Regex("(?:^|[ ._-])(?:sample|trailer|featurettes?|extras?|bonus|behind the scenes)(?:$|[ ._-])", RegexOption.IGNORE_CASE)

    /** Ab hier beschreibt ein Dateiname die Fassung und nicht mehr den Titel. */
    private val technical = Regex(
        "(?:480|576|720|1080|2160)[pi]|uhd|bluray|blu-ray|bdrip|brrip|bdremux|remux|web-?dl|web-?rip|hdtv|hdrip|dvd(?:rip|r|5|9)?|" +
            "x26[45]|h26[45]|hevc|avc|av1|xvid|divx|aac\\d*|e?ac3d?|ddp?\\d*|dts(?:hd)?|truehd|atmos|hdr(?:10)?\\+?|10bit|proper|repack|hdcam",
        RegexOption.IGNORE_CASE,
    )
    /** Kann auch zum Titel gehoeren, zaehlt deshalb nur vor einer weiteren Angabe. */
    private val doubtful = setOf("german", "english", "multi", "dl", "dual", "web", "4k", "dubbed", "subbed", "complete", "extended", "uncut", "unrated", "internal", "h", "nf", "amzn", "dsnp")

    private val code = Regex("(?:^|[ \\[(])s(\\d{1,2}) ?e(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE)
    private val cross = Regex("(?:^|[ \\[(])(\\d{1,2})x(\\d{2,3})(?!\\d)", RegexOption.IGNORE_CASE)
    private val seasonFolder = Regex("(?:season|staffel|s) ?(\\d{1,2})", RegexOption.IGNORE_CASE)
    private val seasonInName = Regex(" (?:season|staffel|s) ?\\d{1,2}(?: .*)?$", RegexOption.IGNORE_CASE)
    private val numberInFile = Regex("^(?:(?:episode|folge|ep?) ?)?(\\d{1,3})(?: |$)", RegexOption.IGNORE_CASE)
    private val year = Regex("[(\\[]?((?:19|20[0-3])\\d{1,2})[)\\]]?")

    fun isVideo(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in videos && !extra.containsMatchIn(path.substringAfterLast('/').substringBeforeLast('.'))

    /** Ordner, in denen nur Beiwerk liegt. */
    fun isExtra(path: String) = extra.matches(path.substringAfterLast('/'))

    fun parse(path: String): OwnFile {
        val parts = path.split('/').map(::spaced)
        val file = spaced(path.substringAfterLast('/').substringBeforeLast('.'))
        val folders = parts.dropLast(1)
        val tags = tags(file).ifEmpty { folders.lastOrNull()?.let(::tags).orEmpty() }
        val hit = code.find(file) ?: cross.find(file)
        val inSeason = folders.indexOfLast { seasonFolder.matches(it) }
        val loose = if (hit == null && inSeason >= 0) numberInFile.find(file) else null
        if (hit == null && loose == null) {
            val own = title(file)
            // Der Ordner weiss es oft besser: "Dune (2021)/film.mkv".
            val folder = if (own.year == null) folders.lastOrNull()?.let(::title)?.takeIf { it.year != null } else null
            val best = folder ?: own
            return OwnFile(best.name, best.year, null, null, null, tags)
        }
        val season = hit?.groupValues?.get(1)?.toInt() ?: seasonFolder.matchEntire(folders[inSeason])!!.groupValues[1].toInt()
        val number = (hit ?: loose)!!.groupValues.last().toInt()
        val before = hit?.let { file.substring(0, it.range.first) }?.trim(' ', '-', '[', '(').orEmpty()
        val above = folders.filterNot { seasonFolder.matches(it) }.lastOrNull()?.replace(seasonInName, "")
        val show = title(before.ifEmpty { above ?: file })
        val rest = file.substring((hit ?: loose)!!.range.last + 1).trim(' ', '-', ']', ')')
        val name = rest.split(' ').let { w -> w.take(cut(w, 0)) }.joinToString(" ").trim(' ', '-')
        return OwnFile(show.name, show.year, season, number, name.ifEmpty { null }, tags)
    }

    private fun spaced(s: String): String {
        val t = s.replace('_', ' ')
        // Punkte trennen nur, wenn es sonst keine Leerzeichen gibt: "Dr. Seltsam" bleibt, wie es ist.
        return (if (' ' in t) t else t.replace('.', ' ')).replace(Regex("\\s+"), " ").trim()
    }

    /** Ab welchem Wort die technischen Angaben beginnen. Bei einem Titel gehoert das erste Wort immer dazu. */
    private fun cut(words: List<String>, from: Int = 1): Int {
        fun hard(w: String) = w.trim('(', ')', '[', ']').let { technical.matches(it) || technical.matches(it.substringBefore('-')) }
        fun soft(w: String) = w.trim('(', ')', '[', ']').lowercase() in doubtful
        return words.indices.firstOrNull { i -> i >= from && (hard(words[i]) || soft(words[i]) && i + 1 < words.size && (hard(words[i + 1]) || soft(words[i + 1]))) }
            ?: words.size
    }

    private fun title(text: String): CleanName {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val head = words.take(cut(words))
        // "Urlaub 2019 Kroatien" ist kein Film "Urlaub" von 2019: Die Zahl zaehlt nur am Ende oder in Klammern.
        val at = head.indices.lastOrNull {
            it > 0 && (it == head.lastIndex || !head[it][0].isDigit()) && head[it].let { w -> year.matches(w) && w.count(Char::isDigit) == 4 }
        }
        val name = (if (at != null) head.take(at) else head).filterNot { it.startsWith('[') && it.endsWith(']') }.joinToString(" ").trim(' ', '-', '(', '[')
        val nice = if (name.none(Char::isUpperCase)) name.split(' ').joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) } else name
        return CleanName(nice.ifEmpty { text }, at?.let { year.matchEntire(head[it])!!.groupValues[1].toInt() })
    }

    /** Nur was [Names] versteht, damit daraus die Beschriftung einer Kopie wird. */
    private fun tags(text: String) = text.split(' ').let { it.drop(cut(it)) }
        // "WEB-DL" bleibt ein Wort, allein hiesse "DL" mehrsprachig.
        .flatMap { if (technical.matches(it)) listOf(it) else it.split('-') }.map { it.trim('(', ')', '[', ']') }.filter(Names::isTag).distinct().joinToString(" ")
}

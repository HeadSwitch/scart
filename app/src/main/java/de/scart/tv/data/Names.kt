package de.scart.tv.data

import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.tr
import java.text.Normalizer
import java.util.Locale

data class CleanName(val name: String, val year: Int?)

/** Was ein Rohname ueber die Fassung verraet: "4K", "de", "Extended". */
data class Marks(val quality: String? = null, val language: String? = null, val extra: String? = null) {
    /** Kleiner ist besser. Ohne Angabe liegt eine Fassung in der Mitte. */
    val qualityRank get() = when (quality) { "4K" -> 0; "1080p" -> 1; null -> 2; "HD" -> 3; "SD" -> 4; else -> 5 }
    val languageRank get() = when (language) { Language.code -> 0; null, Names.MULTI -> 1; else -> 2 }

    /** Was am Titel nicht steht, sagt oft die Kategorie. */
    operator fun plus(other: Marks?) = Marks(quality ?: other?.quality, language ?: other?.language, extra)
}

/** Macht aus "|DE| Metropolis (1927) [4K]" den Titel "Metropolis" und das Jahr 1927. */
object Names {
    const val MULTI = "multi"
    const val CAMERA = "cam"

    private const val TAG =
        "DE|AT|CH|GER|GERMAN|DEUTSCH|EN|ENG|ENGLISH|US|USA|UK|FR|IT|ES|NL|PL|TR|PT|BR|RU|AR|GR|SE|NO|DK|FI|AL|RO|BG|HU|CZ|IN|LAT|" +
            "EX-?YU|MULTI(?:-?SUBS?)?|SUBS?|DL|DUAL|VOD|SD|HD|FHD|QHD|UHD|4K|8K|3D|HDR(?:10\\+?)?|DV|HEVC|H\\.?26[45]|X26[45]|" +
            "720P|1080P|2160P|WEB-?DL|BLURAY|NF|AMZ|D\\+|ATMOS|CAM|HDCAM|TS|HDTS"
    private const val TAGS = "(?:$TAG)(?:[\\s\\-+/|,]+(?:$TAG))*"

    // Ein Laenderkuerzel zaehlt nur mit Trennzeichen, damit "IT (2017)" ein Titel bleibt.
    private val framed = Regex("^\\s*(?:\\|\\s*$TAGS\\s*\\||\\[\\s*$TAGS\\s*]|\\(\\s*$TAGS\\s*\\))\\s*[-:]?\\s*")
    private val prefix = Regex("^\\s*$TAGS\\s*(?:\\||:|\\s-|-\\s)\\s*")
    private val brackets = Regex("\\s*(?:\\[[^]]*]|\\(\\s*$TAGS\\s*\\))", RegexOption.IGNORE_CASE)
    private val trailing = Regex("\\s+(?:4K|8K|UHD|FHD|HDR|HEVC|1080P|2160P|720P)$", RegexOption.IGNORE_CASE)
    private val yearParens = Regex("\\s*\\(((?:19|20)\\d{2})(?:\\s*-\\s*(?:\\d{4})?)?\\)")
    private val yearDash = Regex("\\s+-\\s+((?:19|20)\\d{2})$")
    private val spaces = Regex("\\s+")
    private val marks = Regex("\\p{Mn}+")
    private val noWord = Regex("[^a-z0-9]+")

    fun clean(raw: String): CleanName {
        var s = raw.replace('_', ' ').trim()
        repeat(3) {
            s = s.replaceFirst(framed, "")
            s = s.replaceFirst(prefix, "")
        }
        val inBrackets = Regex("\\[((?:19|20)\\d{2})]").find(s)?.groupValues?.get(1)?.toInt()
        s = s.replace(brackets, "").trim()
        repeat(3) { s = s.replace(trailing, "") }
        val match = yearParens.findAll(s).lastOrNull() ?: yearDash.find(s)
        val year = match?.groupValues?.get(1)?.toInt() ?: inBrackets
        if (match != null) s = s.removeRange(match.range)
        repeat(3) { s = s.replace(trailing, "") }
        s = s.replace(spaces, " ").trim(' ', '-', '|', ':')
        return CleanName(s.ifEmpty { raw.trim() }, year)
    }

    private val qualities = mapOf(
        "CAM" to CAMERA, "HDCAM" to CAMERA, "TS" to CAMERA, "HDTS" to CAMERA,
        "8K" to "4K", "4K" to "4K", "UHD" to "4K", "2160P" to "4K", "1080P" to "1080p", "FHD" to "1080p", "720P" to "HD", "HD" to "HD", "SD" to "SD",
    )
    private val languages = mapOf(
        "DE" to "de", "GER" to "de", "GERMAN" to "de", "DEUTSCH" to "de", "AT" to "de", "CH" to "de",
        "MULTI" to MULTI, "DUAL" to MULTI, "DL" to MULTI,
        "EN" to "en", "ENG" to "en", "ENGLISH" to "en", "US" to "en", "USA" to "en", "UK" to "en",
        "FR" to "fr", "IT" to "it", "ES" to "es", "LAT" to "es", "NL" to "nl", "PL" to "pl", "TR" to "tr", "PT" to "pt", "BR" to "pt",
        "RU" to "ru", "AR" to "ar", "GR" to "el", "SE" to "sv", "NO" to "no", "DK" to "da", "FI" to "fi", "AL" to "sq", "RO" to "ro",
        "BG" to "bg", "HU" to "hu", "CZ" to "cs", "IN" to "in", "YU" to "yu",
    )

    /** Aus "de" wird je nach Sprache der App "Deutsch" oder "German". */
    fun languageName(code: String): String = when (code) {
        MULTI -> tr(R.string.multilingual)
        "yu" -> tr(R.string.ex_yugoslav)
        "in" -> tr(R.string.indian)
        else -> Locale.forLanguageTag(code).getDisplayLanguage(Language.locale)
    }

    fun qualityName(quality: String): String = if (quality == CAMERA) tr(R.string.camera_copy) else quality

    private val words = Regex("[^\\p{L}\\p{N}]+")
    private val onlyTags = Regex("\\s*$TAGS\\s*", RegexOption.IGNORE_CASE)

    /** Kurze Kuerzel zaehlen nur in Grossbuchstaben, sonst wird aus "in" Indisch. */
    private fun language(tokens: List<String>) = tokens.mapNotNull { t -> languages[if (t.length > 2) t.uppercase() else t] }
        .minByOrNull { Marks(language = it).languageRank }

    private fun quality(tokens: List<String>): String? {
        val all = tokens.map { it.uppercase() }
        return qualities.entries.firstOrNull { it.key in all }?.value
    }

    fun isTag(word: String) = quality(listOf(word)) != null || language(listOf(word)) != null

    /** Fassung aus dem Rohnamen. Der Titel selbst zaehlt nicht mit, "IT" ist dort kein Kuerzel. */
    fun marks(raw: String): Marks {
        val text = raw.replace('_', ' ')
        val rest = text.replaceFirst(clean(raw).name, " ")
        val tokens = rest.split(words).filter { it.isNotEmpty() }
        val extra = Regex("\\[([^]]+)]").findAll(rest).map { it.groupValues[1].trim() }
            .firstOrNull { s -> s.any(Char::isLetter) && !onlyTags.matches(s) }?.take(24)
        return Marks(quality(tokens), language(tokens), extra)
    }

    /** Dasselbe fuer Kategorien wie "DE | Horror" oder "NETFLIX 4K DE". Kuerzel zaehlen nur am Rand. */
    fun categoryMarks(raw: String): Marks {
        val tokens = raw.split(words).filter { it.isNotEmpty() }
        val edge = tokens.filterIndexed { i, t -> t.length > 3 || i == 0 || i == tokens.lastIndex }
        return Marks(quality(tokens), language(edge))
    }

    private val kids = Regex("kinder|kids|child|family|familie|animation|anime|zeichentrick|cartoon|disney|pixar|jugend|toon", RegexOption.IGNORE_CASE)

    /** Klingt die Kategorie nach Kindern? Taugt zum Sortieren, nicht zum Freigeben. */
    fun forKids(category: String) = kids.containsMatchIn(category)

    private val divider = Regex("^\\s*[#*=~•_-]{2,}.*")

    /** Sendername ohne Laenderkuerzel. null bei Trennzeilen wie "##### SPORT #####". */
    fun channel(raw: String): String? {
        if (divider.matches(raw)) return null
        var s = raw.trim()
        repeat(2) { s = s.replaceFirst(framed, "").replaceFirst(prefix, "") }
        return s.replace(spaces, " ").trim().ifEmpty { raw.trim() }.ifEmpty { null }
    }

    private val picture = setOf("hd", "fhd", "uhd", "qhd", "sd", "4k", "8k", "hdr", "hevc", "h264", "h265", "x265", "raw", "1080p", "1080", "720p", "50fps", "tv")

    /** Form, in der sich Sender aus verschiedenen Quellen gleichen: "DE: Das Erste HD" und "DasErste" werden "daserste". */
    fun channelKey(name: String): String {
        val words = fold(channel(name) ?: name).split(' ')
        return words.filterNot { it in picture }.ifEmpty { words }.joinToString("")
    }

    /** Form fuer Suche und Vergleich: klein, ohne Akzente, Umlaute wie ihre Grundbuchstaben. */
    fun fold(s: String): String =
        Normalizer.normalize(s.lowercase().replace("ß", "ss"), Normalizer.Form.NFD)
            .replace(marks, "").replace(noWord, " ").trim()

    /** So beginnt mancher seinen Satz, obwohl nur der Titel gemeint ist. */
    private val command = Regex("^(?:suche?|such mir|finde|zeige?(?: mir)?|spiele?|search|find|show(?: me)?|play)(?: nach| for)? +(?=\\S)", RegexOption.IGNORE_CASE)

    /** Diktiertes ohne Satzzeichen am Ende. Der ganze Satz kommt zuerst, denn ein Film kann auch "Finde ..." heissen. */
    fun spoken(text: String): List<String> {
        val whole = text.replace(Regex("\\s+"), " ").trim(' ', '.', ',', '!', '?', '"', '„', '“', '”').take(60)
        return listOf(whole, whole.replace(command, "")).filter { it.isNotEmpty() }.distinct()
    }

    fun yearOf(date: String?): Int? =
        date?.let { Regex("(?:19|20)\\d{2}").find(it) }?.value?.toInt()
}

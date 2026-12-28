package de.scart.tv

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Die Sprache der App. Ohne eigene Wahl gilt die des Geraets: Deutsch auf deutschen Geraeten, sonst Englisch.
 * Weil die Werte Compose-Zustand sind, stellt sich die Oberflaeche beim Wechsel sofort um.
 */
object Language {
    /** Was es gibt. Fuer eine weitere Sprache: hier eintragen und values-xx/strings.xml anlegen. */
    val all = listOf("en" to "English", "de" to "Deutsch")

    private var resources by mutableStateOf<Resources?>(null)
    private var clock by mutableStateOf("HH:mm")

    /** Fuer Datum, Zahlen und die Namen von Laendern und Sprachen. */
    var locale: Locale by mutableStateOf(Locale.US)
        private set

    /** "de" oder "en". Danach richten sich auch TMDB, Tonspur und die bevorzugte Kopie. */
    val code: String get() = locale.language

    /** [choice] ist ein Kuerzel aus [all] oder null fuer die Sprache des Geraets. */
    fun use(context: Context, choice: String?) {
        val app = context.applicationContext
        val device = app.resources.configuration.locales[0]
        val code = all.map { it.first }.let { known -> known.find { it == choice } ?: known.find { it == device.language } ?: known.first() }
        val new = if (device.language == code) device else if (code == "en") Locale.US else Locale.forLanguageTag("$code-${code.uppercase()}")
        resources = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(new) }).resources
        // Deutsch immer mit 24 Stunden, sonst so, wie es am Geraet eingestellt ist.
        clock = if (code == "de" || android.text.format.DateFormat.is24HourFormat(app)) "HH:mm" else "h:mm a"
        locale = new
    }

    fun text(@StringRes id: Int, args: List<Any>): String {
        val r = checkNotNull(resources) { "Language.use fehlt" }
        return if (args.isEmpty()) r.getString(id) else r.getString(id, *args.toTypedArray())
    }

    fun time(ms: Long): String = SimpleDateFormat(clock, locale).format(Date(ms))
    fun date(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(ms))
}

/** Der Text in der Sprache der App. */
fun tr(@StringRes id: Int, vararg args: Any): String = Language.text(id, args.asList())

/** Ein Text, der erst beim Anzeigen uebersetzt wird, fuer Meldungen aus dem Hintergrund. */
data class Msg(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    override fun toString() = if (id == 0) args.joinToString("") else Language.text(id, args)

    companion object {
        /** Schon fertiger Text. */
        fun plain(text: String) = Msg(0, listOf(text))
    }
}

fun msg(@StringRes id: Int, vararg args: Any) = Msg(id, args.asList())

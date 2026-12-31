package de.scart.tv.net

import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Was gerade auf dem Handy steht. Die Seite dort kennt keinen eigenen Text und keinen Ablauf: Sie fragt jede Sekunde nach und zeigt, was hier
 * steht. So laufen Handy und Fernseher immer gemeinsam.
 */
data class PhonePage(
    val title: String,
    val text: String = "",
    /** Kleine Zeile ueber der Ueberschrift, etwa "Schritt 2 von 6". */
    val above: String = "",
    val busy: Boolean = false,
    val problem: String? = null,
    /** Gross und zum Kopieren. */
    val code: String? = null,
    val links: List<Pair<String, String>> = emptyList(),
    val ask: Ask? = null,
    val buttons: List<Button> = emptyList(),
) {
    /** Ein Feld fuer Text. [file] heisst: Statt des Textes geht auch eine Datei. [send] steht auf dem Knopf. */
    data class Ask(val label: String, val example: String, val send: String, val file: String? = null)
    data class Button(val id: String, val name: String, val main: Boolean = false)

    fun json(): String = JSONObject().put("title", title).put("text", text).put("above", above).put("busy", busy).put("problem", problem ?: "").put("code", code ?: "")
        .put("links", JSONArray(links.map { JSONArray(listOf(it.first, it.second)) }))
        .put("ask", ask?.let { JSONObject().put("label", it.label).put("example", it.example).put("send", it.send).put("file", it.file ?: "") } ?: JSONObject.NULL)
        .put("buttons", JSONArray(buttons.map { JSONObject().put("id", it.id).put("name", it.name).put("main", it.main) })).toString()
}

/** Ein Ablauf, den man am Handy bedient, waehrend der Fernseher mitgeht. */
interface PhoneTalk {
    val page: StateFlow<PhonePage>
    /** Ein Knopf, "send" beim Feld. [text] und [file] kommen aus dem Feld. */
    fun answer(button: String, text: String, file: ByteArray?)
}

/** Die offene Verbindung zum Handy. [joined] wird wahr, sobald jemand die Seite geoeffnet hat. */
class PhoneLine(html: ByteArray, scope: CoroutineScope, host: InetAddress?, most: Int, private val talk: PhoneTalk) : AutoCloseable {
    private val _joined = MutableStateFlow(false)
    val joined: StateFlow<Boolean> = _joined

    val pairing = Pairing(html, scope, host, most, state = {
        _joined.value = true
        talk.page.value.json()
    }) { text ->
        val fields = text.lines().associate { it.substringBefore('=') to it.substringAfter('=', "").trim() }
        val file = fields["file"].orEmpty().ifEmpty { null }?.let {
            try {
                java.util.Base64.getDecoder().decode(it)
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        talk.answer(fields["do"].orEmpty(), fields["text"].orEmpty(), file)
        ""
    }

    override fun close() = pairing.close()
}

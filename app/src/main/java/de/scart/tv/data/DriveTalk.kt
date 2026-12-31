package de.scart.tv.data

import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.PhonePage
import de.scart.tv.net.PhoneTalk
import de.scart.tv.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Fuehrt durch die Einrichtung von Google Drive: am Handy immer nur ein Schritt, mit einem Knopf direkt zur richtigen Seite bei Google. Der
 * Fernseher zeigt, wo man gerade ist. [ours] ist ein Zugang, der dieser Fassung von Scart beiliegt. Dann bleibt nur noch der Code.
 */
class DriveTalk(private val own: OwnMedia, private val scope: CoroutineScope, private val ours: Pair<String, String>? = null) : PhoneTalk {
    /** Ein Schritt bei Google. [link] ist die Seite, auf der er zu tun ist. */
    private class Task(val title: Int, val text: Int, val link: String)

    /** [task] zaehlt ab 0. [code] ist da, sobald Google auf die Zustimmung wartet. */
    data class Step(val task: Int, val code: DriveLogin.Code? = null, val busy: Boolean = false, val problem: String? = null, val done: Boolean = false)

    private val _step = MutableStateFlow(Step(0))
    val step: StateFlow<Step> = _step
    private val _page = MutableStateFlow(draw(_step.value))
    override val page: StateFlow<PhonePage> = _page
    private var job: Job? = null
    val tasks get() = TASKS.size
    val title get() = tr(TASKS[_step.value.task.coerceAtMost(TASKS.lastIndex)].title)

    init {
        if (ours != null) begin(ours.first, ours.second)
    }

    private fun show(s: Step) {
        _step.value = s
        _page.value = draw(s)
    }

    private fun draw(s: Step): PhonePage {
        val back = if (s.task > 0) listOf(PhonePage.Button("back", tr(R.string.back))) else emptyList()
        return when {
            s.done -> PhonePage(tr(R.string.drive_ready), tr(R.string.drive_ready_text))
            s.code != null -> PhonePage(
                tr(R.string.drive_code_title), tr(R.string.drive_code_text), code = s.code.text, links = listOf(tr(R.string.drive_code_link) to s.code.page),
                buttons = if (ours == null) back else emptyList(),
            )
            s.busy -> PhonePage(tr(R.string.checking), busy = true)
            else -> {
                val t = TASKS[s.task]
                val last = s.task == TASKS.lastIndex
                PhonePage(
                    tr(t.title), tr(t.text), tr(R.string.drive_step, s.task + 1, TASKS.size), problem = s.problem, links = listOf(tr(R.string.drive_go) to t.link),
                    ask = if (last) PhonePage.Ask(tr(R.string.drive_paste), "…apps.googleusercontent.com  GOCSPX-…", tr(R.string.drive_connect), tr(R.string.drive_file)) else null,
                    buttons = (if (last) emptyList() else listOf(PhonePage.Button("next", tr(R.string.drive_next)))) + back,
                )
            }
        }
    }

    override fun answer(button: String, text: String, file: ByteArray?) {
        val s = _step.value
        when (button) {
            "next" -> if (s.task < TASKS.lastIndex && s.code == null) show(Step(s.task + 1))
            "back" -> {
                job?.cancel()
                show(Step(if (s.code != null) TASKS.lastIndex else (s.task - 1).coerceAtLeast(0)))
            }
            "send" -> {
                val found = find(file?.let { String(it.copyOf(minOf(it.size, 20_000))) } ?: text)
                if (found == null) show(s.copy(problem = tr(R.string.drive_not_found))) else begin(found.first, found.second)
            }
        }
    }

    fun begin(client: String, secret: String) {
        job?.cancel()
        val task = if (ours == null) TASKS.lastIndex else 0
        show(Step(task, busy = true))
        job = scope.launch {
            try {
                val login = own.google(client, secret)
                val code = login.code()
                show(Step(task, code))
                for (i in 1..code.rounds) {
                    delay(code.pause)
                    // Ein kurzer Aussetzer soll den Code nicht wertlos machen.
                    val account = try {
                        login.account(code)
                    } catch (e: SourceException) {
                        if (e.cause != null) null else throw e
                    } ?: continue
                    own.connect(account)
                    return@launch show(Step(task, done = true))
                }
                throw SourceException(msg(R.string.drive_late))
            } catch (e: SourceException) {
                show(Step(task, problem = e.message))
            }
        }
    }

    fun close() {
        job?.cancel()
    }

    companion object {
        private val TASKS = listOf(
            Task(R.string.drive_1, R.string.drive_1_text, "https://console.cloud.google.com/projectcreate"),
            Task(R.string.drive_2, R.string.drive_2_text, "https://console.cloud.google.com/apis/library/drive.googleapis.com"),
            Task(R.string.drive_3, R.string.drive_3_text, "https://console.cloud.google.com/auth/overview"),
            Task(R.string.drive_4, R.string.drive_4_text, "https://console.cloud.google.com/auth/audience"),
            Task(R.string.drive_5, R.string.drive_5_text, "https://console.cloud.google.com/auth/clients/create"),
        )

        /** Fischt Client-ID und Schluessel aus allem heraus, was man einfuegt: beide Texte in einem, oder die JSON-Datei von Google. */
        internal fun find(text: String): Pair<String, String>? {
            val client = Regex("[0-9]+-[a-z0-9]+\\.apps\\.googleusercontent\\.com").find(text)?.value ?: return null
            val secret = Regex("GOCSPX-[A-Za-z0-9_-]+").find(text)?.value ?: Regex("\"client_secret\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: return null
            return client to secret
        }
    }
}

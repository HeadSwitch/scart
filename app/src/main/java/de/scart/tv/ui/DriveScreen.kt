package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.BuildConfig
import de.scart.tv.R
import de.scart.tv.data.DriveTalk
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.SourceException
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import kotlinx.coroutines.launch

/**
 * Google Drive verbinden. Den Zugang dafuer legt jeder selbst bei Google an, [DriveTalk] fuehrt am Handy durch die Schritte. Liegt dieser Fassung von
 * Scart ein Zugang bei, kommt gleich der Code, den man bei Google eingibt.
 */
@Composable
fun DriveScreen(app: Ui) {
    val own = app.library.drive
    val on = own.state.collectAsState().value.visible
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val button = remember { FocusRequester() }
    LaunchedEffect(on, open) {
        app.claimFocus()
        if (on) open = false
        runCatching { button.requestFocus() }
    }
    if (open && !on) return DriveGuide(app, own) { open = false }
    Column(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp).width(480.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Txt("Google Drive", size = 30.sp, weight = FontWeight.Bold)
        if (on) {
            val free by produceState<Long?>(null) { value = try { own.drive?.free() } catch (e: SourceException) { null } }
            Txt(free?.let { tr(R.string.drive_free, Torrents.bytes(it)) } ?: tr(R.string.drive_connected), size = 16.sp, color = Paper)
            Txt(tr(R.string.drive_text), Modifier.width(480.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 4)
            Txt(tr(R.string.drive_disconnect_text), size = 13.sp, color = Dim)
            Pill(tr(R.string.drive_disconnect), { scope.launch { own.forget() } }, Modifier.focusRequester(button))
        } else {
            Txt(tr(R.string.drive_text), Modifier.width(480.dp), size = 16.sp, height = 23.sp, color = Soft, lines = 4)
            if (OURS == null) Txt(tr(R.string.drive_setup_text), Modifier.width(480.dp), size = 14.sp, height = 20.sp, color = Dim, lines = 5)
            Txt(tr(R.string.drive_privacy), Modifier.width(480.dp), size = 14.sp, height = 20.sp, color = Dim, lines = 3)
            Pill(tr(if (OURS == null) R.string.drive_setup else R.string.drive_sign_in), { open = true }, Modifier.focusRequester(button), Icons.Phone)
        }
    }
}

/** Der Zugang, der dieser Fassung beiliegt, siehe build.gradle.kts. */
private val OURS = (BuildConfig.GOOGLE_ID to BuildConfig.GOOGLE_SECRET).takeIf { it.first.isNotEmpty() && it.second.isNotEmpty() }

@Composable
private fun DriveGuide(app: Ui, own: OwnMedia, onClose: () -> Unit) {
    val talk = remember { DriveTalk(own, app.background, OURS) }
    val line = rememberLine(app, talk)
    val joined by line.joined.collectAsState()
    val step by talk.step.collectAsState()
    val button = remember { FocusRequester() }
    var typed by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(onBack = onClose)
    DisposableEffect(talk) { onDispose { talk.close() } }
    LaunchedEffect(Unit) { button.requestFocus() }
    Row(Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.width(480.dp), Arrangement.spacedBy(16.dp)) {
            val code = step.code
            if (code != null) {
                Txt(tr(R.string.drive_code_title), size = 30.sp, weight = FontWeight.Bold)
                Txt(code.page.removePrefix("https://www.").removePrefix("https://"), size = 20.sp, color = Soft)
                Txt(code.text, size = 38.sp, weight = FontWeight.Bold, mono = true)
                Txt(tr(R.string.drive_waiting), size = 14.sp, color = Dim)
            } else {
                Txt("Google Drive", size = 30.sp, weight = FontWeight.Bold)
                if (!joined) {
                    Step(1, tr(R.string.add_scan), tr(R.string.qr_scan_text))
                    line.pairing.address?.let {
                        Txt(
                            tr(R.string.drive_or_pc, it.removePrefix("http://").trimEnd('/'), line.pairing.code.chunked(4).joinToString(" ")),
                            size = 15.sp, height = 22.sp, color = Soft, lines = 3,
                        )
                    }
                } else {
                    Txt(tr(R.string.drive_step, step.task + 1, talk.tasks), size = 14.sp, color = Dim)
                    Txt(talk.title, size = 22.sp, weight = FontWeight.SemiBold)
                    Bar((step.task + 1f) / talk.tasks, Modifier.width(300.dp), 4.dp)
                    Txt(tr(if (step.busy) R.string.checking else R.string.drive_on_phone), size = 15.sp, color = Soft)
                }
                step.problem?.let { Txt(it, size = 15.sp, height = 22.sp, lines = 4) }
                // Wer den Zugang schon hat, kann ihn auch hier eintippen, auf Fire TV bequem ueber die App von Amazon.
                if (OURS == null && !step.busy) Field(tr(R.string.drive_paste), typed, { typed = it }, last = true, onDone = {
                    if (typed.isNotBlank()) {
                        keyboard?.hide()
                        talk.answer("send", typed, null)
                    }
                })
            }
            Pill(tr(R.string.cancel), onClose, Modifier.focusRequester(button))
        }
        val code = step.code
        // Liegt ein Zugang bei, braucht das Handy die Seite von Scart gar nicht.
        if (OURS != null && code != null) Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Skin.Standard.paper).padding(18.dp)) { QrCode(code.page) } else LineCode(line)
    }
}

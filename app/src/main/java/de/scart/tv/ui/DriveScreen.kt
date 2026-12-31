package de.scart.tv.ui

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.DriveLogin
import de.scart.tv.data.SourceException
import de.scart.tv.msg
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Google Drive verbinden. Den Zugang dafuer legt jeder selbst bei Google an, die Schritte stehen am Handy. Danach kommt wie bei anderen
 * Fernseher-Apps ein Code, den man bei Google eingibt.
 */
@Composable
fun DriveScreen(app: Ui) {
    val own = app.library.drive
    val on = own.state.collectAsState().value.visible
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var login by remember { mutableStateOf<Pair<DriveLogin, DriveLogin.Code>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val button = remember { FocusRequester() }
    val phone = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val (pairing, setPhone) = rememberPhone(app, {
        phoneForm(
            context, "Google Drive", tr(R.string.drive_form_intro),
            listOf(FormField("client", tr(R.string.drive_client)), FormField("secret", tr(R.string.drive_secret))),
            tr(R.string.drive_open) to "https://console.cloud.google.com/apis/library/drive.googleapis.com",
            listOf(R.string.drive_step_1, R.string.drive_step_2, R.string.drive_step_3, R.string.drive_step_4, R.string.drive_step_5, R.string.drive_step_6).map { tr(it) },
        )
    }) {
        val client = it["client"].orEmpty()
        val secret = it["secret"].orEmpty()
        if (client.isEmpty() || secret.isEmpty()) throw SourceException(msg(R.string.drive_missing))
        // Stimmt etwas nicht, steht es so gleich am Handy.
        val l = own.google(client, secret)
        login = l to l.code()
        error = null
        phone[0]?.invoke(false)
    }
    phone[0] = setPhone
    val now = login
    LaunchedEffect(now) {
        val (l, code) = now ?: return@LaunchedEffect
        try {
            for (i in 1..code.rounds) {
                delay(code.pause)
                // Ein kurzer Aussetzer soll den Code nicht wertlos machen.
                val account = try {
                    l.account(code)
                } catch (e: SourceException) {
                    if (e.cause != null) null else throw e
                } ?: continue
                own.connect(account)
                login = null
                return@LaunchedEffect
            }
            throw SourceException(msg(R.string.drive_late))
        } catch (e: SourceException) {
            error = e.message
            login = null
        }
    }
    LaunchedEffect(pairing == null, now == null, on) {
        if (pairing != null) return@LaunchedEffect
        app.claimFocus()
        runCatching { button.requestFocus() }
    }
    if (pairing != null) return PhoneSteps(pairing, "Google Drive") { setPhone(false) }
    Row(Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.width(460.dp), Arrangement.spacedBy(20.dp)) {
            Txt("Google Drive", size = 30.sp, weight = FontWeight.Bold)
            when {
                now != null -> {
                    Step(1, tr(R.string.drive_code_open), now.second.page.removePrefix("https://www.").removePrefix("https://"))
                    Step(2, tr(R.string.drive_code_enter), tr(R.string.drive_code_enter_text))
                    Step(3, tr(R.string.drive_code_allow), tr(R.string.drive_code_allow_text))
                    Pill(tr(R.string.cancel), { login = null }, Modifier.focusRequester(button))
                }
                on -> {
                    val free by produceState<Long?>(null) { value = try { own.drive?.free() } catch (e: SourceException) { null } }
                    Txt(free?.let { tr(R.string.drive_free, Torrents.bytes(it)) } ?: tr(R.string.drive_connected), size = 16.sp, color = Paper)
                    Txt(tr(R.string.drive_text), size = 15.sp, height = 22.sp, color = Soft, lines = 4)
                    Txt(tr(R.string.drive_disconnect_text), size = 13.sp, color = Dim)
                    Pill(tr(R.string.drive_disconnect), { scope.launch { own.forget() } }, Modifier.focusRequester(button))
                }
                else -> {
                    Txt(error ?: tr(R.string.drive_text), size = 16.sp, height = 23.sp, color = if (error == null) Soft else Paper, lines = 4)
                    Txt(tr(R.string.drive_setup_text), size = 14.sp, height = 20.sp, color = Dim, lines = 4)
                    Txt(tr(R.string.drive_privacy), size = 14.sp, height = 20.sp, color = Dim, lines = 3)
                    Pill(tr(R.string.drive_setup), { setPhone(true) }, Modifier.focusRequester(button), Icons.Phone)
                }
            }
        }
        if (now != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Skin.Standard.paper).padding(18.dp)) { QrCode(now.second.page) }
            Txt(now.second.text, Modifier.padding(top = 18.dp), size = 30.sp, weight = FontWeight.Bold, mono = true)
        }
    }
}

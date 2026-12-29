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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.PlexLogin
import de.scart.tv.data.PlexServer
import de.scart.tv.data.SourceException
import de.scart.tv.msg
import de.scart.tv.tr
import kotlinx.coroutines.delay

/** Anmeldung bei Plex: Code auf plex.tv eingeben, danach findet Scart den Server selbst. */
@Composable
fun PlexScreen(own: OwnMedia, onDone: () -> Unit, onClose: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf<String?>(null) }
    var servers by remember { mutableStateOf<List<PlexServer>>(emptyList()) }
    var chosen by remember { mutableStateOf<PlexServer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val button = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    LaunchedEffect(attempt) {
        code = null
        token = null
        servers = emptyList()
        chosen = null
        try {
            val login = own.plex()
            val (id, text) = login.code()
            code = text
            var key: String? = null
            for (i in 1..WAITS) {
                delay(2_000)
                // Ein kurzer Aussetzer soll den Code nicht wertlos machen.
                key = try { login.token(id) } catch (e: SourceException) { null }
                if (key != null) break
            }
            if (key == null) throw SourceException(msg(R.string.plex_late))
            val all = login.servers(key)
            if (all.isEmpty()) throw SourceException(msg(R.string.plex_no_server))
            token = key
            servers = all
            if (all.size == 1) chosen = all[0]
        } catch (e: SourceException) {
            error = e.message
        }
    }
    LaunchedEffect(chosen) {
        val server = chosen ?: return@LaunchedEffect
        try {
            own.connect(own.plex().reach(server, token!!))
            onDone()
        } catch (e: SourceException) {
            error = e.message
        }
    }
    val choosing = servers.size > 1 && chosen == null
    LaunchedEffect(error, choosing) { runCatching { button.requestFocus() } }

    Row(Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.width(430.dp), Arrangement.spacedBy(20.dp)) {
            Txt("Plex", size = 30.sp, weight = FontWeight.Bold)
            val problem = error
            when {
                problem != null -> Txt(problem, size = 16.sp, height = 23.sp, color = Soft, lines = 4)
                choosing -> {
                    Txt(tr(R.string.plex_choose), size = 16.sp, color = Soft)
                    // Mehr als sechs passen nicht, so viele Server hat fast niemand.
                    servers.take(6).forEachIndexed { i, s ->
                        Pill(s.name, { chosen = s }, if (i == 0) Modifier.focusRequester(button) else Modifier, Icons.Server)
                    }
                }
                token != null -> Txt(tr(R.string.plex_connecting, chosen?.name ?: "Plex"), size = 16.sp, color = Soft, lines = 2)
                else -> {
                    Step(1, tr(R.string.plex_open), tr(R.string.plex_open_text))
                    Step(2, tr(R.string.plex_sign_in), tr(R.string.plex_sign_in_text))
                    Step(3, tr(R.string.plex_wait), tr(R.string.plex_wait_text))
                }
            }
            Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                if (problem != null) Pill(tr(R.string.retry), { error = null; attempt++ }, Modifier.focusRequester(button), Icons.Restart)
                Pill(tr(R.string.cancel), onClose, if (problem == null && !choosing) Modifier.focusRequester(button) else Modifier)
            }
        }
        if (error == null && token == null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val c = code
            if (c == null) Txt(tr(R.string.loading), color = Dim) else {
                Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Skin.Standard.paper).padding(18.dp)) { QrCode(PlexLogin.LINK + c) }
                Txt("plex.tv/link", Modifier.padding(top = 18.dp), size = 15.sp, color = Soft, weight = FontWeight.Medium)
                Txt(c, Modifier.padding(top = 4.dp), size = 34.sp, weight = FontWeight.Bold, mono = true)
            }
        }
    }
}

/** Alle zwei Sekunden, eine Viertelstunde lang. */
private const val WAITS = 450

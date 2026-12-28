package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.DavAccount
import de.scart.tv.data.OWN_MOVIE
import de.scart.tv.data.OWN_SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.SyncState
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** Filme und Serien aus dem eigenen Speicher. */
@Composable
fun OwnScreen(app: Ui) {
    val lib = app.library
    val version by lib.own.version.collectAsState()
    LaunchedEffect(Unit) { lib.own.refreshIfOld() }
    ShelfScreen(app, version, tr(R.string.own_empty), version, lib.own.sync) {
        listOf(OWN_MOVIE to tr(R.string.own_movies), OWN_SERIES to tr(R.string.own_series)).mapNotNull { (kind, name) ->
            val first = lib.dao.newest(kind, ROW_SIZE, 0)
            if (first.isEmpty()) null else Shelf("own$kind", name, false, Screen.Grid(kind, null, name)) { first.map { Card(it) } }
        }
    }
}

private enum class Service { TorBox, Other }

/** Hier wird der Bereich bewusst eingeschaltet und der Speicher verbunden. */
@Composable
fun OwnSetupScreen(app: Ui) {
    val own = app.library.own
    val state by own.state.collectAsState()
    val sync by own.sync.collectAsState()
    val version by own.version.collectAsState()
    val counts by produceState(0 to 0, version) {
        value = app.library.dao.counts().associate { it.kind to it.count }.let { (it[OWN_MOVIE] ?: 0) to (it[OWN_SERIES] ?: 0) }
    }
    val scope = rememberCoroutineScope()
    val switch = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        switch.requestFocus()
    }
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(310.dp), Arrangement.spacedBy(14.dp)) {
            Txt(tr(R.string.own_media), size = 30.sp, weight = FontWeight.Bold)
            Txt(
                tr(R.string.own_text),
                size = 15.sp, height = 22.sp, color = Soft, lines = 5,
            )
            Txt(
                tr(R.string.own_names),
                size = 13.sp, height = 19.sp, color = Dim, lines = 4,
            )
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
            Target(
                { scope.launch { own.setOn(!state.on) } },
                Modifier.fillMaxWidth().height(56.dp).focusRequester(switch).semantics { contentDescription = tr(R.string.own_switch, if (state.on) tr(R.string.on) else tr(R.string.off)) },
            ) { focused ->
                Row(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.White.copy(alpha = .06f))
                        .padding(horizontal = 18.dp),
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Txt(tr(R.string.own_show), size = 16.sp, weight = FontWeight.Medium)
                    Toggle(state.on)
                }
            }
            val account = state.account
            if (state.on && account == null) Connect(app) { switch.requestFocus() }
            if (state.on && account != null) {
                Txt(
                    account.base.host + "  ·  " + if (account.base.isHttps) tr(R.string.encrypted) else tr(R.string.unencrypted),
                    Modifier.padding(top = 6.dp, start = 18.dp), color = Dim,
                )
                Txt(
                    when (val s = sync) {
                        is SyncState.Running -> s.step
                        is SyncState.Failed -> s.message
                        SyncState.Idle -> tr(R.string.counts_own, counts.first, counts.second)
                    },
                    Modifier.padding(start = 18.dp), color = Dim, lines = 2,
                )
                Row(Modifier.padding(start = 18.dp, top = 4.dp).focusGroup(), Arrangement.spacedBy(10.dp)) {
                    Pill(tr(R.string.refresh_now), { own.refresh() }, icon = Icons.Restart)
                    Pill(tr(R.string.remove_access), {
                        switch.requestFocus()
                        scope.launch { own.forget() }
                    })
                }
            }
        }
    }
}

@Composable
private fun Connect(app: Ui, onDone: () -> Unit) {
    var service by remember { mutableStateOf(Service.TorBox) }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val connect = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val torbox = service == Service.TorBox

    fun submit() {
        if (busy) return
        val account = DavAccount.parse(if (torbox) DavAccount.TORBOX else server, user, pass)
        if (account == null || torbox && (account.user.isEmpty() || account.pass.isEmpty())) {
            error = if (torbox) tr(R.string.own_missing_login) else tr(R.string.own_missing_address)
            return
        }
        // Das Textfeld verlassen, sonst geht die Tastatur spaeter an anderer Stelle wieder auf.
        runCatching { connect.requestFocus() }
        keyboard?.hide()
        busy = true
        error = null
        scope.launch {
            try {
                app.library.own.connect(account)
                onDone()
            } catch (e: SourceException) {
                error = e.message
            }
            busy = false
        }
    }

    val first = remember { FocusRequester() }
    Row(Modifier.focusRestorer(first).focusGroup(), Arrangement.spacedBy(10.dp)) {
        Pill("TorBox", { service = Service.TorBox }, Modifier.focusRequester(first), selected = torbox)
        Pill(tr(R.string.own_other), { service = Service.Other }, selected = !torbox)
    }
    if (!torbox) Field(tr(R.string.address), server, { server = it }, hint = tr(R.string.example_dav))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { Field(if (torbox) tr(R.string.own_mail) else tr(R.string.username), user, { user = it }) }
        Box(Modifier.weight(1f)) { Field(tr(R.string.password), pass, { pass = it }, secret = true, last = true, onDone = ::submit) }
    }
    Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.focusRequester(connect))
    val note = error ?: if (!torbox && server.trim().startsWith("http://", true)) {
        tr(R.string.own_no_https)
    } else null
    Box(Modifier.height(40.dp)) { note?.let { Txt(it, size = 13.sp, height = 18.sp, color = if (error != null) Paper else Dim, lines = 2) } }
}

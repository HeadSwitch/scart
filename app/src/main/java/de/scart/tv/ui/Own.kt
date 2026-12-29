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
import androidx.compose.runtime.key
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.DavAccount
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.SyncState
import de.scart.tv.msg
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** Was sich als eigener Speicher verbinden laesst. Ohne [address] gibt der Nutzer sie selbst an. */
enum class Service(
    val label: String, val storage: Storage, val icon: ImageVector, private val address: String?,
    private val user: Int, private val pass: Int, private val missing: Int,
) {
    TorBox("TorBox", Storage.Own, Icons.Folder, DavAccount.TORBOX, R.string.own_mail, R.string.password, R.string.own_missing_login),
    Debrid("Real-Debrid", Storage.Debrid, Icons.Cloud, DavAccount.DEBRID, R.string.username, R.string.debrid_pass, R.string.debrid_missing),
    WebDav("WebDAV", Storage.Own, Icons.Folder, null, R.string.username, R.string.password, R.string.own_missing_address);

    /** Fester Dienst: Adresse bekannt, Anmeldung Pflicht. */
    val fixed get() = address != null
    val userLabel get() = tr(user)
    val passLabel get() = tr(pass)
    val help get() = tr(if (this == Debrid) R.string.debrid_help else R.string.own_names)

    fun account(server: String, user: String, pass: String): DavAccount {
        val account = DavAccount.parse(address ?: server, user, pass)
        if (account == null || fixed && (account.user.isEmpty() || account.pass.isEmpty())) throw SourceException(msg(missing))
        return account
    }
}

/** Filme und Serien aus einem eigenen Speicher. */
@Composable
fun OwnScreen(app: Ui, own: OwnMedia) {
    val lib = app.library
    val debrid = own.storage == Storage.Debrid
    val version by own.version.collectAsState()
    LaunchedEffect(Unit) { own.refreshIfOld() }
    val kinds = listOf(own.storage.movie, own.storage.series)
    val going by remember(own) { lib.dao.continueWatching(kinds) }.collectAsState(null)
    val g = going
    ShelfScreen(app, version to g, tr(if (debrid) R.string.debrid_empty else R.string.own_empty), version, own.sync) {
        if (g == null) null else listOfNotNull(continueShelf(g)) + listOf(
            own.storage.movie to tr(if (debrid) R.string.movies else R.string.own_movies),
            own.storage.series to tr(if (debrid) R.string.series else R.string.own_series),
        ).mapNotNull { (kind, name) ->
            val first = lib.dao.newest(kind, ROW_SIZE, 0)
            if (first.isEmpty()) null else Shelf("own$kind", name, false, Screen.Grid(kind, null, name)) { first.map { Card(it) } }
        }
    }
}

/** Hier werden die Bereiche bewusst eingeschaltet und die Speicher verbunden. Jeder hat seine eigene Seite. */
@Composable
fun OwnSetupScreen(app: Ui) {
    var storage by remember { mutableStateOf(Storage.Own) }
    val debrid = storage == Storage.Debrid
    val tab = remember { FocusRequester() }
    val switch = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        switch.requestFocus()
    }
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(310.dp), Arrangement.spacedBy(14.dp)) {
            Txt(if (debrid) Service.Debrid.label else tr(R.string.own_media), size = 30.sp, weight = FontWeight.Bold)
            Txt(
                tr(if (debrid) R.string.debrid_text else R.string.own_text),
                size = 15.sp, height = 22.sp, color = Soft, lines = 5,
            )
            Txt(
                (if (debrid) Service.Debrid else Service.WebDav).help,
                size = 13.sp, height = 19.sp, color = Dim, lines = 6,
            )
        }
        // Oben ausgerichtet: So bleiben die Reiter stehen, wenn darunter mehr oder weniger steht.
        Column(Modifier.weight(1f).height(400.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.focusRestorer(tab).focusGroup(), Arrangement.spacedBy(10.dp)) {
                for (s in Storage.entries) Pill(
                    if (s == Storage.Debrid) Service.Debrid.label else tr(R.string.own_media), { storage = s },
                    if (s == storage) Modifier.focusRequester(tab) else Modifier,
                    if (s == Storage.Debrid) Icons.Cloud else Icons.Folder, selected = s == storage,
                )
            }
            key(storage) { Area(app, app.library.storages.first { it.storage == storage }, switch) }
        }
    }
}

/** Schalter und Verbindung eines Speichers. */
@Composable
private fun Area(app: Ui, own: OwnMedia, switch: FocusRequester) {
    val state by own.state.collectAsState()
    val sync by own.sync.collectAsState()
    val version by own.version.collectAsState()
    val counts by produceState(0 to 0, version) {
        value = app.library.dao.counts().associate { it.kind to it.count }.let { (it[own.storage.movie] ?: 0) to (it[own.storage.series] ?: 0) }
    }
    val scope = rememberCoroutineScope()
    val onOff = tr(if (state.on) R.string.on else R.string.off)
    val name = tr(if (own.storage == Storage.Debrid) R.string.debrid_switch else R.string.own_switch, onOff)
    Target(
        { scope.launch { own.setOn(!state.on) } },
        Modifier.fillMaxWidth().height(56.dp).focusRequester(switch).semantics { contentDescription = name },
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
    if (state.on && account == null) Connect(own) { switch.requestFocus() }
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

@Composable
private fun Connect(own: OwnMedia, onDone: () -> Unit) {
    val services = Service.entries.filter { it.storage == own.storage }
    var service by remember { mutableStateOf(services.first()) }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val connect = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun submit() {
        if (busy) return
        val account = try {
            service.account(server, user, pass)
        } catch (e: SourceException) {
            error = e.message
            return
        }
        // Das Textfeld verlassen, sonst geht die Tastatur spaeter an anderer Stelle wieder auf.
        runCatching { connect.requestFocus() }
        keyboard?.hide()
        busy = true
        error = null
        scope.launch {
            try {
                own.connect(account)
                onDone()
            } catch (e: SourceException) {
                error = e.message
            }
            busy = false
        }
    }

    val first = remember { FocusRequester() }
    if (services.size > 1) Row(Modifier.focusRestorer(first).focusGroup(), Arrangement.spacedBy(10.dp)) {
        services.forEachIndexed { i, s ->
            Pill(
                if (s.fixed) s.label else tr(R.string.own_other), { service = s },
                if (i == 0) Modifier.focusRequester(first) else Modifier, selected = s == service,
            )
        }
    }
    if (!service.fixed) Field(tr(R.string.address), server, { server = it }, hint = tr(R.string.example_dav))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { Field(service.userLabel, user, { user = it }) }
        Box(Modifier.weight(1f)) { Field(service.passLabel, pass, { pass = it }, secret = true, last = true, onDone = ::submit) }
    }
    Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.focusRequester(connect))
    val note = error ?: if (!service.fixed && server.trim().startsWith("http://", true)) {
        tr(R.string.own_no_https)
    } else null
    Box(Modifier.height(40.dp)) { note?.let { Txt(it, size = 13.sp, height = 18.sp, color = if (error != null) Paper else Dim, lines = 2) } }
}

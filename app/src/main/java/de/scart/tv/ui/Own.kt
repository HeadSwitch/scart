package de.scart.tv.ui

import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.DavAccount
import de.scart.tv.data.Library
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.ServerAccount
import de.scart.tv.data.ServerKind
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.SyncState
import de.scart.tv.msg
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** Was sich als eigener Speicher verbinden laesst. Ohne [address] gibt der Nutzer sie selbst an. */
enum class Service(
    val label: String, val storage: Storage, val icon: ImageVector, private val address: String?,
    private val user: Int, private val pass: Int?, private val missing: Int, private val about: Int = R.string.own_names,
    /** Seite des Dienstes, auf der die Zugangsdaten stehen. */
    val page: String? = null,
    /** Bei Medienservern gibt es fuer die Anmeldung einen Schluessel, statt des Passworts wird der aufgehoben. */
    val kind: ServerKind? = null,
) {
    TorBox("TorBox", Storage.Own, Icons.Folder, DavAccount.TORBOX, R.string.own_mail, R.string.password, R.string.own_missing_login),
    RealDebrid(
        "Real-Debrid", Storage.Debrid, Icons.Cloud, DavAccount.REAL_DEBRID, R.string.username, R.string.debrid_pass, R.string.debrid_missing,
        R.string.debrid_help, "https://real-debrid.com/account",
    ),
    AllDebrid(
        "AllDebrid", Storage.Debrid, Icons.Cloud, DavAccount.ALL_DEBRID, R.string.alldebrid_key, null, R.string.alldebrid_missing,
        R.string.alldebrid_help, "https://alldebrid.com/apikeys",
    ),
    Premiumize(
        "Premiumize", Storage.Debrid, Icons.Cloud, DavAccount.PREMIUMIZE, R.string.premiumize_id, R.string.premiumize_pin, R.string.premiumize_missing,
        R.string.premiumize_help, "https://www.premiumize.me/account",
    ),
    WebDav("WebDAV", Storage.Own, Icons.Folder, null, R.string.username, R.string.password, R.string.own_missing_address),
    Jellyfin("Jellyfin", Storage.Server, Icons.Server, null, R.string.username, R.string.password, R.string.server_missing, R.string.server_help, kind = ServerKind.Jellyfin),
    Emby("Emby", Storage.Server, Icons.Server, null, R.string.username, R.string.password, R.string.server_missing, R.string.server_help, kind = ServerKind.Emby),
    Plex("Plex", Storage.Server, Icons.Server, null, R.string.username, null, R.string.server_missing, R.string.plex_help, kind = ServerKind.Plex);

    /** Fester Dienst: Adresse bekannt, Anmeldung Pflicht. */
    val fixed get() = address != null
    val userLabel get() = tr(user)
    /** null, wenn der Dienst nur einen Schluessel will. */
    val passLabel get() = pass?.let { tr(it) }
    val help get() = tr(about)
    val example get() = tr(if (kind == null) R.string.example_dav else R.string.example_server)

    /** Die Felder fuers Handy, mit Link dorthin, wo die Zugangsdaten stehen: So sind sie gleich kopiert. */
    fun form(context: Context) = phoneForm(
        context, label, tr(R.string.welcome_phone_intro),
        listOfNotNull(
            if (fixed) null else FormField("server", tr(R.string.address), "", example, "url"),
            FormField("user", userLabel, needed = fixed || kind != null), passLabel?.let { FormField("pass", it, needed = fixed) },
        ),
        page?.let { tr(R.string.debrid_open, label) to it },
    )

    /** Prueft die Angaben und verbindet. Plex geht ueber [PlexScreen]. */
    suspend fun join(library: Library, server: String, user: String, pass: String) {
        val own = library.storages.first { it.storage == storage }
        if (kind == null) return own.connect(account(server, user, pass))
        val at = ServerAccount.address(server)
        if (at == null || user.isBlank()) throw SourceException(msg(missing))
        own.signIn(kind, at, user, pass)
    }

    fun account(server: String, user: String, pass: String): DavAccount {
        // Neben dem Schluessel verlangt AllDebrid irgendein Passwort, welches, ist egal.
        val account = DavAccount.parse(address ?: server, user, if (this.pass == null) "scart" else pass)
        if (account == null || fixed && (account.user.isEmpty() || account.pass.isEmpty())) throw SourceException(msg(missing))
        return account
    }
}

/** Was im Menue und als Titel steht: der verbundene Dienst, sonst der Name der Gattung. */
fun Storage.title(state: OwnMedia.State) = when (this) {
    Storage.Own -> tr(R.string.own_media)
    Storage.Debrid -> state.account?.service ?: "Debrid"
    Storage.Server -> state.account?.service ?: tr(R.string.server)
    Storage.Torrent -> tr(R.string.torrents)
    Storage.Drive -> "Google Drive"
}

val Storage.icon get() = when (this) {
    Storage.Own -> Icons.Folder
    Storage.Debrid -> Icons.Cloud
    Storage.Server -> Icons.Server
    Storage.Torrent -> Icons.Swarm
    Storage.Drive -> Icons.Save
}

val Storage.screen get() = when (this) {
    Storage.Own -> Screen.Own
    Storage.Debrid -> Screen.Debrid
    Storage.Server -> Screen.Server
    Storage.Torrent -> Screen.Torrents
    Storage.Drive -> Screen.Drive
}

/** Filme und Serien aus einem eigenen Speicher. */
@Composable
fun OwnScreen(app: Ui, own: OwnMedia) {
    val lib = app.library
    val mine = own.storage == Storage.Own
    val empty = when (own.storage) {
        Storage.Own -> tr(R.string.own_empty)
        Storage.Debrid -> tr(R.string.debrid_empty, own.storage.title(own.state.value))
        Storage.Server -> tr(R.string.server_empty)
        Storage.Torrent -> tr(R.string.torrent_empty)
        Storage.Drive -> tr(R.string.drive_empty)
    }
    val version by own.version.collectAsState()
    LaunchedEffect(Unit) { own.refreshIfOld() }
    // Noch nichts da: Dann ist Hinzufuegen das Einzige, was man hier wollen kann.
    val torrents = lib.torrents
    if (own.storage == Storage.Torrent && torrents != null && !LocalProfile.current.kids) {
        val loaded by torrents.loaded.collectAsState()
        if (!loaded) return
        // Nur einmal entschieden: Was gerade gefunden wurde, soll stehen bleiben, bis man selbst weitergeht.
        var adding by remember { mutableStateOf(torrents.list.value.isEmpty()) }
        if (adding) return TorrentAddScreen(app) { adding = false }
    }
    val kinds = listOf(own.storage.movie, own.storage.series)
    val going by remember(own) { lib.dao.continueWatching(kinds) }.collectAsState(null)
    val g = going
    ShelfScreen(app, version to g, empty, version, own.sync) {
        if (g == null) null else listOfNotNull(continueShelf(g)) + listOf(
            own.storage.movie to tr(if (mine) R.string.own_movies else R.string.movies),
            own.storage.series to tr(if (mine) R.string.own_series else R.string.series),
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
    val states = app.library.storages.associate { it.storage to it.state.collectAsState().value }
    val connected = states.getValue(storage)
    var plex by remember { mutableStateOf(false) }
    var service by remember { mutableStateOf(Service.TorBox) }
    val about = Service.entries.find { it.label == connected.account?.service } ?: service
    val tab = remember { FocusRequester() }
    val switch = remember { FocusRequester() }
    val own = app.library.storages.first { it.storage == storage }
    val context = LocalContext.current
    val phone = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val (pairing, setPhone) = rememberPhone(app, { service.form(context) }) {
        service.join(app.library, it["server"].orEmpty(), it["user"].orEmpty(), it["pass"].orEmpty())
        phone[0]?.invoke(false)
    }
    phone[0] = setPhone
    LaunchedEffect(pairing == null, plex) {
        if (pairing != null || plex) return@LaunchedEffect
        app.claimFocus()
        switch.requestFocus()
    }
    if (plex) return PlexScreen(own, { plex = false }) { plex = false }
    if (pairing != null) return PhoneSteps(pairing, service.label) { setPhone(false) }
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(310.dp), Arrangement.spacedBy(14.dp)) {
            Txt(storage.title(connected), size = 30.sp, weight = FontWeight.Bold)
            Txt(
                tr(when (storage) {
                    Storage.Own -> R.string.own_text
                    Storage.Debrid -> R.string.debrid_text
                    else -> R.string.server_text
                }),
                size = 15.sp, height = 22.sp, color = Soft, lines = 5,
            )
            Txt(
                about.help,
                size = 13.sp, height = 19.sp, color = Dim, lines = 6,
            )
        }
        // Oben ausgerichtet: So bleiben die Reiter stehen, wenn darunter mehr oder weniger steht.
        Column(Modifier.weight(1f).height(400.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.focusRestorer(tab).focusGroup(), Arrangement.spacedBy(10.dp)) {
                for (s in Storage.services) Pill(
                    s.title(states.getValue(s)),
                    { storage = s; service = Service.entries.first { it.storage == s } },
                    if (s == storage) Modifier.focusRequester(tab) else Modifier,
                    s.icon, selected = s == storage,
                )
            }
            key(storage) { Area(app, own, service, switch, { service = it }) { if (service == Service.Plex) plex = true else setPhone(true) } }
        }
    }
}

/** Schalter und Verbindung eines Speichers. */
@Composable
private fun Area(app: Ui, own: OwnMedia, service: Service, switch: FocusRequester, onService: (Service) -> Unit, onPhone: () -> Unit) {
    val state by own.state.collectAsState()
    val sync by own.sync.collectAsState()
    val version by own.version.collectAsState()
    val counts by produceState(0 to 0, version) {
        value = app.library.dao.counts().associate { it.kind to it.count }.let { (it[own.storage.movie] ?: 0) to (it[own.storage.series] ?: 0) }
    }
    val scope = rememberCoroutineScope()
    val onOff = tr(if (state.on) R.string.on else R.string.off)
    val name = own.storage.title(state) + ", " + onOff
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
    if (state.on && account == null) Connect(app.library, own, service, onService, onPhone) { switch.requestFocus() }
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
private fun Connect(library: Library, own: OwnMedia, service: Service, onService: (Service) -> Unit, onPhone: () -> Unit, onDone: () -> Unit) {
    val services = Service.entries.filter { it.storage == own.storage }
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
        // Das Textfeld verlassen, sonst geht die Tastatur spaeter an anderer Stelle wieder auf.
        runCatching { connect.requestFocus() }
        keyboard?.hide()
        busy = true
        error = null
        scope.launch {
            try {
                service.join(library, server, user, pass)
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
                if (s == Service.WebDav) tr(R.string.own_other) else s.label, { error = null; onService(s) },
                if (i == 0) Modifier.focusRequester(first) else Modifier, selected = s == service,
            )
        }
    }
    if (service == Service.Plex) return Pill(tr(R.string.plex_start), onPhone, icon = Icons.Phone)
    if (!service.fixed) Field(tr(R.string.address), server, { server = it }, hint = service.example)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val second = service.passLabel
        Box(Modifier.weight(1f)) { Field(service.userLabel, user, { user = it }, last = second == null, onDone = { if (second == null) submit() }) }
        if (second != null) Box(Modifier.weight(1f)) { Field(second, pass, { pass = it }, secret = true, last = true, onDone = ::submit) }
    }
    Row(Modifier.focusRestorer(connect).focusGroup(), Arrangement.spacedBy(10.dp)) {
        Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.focusRequester(connect))
        Pill(tr(R.string.welcome_phone), onPhone, icon = Icons.Phone)
    }
    val note = error ?: if (!service.fixed && server.trim().startsWith("http://", true)) {
        tr(R.string.own_no_https)
    } else null
    Box(Modifier.height(40.dp)) { note?.let { Txt(it, size = 13.sp, height = 18.sp, color = if (error != null) Paper else Dim, lines = 2) } }
}

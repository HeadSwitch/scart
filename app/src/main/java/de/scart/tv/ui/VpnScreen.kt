package de.scart.tv.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.data.GeoTable
import de.scart.tv.data.PublicIp
import de.scart.tv.data.SourceServer
import de.scart.tv.data.Spot
import de.scart.tv.R
import de.scart.tv.net.Pairing
import de.scart.tv.net.Vpn
import de.scart.tv.net.VpnApp
import de.scart.tv.tr
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Was die Seite gross anzeigt. */
enum class Protection(private val titleId: Int, private val textId: Int) {
    Safe(R.string.vpn_safe, R.string.vpn_safe_text),
    Open(R.string.vpn_open, R.string.vpn_open_text),
    Connecting(R.string.vpn_connecting, R.string.vpn_connecting_text),
    Blocked(R.string.vpn_blocked, R.string.vpn_blocked_text),
    Off(R.string.vpn_off, R.string.vpn_off_text);

    val title get() = tr(titleId)
    val text get() = tr(textId)

    companion object {
        fun of(required: Boolean, linked: Boolean, connecting: Boolean) = when {
            linked && required -> Safe
            linked -> Open
            connecting -> Connecting
            required -> Blocked
            else -> Off
        }
    }
}

/** Links Zustand und Bedienung, rechts die Weltkugel mit den Messwerten. Erscheint auch von selbst, solange der Kill-Switch blockiert. */
@Composable
fun VpnScreen(app: Ui, onBack: (() -> Unit)? = null) {
    val vpn = app.vpn
    val context = LocalContext.current
    val state by vpn.state.collectAsState()
    val guard by vpn.guard.state.collectAsState()
    val setup by vpn.setup.collectAsState()
    val tunnel = setup.active
    val apps = remember { vpn.apps() }
    var favorite by remember { mutableStateOf(vpn.favorite(apps)) }
    val main = remember { FocusRequester() }
    val chooser = remember { FocusRequester() }
    var note by remember { mutableStateOf<String?>(null) }
    var address by remember { mutableStateOf<PublicIp?>(null) }
    var checking by remember { mutableStateOf(false) }
    var check by remember { mutableIntStateOf(0) }
    var pairing by remember { mutableStateOf<Pairing?>(null) }
    var received by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    /** Angewaehlte Station auf der Weltkugel, null fuer den ganzen Weg. */
    val hops = remember { mutableStateOf<Hop?>(null) }

    LaunchedEffect(pairing == null) {
        app.claimFocus()
        if (pairing == null) main.requestFocus()
    }
    DisposableEffect(Unit) { onDispose { vpn.stopPairing() } }
    // Nur auf Knopfdruck: Von selbst fragt Scart niemanden nach der eigenen Adresse. Der Tunnel braucht manchmal einen
    // Moment, daher mehrere Versuche.
    var checked by remember { mutableIntStateOf(0) }
    LaunchedEffect(guard.linked, check) {
        address = null
        checking = false
        if (check == checked) return@LaunchedEffect
        checked = check
        checking = true
        for (attempt in 1..3) {
            try {
                address = app.library.publicIp()
                break
            } catch (e: IOException) {
                if (guard.blocked) break
                delay(1500)
            }
        }
        checking = false
    }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (vpn.permission() == null) vpn.connect() else note = tr(R.string.vpn_not_allowed)
    }
    fun open(intent: Intent, failed: String) {
        note = null
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { note = failed }
    }
    fun connectOwn() {
        note = null
        val intent = vpn.permission()
        if (intent == null) vpn.connect()
        else runCatching { ask.launch(intent) }.onFailure { note = tr(R.string.vpn_not_possible) }
    }
    fun openApp(a: VpnApp) {
        vpn.remember(a)
        favorite = a
        open(a.intent, tr(R.string.app_not_opening, a.name))
    }
    fun pair() {
        note = null
        val page = phonePage(context, R.raw.pairing)
        pairing = vpn.startPairing(page) { received++ }
    }
    fun endPairing() {
        vpn.stopPairing()
        pairing = null
    }
    // Die Datei ist da: zurueck zum Status und gleich verbinden.
    LaunchedEffect(received) {
        if (received > 0) {
            // Kurz warten, damit das Handy seine Antwort noch bekommt.
            delay(400)
            endPairing()
            connectOwn()
        }
    }
    pairing?.let {
        return PairingScreen(
            it, tr(R.string.server_add),
            listOf(
                tr(R.string.wg_get) to tr(R.string.wg_get_text),
                tr(R.string.wg_send) to tr(R.string.wg_send_text),
            ),
            ::endPairing,
        )
    }

    val connecting = state is Vpn.State.Connecting || (guard.linked && state is Vpn.State.On)
    val geo = geoTable()
    val now = Protection.of(guard.required, guard.linked, connecting)
    /** Adresse des eigenen VPN-Servers. Ihr Land steht in der Tabelle auf dem Geraet. */
    val exit = tunnel?.host?.takeIf { guard.linked && connecting }
    // Nur wer bewusst eine fremde App gewaehlt hat, wird dorthin geschickt.
    val other = favorite?.takeIf { tunnel == null }
    // Ein Knopf an fester Stelle: Er wechselt die Aufgabe, der Fokus bleibt.
    val (label, icon, act) = when {
        now == Protection.Off && (tunnel != null || other != null) -> Triple(tr(R.string.protect), Icons.Shield) {
            vpn.setKillSwitch(true)
            if (tunnel != null) connectOwn() else openApp(other!!)
        }
        now == Protection.Open -> Triple(tr(R.string.kill_switch_on), Icons.Shield) { vpn.setKillSwitch(true) }
        tunnel != null && connecting -> Triple(tr(R.string.disconnect), null) { vpn.disconnect() }
        now == Protection.Blocked && tunnel != null -> Triple(tr(R.string.connect), Icons.Shield, ::connectOwn)
        other != null -> Triple(tr(R.string.open_app, other.name), null) { openApp(other) }
        now == Protection.Safe -> Triple(tr(R.string.server_choose), null) { choosing = true }
        else -> Triple(tr(R.string.vpn_setup), Icons.Shield as ImageVector?, ::pair)
    }

    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(36.dp), Alignment.CenterVertically,
        ) {
            Column(Modifier.width(400.dp)) {
                Txt(now.title, size = 44.sp, weight = FontWeight.Bold)
                Txt(now.text, Modifier.padding(top = 8.dp).height(46.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 2)
                Column(Modifier.padding(top = 18.dp), Arrangement.spacedBy(10.dp)) {
                    Pill(label, act, Modifier.focusRequester(main), icon)
                    if (now == Protection.Blocked) Pill(tr(R.string.vpn_without), { vpn.setKillSwitch(false) })
                    if (onBack != null) Pill(tr(R.string.back_to_setup), onBack)
                }
                Column(Modifier.padding(top = 18.dp).offset(x = (-16).dp).width(416.dp)) {
                    Option(
                        tr(R.string.kill_switch), tr(R.string.kill_switch_text), if (guard.required) tr(R.string.on) else tr(R.string.off), { vpn.setKillSwitch(!guard.required) },
                    ) { Toggle(guard.required) }
                    Option(
                        "Server", tunnel?.name ?: other?.name ?: tr(R.string.any_provider), tr(R.string.choose), { choosing = true }, Modifier.focusRequester(chooser),
                    ) { Icon(Icons.Arrow, 18.dp, Dim) }
                    Option(tr(R.string.check_connection), tr(R.string.check_connection_text), tr(R.string.check), { check++ }) { Icon(Icons.Restart, 18.dp, Dim) }
                }
                val message = note ?: (state as? Vpn.State.Failed)?.message
                Box(Modifier.padding(top = 8.dp).height(36.dp)) { message?.let { Txt(it, size = 13.sp, height = 18.sp, color = Paper, lines = 2) } }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Journey(app, geo, now, guard.required, address, exit, checking, tunnel?.name ?: other?.name, hops, main) { choosing = true }
                Readings(app, geo, now, address, exit, if (checking) tr(R.string.state_checking) else if (guard.blocked) tr(R.string.state_hidden) else tr(R.string.state_unchecked), hops.value)
            }
        }
        if (choosing) {
            fun close() {
                choosing = false
            }
            // Erst wenn die Leiste weg ist: Solange sie steht, gibt sie den Fokus nicht her.
            DisposableEffect(Unit) { onDispose { runCatching { chooser.requestFocus() } } }
            BackHandler(onBack = ::close)
            val entries = buildList<Pair<PanelRow, () -> Unit>> {
                setup.tunnels.forEachIndexed { i, t ->
                    add(PanelRow(t.name, t.host) to {
                        if (t != tunnel || !connecting) {
                            vpn.use(i)
                            favorite = null
                            connectOwn()
                        }
                    })
                }
                add(PanelRow(tr(R.string.server_add), tr(R.string.server_add_text)) to ::pair)
                if (tunnel != null) add(PanelRow(tr(R.string.server_remove, tunnel.name), tr(R.string.server_remove_text)) to {
                    vpn.forget()
                    note = tr(R.string.server_removed, tunnel.name)
                })
                apps.forEach { a -> add(PanelRow(tr(R.string.open_app, a.name), tr(R.string.open_app_text)) to { openApp(a) }) }
            }
            Box(Modifier.align(Alignment.CenterEnd)) {
                ChoicePanel(
                    tr(R.string.server_choose), entries.map { it.first }, setup.tunnels.indexOf(tunnel),
                ) {
                    close()
                    entries[it].second()
                }
            }
        }
    }
}

/** Was die Karte ueber den Server der Quelle weiss. [country] ist null, wenn der Ort unbekannt oder [hidden] ist. */
private class SourcePlace(val server: SourceServer?, val country: String?, val hidden: Boolean)

@Composable
private fun sourcePlace(app: Ui, geo: GeoTable?): SourcePlace {
    val server by app.library.sourceServer.collectAsState()
    val hidden = server?.let { GeoTable.cloudflare(it.ip) } == true
    val country by produceState<String?>(null, server, geo) {
        value = null
        val s = server
        if (s != null && geo != null && !hidden) value = withContext(Dispatchers.Default) { geo.country(s.ip) }
    }
    return SourcePlace(server, country, hidden)
}

/** Land des eigenen VPN-Servers, ohne jemanden zu fragen. */
@Composable
private fun exitCountry(geo: GeoTable?, exit: String?): String? {
    val land by produceState<String?>(null, geo, exit) {
        value = if (geo == null || exit == null) null else withContext(Dispatchers.Default) { geo.country(exit) }
    }
    return land
}

@Composable
private fun geoTable(): GeoTable? {
    val context = LocalContext.current
    val geo by produceState<GeoTable?>(null) {
        value = withContext(Dispatchers.IO) { GeoTable(context.resources.openRawResource(R.raw.geo).use { it.readBytes() }) }
    }
    return geo
}

/** Weltkugel und darunter die Stationen zum Anwaehlen: Die Kugel schwenkt mit dem Fokus. */
@Composable
private fun Journey(
    app: Ui, geo: GeoTable?, now: Protection, killSwitch: Boolean, ip: PublicIp?, exit: String?, checking: Boolean, name: String?, chosen: MutableState<Hop?>, back: FocusRequester, onServers: () -> Unit,
) {
    val source = sourcePlace(app, geo)
    val blocked = now == Protection.Blocked
    // Der Server hat sich noch nie gemeldet: einmal kurz anklopfen.
    LaunchedEffect(blocked, source.server == null) { if (!blocked) app.library.findSource() }
    val exitLand = exitCountry(geo, exit)
    val exitSpot = if (ip?.lat != null && ip.lon != null) Spot(ip.lat, ip.lon) else exitLand?.let { geo?.spot(it) }
    val vpnName = name ?: ip?.country?.let(::country) ?: tr(R.string.vpn)
    Box(Modifier.fillMaxWidth().height(280.dp)) {
        if (geo != null) Globe(
            now, killSwitch, Stop(remember(geo) { geo.home().second }, tr(R.string.home)),
            Stop(exitSpot, vpnName),
            Stop(source.country?.let(geo::spot), if (source.hidden) tr(R.string.source_cloud) else tr(R.string.source), source.hidden), chosen.value, checking, Modifier.fillMaxSize(),
        )
    }
    val first = remember { FocusRequester() }
    Row(
        Modifier.padding(top = 4.dp).onFocusChanged { if (!it.hasFocus) chosen.value = null }.focusRestorer(first).focusGroup(),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Pill(tr(R.string.home), {}, Modifier.focusRequester(first).focusProperties { left = back }, onFocus = { chosen.value = Hop.Home })
        Icon(Icons.Arrow, 14.dp, Dim)
        // Ohne VPN geht es direkt, dann gibt es nur zwei Orte.
        if (now != Protection.Off) {
            Pill(vpnName, onServers, Modifier.widthIn(max = 150.dp), onFocus = { chosen.value = Hop.Vpn })
            Icon(Icons.Arrow, 14.dp, Dim)
        }
        Pill(tr(R.string.source), {}, onFocus = { chosen.value = Hop.Source })
    }
}

/** Werte der angewaehlten Station in Messgeraet-Schrift, sonst das, was andere sehen. */
@Composable
private fun Readings(app: Ui, geo: GeoTable?, now: Protection, ip: PublicIp?, exit: String?, missing: String, chosen: Hop?) {
    val source = sourcePlace(app, geo)
    val exitLand = exitCountry(geo, exit)
    val guard = app.vpn.guard
    val linked = now == Protection.Safe || now == Protection.Open
    val since by produceState("0:00", linked) {
        while (linked) {
            value = clock(guard.linkedFor() ?: 0)
            delay(1000)
        }
    }
    val rows = when (chosen) {
        Hop.Home -> listOf(
            tr(R.string.country) to (geo?.home()?.first?.let(::country) ?: tr(R.string.state_unknown)), tr(R.string.derived_from) to tr(R.string.time_zone),
            tr(R.string.your_address) to if (now == Protection.Off) ip?.address ?: tr(R.string.state_visible) else tr(R.string.state_hidden),
            tr(R.string.kill_switch) to if (guard.state.value.required) tr(R.string.on) else tr(R.string.off),
        )
        Hop.Source -> listOf(
            "Server" to (source.server?.host ?: tr(R.string.state_not_known)),
            tr(R.string.country) to (source.country?.let(::country) ?: if (source.hidden) tr(R.string.state_hidden) else "–"),
            tr(R.string.address) to (source.server?.ip ?: "–"),
            tr(R.string.kind) to if (source.hidden) "Cloudflare" else "Xtream",
        )
        else -> listOf(
            tr(R.string.visible_address) to (ip?.address ?: missing), tr(R.string.location) to ((ip?.country ?: exitLand)?.let(::country) ?: "–"),
            tr(R.string.network) to (ip?.provider ?: "–"), tr(R.string.active_for) to if (linked) since else "–",
        )
    }
    Column(Modifier.width(360.dp).padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
        rows.chunked(2).forEach { (a, b) ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Reading(a.first, a.second, Modifier.width(190.dp))
                Reading(b.first, b.second, Modifier.weight(1f), decode = b.first != tr(R.string.active_for))
            }
        }
    }
}

@Composable
private fun Reading(label: String, value: String, modifier: Modifier, decode: Boolean = true) = Column(modifier, Arrangement.spacedBy(3.dp)) {
    Txt(label, size = 11.sp, color = Dim)
    Txt(if (decode) decoded(value) else value, size = 15.sp, weight = FontWeight.Medium, mono = true)
}

/** Neue Werte entschluesseln sich von links nach rechts. */
@Composable
private fun decoded(text: String): String {
    var shown by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        for (step in 0 until 14) {
            shown = text.mapIndexed { i, c -> if (i < text.length * step / 14 || !c.isLetterOrDigit()) c else "0123456789ABCDEF".random() }.joinToString("")
            delay(40)
        }
        shown = text
    }
    return shown
}

/** Aus "CH" wird "Schweiz". */
private fun country(code: String): String =
    if (code.length == 2) Locale.Builder().setRegion(code).build().getDisplayCountry(Language.locale).ifEmpty { code } else code

/** Eine Zeile mit Erklaerung und Zustand, ueber die volle Breite ansteuerbar. */
@Composable
private fun Option(
    title: String, text: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable () -> Unit,
) = Target(onClick, modifier.fillMaxWidth().height(56.dp).semantics { contentDescription = "$title, $value" }) { focused ->
    Row(
        Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.Transparent)
            .padding(horizontal = 16.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Txt(title, size = 15.sp, weight = FontWeight.Medium, color = if (focused) Paper else Soft)
            Txt(text, size = 13.sp, color = Dim)
        }
        trailing()
    }
}

@Composable
fun Toggle(on: Boolean) {
    val x by animateDpAsState(if (on) 20.dp else 0.dp, tween(160), label = "toggle")
    Box(Modifier.size(46.dp, 26.dp).clip(CircleShape).background(if (on) Accent else Color.White.copy(alpha = .2f)).padding(3.dp)) {
        Box(Modifier.offset(x = x).fillMaxHeight().width(20.dp).clip(CircleShape).background(if (on) Ink else Soft))
    }
}

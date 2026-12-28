package de.scart.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.net.Pairing
import de.scart.tv.net.Updater
import de.scart.tv.net.installIntent
import de.scart.tv.net.permissionIntent
import de.scart.tv.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Neue Versionen von GitHub oder vom PC. Der Empfang vom PC laeuft nur, solange diese Seite offen ist. */
@Composable
fun UpdateScreen(app: Ui) {
    val updater = app.updater
    val context = LocalContext.current
    val state by updater.state.collectAsState()
    val online by updater.online.collectAsState()
    val scope = rememberCoroutineScope()
    var pairing by remember { mutableStateOf<Pairing?>(null) }
    val guard by app.vpn.guard.state.collectAsState()
    val button = remember { FocusRequester() }
    var failed by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(updater.allowed(context)) }
    var noPage by remember { mutableStateOf(false) }
    LaunchedEffect(pairing == null) {
        app.claimFocus()
        if (pairing == null) button.requestFocus()
    }
    DisposableEffect(Unit) {
        updater.start()
        onDispose {
            updater.stopPairing()
            updater.stop()
        }
    }
    LaunchedEffect(Unit) { updater.check() }
    fun endPairing() {
        updater.stopPairing()
        pairing = null
    }
    pairing?.let {
        // Der Schluessel ist da: kurz warten, damit das Handy seine Antwort noch bekommt.
        LaunchedEffect(online) {
            if (online != Updater.Online.None) {
                delay(400)
                endPairing()
            }
        }
        return PairingScreen(
            it, tr(R.string.updates_github),
            listOf(tr(R.string.key_create) to tr(R.string.key_create_text), tr(R.string.key_send) to tr(R.string.key_send_text)),
            ::endPairing,
        )
    }
    fun install(ready: Updater.State.Ready) {
        failed = runCatching { context.startActivity(installIntent(updater.share(context, ready.file))) }.isFailure
    }
    // Fire OS sagt nicht Bescheid, wenn der Nutzer den Schalter umlegt.
    LaunchedEffect(Unit) {
        while (!allowed) {
            delay(700)
            allowed = updater.allowed(context)
        }
    }
    // Die Rueckfrage von Fire OS kommt von selbst, der Knopf ist fuer den zweiten Anlauf.
    LaunchedEffect(state, allowed) { if (allowed) (state as? Updater.State.Ready)?.let(::install) }

    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Column(Modifier.width(470.dp)) {
            val s = state
            val o = online
            Txt(
                when {
                    !allowed -> tr(R.string.update_allow_once)
                    s is Updater.State.Receiving -> tr(R.string.update_receiving)
                    s is Updater.State.Ready -> tr(R.string.version_ready, s.name)
                    o is Updater.Online.Available -> tr(R.string.version_ready, o.release.name)
                    o == Updater.Online.Checking -> tr(R.string.update_searching)
                    o == Updater.Online.Current -> tr(R.string.update_current)
                    o is Updater.Online.Failed -> tr(R.string.update_failed)
                    else -> tr(R.string.update_pc)
                },
                size = 30.sp, weight = FontWeight.Bold,
            )
            Column(Modifier.padding(top = 24.dp).height(if (allowed && o != Updater.Online.None) 90.dp else 200.dp), Arrangement.spacedBy(20.dp)) {
                if (!allowed) {
                    Step(1, tr(R.string.allow_press), tr(R.string.allow_press_text))
                    Step(2, tr(R.string.allow_switch), tr(R.string.allow_switch_text))
                    Step(3, tr(R.string.allow_return), tr(R.string.allow_return_text))
                } else if (o != Updater.Online.None && s !is Updater.State.Receiving && s !is Updater.State.Ready) Note(
                    when (o) {
                        is Updater.Online.Available -> tr(R.string.update_size, o.release.size / 1_000_000)
                        is Updater.Online.Failed -> o.message
                        else -> tr(R.string.update_auto_text)
                    },
                ) else when (s) {
                    is Updater.State.Receiving -> {
                        Bar(s.percent / 100f, Modifier.width(360.dp), 4.dp)
                        Txt("${s.percent} %", size = 15.sp, color = Dim)
                    }
                    is Updater.State.Ready -> {
                        Note(tr(R.string.update_confirm_text))
                        if (failed) Note(tr(R.string.update_no_installer))
                    }
                    Updater.State.NoNetwork ->
                        Note(tr(R.string.no_home_network))
                    else -> {
                        Step(1, tr(R.string.pc_start), tr(R.string.pc_start_text))
                        Step(2, tr(R.string.pc_wait), tr(R.string.pc_wait_text))
                        Step(3, tr(R.string.pc_confirm), tr(R.string.pc_confirm_text))
                    }
                }
            }
            // Der erste Knopf wechselt die Aufgabe und bleibt an seiner Stelle, damit der Fokus bleibt.
            val busy = s is Updater.State.Receiving || o == Updater.Online.Checking
            val (label, act) = when {
                !allowed -> tr(R.string.allow) to { noPage = runCatching { context.startActivity(permissionIntent(context)) }.isFailure }
                s is Updater.State.Ready -> tr(R.string.install) to { install(s) }
                busy || o == Updater.Online.None -> tr(R.string.cancel) to { app.back(); Unit }
                o is Updater.Online.Available -> tr(R.string.load_now) to { scope.launch { updater.download() }; Unit }
                else -> tr(R.string.search_again) to { scope.launch { updater.check() }; Unit }
            }
            Row(Modifier.padding(top = 20.dp), Arrangement.spacedBy(10.dp)) {
                Pill(label, act, Modifier.focusRequester(button))
                if (allowed && s !is Updater.State.Ready && !busy) {
                    if (o == Updater.Online.None) Pill(tr(R.string.auto_github), { pairing = updater.startPairing(phonePage(context, R.raw.token)) {} })
                    else Pill(tr(R.string.remove_access), {
                        button.requestFocus()
                        updater.disconnect()
                    })
                }
            }
            if (noPage && !allowed) Txt(
                tr(R.string.allow_missing),
                Modifier.padding(top = 14.dp), size = 13.sp, height = 18.sp, color = Dim, lines = 2,
            )
        }
        if (allowed) (state as? Updater.State.Waiting)?.let { w ->
            Column(Modifier.width(250.dp)) {
                Txt(if (online == Updater.Online.None) tr(R.string.device_address) else tr(R.string.or_from_pc), size = 13.sp, color = Dim)
                Txt(w.address.removePrefix("http://").trimEnd('/'), Modifier.padding(top = 4.dp), size = 20.sp, weight = FontWeight.Medium)
                Txt(tr(R.string.installed), Modifier.padding(top = 20.dp), size = 13.sp, color = Dim)
                Txt(tr(R.string.version_is, updater.installed.name), Modifier.padding(top = 4.dp), size = 20.sp, weight = FontWeight.Medium)
                // Leitet das VPN auch das Heimnetz um, verwirft Android alles, was der PC schickt.
                if (guard.linked && w.problem == null) Txt(
                    tr(R.string.pc_vpn_hint),
                    Modifier.padding(top = 20.dp), size = 13.sp, height = 19.sp, color = Dim, lines = 4,
                )
                w.problem?.let {
                    Txt(tr(R.string.refused), Modifier.padding(top = 20.dp), size = 13.sp, color = Dim)
                    Txt(it, Modifier.padding(top = 4.dp), size = 15.sp, height = 21.sp, lines = 4)
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Txt(text, size = 15.sp, height = 22.sp, color = Soft, lines = 4)

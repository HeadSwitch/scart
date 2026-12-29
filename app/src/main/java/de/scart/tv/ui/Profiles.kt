package de.scart.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.AllowedRow
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Names
import de.scart.tv.data.Pin
import de.scart.tv.data.PinResult
import de.scart.tv.data.Profile
import de.scart.tv.data.SERIES
import de.scart.tv.data.Storage
import de.scart.tv.tr
import kotlinx.coroutines.launch

/** Wer gerade schaut. */
val LocalProfile = staticCompositionLocalOf { Profile.FIRST }

private const val MAX_PROFILES = 6

@Composable
private fun Avatar(p: Profile, size: Dp, focused: Boolean = false) = Box(
    Modifier.size(size).clip(CircleShape).background(if (focused) Accent else Faint), Alignment.Center,
) { Txt(p.label.take(1).uppercase(), size = (size.value * .38f).sp, weight = FontWeight.SemiBold, color = if (focused) Ink else Paper) }

/**
 * "Wer schaut?" [start]: gleich nach dem Oeffnen der App, sonst aus dem Menue heraus. Der Wechsel passiert erst,
 * wenn die noetige PIN stimmt.
 */
@Composable
fun ProfileChooser(app: Ui, all: List<Profile>, start: Boolean) {
    val profiles = app.library.profiles
    val me = all.find { it.active } ?: all.first()
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    /** Wohin es gehen soll, sobald die PIN des zweiten stimmt. */
    var asking by remember { mutableStateOf<Pair<Profile, Profile>?>(null) }
    fun enter(p: Profile) {
        scope.launch { app.enter(p) }
    }
    asking?.let { (to, owner) ->
        return AskPin(app, owner, if (owner.id == to.id) to.label else tr(R.string.kids_leave, owner.label), { asking = null }) { enter(to) }
    }
    LaunchedEffect(Unit) {
        app.claimFocus()
        runCatching { first.requestFocus() }
    }
    Column(
        Modifier.fillMaxSize().padding(start = if (start) 0.dp else Rail), Arrangement.spacedBy(44.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Txt(tr(R.string.who_watches), size = 32.sp, weight = FontWeight.Bold)
        LazyRow(
            Modifier.fillMaxWidth().focusRestorer(first), contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            items(all, { it.id }) { p ->
                val lock = profiles.lockFor(me, p, all, start)
                Target(
                    { if (lock != null) asking = p to lock else enter(p) },
                    (if (p.id == me.id) Modifier.focusRequester(first) else Modifier).size(136.dp, 168.dp).semantics { contentDescription = p.label },
                    grow = 1.05f,
                ) { focused ->
                    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                        Avatar(p, 104.dp, focused)
                        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                            if (lock != null) Icon(Icons.Lock, 13.dp, Dim)
                            Txt(p.label, size = 15.sp, weight = FontWeight.Medium, color = if (focused) Paper else Soft)
                        }
                        if (p.kids && p.name.isNotBlank()) Txt(tr(R.string.profile_kind_kids), size = 12.sp, color = Dim)
                    }
                }
            }
        }
    }
}

/** Fragt die PIN von [owner] ab. Wer sie vergessen hat, kann sich mit dem Passwort der Quelle helfen. */
@Composable
private fun AskPin(app: Ui, owner: Profile, text: String, onClose: () -> Unit, onOk: () -> Unit) {
    val profiles = app.library.profiles
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    fun told(r: PinResult, wrong: Int): Boolean {
        error = when (r) {
            PinResult.Ok -> null
            PinResult.Wrong -> tr(wrong)
            is PinResult.Wait -> tr(R.string.pin_wait, r.seconds)
        }
        busy = false
        return r == PinResult.Ok
    }
    if (!forgot) return PinPad(tr(R.string.pin_enter), text, error, onClose, { error = null; forgot = true }) { pin ->
        if (!busy) {
            busy = true
            scope.launch { if (told(profiles.check(owner, pin), R.string.pin_wrong)) onOk() }
        }
    }
    val byLink = app.library.account.collectAsState().value == null
    var password by remember { mutableStateOf("") }
    val field = remember { FocusRequester() }
    val button = remember { FocusRequester() }
    BackHandler { error = null; forgot = false }
    LaunchedEffect(Unit) { field.requestFocus() }
    fun reset() {
        if (busy || password.isBlank()) return
        busy = true
        runCatching { button.requestFocus() }
        scope.launch { if (told(profiles.reset(owner, password), R.string.password_wrong)) onOk() }
    }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Txt(tr(R.string.pin_forgot), size = 28.sp, weight = FontWeight.Bold)
        Txt(tr(if (byLink) R.string.pin_forgot_list else R.string.pin_forgot_text), Modifier.width(420.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 3, align = TextAlign.Center)
        Box(Modifier.width(380.dp)) {
            Field(tr(if (byLink) R.string.list_m3u_link else R.string.password), password, { password = it }, Modifier.focusRequester(field), secret = true, last = true, onDone = ::reset)
        }
        Pill(tr(R.string.pin_remove), ::reset, Modifier.focusRequester(button))
        Box(Modifier.height(24.dp)) { error?.let { Txt(it, size = 14.sp) } }
    }
}

/** Vier Ziffern mit den Pfeiltasten oder einer Fernbedienung mit Zahlen. Nach der vierten geht es von selbst weiter. */
@Composable
private fun PinPad(title: String, text: String, error: String?, onClose: () -> Unit, onForgot: (() -> Unit)?, onDone: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val middle = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { middle.requestFocus() }
    fun type(c: Char) {
        if (typed.length == Pin.LENGTH) return
        typed += c
        if (typed.length == Pin.LENGTH) {
            onDone(typed)
            typed = ""
        }
    }
    Row(
        Modifier.fillMaxSize().padding(horizontal = 110.dp).onPreviewKeyEvent { e ->
            val c = e.utf16CodePoint
            if (e.type == KeyEventType.KeyDown && c in '0'.code..'9'.code) {
                type(c.toChar())
                true
            } else false
        },
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Column(Modifier.width(400.dp)) {
            Txt(title, size = 32.sp, weight = FontWeight.Bold)
            Txt(text, Modifier.padding(top = 10.dp).height(66.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 3)
            Row(Modifier.padding(top = 22.dp).semantics { contentDescription = "${typed.length}/${Pin.LENGTH}" }, Arrangement.spacedBy(16.dp)) {
                repeat(Pin.LENGTH) { i ->
                    Box(Modifier.size(18.dp).clip(CircleShape).background(if (i < typed.length) Accent else Color.Transparent).border(1.5.dp, if (i < typed.length) Accent else Dim, CircleShape))
                }
            }
            Box(Modifier.padding(top = 20.dp).height(44.dp)) { error?.let { Txt(it, size = 14.sp, height = 20.sp, lines = 2) } }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.cancel), onClose)
                if (onForgot != null) Pill(tr(R.string.pin_forgot), onForgot)
            }
        }
        Column(Modifier.focusRestorer(middle).focusGroup(), Arrangement.spacedBy(8.dp)) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { c -> Digit(c, if (c == '5') Modifier.focusRequester(middle) else Modifier) { type(c) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.size(72.dp, 56.dp))
                Digit('0', Modifier) { type('0') }
                Key(Modifier.size(72.dp, 56.dp).semantics { contentDescription = tr(R.string.key_clear) }, {}, { typed = typed.dropLast(1) }) { Icon(Icons.Erase, 22.dp, it) }
            }
        }
    }
}

@Composable
private fun Digit(c: Char, modifier: Modifier, onClick: () -> Unit) =
    Key(modifier.size(72.dp, 56.dp), {}, onClick) { Txt("$c", size = 22.sp, color = it, weight = FontWeight.Medium) }

/** Neue PIN, zur Sicherheit zweimal. */
@Composable
private fun NewPin(text: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var once by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    PinPad(tr(if (once == null) R.string.pin_new else R.string.pin_again), text, error, onClose, null) { pin ->
        val before = once
        error = null
        when (before) {
            null -> once = pin
            pin -> onDone(pin)
            else -> {
                once = null
                error = tr(R.string.pin_differs)
            }
        }
    }
}

/** Alle Profile verwalten, erreichbar nur aus den Einstellungen und damit nicht fuer Kinder. */
@Composable
fun ProfileSetupScreen(app: Ui, all: List<Profile>) {
    val profiles = app.library.profiles
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var asking by remember { mutableStateOf<Profile?>(null) }
    asking?.let { p -> return AskPin(app, p, p.label, { asking = null }) { app.open(Screen.ProfileEdit(p.id)) } }
    LaunchedEffect(Unit) {
        app.claimFocus()
        runCatching { first.requestFocus() }
    }
    fun add(kids: Boolean) = scope.launch { app.open(Screen.ProfileEdit(profiles.add(kids).id)) }
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(310.dp), Arrangement.spacedBy(14.dp)) {
            Txt(tr(R.string.profiles), size = 30.sp, weight = FontWeight.Bold)
            Txt(tr(R.string.profiles_text), size = 15.sp, height = 22.sp, color = Soft, lines = 6)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            all.forEachIndexed { i, p ->
                val notes = listOfNotNull(
                    tr(R.string.profile_kind_kids).takeIf { p.kids }, tr(R.string.profile_active).takeIf { p.active }, tr(R.string.with_pin).takeIf { p.pin != null },
                )
                Target(
                    { if (!p.kids && p.pin != null && !p.active) asking = p else app.open(Screen.ProfileEdit(p.id)) },
                    (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().height(58.dp).semantics { contentDescription = p.label },
                ) { focused ->
                    Row(
                        Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.Transparent)
                            .padding(horizontal = 12.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Avatar(p, 38.dp)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                            Txt(p.label, size = 16.sp, weight = FontWeight.Medium)
                            if (notes.isNotEmpty()) Txt(notes.joinToString("  ·  "), size = 12.sp, color = Dim)
                        }
                        Icon(Icons.Arrow, 18.dp, Dim)
                    }
                }
            }
            if (all.size < MAX_PROFILES) Row(Modifier.padding(start = 12.dp, top = 12.dp), Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.profile_add), { add(kids = false) }, icon = Icons.Person)
                Pill(tr(R.string.profile_add_kids), { add(kids = true) }, icon = Icons.Person)
            }
        }
    }
}

@Composable
fun ProfileEditScreen(app: Ui, all: List<Profile>, id: Int) {
    val profiles = app.library.profiles
    val p = all.find { it.id == id } ?: return
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val pinButton = remember { FocusRequester() }
    var name by remember { mutableStateOf(p.name) }
    var pinning by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val allowed by remember { app.library.dao.allowed(id) }.collectAsState(emptyList())
    val memory = app.memory { EditMemory() }
    val pinText = tr(if (p.kids) R.string.pin_text_kids else R.string.pin_text)
    if (pinning) return NewPin(pinText, { pinning = false }) { pin ->
        pinning = false
        scope.launch { profiles.setPin(id, pin) }
    }
    LaunchedEffect(Unit) {
        // Zurueck von der PIN steht der Fokus wieder auf deren Knopf, sonst auf dem ersten.
        val back = memory.pin
        memory.pin = false
        app.claimFocus()
        runCatching { (if (back) pinButton else first).requestFocus() }
    }
    // Laeuft weiter, auch wenn man die Seite gleich verlaesst.
    fun save() = app.background.launch { profiles.rename(id, name) }
    DisposableEffect(Unit) { onDispose { if (name.trim() != p.name) save() } }

    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.width(270.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            val shown = p.copy(name = name)
            Avatar(shown, 128.dp)
            Txt(shown.label, Modifier.padding(top = 6.dp), size = 26.sp, weight = FontWeight.Bold)
            if (p.kids) Txt(tr(R.string.profile_kind_kids), size = 14.sp, color = Dim)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
            if (p.kids) {
                Txt(tr(R.string.allowed), size = 15.sp, weight = FontWeight.SemiBold)
                val count = allowed.count { a -> Storage.entries.none { it.series == a.kind } }
                Txt(if (count == 0) tr(R.string.allowed_none) else tr(R.string.allowed_count, count), size = 14.sp, height = 20.sp, color = Dim, lines = 2)
                Pill(tr(R.string.allowed_choose), { app.open(Screen.Allowed(id)) }, Modifier.padding(bottom = 10.dp).focusRequester(first), Icons.Check)
            }
            Box(Modifier.width(380.dp)) {
                Field(tr(R.string.profile_name), name, { name = it.take(20) }, hint = p.copy(name = "").label, last = true, words = true, onDone = { save() })
            }
            Txt(pinText, Modifier.padding(top = 10.dp).width(430.dp), size = 14.sp, height = 20.sp, color = Dim, lines = 4)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(
                    tr(if (p.pin == null) R.string.pin_set else R.string.pin_change), { memory.pin = true; pinning = true },
                    (if (p.kids) Modifier else Modifier.focusRequester(first)).focusRequester(pinButton), Icons.Lock,
                )
                if (p.pin != null) Pill(tr(R.string.pin_remove), {
                    runCatching { pinButton.requestFocus() }
                    scope.launch { profiles.setPin(id, null) }
                })
            }
            // Das letzte normale Profil muss bleiben.
            if (all.any { it.id != id && !it.kids }) Pill(tr(if (confirm) R.string.profile_delete_sure else R.string.profile_delete), {
                if (!confirm) confirm = true
                else scope.launch {
                    val mine = p.active
                    if (profiles.remove(id)) if (mine) {
                        app.chosen = false
                        app.reset()
                    } else app.back()
                }
            }, Modifier.padding(top = 10.dp))
        }
    }
}

private class EditMemory {
    var pin = false
}

/** Freigabe fuer ein Kinderprofil. Alles ist gesperrt, bis es hier eingeschaltet wird. */
@Composable
fun AllowedScreen(app: Ui, id: Int) {
    val lib = app.library
    var kind by remember { mutableIntStateOf(MOVIE) }
    var rows by remember { mutableStateOf<List<AllowedRow>?>(null) }
    val list = rememberLazyListState()
    val tab = remember { FocusRequester() }
    val areas = lib.storages.associate { it.storage to it.state.collectAsState().value }.filterValues { it.visible }
    val allowed by remember { lib.dao.allowed(id) }.collectAsState(emptyList())
    LaunchedEffect(Unit) { if (app.claimFocus()) tab.requestFocus() }
    LaunchedEffect(kind) {
        // Was nach Kindern klingt, steht vorn. Freigegeben wird davon nichts von selbst.
        rows = lib.dao.allowedRows(id, kind).sortedByDescending { Names.forKids(it.raw) }
        list.scrollToItem(0)
    }
    fun allow(ids: Set<String>, on: Boolean) {
        rows = rows?.map { if (it.id in ids) it.copy(allowed = on) else it }
        app.background.launch { lib.profiles.allow(id, kind, ids, on) }
    }
    @Composable fun Areas() = areas.forEach { (s, state) ->
        val on = allowed.any { it.kind == s.movie }
        Pill(s.title(state) + ", " + tr(if (on) R.string.on else R.string.off), {
            app.background.launch { listOf(s.movie, s.series).forEach { lib.profiles.allow(id, it, listOf(""), !on) } }
        }, icon = s.icon)
    }
    val all = rows.orEmpty()
    Column(Modifier.fillMaxSize().padding(start = Rail + 12.dp, top = 28.dp, end = Edge)) {
        Txt(tr(R.string.allowed), size = 24.sp, weight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth().padding(top = 16.dp).focusRestorer(tab).focusGroup(), Arrangement.spacedBy(10.dp)) {
            listOf(MOVIE to tr(R.string.movies), SERIES to tr(R.string.series), LIVE to tr(R.string.live_tv)).forEach { (k, name) ->
                Pill(name, { kind = k }, if (k == kind) Modifier.focusRequester(tab) else Modifier, selected = k == kind)
            }
            Spacer(Modifier.weight(1f))
            if (areas.size < 3) Areas()
            if (all.isNotEmpty()) {
                val some = all.any { it.allowed }
                Pill(tr(if (some) R.string.block_all else R.string.allow_all), { allow(all.mapTo(HashSet()) { it.id }, !some) })
            }
        }
        // Zu dritt passen sie nicht mehr daneben.
        if (areas.size > 2) Row(Modifier.padding(top = 10.dp).focusGroup(), Arrangement.spacedBy(10.dp)) { Areas() }
        Txt(tr(R.string.allowed_help), Modifier.padding(top = 14.dp, bottom = 8.dp), size = 13.sp, color = Dim)
        val first = remember(kind) { FocusRequester() }
        LazyColumn(Modifier.fillMaxSize().focusRestorer(first), list, contentPadding = PaddingValues(bottom = 60.dp)) {
            itemsIndexed(all, { _, c -> c.id }) { i, c ->
                Target(
                    { allow(setOf(c.id), !c.allowed) },
                    (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().height(50.dp)
                        .semantics { contentDescription = tr(if (c.allowed) R.string.is_allowed else R.string.is_blocked, c.name) },
                ) { focused ->
                    Row(
                        Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(if (focused) Color.White.copy(alpha = .16f) else Color.Transparent)
                            .padding(horizontal = 16.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Txt(c.raw.ifEmpty { c.name }, Modifier.weight(1f), size = 15.sp, color = if (c.allowed) Paper else Dim, weight = FontWeight.Medium)
                        Txt("${c.count}", size = 13.sp, color = Dim)
                        Toggle(c.allowed)
                    }
                }
            }
        }
    }
}

/** Der Kill-Switch blockiert. Die VPN-Seite mit dem Schalter dafuer ist nichts fuer Kinder. */
@Composable
fun KidsBlocked(app: Ui) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        runCatching { first.requestFocus() }
    }
    val setup by app.vpn.setup.collectAsState()
    val ready = setup.active != null && remember { app.vpn.permission() == null }
    Column(Modifier.fillMaxSize().padding(start = Rail), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Txt(tr(R.string.vpn_blocked), size = 40.sp, weight = FontWeight.Bold)
        Txt(tr(R.string.kids_blocked), Modifier.width(420.dp), size = 16.sp, height = 23.sp, color = Soft, lines = 2, align = TextAlign.Center)
        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
            if (ready) Pill(tr(R.string.connect), { app.vpn.connect() }, Modifier.focusRequester(first), Icons.Shield)
            Pill(tr(R.string.profile_switch), { app.switch(Screen.Profiles) }, if (ready) Modifier else Modifier.focusRequester(first), Icons.Person)
        }
    }
}

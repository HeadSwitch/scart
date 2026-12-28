package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.Account
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.SyncState
import de.scart.tv.net.Updater
import de.scart.tv.tr
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
fun Field(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    hint: String = "", secret: Boolean = false, last: Boolean = false, words: Boolean = false, onDone: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    /** Die Tastatur ist vermutlich offen. */
    var typing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // "Zurueck" schliesst zuerst nur die Tastatur. Ohne das verliert das Feld dabei den Fokus.
    val closeFirst = { e: KeyEvent ->
        if (e.key == Key.Back && typing) {
            if (e.type == KeyEventType.KeyUp) {
                keyboard?.hide()
                typing = false
            }
            true
        } else false
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Txt(label, size = 12.sp, color = Dim)
        BasicTextField(
            value, onChange,
            modifier.fillMaxWidth().testTag(label).onFocusChanged {
                focused = it.isFocused
                typing = it.isFocused
            }.onPreInterceptKeyBeforeSoftKeyboard(closeFirst).onPreviewKeyEvent { e ->
                if (closeFirst(e)) return@onPreviewKeyEvent true
                if (e.key == Key.DirectionCenter || e.key == Key.Enter) typing = true
                // Compose verlaesst Textfelder nur bei manchen Fernbedienungen von selbst.
                val to = when (e.key) {
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) focus.moveFocus(to)
                true
            },
            singleLine = true,
            textStyle = TextStyle(color = Paper, fontSize = 15.sp),
            cursorBrush = SolidColor(Paper),
            // Beim Tippen auf der Fernbedienung sieht niemand mit, ein Blick auf das Passwort hilft aber.
            visualTransformation = if (secret && !focused) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                if (words) KeyboardCapitalization.Words else KeyboardCapitalization.None, autoCorrectEnabled = false,
                keyboardType = if (secret) KeyboardType.Password else if (words) KeyboardType.Text else KeyboardType.Uri,
                imeAction = if (last) ImeAction.Done else ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(
                onNext = { focus.moveFocus(FocusDirection.Down) },
                onDone = {
                    defaultKeyboardAction(ImeAction.Done)
                    onDone()
                },
            ),
            decorationBox = { inner ->
                Box(
                    Modifier.height(42.dp).clip(Corner).background(Faint)
                        .border(2.dp, if (focused) Accent else Color.Transparent, Corner).padding(horizontal = 12.dp),
                    Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) Txt(hint, size = 15.sp, color = Faded)
                    inner()
                }
            },
        )
    }
}

@Composable
fun SetupScreen(app: Ui) {
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val connect = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { first.requestFocus() }

    fun submit() {
        if (busy) return
        val account = Account.parse(server, user, pass)
        if (account == null) {
            error = tr(R.string.setup_missing)
            return
        }
        // Das Textfeld verlassen, sonst geht die Tastatur spaeter an anderer Stelle wieder auf.
        runCatching { connect.requestFocus() }
        keyboard?.hide()
        busy = true
        error = null
        scope.launch {
            try {
                app.reset()
                app.library.connect(account)
            } catch (e: SourceException) {
                error = if ("://" !in server) tr(R.string.setup_try_http, e.text) else e.message
            }
            busy = false
        }
    }

    Row(Modifier.fillMaxSize().padding(horizontal = 90.dp), Arrangement.spacedBy(80.dp), Alignment.CenterVertically) {
        Column(Modifier.width(300.dp), Arrangement.spacedBy(14.dp)) {
            Txt("SCART", size = 15.sp, weight = FontWeight.Black)
            Txt(tr(R.string.setup_title), size = 32.sp, weight = FontWeight.Bold)
            Txt(
                tr(R.string.setup_text),
                size = 14.sp, height = 20.sp, color = Dim, lines = 5,
            )
        }
        Column(Modifier.width(400.dp), Arrangement.spacedBy(12.dp)) {
            Field(tr(R.string.server_address), server, { server = it }, Modifier.focusRequester(first), tr(R.string.example_host))
            Field(tr(R.string.username), user, { user = it })
            Field(tr(R.string.password), pass, { pass = it }, secret = true, last = true, onDone = ::submit)
            Row(Modifier.padding(top = 6.dp).focusRestorer(connect).focusGroup(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.focusRequester(connect))
                Pill(tr(R.string.vpn_setup), { app.showVpn = true }, icon = Icons.Shield)
                Pill(tr(R.string.setup_m3u), { app.showLists = true })
            }
            val note = error ?: if (server.trim().startsWith("http://", true)) {
                tr(R.string.setup_no_https)
            } else null
            Box(Modifier.height(60.dp)) { note?.let { Txt(it, size = 13.sp, height = 18.sp, color = if (error != null) Paper else Dim, lines = 3) } }
        }
    }
}

/** Von welcher Unterseite man zurueckkehrt, dorthin geht der Fokus. */
private class SettingsMemory {
    var opened: Screen? = null
}

@Composable
fun SettingsScreen(app: Ui) {
    val lib = app.library
    val account by lib.account.collectAsState()
    val list by lib.lists.state.collectAsState()
    val sync by lib.sync.collectAsState()
    val version by lib.version.collectAsState()
    val counts by produceState(emptyMap<Int, Int>(), version, sync) { value = lib.dao.counts().associate { it.kind to it.count } }
    var key by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(lib.prefs.tmdbKey != null) }
    var note by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val update = remember { FocusRequester() }
    val categories = remember { FocusRequester() }
    val lists = remember { FocusRequester() }
    val own = remember { FocusRequester() }
    val people = remember { FocusRequester() }
    val look = remember { FocusRequester() }
    var rate by remember { mutableStateOf(lib.prefs.matchRate) }
    val memory = app.memory { SettingsMemory() }
    LaunchedEffect(Unit) {
        if (app.claimFocus()) when (memory.opened) {
            Screen.Update -> update
            Screen.Categories -> categories
            Screen.Lists -> lists
            Screen.OwnSetup -> own
            Screen.ProfileSetup -> people
            Screen.Skins -> look
            else -> first
        }.requestFocus()
        memory.opened = null
    }
    fun visit(screen: Screen) {
        memory.opened = screen
        app.open(screen)
    }

    fun saveKey(value: String) {
        scope.launch {
            note = tr(R.string.key_checking)
            note = try {
                if (lib.setTmdbKey(value)) {
                    hasKey = value.isNotBlank()
                    key = ""
                    if (hasKey) tr(R.string.key_saved) else tr(R.string.key_removed)
                } else tr(R.string.key_refused)
            } catch (e: IOException) {
                tr(R.string.tmdb_down)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = Rail + 12.dp, top = 28.dp, end = Edge, bottom = 28.dp),
        Arrangement.spacedBy(20.dp),
    ) {
        Txt(tr(R.string.settings), size = 24.sp, weight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) { Section(tr(R.string.source), Modifier.weight(1f)) {
            val a = account
            val parts = listOfNotNull(
                a?.base?.host ?: list.m3u?.let { it.host + "  ·  M3U" },
                a?.let { if (it.encrypted) tr(R.string.encrypted) else tr(R.string.unencrypted) },
                lib.prefs.expires?.let { tr(R.string.valid_until, Language.date(it)) },
            )
            Txt(parts.joinToString("  ·  "), color = Dim)
            val state = when (val s = sync) {
                is SyncState.Running -> s.step
                is SyncState.Failed -> s.message
                SyncState.Idle -> tr(R.string.counts, counts[MOVIE] ?: 0, counts[SERIES] ?: 0, counts[LIVE] ?: 0)
            }
            Txt(if (confirm) tr(R.string.sign_out_text) else state, color = if (confirm) Paper else Dim, lines = 2)
            Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.refresh_now), { lib.refresh() }, Modifier.focusRequester(first), Icons.Restart)
                Pill(tr(R.string.categories), { visit(Screen.Categories) }, Modifier.focusRequester(categories))
                Pill(tr(R.string.lists), { visit(Screen.Lists) }, Modifier.focusRequester(lists))
                Pill(if (confirm) tr(R.string.sign_out_sure) else tr(R.string.sign_out), {
                    if (confirm) app.background.launch {
                        confirm = false
                        lib.signOut()
                        app.reset()
                    } else confirm = true
                })
            }
        }
        Section("Scart", Modifier.width(210.dp)) {
            Txt(tr(R.string.version_is, app.updater.installed.name), color = Dim)
            val online by app.updater.online.collectAsState()
            val new = (online as? Updater.Online.Available)?.release
            Txt(new?.let { tr(R.string.version_ready, it.name) } ?: tr(R.string.updates_check), color = if (new != null) Paper else Dim)
            Pill(tr(R.string.update), { visit(Screen.Update) }, Modifier.padding(top = 4.dp).focusRequester(update))
        } }
        Section(tr(R.string.general)) {
            Txt(
                tr(R.string.rate_text),
                Modifier.width(560.dp), color = Dim, lines = 2, height = 20.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(tr(R.string.rate_match, if (rate) tr(R.string.on) else tr(R.string.off)), {
                    rate = !rate
                    lib.prefs.matchRate = rate
                })
                Pill(tr(R.string.own_media), { visit(Screen.OwnSetup) }, Modifier.focusRequester(own), Icons.Folder)
                val language = lib.prefs.language
                Pill(tr(R.string.language_is, Language.all.toMap()[language] ?: tr(R.string.language_device)), {
                    val choices = listOf(null) + Language.all.map { it.first }
                    app.speak(choices[(choices.indexOf(language) + 1) % choices.size])
                }, icon = Icons.Globe)
                Pill(tr(R.string.profiles), { visit(Screen.ProfileSetup) }, Modifier.focusRequester(people), Icons.Person)
                Pill(tr(R.string.skins), { visit(Screen.Skins) }, Modifier.focusRequester(look), Icons.Look)
            }
        }
        Section(tr(R.string.tmdb_title)) {
            Txt(
                tr(R.string.tmdb_text),
                Modifier.width(560.dp), color = Dim, lines = 3, height = 20.sp,
            )
            if (hasKey) Pill(tr(R.string.key_remove), { saveKey("") })
            else Row(Modifier.width(560.dp), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
                Box(Modifier.weight(1f)) {
                    Field(tr(R.string.tmdb_key), key, { key = it }, last = true, onDone = { if (key.isNotBlank()) saveKey(key) })
                }
                Pill(tr(R.string.save), { if (key.isNotBlank()) saveKey(key) })
            }
            note?.let { Txt(it, color = Paper) }
        }
        Txt(
            "This product uses the TMDB API but is not endorsed or certified by TMDB.  ·  IP Geolocation by DB-IP (db-ip.com)",
            size = 11.sp, color = Faded,
        )
        Txt("Free software under GPL 3.0. Source and licenses: github.com/HeadSwitch/scart", size = 11.sp, color = Faded)
    }
}

@Composable
private fun Section(name: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Txt(name, size = 15.sp, weight = FontWeight.SemiBold)
    content()
}

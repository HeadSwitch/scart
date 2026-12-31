package de.scart.tv.ui

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.Account
import de.scart.tv.data.LIVE
import de.scart.tv.data.MOVIE
import de.scart.tv.data.SERIES
import de.scart.tv.data.SourceException
import de.scart.tv.data.Storage
import de.scart.tv.data.SyncState
import de.scart.tv.msg
import de.scart.tv.net.Pairing
import de.scart.tv.tr
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Die Schritte beim ersten Start. [part] zaehlt fuer den Fortschritt, Unterseiten gehoeren zum selben Teil. */
enum class WelcomeStep(val part: Int) { Hello(0), Vpn(1), Source(2), Login(2), Pictures(3), Own(4), Storage(4), Done(5) }

/** Wo man gerade ist und was schon getippt wurde. Ueberlebt den Abstecher auf die VPN-Seite. */
@Stable
class Welcome {
    /** null, sobald alles eingerichtet ist. */
    var step by mutableStateOf<WelcomeStep?>(null)
        private set
    var forward by mutableStateOf(true)
        private set
    var server by mutableStateOf("")
    var user by mutableStateOf("")
    var pass by mutableStateOf("")
    /** Was im Schritt [WelcomeStep.Storage] verbunden wird. */
    var service by mutableStateOf(Service.TorBox)
    /** Offene Seite fuers Handy, solange der QR-Code zu sehen ist. */
    var pairing by mutableStateOf<Pairing?>(null)
    /** Der eigene Speicher ist die einzige Quelle, der Schritt dazu kommt dann nicht noch einmal. */
    var onlyOwn by mutableStateOf(false)

    fun go(to: WelcomeStep) {
        forward = to >= (step ?: WelcomeStep.Hello)
        // Zugangsdaten nur so lange behalten, wie ihre Seite sie braucht.
        if (to != WelcomeStep.Login && to != WelcomeStep.Storage) { server = ""; user = ""; pass = "" }
        step = to
    }

    /** Eine Quelle ist da. */
    fun connected() {
        if (step == WelcomeStep.Source || step == WelcomeStep.Login || step == WelcomeStep.Storage) go(WelcomeStep.Pictures)
    }

    /** false auf der ersten Seite, dort verlaesst "Zurueck" die App. */
    fun back(source: Boolean): Boolean {
        go(when (step) {
            WelcomeStep.Vpn -> WelcomeStep.Hello
            WelcomeStep.Source -> WelcomeStep.Vpn
            WelcomeStep.Login -> WelcomeStep.Source
            WelcomeStep.Storage -> if (source) WelcomeStep.Own else WelcomeStep.Source
            WelcomeStep.Own -> WelcomeStep.Pictures
            WelcomeStep.Done -> if (onlyOwn) WelcomeStep.Pictures else WelcomeStep.Own
            else -> return false
        })
        return true
    }

    fun finish() {
        go(WelcomeStep.Hello)
        step = null
        onlyOwn = false
    }
}

@Composable
fun WelcomeScreen(app: Ui, source: Boolean) {
    val w = app.welcome
    val step = w.step ?: return
    BackHandler(step != WelcomeStep.Hello && step != WelcomeStep.Pictures) { w.back(source) }
    // Hinter eine Quelle fuehrt kein Weg zurueck, abmelden kann man sich in den Einstellungen.
    BackHandler(step == WelcomeStep.Pictures) {}
    Box(Modifier.fillMaxSize()) {
        Light(step)
        if (step != WelcomeStep.Hello) Parts(step.part)
        key(step) {
            Box(Modifier.fillMaxSize().turn(w.forward)) {
                when (step) {
                    WelcomeStep.Hello -> Hello(app)
                    WelcomeStep.Vpn -> VpnStep(app)
                    WelcomeStep.Source -> SourceStep(app)
                    WelcomeStep.Login -> LoginStep(app)
                    WelcomeStep.Pictures -> PicturesStep(app)
                    WelcomeStep.Own -> OwnStep(app)
                    WelcomeStep.Storage -> StorageStep(app, source)
                    WelcomeStep.Done -> DoneStep(app)
                }
            }
        }
    }
}

/** Vorwaerts kommt die neue Seite von rechts, zurueck von links. Bedienen laesst sie sich sofort. */
@Composable
private fun Modifier.turn(forward: Boolean): Modifier {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(260, easing = Swift)) }
    return graphicsLayer {
        alpha = p.value
        translationX = (1 - p.value) * 28.dp.toPx() * if (forward) 1 else -1
    }
}

private val Warm = Color(0xFFD67A3A)
private val Cool = Color(0xFF1E8096)
private val Glow = Color(0xFFFAE2BE)

/** Das Licht des Fernsehers im dunklen Raum, wie auf der Kachel der App. Mit jedem Schritt wandert es ein Stueck weiter. */
@Composable
private fun Light(step: WelcomeStep) {
    val on = remember { Animatable(0f) }
    LaunchedEffect(Unit) { on.animateTo(1f, tween(1400, delayMillis = 350, easing = FastOutSlowInEasing)) }
    val at by animateFloatAsState(step.part / 5f, tween(900, easing = FastOutSlowInEasing), label = "licht")
    // Auf der Begruessung hell, danach leiser: Dort wird gelesen.
    val strength by animateFloatAsState(if (step == WelcomeStep.Hello || step == WelcomeStep.Done) .8f else .42f, tween(900, easing = FastOutSlowInEasing), label = "staerke")
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val move = (at - .5f) * w * .3f
        spot(Warm, Offset(w * .2f + move, h * 1.16f), w * .5f, .62f, on.value * strength)
        spot(Cool, Offset(w * .84f + move, h * 1.14f), w * .56f, .7f, on.value * strength)
        spot(Glow, Offset(w * .52f + move, h * 1.2f), w * .34f, .5f, on.value * strength * .8f)
    }
}

private fun DrawScope.spot(color: Color, at: Offset, radius: Float, flat: Float, alpha: Float) {
    // Weich auslaufend statt linear, sonst sieht man den Rand.
    val stops = Array(9) { i -> (i / 8f).let { t -> t to color.copy(alpha = alpha * (1 - t) * (1 - t) * (1 + 2 * t)) } }
    scale(1f, flat, at) { drawCircle(Brush.radialGradient(*stops, center = at, radius = radius), radius, at) }
}

@Composable
private fun Parts(part: Int) = Row(
    Modifier.padding(start = 92.dp, top = 44.dp).semantics { contentDescription = tr(R.string.welcome_part, part, 5) }, Arrangement.spacedBy(6.dp),
) {
    for (i in 1..5) {
        val lit by animateFloatAsState(if (i <= part) 1f else .16f, tween(300), label = "teil")
        Box(Modifier.size(34.dp, 3.dp).graphicsLayer { alpha = lit }.clip(RoundedCornerShape(2.dp)).background(Paper))
    }
}

private fun outline() = Path().apply {
    moveTo(2f, 2f); lineTo(204f, 2f); lineTo(238f, 36f); lineTo(238f, 98f); lineTo(2f, 98f); close()
}

/** Der Stecker zeichnet sich einmal selbst, dann erscheint der Name darin. */
@Composable
private fun Plug(modifier: Modifier = Modifier) {
    val draw = remember { Animatable(0f) }
    LaunchedEffect(Unit) { draw.animateTo(1f, tween(1000, easing = FastOutSlowInEasing)) }
    val line = remember { PathMeasure().apply { setPath(outline(), false) } }
    val part = remember { Path() }
    val strokes = remember { PathParser().parsePathString("M76,66h-18a12,12 0,0 0,0 24h6a12,12 0,0 1,0 24h-18M126,66h-10a24,24 0,0 0,0 48h10M196,118.5v-52.5h16a13,13 0,0 1,0 26h-16M238,66h36M256,66v52.5").toPath() }
    val fills = remember {
        PathParser().parsePathString("M137,118.5L155.5,61.5h9L183,118.5h-9.6l-4.2,-13h-18.4l-4.2,13zM153.7,96.5h12.6L160,77.2zM206,94h10.5L233,118.5h-10.5z").toPath()
            .apply { fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd }
    }
    Canvas(modifier.size(192.dp, 80.dp).semantics { contentDescription = "Scart" }) {
        val k = size.width / 240f
        withTransform({ scale(k, k, Offset.Zero) }) {
            part.reset()
            // Fertig gezeichnet die geschlossene Form, sonst bliebe an der ersten Ecke eine Kerbe.
            if (draw.value < 1f) line.getSegment(0f, line.length * draw.value, part, true) else part.addPath(outline())
            drawPath(part, Paper, style = Stroke(3f, join = StrokeJoin.Round))
        }
        val shown = ((draw.value - .55f) / .45f).coerceIn(0f, 1f)
        val s = size.width * .66f / 232.5f
        withTransform({
            translate(center.x - 157.75f * s, center.y - 90f * s)
            scale(s, s, Offset.Zero)
        }) {
            drawPath(strokes, Paper.copy(alpha = shown), style = Stroke(9f))
            drawPath(fills, Paper.copy(alpha = shown))
        }
    }
}

@Composable
private fun Hello(app: Ui) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(Modifier.fillMaxSize().padding(start = 92.dp, bottom = 24.dp), Arrangement.Center) {
        Plug()
        Txt(tr(R.string.welcome_hello), Modifier.padding(top = 34.dp), size = 58.sp, weight = FontWeight.Bold)
        Txt(tr(R.string.welcome_text), Modifier.padding(top = 8.dp).width(470.dp), size = 18.sp, height = 27.sp, color = Soft, lines = 3)
        Row(Modifier.padding(top = 30.dp).focusGroup(), Arrangement.spacedBy(10.dp)) {
            Pill(tr(R.string.welcome_start), { app.welcome.go(WelcomeStep.Vpn) }, Modifier.focusRequester(first))
            // Steht in der jeweils anderen Sprache da, damit man ihn auch dann findet, wenn man diese hier nicht versteht.
            val other = Language.all.first { it.first != Language.code }
            Pill(other.second, { app.speak(other.first) }, icon = Icons.Globe)
        }
    }
}

/** Links die Frage, rechts die Antworten. */
@Composable
private fun Page(title: String, text: String, note: String? = null, content: @Composable () -> Unit) = Row(
    Modifier.fillMaxSize().padding(start = 92.dp, end = 60.dp, top = 24.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
) {
    Column(Modifier.width(320.dp), Arrangement.spacedBy(14.dp)) {
        Txt(title, size = 34.sp, height = 40.sp, weight = FontWeight.Bold, lines = 3)
        Txt(text, size = 16.sp, height = 24.sp, color = Soft, lines = 7)
        if (note != null) Txt(note, size = 13.sp, height = 19.sp, color = Dim, lines = 5)
    }
    Column(Modifier.width(430.dp).focusGroup(), Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun Choice(title: String, text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) =
    Target(onClick, modifier.fillMaxWidth().height(66.dp).semantics { contentDescription = title }) { focused ->
        val fg = if (focused) Ink else Paper
        Row(
            Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(if (focused) Accent else Color.White.copy(alpha = .08f)).padding(horizontal = 18.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            Icon(icon, 22.dp, fg)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Txt(title, size = 16.sp, weight = FontWeight.Medium, color = fg)
                Txt(text, size = 13.sp, color = if (focused) Ink.copy(alpha = .72f) else Dim)
            }
            Icon(Icons.Arrow, 16.dp, if (focused) Ink else Dim)
        }
    }

@Composable
private fun VpnStep(app: Ui) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    val guard by app.vpn.guard.state.collectAsState()
    Page(tr(if (guard.linked) R.string.welcome_vpn_runs else R.string.welcome_vpn), tr(if (guard.linked) R.string.welcome_vpn_runs_text else R.string.welcome_vpn_text)) {
        val next = { app.welcome.go(WelcomeStep.Source) }
        if (guard.linked) {
            Choice(tr(R.string.welcome_next), tr(R.string.welcome_vpn_on_text), Icons.ShieldCheck, next, Modifier.focusRequester(first))
            Choice(tr(R.string.welcome_vpn_change), tr(R.string.welcome_vpn_change_text), Icons.Settings, { app.showVpn = true })
        } else {
            Choice(tr(R.string.vpn_setup), tr(R.string.welcome_vpn_yes_text), Icons.Shield, { app.showVpn = true }, Modifier.focusRequester(first))
            Choice(tr(R.string.welcome_vpn_no), tr(R.string.welcome_later), Icons.ShieldOff, next)
        }
    }
}

@Composable
private fun SourceStep(app: Ui) {
    val w = app.welcome
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Page(tr(R.string.welcome_source), tr(R.string.welcome_source_text), tr(R.string.welcome_source_note)) {
        Choice(tr(R.string.welcome_login), tr(R.string.welcome_login_text), Icons.Person, { w.go(WelcomeStep.Login) }, Modifier.focusRequester(first))
        Choice(tr(R.string.welcome_m3u), tr(R.string.welcome_m3u_text), Icons.Live, { app.showLists = true })
        Choice(tr(R.string.welcome_only_own), tr(R.string.welcome_only_own_text), Icons.Folder, { w.onlyOwn = true; w.go(WelcomeStep.Storage) })
    }
}

/**
 * Ein beschriftetes Feld. Es ist erst nur eine Zeile, die man ansteuert: Die Tastatur von Fire TV verdeckt fast alles, deshalb
 * geht sie erst auf OK auf. Danach steht das Getippte lesbar da, und die naechste Zeile ist angesteuert.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Entry(
    label: String, value: String, onChange: (String) -> Unit, hint: String, me: FocusRequester, next: FocusRequester,
    secret: Boolean = false, address: Boolean = false,
) {
    var typing by remember { mutableStateOf(false) }
    /** Wohin der Fokus nach dem Tippen geht. */
    var after by remember { mutableStateOf<FocusRequester?>(null) }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(typing) {
        if (typing) {
            field.requestFocus()
            keyboard?.show()
        } else {
            after?.let { runCatching { it.requestFocus() } }
            after = null
        }
    }
    fun close(to: FocusRequester) {
        keyboard?.hide()
        after = to
        typing = false
    }
    val back = { e: KeyEvent ->
        if (e.key == Key.Back) {
            if (e.type == KeyEventType.KeyUp) close(me)
            true
        } else false
    }
    @Composable fun Line(lit: Boolean, content: @Composable () -> Unit) = Row(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = if (lit) .16f else .08f))
            .border(2.dp, if (lit) Accent else Color.Transparent, RoundedCornerShape(14.dp)).padding(horizontal = 18.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(label, size = 12.sp, color = if (lit) Soft else Dim)
            content()
        }
        if (value.isNotBlank() && !typing) Icon(Icons.Check, 16.dp, Dim)
    }
    if (typing) InterceptPlatformTextInput({ request, session ->
        // Die Tastatur bekommt gesagt, worum es geht, und kann es ueber ihrer Zeile anzeigen.
        session.startInputMethod(object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                request.createInputConnection(outAttributes).also {
                    outAttributes.label = label
                    outAttributes.hintText = if (address) hint else null
                }
        })
    }) {
        Line(true) {
            BasicTextField(
                value, { onChange(it.replace('\n', ' ')) },
                Modifier.fillMaxWidth().testTag(label).focusRequester(field).onPreInterceptKeyBeforeSoftKeyboard(back).onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionDown || e.key == Key.DirectionUp) {
                        if (e.type == KeyEventType.KeyDown) close(if (e.key == Key.DirectionDown) next else me)
                        true
                    } else back(e)
                },
                singleLine = true, textStyle = TextStyle(color = Paper, fontSize = 17.sp, fontWeight = FontWeight.Medium), cursorBrush = SolidColor(Paper),
                keyboardOptions = KeyboardOptions(
                    KeyboardCapitalization.None, autoCorrectEnabled = false,
                    keyboardType = if (secret) KeyboardType.Password else if (address) KeyboardType.Uri else KeyboardType.Text, imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(onNext = { close(next) }, onDone = { close(next) }),
            )
        }
    } else Target({ typing = true }, Modifier.focusRequester(me).semantics { contentDescription = label }) { focused ->
        Line(focused) {
            // Solange man darauf steht, ist auch das Passwort lesbar: Auf der Fernbedienung vertippt man sich leicht.
            val text = if (secret && !focused) "•".repeat(value.length) else value
            Txt(text.ifEmpty { hint }, size = 17.sp, color = if (value.isEmpty()) Faded else Paper, weight = FontWeight.Medium)
        }
    }
}

/** Meldung unter den Knoepfen. Der Platz ist immer da, damit nichts springt. */
@Composable
private fun Message(error: String?, hint: String? = null) = Box(Modifier.height(40.dp)) {
    (error ?: hint)?.let { Txt(it, size = 13.sp, height = 18.sp, color = if (error != null) Paper else Dim, lines = 2) }
}

/**
 * Eintippen am Handy. [form] ist die Seite dafuer, [take] uebernimmt die Antworten und meldet Fehler als [SourceException], die
 * dann am Handy stehen. Gibt die offene Seite zurueck, solange der QR-Code zu sehen ist.
 */
@Composable
internal fun rememberPhone(app: Ui, form: () -> ByteArray, most: Int = Pairing.MAX, take: suspend (Map<String, String>) -> Unit): Pair<Pairing?, (Boolean) -> Unit> {
    val w = app.welcome
    fun close() {
        val p = w.pairing ?: return
        w.pairing = null
        // Erst kurz danach, das Handy soll seine Antwort noch bekommen.
        app.background.launch {
            delay(800)
            p.close()
        }
    }
    DisposableEffect(Unit) { onDispose(::close) }
    return w.pairing to { on ->
        if (!on) close() else {
            w.pairing?.close()
            w.pairing = app.library.receive(form(), most) { text -> take(text.lines().associate { it.substringBefore('=') to it.substringAfter('=', "").trim() }) }
        }
    }
}

@Composable
internal fun PhoneSteps(pairing: Pairing, title: String, onClose: () -> Unit) = PairingScreen(
    pairing, title, listOf(tr(R.string.welcome_phone_fill) to tr(R.string.welcome_phone_fill_text), tr(R.string.welcome_phone_send) to tr(R.string.welcome_phone_send_text)), onClose,
)

@Composable
private fun LoginStep(app: Ui) {
    val w = app.welcome
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (phoneButton, server, user) = remember { List(3) { FocusRequester() } }
    val (pass, connect) = remember { List(2) { FocusRequester() } }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun connect(at: String, name: String, word: String) {
        val account = Account.parse(at, name, word) ?: throw SourceException(msg(R.string.setup_missing))
        try {
            app.library.connect(account)
        } catch (e: SourceException) {
            throw if ("://" in at) e else SourceException(msg(R.string.setup_try_http, e.text), e)
        }
    }
    val (pairing, phone) = rememberPhone(app, {
        phoneForm(
            context, tr(R.string.welcome_login), tr(R.string.welcome_phone_intro),
            listOf(
                FormField("server", tr(R.string.server_address), tr(R.string.welcome_server_hint), tr(R.string.example_host), "url"),
                FormField("user", tr(R.string.username)), FormField("pass", tr(R.string.password)),
            ),
        )
    }) { connect(it["server"].orEmpty(), it["user"].orEmpty(), it["pass"].orEmpty()) }
    LaunchedEffect(pairing == null) { if (pairing == null) phoneButton.requestFocus() }
    pairing?.let { return PhoneSteps(it, tr(R.string.welcome_login)) { phone(false) } }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                connect(w.server, w.user, w.pass)
            } catch (e: SourceException) {
                error = e.message
            }
            busy = false
        }
    }
    Page(tr(R.string.welcome_login), tr(R.string.welcome_login_help)) {
        Choice(tr(R.string.welcome_phone), tr(R.string.welcome_phone_text), Icons.Phone, { phone(true) }, Modifier.focusRequester(phoneButton))
        Entry(tr(R.string.server_address), w.server, { w.server = it }, tr(R.string.example_host), server, user, address = true)
        Entry(tr(R.string.username), w.user, { w.user = it }, tr(R.string.welcome_press_ok), user, pass)
        Entry(tr(R.string.password), w.pass, { w.pass = it }, tr(R.string.welcome_press_ok), pass, connect, secret = true)
        Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.padding(top = 4.dp).focusRequester(connect))
        Message(error, if (w.server.trim().startsWith("http://", true)) tr(R.string.setup_no_https) else null)
    }
}

@Composable
private fun PicturesStep(app: Ui) {
    val w = app.welcome
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (phoneButton, field, save) = remember { List(3) { FocusRequester() } }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val next = { w.go(if (w.onlyOwn) WelcomeStep.Done else WelcomeStep.Own) }

    suspend fun use(value: String) {
        val good = try {
            app.library.setTmdbKey(value)
        } catch (e: IOException) {
            throw SourceException(msg(R.string.tmdb_down), e)
        }
        if (value.isBlank() || !good) throw SourceException(msg(R.string.key_refused))
        next()
    }
    val (pairing, phone) = rememberPhone(app, {
        phoneForm(
            context, tr(R.string.welcome_pictures), tr(R.string.welcome_key_intro),
            listOf(FormField("key", tr(R.string.tmdb_key), tr(R.string.welcome_key_hint))), tr(R.string.welcome_key_open) to "https://www.themoviedb.org/settings/api",
        )
    }) { use(it["key"].orEmpty()) }
    LaunchedEffect(pairing == null) { if (pairing == null) phoneButton.requestFocus() }
    pairing?.let { return PhoneSteps(it, tr(R.string.welcome_pictures)) { phone(false) } }

    fun submit() {
        if (busy) return
        if (text.isBlank()) return next()
        busy = true
        error = null
        scope.launch {
            try {
                use(text)
            } catch (e: SourceException) {
                error = e.message
            }
            busy = false
        }
    }
    Page(tr(R.string.welcome_pictures), tr(R.string.welcome_pictures_text), tr(R.string.welcome_pictures_note)) {
        Choice(tr(R.string.welcome_phone), tr(R.string.welcome_key_phone_text), Icons.Phone, { phone(true) }, Modifier.focusRequester(phoneButton))
        Entry(tr(R.string.tmdb_key), text, { text = it }, tr(R.string.welcome_press_ok), field, save)
        // Ein Knopf: Ohne Schluessel geht es einfach weiter.
        Pill(if (busy) tr(R.string.checking) else if (text.isBlank()) tr(R.string.welcome_skip) else tr(R.string.save), ::submit, Modifier.padding(top = 4.dp).focusRequester(save))
        Message(error)
    }
}

@Composable
private fun OwnStep(app: Ui) {
    val w = app.welcome
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    val areas = app.library.storages.map { it.state.collectAsState().value }.filter { it.visible }
    Page(tr(R.string.welcome_own), tr(R.string.welcome_own_text)) {
        val done = { w.go(WelcomeStep.Done) }
        val ready = areas.joinToString("  ·  ") { it.account!!.name }
        if (ready.isNotEmpty()) Choice(tr(R.string.welcome_next), ready, Icons.Check, done, Modifier.focusRequester(first))
        else Choice(tr(R.string.welcome_own_no), tr(R.string.welcome_later), Icons.Check, done, Modifier.focusRequester(first))
        val open = { s: Service -> w.service = s; w.go(WelcomeStep.Storage) }
        Choice("TorBox", tr(R.string.welcome_torbox_text), Icons.Folder, { open(Service.TorBox) })
        Choice("Debrid", Service.entries.filter { it.storage == Storage.Debrid }.joinToString(", ") { it.label }, Icons.Cloud, { open(Service.RealDebrid) })
        Choice("WebDAV", tr(R.string.welcome_webdav_text), Icons.Folder, { open(Service.WebDav) })
        Choice(tr(R.string.server), "Jellyfin, Emby, Plex", Icons.Server, { open(Service.Jellyfin) })
    }
}

@Composable
private fun StorageStep(app: Ui, source: Boolean) {
    val w = app.welcome
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (kind, phoneButton, server) = remember { List(3) { FocusRequester() } }
    val (user, pass, connect) = remember { List(3) { FocusRequester() } }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val service = w.service

    suspend fun connect(at: String, who: String, word: String) {
        service.join(app.library, at, who, word)
        // War es die erste Quelle, geht es von selbst mit den Bildern weiter.
        if (source) w.go(WelcomeStep.Done)
    }
    val (pairing, phone) = rememberPhone(app, {
        service.form(context)
    }) { connect(it["server"].orEmpty(), it["user"].orEmpty(), it["pass"].orEmpty()) }
    var plex by remember { mutableStateOf(false) }
    LaunchedEffect(pairing == null, plex) { if (pairing == null && !plex) phoneButton.requestFocus() }
    if (plex) return PlexScreen(app.library.server, { if (source) w.go(WelcomeStep.Done) }) { plex = false }
    pairing?.let { return PhoneSteps(it, service.label) { phone(false) } }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                connect(w.server, w.user, w.pass)
            } catch (e: SourceException) {
                error = e.message
            }
            busy = false
        }
    }
    Page(tr(R.string.welcome_own), service.help) {
        // Passt nicht in eine Zeile.
        FlowRow(Modifier.focusRestorer(kind).focusGroup(), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(8.dp)) {
            for (s in Service.entries) Pill(
                s.label, { w.service = s; error = null }, if (s == service) Modifier.focusRequester(kind) else Modifier, selected = s == service,
            )
        }
        if (service == Service.Plex) return@Page Choice(tr(R.string.plex_start), tr(R.string.plex_start_text), Icons.Phone, { plex = true }, Modifier.focusRequester(phoneButton))
        Choice(tr(R.string.welcome_phone), tr(R.string.welcome_phone_text), Icons.Phone, { phone(true) }, Modifier.focusRequester(phoneButton))
        if (!service.fixed) Entry(tr(R.string.address), w.server, { w.server = it }, service.example, server, user, address = true)
        val second = service.passLabel
        Entry(service.userLabel, w.user, { w.user = it }, tr(R.string.welcome_press_ok), user, if (second != null) pass else connect)
        if (second != null) Entry(second, w.pass, { w.pass = it }, tr(R.string.welcome_press_ok), pass, connect, secret = true)
        Pill(if (busy) tr(R.string.checking) else tr(R.string.connect), ::submit, Modifier.padding(top = 2.dp).focusRequester(connect))
        Message(error, if (!service.fixed && w.server.trim().startsWith("http://", true)) tr(R.string.own_no_https) else null)
    }
}

/** Waehrend der Schritte davor hat Scart schon geladen. Warten muss hier niemand. */
@Composable
private fun DoneStep(app: Ui) {
    val lib = app.library
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    val sync by lib.sync.collectAsState()
    val list by lib.lists.sync.collectAsState()
    val areas = lib.storages.map { it.sync.collectAsState().value }
    val version by lib.version.collectAsState()
    val mine = lib.storages.map { it.version.collectAsState().value }
    val counts by produceState(emptyMap<Int, Int>(), version, mine, sync) { value = lib.dao.counts().associate { it.kind to it.count } }
    val running = (listOf(sync, list) + areas).firstNotNullOfOrNull { it as? SyncState.Running }
    val failed = (listOf(sync, list) + areas).firstNotNullOfOrNull { it as? SyncState.Failed }
    Column(Modifier.fillMaxSize().padding(start = 92.dp, top = 24.dp), Arrangement.Center) {
        Txt(tr(R.string.welcome_done), size = 48.sp, weight = FontWeight.Bold)
        Txt(tr(if (running != null) R.string.welcome_loading else R.string.welcome_done_text), Modifier.padding(top = 8.dp).width(520.dp), size = 18.sp, height = 27.sp, color = Soft, lines = 3)
        Box(Modifier.padding(top = 16.dp).height(24.dp)) {
            fun n(source: Int, own: (Storage) -> Int) = (listOf(source) + Storage.entries.map(own)).sumOf { counts[it] ?: 0 }
            Txt(running?.step ?: failed?.message ?: tr(R.string.counts, n(MOVIE) { it.movie }, n(SERIES) { it.series }, counts[LIVE] ?: 0), size = 15.sp, color = Dim)
        }
        Pill(tr(R.string.welcome_go), {
            app.welcome.finish()
            app.reset()
        }, Modifier.padding(top = 26.dp).focusRequester(first))
    }
}

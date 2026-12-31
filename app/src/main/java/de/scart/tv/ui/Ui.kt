package de.scart.tv.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import de.scart.tv.R
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.MOVIE
import de.scart.tv.data.OwnMedia
import de.scart.tv.data.Profile
import de.scart.tv.data.Program
import de.scart.tv.data.SERIES
import de.scart.tv.data.SyncState
import de.scart.tv.data.Title
import de.scart.tv.net.Updater
import de.scart.tv.net.Vpn
import de.scart.tv.tr
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

sealed interface Screen {
    /** Nichts fuer Kinder. */
    val grownUps get() = this in listOf(Settings, Vpn, Update, Categories, Lists, OwnSetup, ProfileSetup, Skins) || this is ProfileEdit || this is Allowed

    /** Geht auch, wenn der Kill-Switch blockiert. */
    val offline get() = grownUps || this == Profiles || this is Play

    data object Home : Screen
    data object Search : Screen
    data object Movies : Screen
    data object Series : Screen
    data object Live : Screen
    data object Guide : Screen
    data object Favorites : Screen
    data object Vpn : Screen
    data object Settings : Screen
    data object Update : Screen
    data object Categories : Screen
    /** Eigene M3U-Liste und Programmdaten. */
    data object Lists : Screen
    data object Own : Screen
    data object Debrid : Screen
    data object Server : Screen
    data object Torrents : Screen
    data object Drive : Screen
    data object OwnSetup : Screen
    data object TorrentSetup : Screen
    data object DriveSetup : Screen
    data object TorrentAdd : Screen
    data object TorrentLeak : Screen
    /** "Wer schaut?" */
    data object Profiles : Screen
    data object ProfileSetup : Screen
    data object Skins : Screen
    data class ProfileEdit(val id: Int) : Screen
    data class Allowed(val id: Int) : Screen
    data class Grid(val kind: Int, val category: String?, val name: String) : Screen
    data class Detail(val key: String) : Screen
    /** [program] ist eine vergangene Sendung des Senders [title]. */
    data class Play(val title: String, val episode: String?, val restart: Boolean, val program: Program? = null) : Screen
}

/**
 * Ansichten mit grossem Bild blenden nur ihren Inhalt ein, und zwar erst, wenn er da ist: Von der Startseite zum Film und zurueck
 * ist es oft dasselbe Bild, das sonst blinken wuerde. Im Player laeuft Video, dort blendet nichts.
 */
private val Screen.arrives get() = this is Screen.Play || this is Screen.Detail ||
    this in listOf(Screen.Home, Screen.Movies, Screen.Series, Screen.Live, Screen.Own, Screen.Debrid, Screen.Server, Screen.Torrents, Screen.Drive)

/** Wie weit das Menue offen ist, 0 bis 1. */
val LocalSlide = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** Ein Eintrag im Verlauf samt dem, was seine Ansicht sich merken will. */
class Place(val screen: Screen) {
    var memory: Any? = null
}

/** Zustand der Oberflaeche: Verlauf, Fokusvergabe und Zugriff auf die Bibliothek. */
@Stable
class Ui(
    val library: Library,
    /** Lebt laenger als eine Ansicht, damit der letzte Stand beim Verlassen noch gespeichert wird. */
    val background: CoroutineScope,
    val vpn: Vpn,
    val updater: Updater,
    val newPlayer: (Context) -> Player,
) {
    val places = mutableStateListOf(Place(Screen.Home))
    val place get() = places.last()
    val menu = FocusRequester()
    private var focusOwed = true
    /** Die Schritte beim ersten Start. */
    val welcome = Welcome()
    /** VPN-Einstellungen vor der ersten Anmeldung, wenn es noch kein Menue gibt. */
    var showVpn by mutableStateOf(false)
    /** Ebenso die Eingabe einer M3U-Liste. */
    var showLists by mutableStateOf(false)
    val lastFocus = LastFocus()
    var menuOpen by mutableStateOf(false)
    /** Was gerade gross im Hintergrund steht. Die Seite dazu uebernimmt das Bild, bis ihre eigenen Angaben da sind. */
    var shown: Facts? = null
    /** Der Bereich neben dem Menue. */
    val content = FocusRequester()

    fun open(screen: Screen) {
        focusOwed = true
        places += Place(screen)
    }

    /** Sender laufen sofort, Filme und Serien zeigen erst ihre Seite. */
    fun open(title: Title) = open(if (title.kind == LIVE) Screen.Play(title.key, null, restart = false) else Screen.Detail(title.key))

    /** Wechsel ueber das Menue: Der Verlauf beginnt neu. */
    fun switch(screen: Screen) {
        focusOwed = true
        val keep = places.first().takeIf { it.screen == Screen.Home }
        places.clear()
        places += if (screen == Screen.Home && keep != null) keep else Place(screen)
    }

    fun back(): Boolean {
        if (places.size > 1) {
            focusOwed = true
            places.removeAt(places.lastIndex)
            return true
        }
        if (place.screen != Screen.Home) {
            switch(Screen.Home)
            return true
        }
        return false
    }

    /** Erst nach der Auswahl beim Start wahr, wenn es dort etwas zu waehlen gab. */
    var chosen by mutableStateOf(false)

    /** Wechselt das Profil. Nichts vom vorigen bleibt im Verlauf der Ansichten stehen. */
    suspend fun enter(p: Profile) {
        library.profiles.activate(p.id)
        reset()
        chosen = true
    }

    fun reset() {
        places.clear()
        places += Place(Screen.Home)
        focusOwed = true
    }

    /** Wechselt die Sprache, null fuer die des Geraets. Gemerkte Reihen tragen noch alte Namen und werden neu gebaut. */
    fun speak(choice: String?) {
        library.prefs.language = choice
        library.useLanguage()
        places.forEach { if (it !== place) it.memory = null }
    }

    /** Nur das erste passende Element einer neuen Ansicht bekommt den Fokus. */
    fun claimFocus(): Boolean = focusOwed.also { focusOwed = false }

    fun oweFocus() {
        focusOwed = true
    }

    fun focusMenu() {
        focusOwed = false
        runCatching { menu.requestFocus() }
    }

    @Composable
    inline fun <reified T : Any> memory(crossinline create: () -> T): T {
        val p = remember { place }
        return remember { (p.memory as? T) ?: create().also { p.memory = it } }
    }
}

private class MenuItem(val screen: Screen, private val nameId: Int?, val icon: ImageVector) {
    /** Ohne eigenen Text ist es ein Speicher, der heisst wie der verbundene Dienst. */
    fun name(library: Library) = nameId?.let { tr(it) } ?: library.behind(screen)!!.let { it.storage.title(it.state.value) }
}

/** Der Speicher hinter einem Bereich, null bei allen anderen Ansichten. */
private fun Library.behind(screen: Screen): OwnMedia? = storages.find { it.storage.screen == screen }

private val MENU = listOf(
    MenuItem(Screen.Home, R.string.menu_home, Icons.Home),
    MenuItem(Screen.Search, R.string.menu_search, Icons.Search),
    MenuItem(Screen.Movies, R.string.movies, Icons.Movies),
    MenuItem(Screen.Series, R.string.series, Icons.Series),
    MenuItem(Screen.Live, R.string.live_tv, Icons.Live),
    MenuItem(Screen.Own, R.string.own_media, Icons.Folder),
    MenuItem(Screen.Debrid, null, Icons.Cloud),
    MenuItem(Screen.Server, null, Icons.Server),
    MenuItem(Screen.Torrents, null, Icons.Swarm),
    MenuItem(Screen.Drive, null, Icons.Save),
    MenuItem(Screen.Favorites, R.string.favorites, Icons.Heart),
    MenuItem(Screen.Profiles, R.string.profiles, Icons.Person),
    MenuItem(Screen.Vpn, R.string.vpn, Icons.Shield),
    MenuItem(Screen.Settings, R.string.settings, Icons.Settings),
)

/** Der untere Block im Menue. */
private val LOWER = listOf(Screen.Profiles, Screen.Vpn, Screen.Settings)

@Composable
fun ScartRoot(app: Ui) {
    val account by app.library.account.collectAsState()
    remember { Skins.load(app.library.prefs) }
    Box(Modifier.fillMaxSize().background(Ink)) {
        // Beim Schauen und davor soll nichts ablenken.
        if (app.place.screen !is Screen.Play) Ambient()
        val guard by app.vpn.guard.state.collectAsState()
        val lists by app.library.lists.state.collectAsState()
        val areas = app.library.storages.filter { it.state.collectAsState().value.visible }
        // Eine M3U-Liste oder ein eigener Speicher allein reicht auch.
        val onlyOwn = account == null && lists.m3u == null
        val source = !onlyOwn || areas.isNotEmpty()
        LaunchedEffect(source) {
            if (!source) app.welcome.go(WelcomeStep.Hello) else {
                app.showLists = false
                app.welcome.connected()
            }
        }
        if (!source || app.welcome.step != null) {
            BackHandler(app.showVpn || app.showLists) { app.showVpn = false; app.showLists = false }
            return@Box when {
                app.showVpn -> VpnScreen(app) { app.showVpn = false }
                app.showLists -> ListsScreen(app) { app.showLists = false }
                else -> WelcomeScreen(app, source)
            }
        }
        // Ohne Anbieter waere die Startseite leer, dann beginnt es bei den eigenen Dateien.
        LaunchedEffect(onlyOwn) { if (onlyOwn && app.place.screen == Screen.Home) areas.firstOrNull()?.let { app.switch(it.storage.screen) } }
        // Solange unbekannt ist, wer schaut, bleibt der Schirm leer.
        val all = remember { app.library.profiles.all }.collectAsState(null).value ?: return@Box
        val me = all.find { it.active } ?: all.first()
        if (!app.chosen) {
            if (all.size > 1 || me.pin != null) return@Box ProfileChooser(app, all, start = true)
            SideEffect { app.chosen = true }
        }
        BackHandler(app.places.size > 1 || app.place.screen != Screen.Home) { app.back() }
        val place = app.place
        if (me.kids && place.screen.grownUps) {
            SideEffect { app.reset() }
            return@Box
        }
        val allowed by remember(me.id) { app.library.dao.allowed(me.id) }.collectAsState(emptyList())
        // Ohne VPN laeuft bei scharfem Kill-Switch nichts. Dann lieber gleich zeigen, woran es liegt.
        // Die VPN-Seite selbst bleibt stehen, sonst springt beim Umschalten der Fokus weg.
        val held = guard.blocked && !place.screen.offline
        LaunchedEffect(guard.blocked) { if (!guard.blocked) {
            app.library.refreshIfOld()
            app.library.storages.forEach { it.refreshIfOld() }
            app.updater.checkIfOld()
        } }
        val hasMenu = held || place.screen !is Screen.Detail && place.screen !is Screen.Play && place.screen != Screen.Guide
        val slide = animateFloatAsState(if (app.menuOpen && hasMenu) 1f else 0f, tween(240, easing = FastOutSlowInEasing), label = "menu")
        // Titel und Reihen machen dem offenen Menue Platz, statt verdeckt zu werden.
        Box(
            Modifier.fillMaxSize().graphicsLayer { translationX = MenuShift.toPx() * slide.value },
        ) { CompositionLocalProvider(LocalSlide provides slide, LocalProfile provides me) { if (held) {
            DisposableEffect(Unit) { onDispose { app.oweFocus() } }
            if (me.kids) KidsBlocked(app) else VpnScreen(app)
        } else key(place) { CompositionLocalProvider(LocalLastFocus provides app.lastFocus) { Box(Modifier.fillMaxSize().then(if (place.screen.arrives) Modifier else Modifier.arrive()).focusRequester(app.content).focusGroup()) {
            when (val s = place.screen) {
                Screen.Vpn -> VpnScreen(app)
                Screen.Home -> HomeScreen(app)
                Screen.Movies -> KindScreen(app, MOVIE)
                Screen.Series -> KindScreen(app, SERIES)
                Screen.Live -> LiveScreen(app)
                Screen.Guide -> GuideScreen(app)
                Screen.Search -> SearchScreen(app)
                Screen.Favorites -> FavoritesScreen(app)
                Screen.Settings -> SettingsScreen(app)
                Screen.Update -> UpdateScreen(app)
                Screen.Categories -> CategoriesScreen(app)
                Screen.Lists -> ListsScreen(app)
                Screen.Own, Screen.Debrid, Screen.Server, Screen.Torrents, Screen.Drive -> OwnScreen(app, app.library.behind(s)!!)
                Screen.OwnSetup -> OwnSetupScreen(app)
                Screen.TorrentSetup -> TorrentScreen(app)
                Screen.DriveSetup -> DriveScreen(app)
                Screen.TorrentAdd -> TorrentAddScreen(app)
                Screen.TorrentLeak -> LeakScreen(app)
                Screen.Profiles -> ProfileChooser(app, all, start = false)
                Screen.ProfileSetup -> ProfileSetupScreen(app, all)
                Screen.Skins -> SkinsScreen(app)
                is Screen.ProfileEdit -> ProfileEditScreen(app, all, s.id)
                is Screen.Allowed -> AllowedScreen(app, s.id)
                is Screen.Grid -> GridScreen(app, s)
                is Screen.Detail -> DetailScreen(app, s.key)
                is Screen.Play -> PlayerScreen(app, s)
            }
        } } } } }
        if (hasMenu) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val p = slide.value
                    if (p > 0f) {
                        drawRect(Ink.copy(alpha = .3f * p))
                        drawRect(
                            Brush.horizontalGradient(
                                0f to Ink.copy(alpha = .92f * p), .16f to Ink.copy(alpha = .8f * p), .3f to Ink.copy(alpha = .4f * p), .5f to Color.Transparent,
                            ),
                        )
                    }
                },
            )
            SideMenu(app, slide, all.size > 1) { screen -> !me.kids || !screen.grownUps && app.library.behind(screen).let { own -> own == null || allowed.any { it.kind == own.storage.movie } } }
        }
    }
}

/** Wie weit Titel und Reihen fuer das offene Menue nach rechts ruecken. Das Hintergrundbild bleibt stehen. */
val MenuShift = 148.dp
private val MenuWide = 190.dp

/**
 * Kein eigenes Feld, sondern Teil des Bildes: Das Hintergrundbild laeuft durch und wird nach links nur
 * dunkler. Symbole stehen fest, die Namen kommen daneben zum Vorschein.
 */
@Composable
private fun SideMenu(app: Ui, progress: State<Float>, several: Boolean, open: (Screen) -> Boolean) {
    val manager = LocalFocusManager.current
    val sync by app.library.sync.collectAsState()
    val areas = app.library.storages.filter { it.state.collectAsState().value.visible }
    val current = app.places.first().screen
    val guard by app.vpn.guard.state.collectAsState()
    val online by app.updater.online.collectAsState()
    val p = progress.value
    Box(
        Modifier
            .fillMaxHeight()
            .onFocusChanged { app.menuOpen = it.hasFocus }
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionRight || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                runCatching { app.lastFocus.at?.requestFocus() ?: false }.getOrDefault(false) ||
                    runCatching { app.content.requestFocus() }.getOrDefault(false) || manager.moveFocus(FocusDirection.Right)
                true
            }
            .focusProperties { onEnter = { app.menu.requestFocus() } }
            .focusGroup(),
    ) {
        val items = MENU.filter {
            app.library.behind(it.screen).let { own -> own == null || own in areas } && (it.screen != Screen.Profiles || several) && open(it.screen)
        }
        // Mit allen Bereichen wird es in der Hoehe eng, dann ruecken sie etwas zusammen und werden flacher.
        val tall = if (items.size > 12) 34.dp else 40.dp
        Column(Modifier.fillMaxHeight().padding(start = 20.dp), Arrangement.spacedBy(if (items.size > 11) 2.dp else if (items.size > 10) 4.dp else 8.dp, Alignment.CenterVertically)) {
            items.forEach { item ->
                if (item === items.find { it.screen in LOWER }) Spacer(Modifier.height(16.dp))
                val selected = item.screen == current
                Target(
                    { app.switch(item.screen) },
                    (if (selected) Modifier.focusRequester(app.menu) else Modifier)
                        // Nur so breit wie sichtbar: Reicht die Flaeche unter die Poster, fuehrt "Links" nicht mehr hierher.
                        .width(lerp(40.dp, MenuWide, p)).height(tall).semantics { contentDescription = item.name(app.library) },
                ) { focused ->
                    val fg = if (focused || selected) Paper else Color(0xFFB4B4BB)
                    Row(
                        Modifier.fillMaxHeight().clip(RoundedCornerShape(20.dp)).background(
                            when {
                                focused -> Color.White.copy(alpha = .2f)
                                // Offen zeigt schon die helle Schrift, wo man ist.
                                selected -> Color.White.copy(alpha = .12f * (1f - p))
                                else -> Color.Transparent
                            },
                        ).padding(start = 10.dp, end = 10.dp + 8.dp * p),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Auf einen Blick: Haken, solange ein VPN laeuft.
                        Box {
                            Icon(if (item.screen == Screen.Vpn && guard.linked) Icons.ShieldCheck else item.icon, 20.dp, fg)
                            // Ein Punkt an den Einstellungen: Es gibt eine neue Version.
                            if (item.screen == Screen.Settings && online is Updater.Online.Available) Box(
                                Modifier.align(Alignment.TopEnd).offset(3.dp, (-3).dp).size(8.dp).background(Accent, CircleShape),
                            )
                        }
                        if (p > 0f) Txt(
                            item.name(app.library), Modifier.reveal(p).padding(start = 16.dp).alpha(p), size = 16.sp, color = fg,
                            weight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }
        val running = sync as? SyncState.Running
        if (running != null) Txt(
            running.step, Modifier.align(Alignment.BottomStart).padding(start = 30.dp, bottom = 24.dp).alpha(p), size = 11.sp, color = Dim,
        )
    }
}

/**
 * Eine neue Ansicht wird kurz hell, statt hart umzuspringen. Bedienen laesst sie sich sofort.
 */
@Composable
fun Modifier.arrive(): Modifier {
    val light = remember { Animatable(.35f) }
    LaunchedEffect(Unit) { light.animateTo(1f, tween(180, easing = Swift)) }
    return graphicsLayer { alpha = light.value }
}

/** Misst die Schrift in voller Breite und gibt nur einen Teil davon frei, so wird sie nie gequetscht. */
private fun Modifier.reveal(p: Float) = layout { measurable, c ->
    val full = measurable.measure(c.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    layout((full.width * p).roundToInt(), full.height) { full.place(0, 0) }
}

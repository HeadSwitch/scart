package de.scart.tv.ui

import android.app.Activity
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.Copy
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.Playable
import de.scart.tv.data.SourceException
import de.scart.tv.data.Title
import de.scart.tv.data.Voice
import de.scart.tv.data.Watching
import de.scart.tv.net.NoVpnException
import de.scart.tv.net.isHomeBlocked
import de.scart.tv.net.isNoVpn
import de.scart.tv.torrent.TorrentException
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Ablauf ohne Oberflaeche: laden, fortsetzen, Stand sichern, naechste Folge, Fehler. */
@Stable
class Playback(val player: Player, private val library: Library, private val scope: CoroutineScope) {
    var current by mutableStateOf<Playable?>(null)
        private set
    var next by mutableStateOf<Playable?>(null)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var ended by mutableStateOf(false)
        private set
    var tracks by mutableStateOf(Tracks.EMPTY)
        private set

    /** Was der Einschlaf-Timer noch laesst, null ohne Timer. */
    var sleepLeft by mutableStateOf<Long?>(null)
        private set
    /** Schluss nach der laufenden Folge statt nach einer Zeit. */
    var sleepAfter by mutableStateOf(false)
        private set
    /** Gleich ist Schluss. Wer noch wach ist, drueckt irgendeine Taste. */
    val drowsy get() = sleepLeft.let { it != null && it <= DROWSY }

    /** Ziel beim Spulen. Erst wenn die Taste kurz ruht, wird wirklich gesprungen. */
    var target by mutableStateOf<Long?>(null)
        private set
    /** Alle Fassungen des laufenden Titels. */
    var copies by mutableStateOf<List<Copy>>(emptyList())
        private set
    /** Womit dieser Titel zuletzt lief, und ob das fuer den jetzigen Start schon eingestellt ist. */
    private var voice: Voice? = null
    private var voiced = true
    private var steps = 0
    private var retries = 0
    val live get() = current?.live == true
    private val navigation = Mutex()
    private val lifetime = Job(scope.coroutineContext[Job])
    private val session = CoroutineScope(scope.coroutineContext + lifetime)
    private var transition: Job? = null
    private var foreground = true
    private var unavailable = false
    private var zapping: Job? = null
    /** Wo in einer vergangenen Sendung der laufende Stream beginnt. */
    private var skipped = 0L
    /** Haelt fuer den Medienserver eine Wiedergabe zusammen. */
    private var run = ""
    private var told = 0L

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) = read()
        override fun onTracksChanged(tracks: Tracks) {
            if (!voiced && !tracks.isEmpty) {
                voiced = true
                voice?.let { applyVoice(tracks, it) }
            }
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) retries = 0
            if (state == Player.STATE_ENDED) finish()
        }
        override fun onPlayerError(e: PlaybackException) {
            // Kurze Aussetzer sind bei IPTV haeufig: still neu verbinden, bei Sendern oefter.
            val dropped = e.errorCode in 2000..2999 && e.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            val behind = e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            if (retries < (if (live) 3 else 1) && !e.isNoVpn() && e.torrent() == null && (dropped || behind)) {
                retries++
                if (live) player.seekToDefaultPosition()
                player.prepare()
            } else {
                error = message(e)
            }
        }
    }

    init {
        player.addListener(listener)
    }

    /** [from] ist eine feste Stelle, sonst geht es dort weiter, wo zuletzt Schluss war. */
    suspend fun start(what: Playable, restart: Boolean, from: Long? = null) {
        val known = library.progress(what)
        val at = from ?: if (restart || known == null || known.finished) 0 else (known.position - 3000).coerceAtLeast(0)
        if (what.title.kind != LIVE && copies.none { it.title.key == what.title.key }) copies = library.copies(what.title.key)
        next = library.next(what)

        // Die Auswahl der letzten Folge gilt nur fuer deren Spuren. Welche hier passt, zeigt sich erst nach dem Laden.
        voice = if (what.title.kind == LIVE) null else library.voice(what.title)
        val url = try {
            library.url(what)
        } catch (e: SourceException) {
            player.stop()
            current = what
            unavailable = true
            error = e.message
            return
        }
        currentCoroutineContext().ensureActive()
        library.torrents?.keep(url.takeIf(Torrents::handles))
        unavailable = false
        retries = 0
        skipped = 0
        player.setMediaItem(MediaItem.fromUri(url), at)
        val wish = player.trackSelectionParameters.buildUpon().clearOverrides()
        voice?.let { v ->
            v.audio?.let { wish.setPreferredAudioLanguages(it, Language.code) }
            v.textOn?.let { wish.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !it) }
        }
        player.trackSelectionParameters = wish.build()
        // Erst jetzt: Was sich bis hierher meldet, sind noch die Spuren von vorher.
        voiced = false
        current = what
        error = null
        ended = false
        target = null
        run = "${what.key}-${System.nanoTime()}"
        told = 0
        tell(what, at, Watching.Start)
        player.prepare()
        if (foreground) player.play() else player.pause()
    }

    /** Zum Nachbarsender derselben Kategorie. Geladen wird erst, wenn das Blaettern kurz ruht. */
    fun zap(direction: Int) {
        zapping?.cancel()
        transition?.cancel()
        session.launch {
            navigation.withLock {
                val c = current?.takeIf { it.live } ?: return@withLock
                val channel = library.neighbor(c.title, direction) ?: return@withLock
                val to = Playable(channel, null)
                current = to
                error = null
                zapping?.cancel()
                zapping = session.launch {
                    delay(350)
                    start(to, restart = false)
                }
            }
        }
    }

    /** Dieselbe Stelle in einer anderen Fassung. */
    fun switchTo(copy: Copy) {
        val c = current ?: return
        transition?.cancel()
        if (copy.title.key == c.title.key) return
        val at = player.currentPosition.takeIf { it > 0 }
        transition = session.launch {
            val to = try {
                library.inCopy(copy.title, c)
            } catch (e: SourceException) {
                null
            }
            if (to == null) {
                error = tr(R.string.player_no_episode)
                return@launch
            }
            currentCoroutineContext().ensureActive()
            start(to, restart = false, from = at)
            if (!unavailable) library.choose(copy.title)
        }
    }

    /** Die naechste in der Liste, wenn die laufende nicht geht. */
    fun nextCopy() {
        val i = copies.indexOfFirst { it.title.key == current?.title?.key }
        copies.getOrNull((i + 1) % copies.size.coerceAtLeast(1))?.let(::switchTo)
    }

    fun retry() {
        if (unavailable) {
            val c = current ?: return
            transition?.cancel()
            transition = session.launch {
                val fresh = library.dao.title(c.title.key) ?: return@launch
                val to = library.inCopy(fresh, c) ?: return@launch
                start(to, restart = false)
            }
            return
        }
        error = null
        retries = 0
        player.prepare()
        player.play()
    }

    fun playNext() {
        val n = next ?: return
        save(Watching.Stop)
        transition?.cancel()
        transition = session.launch { start(n, restart = false) }
    }

    fun toggle() {
        if (player.playWhenReady) return player.pause()
        // Nach einer Pause wieder dorthin, wo der Sender gerade ist.
        if (live) player.seekToDefaultPosition()
        player.play()
    }

    /** 10 Sekunden je Druck, beim Halten in groesseren Schritten. */
    fun nudge(direction: Int) {
        if (duration <= 0) return
        steps++
        val step = if (steps > 24) 60_000 else if (steps > 8) 30_000 else 10_000
        target = ((target ?: position) + direction * step).coerceIn(0, (duration - 1000).coerceAtLeast(0))
    }

    fun commitSeek() {
        target?.let {
            val program = current?.takeIf { c -> c.program != null }
            if (program == null || it >= skipped && player.duration != C.TIME_UNSET && player.isCurrentMediaItemSeekable) player.seekTo(it - skipped) else {
                // Im Archiv laesst sich oft nicht spulen. Dann beginnt der Stream an der neuen Stelle neu.
                // Nur auf ganze Minuten, deshalb in Richtung des Spulens gerundet: Vorwaerts darf nie zurueckfuehren.
                val minute = if (it > position) (it + MINUTE - 1) / MINUTE else it / MINUTE
                skipped = (minute * MINUTE).coerceAtMost((duration - MINUTE).coerceAtLeast(0))
                try {
                    player.setMediaItem(MediaItem.fromUri(library.url(program, skipped)))
                    player.prepare()
                } catch (e: SourceException) {
                    error = e.message
                }
            }
            position = if (program == null) it else maxOf(skipped, it)
        }
        target = null
        steps = 0
    }

    fun read() {
        position = skipped + player.currentPosition
        // Nur beim Archiv ist die Laenge auch ohne den Stream bekannt.
        duration = current?.program?.let { it.stop - it.start } ?: player.duration.takeIf { it != C.TIME_UNSET } ?: 0
        playing = player.isPlaying
        loading = player.playbackState == Player.STATE_BUFFERING
        tracks = player.currentTracks
    }

    /** Stellt den Einschlaf-Timer, ohne Angaben ist er aus. */
    fun sleep(after: Long? = null, episode: Boolean = false) {
        sleepLeft = after
        sleepAfter = episode
    }

    /** Laesst den Timer um [ms] weiterlaufen. Danach ist die Wiedergabe zu Ende. */
    fun doze(ms: Long) {
        val left = (sleepLeft ?: return) - ms
        sleepLeft = left.coerceAtLeast(0)
        if (left > 0) return
        player.pause()
        ended = true
    }

    fun stopped() {
        foreground = false
        player.pause()
        save(Watching.Stop)
    }

    fun visible() { foreground = true }

    fun save(state: Watching = Watching.Playing) {
        if (unavailable) return
        val c = current ?: return
        val p = player.currentPosition
        val d = player.duration.takeIf { it != C.TIME_UNSET } ?: return
        scope.launch { library.saveProgress(c, p, d) }
        // Dem Server reicht es alle paar Sekunden.
        if (state != Watching.Playing || kotlin.math.abs(p - told) >= 10_000) tell(c, p, state, d)
    }

    private fun tell(what: Playable, position: Long, state: Watching, duration: Long = 0) {
        if (!what.title.served) return
        told = position
        val id = run
        scope.launch { library.report(what, position, duration, state, id) }
    }

    private fun finish() {
        val c = current ?: return
        if (c.live) {
            // Ein Sender hoert nicht auf, da ist nur die Verbindung zu Ende.
            transition?.cancel()
            transition = session.launch {
                delay(1000)
                if (current == c) {
                    player.seekToDefaultPosition()
                    player.prepare()
                }
            }
            return
        }
        val d = player.duration.takeIf { it != C.TIME_UNSET } ?: player.currentPosition
        transition?.cancel()
        transition = session.launch {
            library.saveProgress(c, d, d)
            tell(c, d, Watching.Stop, d)
            val n = if (sleepAfter) null else library.next(c)
            if (n != null) start(n, restart = false) else ended = true
        }
    }

    private fun applyVoice(tracks: Tracks, v: Voice) {
        pickTrack(tracksOf(tracks, C.TRACK_TYPE_AUDIO), v.audio, v.audioLabel)?.takeIf { !it.selected }
            ?.let { show(it.group, it.index, C.TRACK_TYPE_AUDIO) }
        if (v.textOn == true) pickTrack(tracksOf(tracks, C.TRACK_TYPE_TEXT), v.text, v.textLabel)?.takeIf { !it.selected }
            ?.let { show(it.group, it.index, C.TRACK_TYPE_TEXT) }
    }

    /** Vom Nutzer gewaehlt: gilt ab jetzt fuer alle Folgen. */
    fun select(group: Tracks.Group?, track: Int, type: Int) {
        show(group, track, type)
        val title = current?.title ?: return
        val format = group?.getTrackFormat(track)
        val v = voice ?: Voice(title.key)
        val new = if (type == C.TRACK_TYPE_AUDIO) v.copy(audio = format?.language, audioLabel = format?.label)
        else v.copy(textOn = group != null, text = format?.language ?: v.text, textLabel = format?.label ?: v.textLabel)
        voice = new
        scope.launch { library.saveVoice(title, new) }
    }

    private fun show(group: Tracks.Group?, track: Int, type: Int) {
        val b = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, group == null)
        if (group != null) b.addOverride(TrackSelectionOverride(group.mediaTrackGroup, track))
        player.trackSelectionParameters = b.build()
    }

    fun release() {
        lifetime.cancel()
        save(Watching.Stop)
        player.removeListener(listener)
        player.release()
        library.torrents?.keep(null)
    }

    private fun Throwable.torrent() = generateSequence(this) { it.cause }.take(8).firstNotNullOfOrNull { it as? TorrentException }

    private fun Throwable.source() = generateSequence(this) { it.cause }.take(8).firstNotNullOfOrNull { it as? SourceException }

    private fun message(e: PlaybackException) = e.torrent()?.message ?: e.source()?.message ?: if (e.isNoVpn()) tr(R.string.no_vpn) else if (e.isHomeBlocked()) tr(R.string.home_blocked) else when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> tr(if (live) R.string.player_blocked_channel else R.string.player_blocked_title)
        in 2000..2999 -> tr(R.string.player_lost)
        in 4000..4999 -> tr(R.string.player_format)
        else -> tr(if (live) R.string.player_failed_channel else R.string.player_failed_title)
    }
}

private enum class Panel { Audio, Text, Copy, Sleep }

/** So lange vor dem Ende kuendigt der Einschlaf-Timer sich an. */
private const val DROWSY = 30_000L
private const val MINUTE = 60_000L

internal val OK_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(app: Ui, screen: Screen.Play) {
    val context = LocalContext.current
    val pb = remember { Playback(app.newPlayer(context), app.library, app.background) }
    DisposableEffect(Unit) {
        val exo = pb.player as? ExoPlayer
        val match = if (exo != null && context is Activity && app.library.prefs.matchRate) FrameMatcher(context, exo, app.background) else null
        onDispose {
            match?.release()
            pb.release()
        }
    }
    LaunchedEffect(Unit) {
        val title = app.library.dao.title(screen.title)
        val episode = screen.episode?.let { k -> app.library.dao.episodes(screen.title).find { it.key == k } }
        if (title == null || (screen.episode != null && episode == null)) app.back() else pb.start(Playable(title, episode, screen.program), screen.restart)
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) pb.stopped()
            if (e == Lifecycle.Event.ON_START) pb.visible()
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            delay(500)
            pb.read()
            pb.doze(500)
            if (++n % 10 == 0 && pb.playing) pb.save()
        }
    }
    LaunchedEffect(pb.target) {
        if (pb.target != null) {
            delay(450)
            pb.commitSeek()
        }
    }
    LaunchedEffect(pb.ended) { if (pb.ended) app.back() }

    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var buttons by remember { mutableStateOf(false) }
    /** Die Leiste ist nur vom Umschalten da: Hoch und Runter schalten dann weiter. */
    var surfing by remember { mutableStateOf(false) }
    var touched by remember { mutableIntStateOf(0) }
    val root = remember { FocusRequester() }
    val bar = remember { FocusRequester() }
    LaunchedEffect(controls, touched, pb.playing, panel) {
        if (controls && pb.playing && panel == null) {
            delay(4000)
            controls = false
            surfing = false
        }
    }
    // Die Leiste gibt es erst, wenn der Titel geladen ist, deshalb auch darauf warten.
    LaunchedEffect(controls, panel, pb.error, pb.current == null) {
        if (pb.error != null || panel != null) return@LaunchedEffect
        runCatching { root.requestFocus() }
        // Die eingeblendete Leiste ist erst nach ein, zwei Bildern ansteuerbar.
        if (controls && pb.current != null) repeat(10) {
            if (runCatching { bar.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    fun back() {
        when {
            pb.error != null -> app.back()
            panel != null -> panel = null
            controls && pb.playing -> controls = false
            else -> app.back()
        }
    }
    BackHandler { back() }
    fun zap(direction: Int): Boolean {
        pb.zap(direction)
        surfing = true
        controls = true
        return true
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
            // Compose nimmt "Zurueck" sonst selbst, um den Fokus von der Leiste zu loesen.
            if (e.key == Key.Back) {
                if (e.type == KeyEventType.KeyUp) back()
                return@onPreviewKeyEvent true
            }
            if (pb.drowsy && e.type == KeyEventType.KeyDown) {
                pb.sleep()
                return@onPreviewKeyEvent true
            }
            if (pb.live && e.type == KeyEventType.KeyDown && panel == null) {
                val free = !controls || surfing || pb.error != null
                val step = when (e.key) {
                    Key.ChannelUp, Key.MediaNext -> 1
                    Key.ChannelDown, Key.MediaPrevious -> -1
                    Key.DirectionUp -> if (free) 1 else 0
                    Key.DirectionDown -> if (free) -1 else 0
                    Key.DirectionRight -> if (pb.error == null && !buttons) 1 else 0
                    Key.DirectionLeft -> if (pb.error == null && !buttons) -1 else 0
                    else -> 0
                }
                if (step != 0) {
                    touched++
                    return@onPreviewKeyEvent zap(step)
                }
                // Das erste OK zeigt nur, was laeuft.
                if (pb.error == null && !controls && e.key in OK_KEYS) {
                    touched++
                    controls = true
                    return@onPreviewKeyEvent true
                }
                surfing = false
            }
            if (e.type != KeyEventType.KeyDown || pb.error != null) return@onPreviewKeyEvent false
            touched++
            // Auf den Tasten und in der Auswahl gehoeren Pfeile und OK diesen, sonst dem Film.
            val elsewhere = (controls && buttons) || panel != null
            when (e.key) {
                Key.MediaPlayPause -> { pb.toggle(); controls = true; true }
                Key.MediaPlay -> { pb.player.play(); true }
                Key.MediaPause, Key.MediaStop -> { pb.player.pause(); controls = true; true }
                Key.MediaFastForward -> { controls = true; pb.nudge(1); true }
                Key.MediaRewind -> { controls = true; pb.nudge(-1); true }
                Key.MediaNext -> { pb.playNext(); true }
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (elsewhere) false else { pb.toggle(); controls = true; true }
                Key.DirectionLeft, Key.DirectionRight -> if (elsewhere) false else {
                    controls = true
                    pb.nudge(if (e.key == Key.DirectionRight) 1 else -1)
                    true
                }
                Key.DirectionUp, Key.DirectionDown -> if (controls) false else { controls = true; true }
                else -> false
            }
        }.focusRequester(root).focusable(),
    ) {
        AndroidView(
            { c -> (LayoutInflater.from(c).inflate(R.layout.player, null) as PlayerView).apply { player = pb.player } },
            Modifier.fillMaxSize(), onRelease = { it.player = null },
        )
        if (pb.loading && pb.error == null) Txt(tr(R.string.loading), Modifier.align(Alignment.Center), size = 16.sp, color = Paper)
        AnimatedVisibility(controls && pb.error == null, enter = fadeIn(), exit = fadeOut()) {
            Controls(app.library, pb, bar, onButtons = { buttons = it }, onPanel = { panel = it })
        }
        // Steht mit den Tasten da und immer, solange das Bild wartet.
        val live = app.library.torrents?.live?.collectAsState()?.value
        AnimatedVisibility(live != null && pb.error == null && (controls || pb.loading) && panel == null, Modifier.align(Alignment.TopEnd), enter = fadeIn(), exit = fadeOut()) {
            // Beim Ausblenden ist der letzte Stand noch zu sehen.
            var last by remember { mutableStateOf(live) }
            if (live != null) last = live
            last?.let { TorrentPanel(it, pb.position, pb.duration, Modifier.padding(48.dp, 32.dp)) }
        }
        panel?.let { p ->
            Box(Modifier.align(Alignment.CenterEnd)) {
                if (p == Panel.Copy) CopyPanel(app.library, pb.copies, pb.current?.title?.key) {
                    panel = null
                    pb.switchTo(it)
                } else if (p == Panel.Sleep) SleepPanel(pb) { panel = null } else TrackPanel(pb, p) { panel = null }
            }
        }
        // Leise am Rand, damit es niemanden weckt.
        if (pb.drowsy && pb.error == null) Txt(
            tr(R.string.sleep_soon),
            Modifier.align(Alignment.TopEnd).padding(48.dp, 32.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xB3000000)).padding(18.dp, 10.dp),
            size = 15.sp, color = Soft,
        )
        pb.error?.let { Failure(it, pb::retry, if (pb.copies.size > 1) pb::nextCopy else null) { app.back() } }
    }
}

@Composable
private fun Controls(library: Library, pb: Playback, bar: FocusRequester, onButtons: (Boolean) -> Unit, onPanel: (Panel) -> Unit) = Box(
    Modifier.fillMaxSize().background(
        Brush.verticalGradient(0f to Color(0xA6000000), .28f to Color.Transparent, .55f to Color.Transparent, 1f to Color(0xE6000000)),
    ),
) {
    val c = pb.current ?: return@Box
    Column(Modifier.padding(48.dp, 32.dp), Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(c.program?.title ?: c.title.name, size = 24.sp, weight = FontWeight.Bold)
            if (c.live) LiveBadge()
        }
        c.episode?.let { Txt(tr(R.string.season_episode, it.season, it.number) + "  ·  " + it.label, color = Soft) }
        c.program?.let { Txt(c.title.name + "  ·  " + Language.date(it.start) + "  ·  " + Language.time(it.start), color = Soft) }
    }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(48.dp, 30.dp), Arrangement.spacedBy(16.dp)) {
        var focused by remember { mutableStateOf(false) }
        val shown = pb.target ?: pb.position
        Row(
            Modifier.fillMaxWidth().focusRequester(bar).onFocusChanged { focused = it.isFocused }.focusable(),
            Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
        ) {
            Icon(if (pb.playing) Icons.Pause else Icons.Play, 22.dp, if (focused) Paper else Dim)
            if (c.live) {
                ProgramLine(nowNext(library, c.title), Modifier.weight(1f))
                Txt(tr(R.string.channel_keys), size = 12.sp, color = Dim)
                return@Row
            }
            Txt(clock(shown), Modifier.width(58.dp), weight = FontWeight.Medium)
            Bar(if (pb.duration > 0) shown.toFloat() / pb.duration else 0f, Modifier.weight(1f), if (focused) 7.dp else 4.dp)
            Txt("−" + clock((pb.duration - shown).coerceAtLeast(0)), color = Dim)
        }
        val actions = buildList<Triple<String, ImageVector, () -> Unit>> {
            if (tracksOf(pb.tracks, C.TRACK_TYPE_AUDIO).size > 1) add(Triple(tr(R.string.audio_track), Icons.Audio) { onPanel(Panel.Audio) })
            if (tracksOf(pb.tracks, C.TRACK_TYPE_TEXT).isNotEmpty()) add(Triple(tr(R.string.subtitles), Icons.Subtitles) { onPanel(Panel.Text) })
            if (pb.copies.size > 1) add(Triple(tr(R.string.copy), Icons.Copies) { onPanel(Panel.Copy) })
            if (pb.next != null) add(Triple(tr(R.string.next_episode), Icons.Next, pb::playNext))
            val left = pb.sleepLeft
            val sleep = if (pb.sleepAfter) tr(R.string.sleep_after) else if (left != null) tr(R.string.sleep_left, ((left + MINUTE - 1) / MINUTE).toInt()) else tr(R.string.sleep)
            add(Triple(sleep, Icons.Moon) { onPanel(Panel.Sleep) })
        }
        val firstButton = remember { FocusRequester() }
        DisposableEffect(Unit) { onDispose { onButtons(false) } }
        Row(
            Modifier.height(38.dp).onFocusChanged { onButtons(it.hasFocus) }.focusRestorer(firstButton).focusGroup(),
            Arrangement.spacedBy(10.dp),
        ) {
            actions.forEachIndexed { i, (name, icon, run) ->
                Pill(name, run, if (i == 0) Modifier.focusRequester(firstButton) else Modifier, icon)
            }
        }
    }
}

/** Gleiche Sprache und Beschriftung, sonst gleiche Sprache. So bleibt es beim Kommentar, wenn man den gewaehlt hat. */
fun pickTrack(all: List<TrackChoice>, language: String?, label: String?): TrackChoice? =
    all.find { it.language == language && it.name == label && (language != null || label != null) }
        ?: all.find { language != null && it.language == language }

class TrackChoice(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean) {
    val language get() = group.getTrackFormat(index).language
    val name get() = group.getTrackFormat(index).label
}

@androidx.annotation.OptIn(UnstableApi::class)
fun tracksOf(tracks: Tracks, type: Int): List<TrackChoice> = tracks.groups.filter { it.type == type }.flatMap { g ->
    (0 until g.length).filter { g.isTrackSupported(it) }.map { TrackChoice(g, it, trackLabel(g.getTrackFormat(it)), g.isTrackSelected(it)) }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun trackLabel(f: Format): String {
    val language = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).getDisplayLanguage(Language.locale) }
    val channels = when (f.channelCount) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> null
    }
    val forced = if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) tr(R.string.track_forced) else null
    return listOfNotNull(language ?: f.label ?: tr(R.string.track_unknown), f.label?.takeIf { language != null && it != language }, channels, forced)
        .joinToString("  ·  ")
}

@Composable
private fun TrackPanel(pb: Playback, panel: Panel, close: () -> Unit) {
    val type = if (panel == Panel.Audio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
    val list = tracksOf(pb.tracks, type)
    val off = panel == Panel.Text
    val labels = (if (off) listOf(tr(R.string.subtitles_off)) else emptyList()) + list.map { it.label }
    ChoicePanel(
        if (panel == Panel.Audio) tr(R.string.audio_track) else tr(R.string.subtitles), labels.map { PanelRow(it) }, list.indexOfFirst { it.selected } + if (off) 1 else 0,
    ) { i ->
        val pick = list.getOrNull(if (off) i - 1 else i)
        pb.select(pick?.group, pick?.index ?: 0, type)
        close()
    }
}

@Composable
private fun SleepPanel(pb: Playback, close: () -> Unit) {
    val times = listOf(15, 30, 45, 60, 90)
    // Ohne naechste Folge ist nach dem Film ohnehin Schluss.
    val after = pb.next != null || pb.sleepAfter
    val rows = listOf(PanelRow(tr(R.string.sleep_off))) + times.map { PanelRow(tr(R.string.sleep_minutes, it)) } +
        if (after) listOf(PanelRow(tr(R.string.sleep_after))) else emptyList()
    ChoicePanel(tr(R.string.sleep), rows, if (pb.sleepAfter) rows.lastIndex else if (pb.sleepLeft == null) 0 else -1) { i ->
        when {
            i == 0 -> pb.sleep()
            i <= times.size -> pb.sleep(times[i - 1] * MINUTE)
            else -> pb.sleep(episode = true)
        }
        close()
    }
}

@Composable
private fun Failure(message: String, retry: () -> Unit, other: (() -> Unit)?, back: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier.fillMaxSize().background(Ink), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Txt(message, Modifier.width(520.dp), size = 18.sp, lines = 4, height = 26.sp, align = androidx.compose.ui.text.style.TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(tr(R.string.retry), retry, Modifier.focusRequester(first), Icons.Restart)
            if (other != null) Pill(tr(R.string.other_copy), other, icon = Icons.Copies)
            Pill(tr(R.string.back), back)
        }
    }
}

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
}

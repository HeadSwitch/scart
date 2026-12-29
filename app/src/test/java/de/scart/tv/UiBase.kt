package de.scart.tv

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import de.scart.tv.ui.ScartRoot
import de.scart.tv.ui.Ui
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Fernseher mit 1080p, bedient ueber echte Tastenereignisse wie von der Fernbedienung. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class UiBase {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    val fake by lazy { Fake() }
    val player by lazy { FakePlayer() }
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val app by lazy { Ui(fake.library, background, fake.vpn, fake.updater) { player } }

    @After fun end() {
        rule.activityRule.scenario.close()
        // Beim Verlassen speichert der Player noch seine Stelle. Erst danach darf die Datenbank zu.
        for (i in 1..150) {
            if (background.coroutineContext.job.children.none()) break
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        fake.close()
    }

    fun show() {
        rule.setContent { ScartRoot(app) }
        settle()
    }

    /** Netz und Datenbank laufen neben der Testuhr, deshalb beides abwechselnd vorruecken. */
    fun settle(rounds: Int = 8) = repeat(rounds) {
        Thread.sleep(25)
        rule.mainClock.advanceTimeBy(120)
        rule.waitForIdle()
    }

    fun press(vararg codes: Int) = codes.forEach { code ->
        rule.runOnUiThread {
            rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        settle(3)
    }

    /** OK lange gedrueckt, mit den Wiederholungen, die eine echte Fernbedienung dabei schickt. */
    fun holdOk() {
        fun send(action: Int, repeat: Int) = rule.runOnUiThread { rule.activity.dispatchKeyEvent(KeyEvent(0, 0, action, OK, repeat)) }
        send(KeyEvent.ACTION_DOWN, 0)
        repeat(12) { settle(1); send(KeyEvent.ACTION_DOWN, it + 1) }
        send(KeyEvent.ACTION_UP, 0)
        settle(3)
    }

    /** Beschriftung des Elements mit Fokus. */
    val focused: String
        get() {
            val nodes = rule.onAllNodes(isFocused(), useUnmergedTree = false).fetchSemanticsNodes()
            val c = nodes.lastOrNull()?.config ?: return "(kein Fokus)"
            return c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                ?: c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: "(ohne Text)"
        }

    fun until(what: String, check: () -> Boolean) {
        repeat(150) {
            if (check()) return
            settle(1)
        }
        // Was stattdessen dasteht, hilft bei Fehlern, die nur selten auftreten.
        val seen = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }.distinct().take(12)
        fail("Nicht eingetreten: $what (Fokus: $focused, sichtbar: $seen)")
    }

    /** "Verbindung pruefen", ohne den Fokus zu verschieben. */
    fun askAddress() {
        rule.onNode(hasContentDescription(tr(R.string.check_connection), substring = true)).performSemanticsAction(SemanticsActions.OnClick)
        until("Adresse geprueft") { rule.onAllNodesWithText("203.0.113.7").fetchSemanticsNodes().isNotEmpty() }
    }

    fun shot(name: String) {
        settle(10)
        rule.onRoot().captureRoboImage(File("build/shots/$name.png"))
    }

    companion object {
        const val UP = KeyEvent.KEYCODE_DPAD_UP
        const val DOWN = KeyEvent.KEYCODE_DPAD_DOWN
        const val LEFT = KeyEvent.KEYCODE_DPAD_LEFT
        const val RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT
        const val OK = KeyEvent.KEYCODE_DPAD_CENTER
        const val BACK = KeyEvent.KEYCODE_BACK
    }
}

/** Player ohne Video. Die Zeit laeuft nur, wenn der Test sie stellt. */
class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    val opened = mutableListOf<String>()
    private var item: MediaItem? = null
    private var at = 0L
    private var ready = Player.STATE_IDLE
    private var go = false
    private var problem: PlaybackException? = null
    private var chosen = TrackSelectionParameters.DEFAULT
    var released = false
    /** Ein Stream, in dem sich nicht spulen laesst. */
    var fixed = false
    val length = 2_400_000L
    val now get() = at

    private fun audio(language: String, channels: Int) = Tracks.Group(
        TrackGroup("a$language", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage(language).setChannelCount(channels).build()),
        false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf((chosen.overrides.keys.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }?.id ?: "ade") == "a$language"),
    )

    private val text get() = Tracks.Group(
        TrackGroup("tde", Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("de").build()),
        false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(chosen.overrides.keys.any { it.id == "tde" }),
    )

    override fun getState(): State {
        val b = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaybackState(ready).setPlayWhenReady(go, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(problem).setTrackSelectionParameters(chosen).setContentPositionMs { at }
        item?.let {
            b.setPlaylist(listOf(
                MediaItemData.Builder(it.localConfiguration!!.uri).setMediaItem(it).setDurationUs(length * 1000).setIsSeekable(!fixed)
                    .setTracks(if (ready != Player.STATE_READY && ready != Player.STATE_ENDED) Tracks.EMPTY else Tracks(listOf(audio("de", 6), audio("en", 2), text))).build(),
            ))
        }
        return b.build()
    }

    fun move(ms: Long) { at = ms; invalidateState() }
    fun finish() { at = length; ready = Player.STATE_ENDED; invalidateState() }
    fun break_(code: Int, cause: Throwable? = null) { problem = PlaybackException("x", cause, code); ready = Player.STATE_IDLE; invalidateState() }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetMediaItems(items: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        item = items.single()
        opened += items.single().localConfiguration!!.uri.toString()
        at = startPositionMs.coerceAtLeast(0)
        // Wie beim echten Player: Die Spuren sind erst nach dem Laden bekannt.
        ready = if (problem == null) Player.STATE_BUFFERING else Player.STATE_IDLE
        return done()
    }
    override fun handlePrepare(): ListenableFuture<*> { problem = null; ready = Player.STATE_READY; return done() }
    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> { go = playWhenReady; return done() }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> { at = positionMs; return done() }
    override fun handleSetTrackSelectionParameters(p: TrackSelectionParameters): ListenableFuture<*> { chosen = p; return done() }
    override fun handleSetVideoOutput(videoOutput: Any) = done()
    override fun handleClearVideoOutput(videoOutput: Any?) = done()
    override fun handleRelease(): ListenableFuture<*> { released = true; return done() }
}

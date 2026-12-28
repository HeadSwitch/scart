package de.scart.tv.ui

import android.app.Activity
import android.hardware.display.DisplayManager
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Ein Bildmodus des Fernsehers. */
data class Mode(val id: Int, val width: Int, val height: Int, val hz: Float)

object Rates {
    private val USUAL = listOf(24000 / 1001.0, 24.0, 25.0, 30000 / 1001.0, 30.0, 50.0, 60000 / 1001.0, 60.0)

    /** Die uebliche Bildrate zu einer gemessenen. 23,976 und 24 liegen nur ein Promille auseinander. */
    fun usual(fps: Double): Double? = USUAL.minBy { abs(it - fps) }.takeIf { abs(it - fps) / it < .01 }

    /** Zeigt [hz] jedes Bild gleich lange? 25 Bilder passen auch auf 50 Hertz. */
    fun fits(hz: Float, fps: Double): Boolean {
        val times = (hz / fps).roundToInt()
        return times >= 1 && abs(hz / fps - times) < .0006 * times
    }

    /** Der passende Modus in derselben Aufloesung, null, wenn der jetzige passt oder es keinen gibt. */
    fun pick(modes: List<Mode>, now: Mode, fps: Double): Mode? =
        if (fits(now.hz, fps)) null
        else modes.filter { it.width == now.width && it.height == now.height && fits(it.hz, fps) }.maxByOrNull { it.hz }
}

/** Misst die Bildrate an den Zeitstempeln, weil MKV und TS sie nicht verraten. */
class RateMeter {
    private var first = 0L
    private var last = 0L
    private var frames = 0

    fun reset() {
        frames = 0
    }

    /** Liefert nach genug Bildern in Folge die Rate, vorher null. */
    fun add(timeUs: Long): Double? {
        // Nach einem Sprung von vorn: Sonst zaehlt die Luecke mit.
        if (frames > 0 && timeUs - last !in 1L..500_000L) frames = 0
        if (frames == 0) first = timeUs
        last = timeUs
        if (++frames < ENOUGH) return null
        val fps = (frames - 1) * 1_000_000.0 / (last - first)
        frames = 0
        return fps
    }

    private companion object {
        /** Die Zeitstempel in MKV sind auf Millisekunden gerundet. Erst ueber viele Bilder faellt das nicht mehr ins Gewicht. */
        const val ENOUGH = 120
    }
}

/**
 * Stellt den Fernseher auf die Bildrate des Films, damit Schwenks nicht ruckeln. Das Bild ist beim Umschalten
 * kurz schwarz, deshalb nur, wenn die Rate wirklich nicht passt. Beim Verlassen geht es zurueck.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FrameMatcher(private val activity: Activity, private val player: ExoPlayer, private val scope: CoroutineScope) {
    private val main = Handler(Looper.getMainLooper())
    private val meter = RateMeter()
    private var released = false
    @Volatile private var known = false
    private var switching: Job? = null

    private val frames = object : VideoFrameMetadataListener {
        // Kommt vom Abspiel-Thread, einmal je Bild.
        override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
            if (known) return
            val fps = format.frameRate.toDouble().takeIf { it > 0 } ?: meter.add(presentationTimeUs) ?: return
            known = true
            main.post { if (!released) apply(fps) }
        }
    }
    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            meter.reset()
            known = false
        }
    }

    init {
        player.setVideoFrameMetadataListener(frames)
        player.addListener(listener)
    }

    private fun apply(fps: Double) {
        val display = activity.window.decorView.display ?: return
        val rate = Rates.usual(fps) ?: return
        val now = display.mode.let { Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val to = Rates.pick(display.supportedModes.map { Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }, now, rate) ?: return
        switching?.cancel()
        switching = scope.launch {
            val playing = player.playWhenReady
            if (playing) player.pause()
            val done = CompletableDeferred<Unit>()
            val manager = activity.getSystemService(DisplayManager::class.java)
            val watch = object : DisplayManager.DisplayListener {
                override fun onDisplayChanged(displayId: Int) { done.complete(Unit) }
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
            }
            manager.registerDisplayListener(watch, main)
            try {
                want(to.id)
                // Laut Amazon ist das Bild auch nach der Meldung noch einen Moment weg.
                if (withTimeoutOrNull(3000) { done.await() } != null) delay(1200)
            } finally {
                manager.unregisterDisplayListener(watch)
            }
            val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
            if (playing && !released && lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) != false) {
                player.play()
            }
        }
    }

    private fun want(mode: Int) {
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = mode }
    }

    fun release() {
        released = true
        switching?.cancel()
        player.clearVideoFrameMetadataListener(frames)
        player.removeListener(listener)
        want(0)
    }
}

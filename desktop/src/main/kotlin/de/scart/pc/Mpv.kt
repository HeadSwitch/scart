package de.scart.pc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Callback
import com.sun.jna.Library as JnaLibrary
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.util.Locale
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

private interface LibC : JnaLibrary {
    fun setlocale(category: Int, locale: String): String?
}

private fun interface OnFrame : Callback {
    fun invoke(context: Pointer?)
}

private interface LibMpv : JnaLibrary {
    fun mpv_create(): Pointer?
    fun mpv_initialize(h: Pointer): Int
    fun mpv_terminate_destroy(h: Pointer)
    fun mpv_set_option_string(h: Pointer, name: String, value: String): Int
    fun mpv_set_property_string(h: Pointer, name: String, value: String): Int
    fun mpv_get_property_string(h: Pointer, name: String): Pointer?
    fun mpv_command_async(h: Pointer, id: Long, args: Array<String?>): Int
    fun mpv_free(p: Pointer)
    fun mpv_render_context_create(out: PointerByReference, h: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(c: Pointer, callback: OnFrame, data: Pointer?)
    fun mpv_render_context_update(c: Pointer): Long
    fun mpv_render_context_render(c: Pointer, params: Pointer): Int
    fun mpv_render_context_free(c: Pointer)
}

data class Track(val id: String, val label: String, val selected: Boolean)

/**
 * Spielt mit mpv und malt jedes Bild in den Speicher. So liegen Knoepfe und Bild in derselben Zeichenflaeche, und das Bild
 * laesst sich gross im Player und klein in der Ecke zeigen. Fuer 4K gehoert das spaeter auf die Grafikkarte.
 */
class Mpv private constructor(private val lib: LibMpv, private val h: Pointer) {
    var position by mutableStateOf(0.0)
        private set
    var duration by mutableStateOf(0.0)
        private set
    var paused by mutableStateOf(false)
        private set
    var volume by mutableStateOf(100.0)
        private set
    var muted by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var audio by mutableStateOf<List<Track>>(emptyList())
        private set
    var texts by mutableStateOf<List<Track>>(emptyList())
        private set
    /** Steigt mit jedem Bild. */
    var frame by mutableLongStateOf(0)
        private set
    @Volatile var image: Image? = null
        private set
    @Volatile private var width = 0
    @Volatile private var height = 0

    private val wake = Semaphore(0)
    private val onFrame = OnFrame { wake.release() }
    private val context: Pointer
    @Volatile private var open = true

    init {
        val out = PointerByReference()
        check(lib.mpv_render_context_create(out, h, params(API_TYPE to Memory(3).apply { setString(0, "sw") })) >= 0) { "mpv kann nicht in den Speicher zeichnen" }
        context = out.value
        lib.mpv_render_context_set_update_callback(context, onFrame, null)
        thread(isDaemon = true, name = "mpv-bild") { while (open) { wake.acquire(); wake.drainPermits(); if (open) draw() } }
        thread(isDaemon = true, name = "mpv-stand") { while (open) { read(); Thread.sleep(150) } }
    }

    private fun params(vararg all: Pair<Int, Pointer>) = Memory((all.size + 1) * 16L).apply {
        clear()
        all.forEachIndexed { i, (type, data) -> setInt(i * 16L, type); setPointer(i * 16L + 8, data) }
    }

    /** So gross wird das Bild gerade gezeigt. */
    fun size(w: Int, hh: Int) {
        if (w == width && hh == height || w < 16 || hh < 16) return
        width = w
        height = hh
        wake.release()
    }

    private val shown = ArrayDeque<Image>()
    private val sizes = Memory(8)
    private val stride = Memory(8)
    private val format = Memory(8).apply { setString(0, "bgr0") }

    private fun draw() {
        lib.mpv_render_context_update(context)
        val w = width
        val hh = height
        if (w == 0) return
        val bitmap = Bitmap().apply { allocPixels(ImageInfo(w, hh, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)) }
        val pixels = bitmap.peekPixels() ?: return
        sizes.setInt(0, w); sizes.setInt(4, hh)
        stride.setLong(0, pixels.rowBytes.toLong())
        val done = lib.mpv_render_context_render(context, params(SW_SIZE to sizes, SW_FORMAT to format, SW_STRIDE to stride, SW_POINTER to Pointer(pixels.addr)))
        if (done < 0) return
        bitmap.setImmutable()
        val next = Image.makeFromBitmap(bitmap)
        bitmap.close()
        image = next
        frame++
        // Das vorige Bild wird vielleicht gerade noch gezeichnet, erst das davor darf weg. Von selbst dauert es zu lange.
        shown.addLast(next)
        while (shown.size > 3) shown.removeFirst().close()
    }

    private fun get(name: String): String? = lib.mpv_get_property_string(h, name)?.let { p -> p.getString(0, "UTF-8").also { lib.mpv_free(p) } }

    private fun read() {
        position = get("time-pos")?.toDoubleOrNull() ?: 0.0
        duration = get("duration")?.toDoubleOrNull() ?: 0.0
        paused = get("pause") == "yes"
        volume = get("volume")?.toDoubleOrNull() ?: 100.0
        muted = get("mute") == "yes"
        ended = get("eof-reached") == "yes"
        val all = (0 until (get("track-list/count")?.toIntOrNull() ?: 0)).map { i ->
            fun at(n: String) = get("track-list/$i/$n")
            at("type") to Track(at("id").orEmpty(), listOfNotNull(at("lang")?.let { l -> Locale.forLanguageTag(l).getDisplayLanguage(Locale.GERMAN).takeIf { it != l } ?: l }, at("title")).joinToString(", ").ifEmpty { "Spur ${at("id")}" }, at("selected") == "yes")
        }
        audio = all.filter { it.first == "audio" }.map { it.second }
        texts = all.filter { it.first == "sub" }.map { it.second }
    }

    private fun command(vararg args: String) { lib.mpv_command_async(h, 0, arrayOf(*args, null)) }
    private fun set(name: String, value: String) { lib.mpv_set_property_string(h, name, value) }

    fun play(path: String, from: Float) {
        set("start", if (from > 0) "${(from * 100).coerceIn(0f, 99f)}%" else "0")
        set("pause", "no")
        command("loadfile", path)
    }

    fun toggle() { if (ended) { command("seek", "0", "absolute"); set("pause", "no") } else set("pause", if (paused) "no" else "yes") }
    fun seek(seconds: Double) { position = seconds; command("seek", "$seconds", "absolute") }
    fun skip(seconds: Int) = command("seek", "$seconds", "relative")
    fun volume(v: Double) { volume = v.coerceIn(0.0, 100.0); set("mute", "no"); set("volume", "$volume") }
    fun mute() = set("mute", if (muted) "no" else "yes")
    fun audio(id: String) = set("aid", id)
    fun text(id: String?) = set("sid", id ?: "no")
    fun stop() { command("stop"); image = null; frame++ }

    fun close() {
        open = false
        wake.release()
        lib.mpv_render_context_free(context)
        lib.mpv_terminate_destroy(h)
    }

    companion object {
        private const val API_TYPE = 1
        private const val SW_SIZE = 17
        private const val SW_FORMAT = 18
        private const val SW_STRIDE = 19
        private const val SW_POINTER = 20

        /** null, wenn mpv auf diesem Rechner fehlt. */
        fun start(): Mpv? {
            val lib = listOf("libmpv.so.2", "mpv", "libmpv.so.1").firstNotNullOfOrNull { runCatching { Native.load(it, LibMpv::class.java) }.getOrNull() } ?: return null
            // mpv verlangt Punkte als Dezimalzeichen, sonst startet es nicht.
            runCatching { Native.load("c", LibC::class.java).setlocale(1, "C") }
            val h = lib.mpv_create() ?: return null
            for ((k, v) in mapOf("vo" to "libmpv", "hwdec" to "auto-copy-safe", "keep-open" to "yes", "osc" to "no", "input-default-bindings" to "no", "terminal" to "no")) lib.mpv_set_option_string(h, k, v)
            System.getenv("SCART_AO")?.let { lib.mpv_set_option_string(h, "ao", it) }
            if (lib.mpv_initialize(h) < 0) return null
            return runCatching { Mpv(lib, h) }.getOrNull()
        }
    }
}

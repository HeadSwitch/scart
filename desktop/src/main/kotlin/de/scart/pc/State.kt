package de.scart.pc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class Place(val label: String) { Home("Start"), Movies("Filme"), Series("Serien"), Favorites("Favoriten") }

/** Was im Fenster steht, samt dem, was im Hintergrund weiterlaeuft. */
class App {
    var place by mutableStateOf(Place.Home)
        private set
    /** Offene Titelseiten, die letzte ist zu sehen. */
    val open = mutableStateListOf<Title>()
    var query by mutableStateOf("")
    var playing by mutableStateOf<Item?>(null)
        private set
    /** Gross im Fenster oder klein in der Ecke, waehrend man weiterstoebert. */
    var big by mutableStateOf(false)
    var full by mutableStateOf(false)
    val mpv = Mpv.start()

    private val demo by lazy {
        File.createTempFile("scart", ".mp4").apply {
            deleteOnExit()
            App::class.java.getResourceAsStream("/demo.mp4")!!.use { Files.copy(it, toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }.path
    }

    fun go(to: Place) {
        place = to
        query = ""
        open.clear()
    }

    fun back() {
        if (playing != null && big) shrink()
        else if (open.isNotEmpty()) open.removeAt(open.lastIndex)
        else if (query.isNotEmpty()) query = ""
        else if (place != Place.Home) go(Place.Home)
    }

    fun shrink() {
        big = false
        full = false
    }

    fun play(t: Title, restart: Boolean = false) = if (t.series) play(Library.current(t), restart) else start(Item(t.name, "${t.year}", t.key, demo, t), if (restart) 0f else t.progress)

    fun play(e: Episode, restart: Boolean = false) = start(
        Item(e.title.name, listOf("Staffel ${e.season}, Folge ${e.number}", e.name).filter { it.isNotEmpty() }.joinToString(": "), e.key, demo, e.title, e),
        if (restart || e != Library.current(e.title)) 0f else e.title.progress,
    )

    fun play(file: File) = start(Item(file.nameWithoutExtension, "", file.path, file.path), 0f)

    private fun start(item: Item, from: Float) {
        remember()
        playing = item
        big = true
        mpv?.play(item.path, from)
    }

    fun next() = playing?.episode?.let { e ->
        Library.seen += e.key
        Library.progress[e.title.key] = 0f
        play(Library.episodes(e.title, e.season).getOrNull(e.number) ?: return@let, restart = true)
    }

    /** Merkt sich die Stelle fuer "Weiterschauen". */
    fun remember() {
        val t = playing?.title ?: return
        val m = mpv ?: return
        if (m.duration > 0) Library.progress[t.key] = (m.position / m.duration).toFloat()
    }

    fun stop() {
        remember()
        mpv?.stop()
        playing = null
        shrink()
    }

    fun mark(t: Title) { Library.progress[t.key] = if (t.progress > .95f) 0f else 1f }
    fun mark(e: Episode) { if (!Library.seen.remove(e.key)) Library.seen += e.key }
    fun like(t: Title) { if (!Library.favorites.remove(t.key)) Library.favorites += t.key }
}

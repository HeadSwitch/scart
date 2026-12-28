package de.scart.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.Prefs
import de.scart.tv.tr
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Farben und Motiv der ganzen App. Die Toenung ist mit Absicht knapp: Farbe kommt weiter vor allem aus den Filmbildern.
 * [accent] zeigt, was angesteuert oder eingeschaltet ist, darauf steht immer [ink].
 */
enum class Skin(
    private val nameId: Int,
    val ink: Color, val panel: Color, val tile: Color,
    val paper: Color, val soft: Color, val dim: Color, val faded: Color,
    val accent: Color,
) {
    Standard(R.string.skin_standard, Color(0xFF0B0B0C), Color(0xFF121214), Color(0xFF1A1A1D), Color(0xFFF4F4F5), Color(0xFFD4D4D8), Color(0xFFA1A1AA), Color(0xFF71717A), Color(0xFFF4F4F5)),
    Spring(R.string.skin_spring, Color(0xFF090D0A), Color(0xFF0F1511), Color(0xFF161D18), Color(0xFFF2F6F1), Color(0xFFD0D9D0), Color(0xFF9AA79B), Color(0xFF6B776C), Color(0xFFC3E2B4)),
    Summer(R.string.skin_summer, Color(0xFF0E0C08), Color(0xFF16130D), Color(0xFF1F1B14), Color(0xFFF8F5EE), Color(0xFFDDD7CA), Color(0xFFADA491), Color(0xFF7C7463), Color(0xFFF3DB9B)),
    Autumn(R.string.skin_autumn, Color(0xFF0E0A08), Color(0xFF16100D), Color(0xFF201814), Color(0xFFF7F2EF), Color(0xFFDBD1CB), Color(0xFFAE9F96), Color(0xFF7E6F66), Color(0xFFE8AF89)),
    Winter(R.string.skin_winter, Color(0xFF080B0F), Color(0xFF0E131A), Color(0xFF151B23), Color(0xFFF1F5F9), Color(0xFFCCD6E1), Color(0xFF96A4B4), Color(0xFF667380), Color(0xFFBADCF4));

    val label get() = tr(nameId)
}

object Skins {
    /** Gespeicherter Name fuer "folgt der Jahreszeit". */
    const val AUTO = "auto"

    var now by mutableStateOf(Skin.Standard)
        private set
    /** Bewegt sich das Motiv? */
    var motion by mutableStateOf(true)

    fun of(choice: String?): Skin = if (choice == AUTO) season() else Skin.entries.find { it.name == choice } ?: Skin.Standard

    fun load(prefs: Prefs) {
        now = of(prefs.skin)
        motion = prefs.skinMotion
    }

    /** Zeigt einen Skin, ohne ihn zu speichern. */
    fun preview(choice: String?) {
        now = of(choice)
    }

    private val south = listOf(
        "Australia/", "Antarctica/", "Pacific/Auckland", "Pacific/Fiji", "America/Argentina", "America/Buenos_Aires", "America/Sao_Paulo", "America/Santiago",
        "America/Montevideo", "America/Asuncion", "Africa/Johannesburg", "Africa/Harare", "Africa/Maputo", "Africa/Windhoek",
    )

    /** Nach dem Kalender der Meteorologen: Der Winter beginnt am 1. Dezember, auf der Suedhalbkugel am 1. Juni. */
    fun season(at: Calendar = Calendar.getInstance(), zone: String = TimeZone.getDefault().id): Skin {
        val month = (at.get(Calendar.MONTH) + if (south.any { zone.startsWith(it) }) 6 else 0) % 12
        return when (month) {
            Calendar.MARCH, Calendar.APRIL, Calendar.MAY -> Skin.Spring
            Calendar.JUNE, Calendar.JULY, Calendar.AUGUST -> Skin.Summer
            Calendar.SEPTEMBER, Calendar.OCTOBER, Calendar.NOVEMBER -> Skin.Autumn
            else -> Skin.Winter
        }
    }
}

/** Sekunden seit dem Start, rund zwanzigmal je Sekunde. Mehr braucht das langsame Motiv nicht, und der Stick bleibt frei. */
@Composable
private fun seconds(): State<Float> {
    val t = remember { mutableFloatStateOf(START) }
    if (Skins.motion) LaunchedEffect(Unit) {
        var last = 0L
        while (true) androidx.compose.animation.core.withInfiniteAnimationFrameMillis { ms ->
            if (last == 0L) last = ms
            if (ms - last >= 48) {
                // Nach einer Pause geht es an derselben Stelle weiter.
                t.floatValue += (ms - last).coerceAtMost(100) / 1000f
                last = ms
            }
        }
    }
    return t
}

private const val START = 40f

/** Das Motiv der Jahreszeit hinter dem Inhalt. Der Standard hat keins. */
@Composable
fun Ambient(modifier: Modifier = Modifier, strength: Float = 1f) {
    val skin = Skins.now
    if (skin == Skin.Standard) return
    val t = seconds()
    val path = remember { Path() }
    // Gelesen wird die Zeit erst beim Zeichnen, so baut sich nichts neu auf.
    Canvas(modifier.fillMaxSize()) { motif(skin, t.value, strength, path) }
}

/** Fester Zufall: Jedes Teilchen behaelt seine Bahn, und jedes Bild sieht zur selben Zeit gleich aus. */
private fun chance(i: Int, salt: Int): Float {
    val x = sin(i * 127.1 + salt * 311.7) * 43758.5453
    return (x - kotlin.math.floor(x)).toFloat()
}

private fun DrawScope.motif(skin: Skin, t: Float, strength: Float, path: Path) {
    val w = size.width
    val h = size.height
    // Gezeichnet wird fuer 960 Punkte Breite, die Vorschau ist nur kleiner.
    val u = w / 960f
    when (skin) {
        Skin.Standard -> Unit
        // Halme am unteren Rand, die sich langsam wiegen.
        Skin.Spring -> for (i in 0 until 46) {
            val x = w * (.56f + .46f * (i + chance(i, 1)) / 46f)
            val tall = h * (.10f + .28f * chance(i, 2)) * (.35f + .65f * ((x / w - .56f) / .44f).coerceIn(0f, 1f))
            val lean = (sin(t * .5f + i * .35f) * .5f + chance(i, 3) - .35f) * 34f * u
            path.rewind()
            path.moveTo(x, h)
            path.quadraticTo(x, h - tall * .6f, x + lean, h - tall)
            val a = (.10f + .18f * chance(i, 4)) * clear(x / w) * strength
            drawPath(path, skin.accent.copy(alpha = a), style = Stroke(1.2f * u, cap = StrokeCap.Round))
            if (i % 3 == 0) drawCircle(skin.accent.copy(alpha = a * 1.9f), 1.7f * u, Offset(x + lean, h - tall))
        }
        // Flimmernde Linien ueber dem Horizont.
        Skin.Summer -> for (i in 0 until 13) {
            val y = h * (.60f + .034f * i)
            path.rewind()
            var x = w * .30f
            path.moveTo(x, y)
            while (x < w) {
                x += 12f * u
                val k = ((x / w - .30f) / .70f).coerceIn(0f, 1f)
                path.lineTo(x, y + sin(x / (74f * u) + t * .55f + i * .8f) * cos(x / (190f * u) - t * .2f + i) * 7.5f * u * k)
            }
            val a = (.05f + .17f * (1f - kotlin.math.abs(i - 5) / 8f).coerceAtLeast(0f)) * strength
            drawPath(
                path, androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent, .5f to Color.Transparent, 1f to skin.accent.copy(alpha = a)),
                style = Stroke(1.2f * u, cap = StrokeCap.Round),
            )
        }
        // Schmale Blaetter als Umriss mit Mittelrippe und Stiel, die sich im Fallen drehen.
        Skin.Autumn -> for (i in 0 until 24) {
            val fall = (chance(i, 1) + t * (.012f + .014f * chance(i, 2))) % 1f
            val x = w * (.50f + .56f * chance(i, 3)) + sin(t * .4f + i) * 26f * u - fall * 60f * u
            val y = h * (fall * 1.1f - .05f)
            val turn = t * (.35f + .5f * chance(i, 4)) + i
            val half = (6f + 7f * chance(i, 5)) * u
            val dx = cos(turn) * half
            val dy = sin(turn) * half
            // Beim Drehen sieht man das Blatt mal von der Flaeche, mal von der Kante.
            val wide = .35f + .65f * kotlin.math.abs(cos(t * .45f + i * 2.1f))
            val a = (.14f + .30f * chance(i, 6)) * edge(fall) * clear(x / w) * strength
            path.rewind()
            path.moveTo(x - dx, y - dy)
            path.quadraticTo(x - dy * wide, y + dx * wide, x + dx, y + dy)
            path.quadraticTo(x + dy * wide, y - dx * wide, x - dx, y - dy)
            // Stiel und Mittelrippe in einem Zug.
            path.moveTo(x - dx * 1.55f, y - dy * 1.55f)
            path.lineTo(x + dx * .55f, y + dy * .55f)
            drawPath(path, skin.accent.copy(alpha = a), style = Stroke(1.1f * u, cap = StrokeCap.Round))
        }
        // Schnee: viele kleine Punkte weit hinten, wenige groessere vorn.
        Skin.Winter -> for (i in 0 until 70) {
            val near = chance(i, 1)
            val fall = (chance(i, 2) + t * (.010f + .022f * near)) % 1f
            val x = w * (.44f + .58f * chance(i, 3)) + sin(t * .3f + i * 1.7f) * (6f + 12f * near) * u
            val a = (.14f + .34f * near) * edge(fall) * clear(x / w) * strength
            drawCircle(skin.accent.copy(alpha = a), (.7f + 1.3f * near * near) * u, Offset(x, h * fall))
        }
    }
}

/** Blendet oben und unten weich ein und aus. */
private fun edge(k: Float) = (k / .12f).coerceIn(0f, 1f) * ((1f - k) / .2f).coerceIn(0f, 1f)

/** Links steht Text, dort laeuft das Motiv aus. */
private fun clear(x: Float) = ((x - .5f) / .22f).coerceIn(0f, 1f)

/** Auswahl mit Vorschau: Schon beim Ansteuern nimmt die ganze App den Skin an, erst OK behaelt ihn. */
@Composable
fun SkinsScreen(app: Ui) {
    val prefs = app.library.prefs
    var chosen by remember { mutableStateOf(prefs.skin ?: Skin.Standard.name) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        first.requestFocus()
    }
    DisposableEffect(Unit) { onDispose { Skins.load(prefs) } }
    Column(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(26.dp, Alignment.CenterVertically),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(tr(R.string.skins), size = 30.sp, weight = FontWeight.Bold)
            Txt(tr(R.string.skins_text), size = 15.sp, color = Soft)
        }
        Row(Modifier.offset(x = (-8).dp).focusRestorer(first).focusGroup(), Arrangement.spacedBy(2.dp)) {
            (Skin.entries.map { it.name } + Skins.AUTO).forEach { id ->
                val skin = Skins.of(id)
                val label = if (id == Skins.AUTO) tr(R.string.skin_auto) else skin.label
                Target(
                    {
                        chosen = id
                        prefs.skin = id
                    },
                    (if (id == chosen) Modifier.focusRequester(first) else Modifier).width(136.dp).semantics { contentDescription = label },
                    onFocus = { Skins.preview(id) },
                ) { focused ->
                    Column(Modifier.padding(8.dp), Arrangement.spacedBy(10.dp)) {
                        Sample(skin, focused)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (id == chosen) Icon(Icons.Check, 14.dp, Accent)
                            Txt(label, size = 14.sp, weight = FontWeight.Medium, color = if (focused) Paper else Soft)
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(tr(R.string.skin_motion, tr(if (Skins.motion) R.string.on else R.string.off)), {
                Skins.motion = !Skins.motion
                prefs.skinMotion = Skins.motion
            }, onFocus = { Skins.load(prefs) })
            Txt(tr(R.string.skin_auto_text, Skins.season().label), size = 13.sp, color = Dim)
        }
    }
}

/** Ein Fernseher im Kleinen: Grund, Schrift, Poster, eins davon angesteuert, dahinter das Motiv. */
@Composable
private fun Sample(skin: Skin, focused: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(120.dp, 72.dp).clip(shape).background(skin.ink).border(2.dp, if (focused) Accent else Color.White.copy(alpha = .12f), shape)) {
        val path = remember { Path() }
        Canvas(Modifier.fillMaxSize()) {
            // Duenne Linien waeren so klein kaum zu sehen.
            motif(skin, START, 2.6f, path)
            val r = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
            fun bar(x: Float, y: Float, w: Float, h: Float, c: Color) =
                drawRoundRect(c, Offset(x.dp.toPx(), y.dp.toPx()), androidx.compose.ui.geometry.Size(w.dp.toPx(), h.dp.toPx()), r)
            bar(12f, 14f, 38f, 5f, skin.paper)
            bar(12f, 23f, 26f, 3f, skin.dim)
            bar(12f, 38f, 15f, 22f, skin.accent)
            for (i in 1..3) bar(12f + i * 19f, 38f, 15f, 22f, skin.tile)
        }
    }
}

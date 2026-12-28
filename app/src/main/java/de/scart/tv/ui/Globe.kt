package de.scart.tv.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.Spot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.launch

/** Punkt auf der Einheitskugel. */
class Vec(val x: Double, val y: Double, val z: Double) {
    operator fun times(k: Double) = Vec(x * k, y * k, z * k)
    operator fun plus(o: Vec) = Vec(x + o.x, y + o.y, z + o.z)
    infix fun dot(o: Vec) = x * o.x + y * o.y + z * o.z
    val lat get() = Math.toDegrees(asin(z.coerceIn(-1.0, 1.0)))
    val lon get() = Math.toDegrees(atan2(y, x))
}

object Geo {
    fun vec(s: Spot): Vec {
        val a = Math.toRadians(s.lat)
        val o = Math.toRadians(s.lon)
        return Vec(cos(a) * cos(o), cos(a) * sin(o), sin(a))
    }

    /** Winkel zwischen zwei Orten in Bogenmass. */
    fun apart(a: Vec, b: Vec) = acos((a dot b).coerceIn(-1.0, 1.0))

    /** Ort auf der kuerzesten Linie von [a] nach [b]. */
    fun between(a: Vec, b: Vec, t: Double): Vec {
        val w = apart(a, b)
        if (w < 1e-6) return a
        return a * (sin((1 - t) * w) / sin(w)) + b * (sin(t * w) / sin(w))
    }

    /** Der Ort, der von [a] aus in Richtung [bearing] (Grad, 0 ist Norden) um [far] entfernt liegt. */
    fun away(a: Vec, bearing: Double, far: Double): Vec {
        val lat = Math.toRadians(a.lat)
        val lon = Math.toRadians(a.lon)
        val north = Vec(-sin(lat) * cos(lon), -sin(lat) * sin(lon), cos(lat))
        val east = Vec(-sin(lon), cos(lon), 0.0)
        val b = Math.toRadians(bearing)
        return a * cos(far) + (north * cos(b) + east * sin(b)) * sin(far)
    }

    /** Mitte mehrerer Orte und wie weit der aeusserste davon entfernt ist. */
    fun middle(all: List<Vec>): Pair<Vec, Double> {
        val sum = all.reduce(Vec::plus)
        val long = sqrt(sum dot sum)
        // Genau gegenueberliegende Orte haben keine Mitte.
        val m = if (long < 1e-3) all[0] else sum * (1 / long)
        return m to all.maxOf { apart(m, it) }
    }
}

/** Alle Punkte, die auf Land liegen. Die Karte dazu ist res/raw/land.bin, erzeugt von tools/weltkugel.js. */
private class Land(bits: ByteArray) {
    val count: Int
    val x: FloatArray
    val y: FloatArray
    val z: FloatArray
    /** Je Helligkeit eine Liste, damit ein Bild mit wenigen Zeichenbefehlen auskommt. */
    val lists: Array<FloatArray>
    val used = IntArray(LEVELS)

    init {
        val all = bits.size * 8
        val on = (0 until all).filter { bits[it shr 3].toInt() shr (it and 7) and 1 == 1 }
        count = on.size
        x = FloatArray(count)
        y = FloatArray(count)
        z = FloatArray(count)
        on.forEachIndexed { n, i ->
            val up = 1 - 2 * (i + .5) / all
            val lon = Math.toRadians(i * 137.50776405003785 % 360 - 180)
            val r = sqrt(1 - up * up)
            x[n] = (r * cos(lon)).toFloat()
            y[n] = (r * sin(lon)).toFloat()
            z[n] = up.toFloat()
        }
        lists = Array(LEVELS) { FloatArray(count * 2) }
    }

    companion object {
        const val LEVELS = 5
    }
}

/** Blick auf die Kugel: welcher Ort vorn liegt und wie nah. */
private class View(lat: Float, lon: Float, val radius: Float, val center: Offset) {
    private val a = Math.toRadians(lat.toDouble())
    private val o = Math.toRadians(lon.toDouble())
    val front = Vec(cos(a) * cos(o), cos(a) * sin(o), sin(a))
    val east = Vec(-sin(o), cos(o), 0.0)
    val north = Vec(-sin(a) * cos(o), -sin(a) * sin(o), cos(a))

    fun depth(v: Vec) = v dot front

    /** null, wenn der Ort hinter der Kugel liegt. [high] hebt ihn von der Oberflaeche ab. */
    fun at(v: Vec, high: Double = 1.0): Offset? {
        val x = (v dot east) * high
        val y = (v dot north) * high
        if (depth(v) < 0 && x * x + y * y < 1) return null
        return Offset(center.x + (x * radius).toFloat(), center.y - (y * radius).toFloat())
    }
}

/** Die Stationen, die man anwaehlen kann. */
enum class Hop { Home, Vpn, Source }

/**
 * Eine Station auf der Karte. [spot] ist null, solange der Ort nicht bekannt ist. [cloud]: Der Server versteckt sich hinter
 * Cloudflare, sein Ort laesst sich nicht herausfinden.
 */
class Stop(val spot: Spot?, val label: String, val cloud: Boolean = false)

/**
 * Weltkugel mit dem Weg der Daten: von zu Hause in einer Leitung zum VPN und von dort zum Server der Quelle, ohne VPN
 * direkt. Der Kill-Switch ist der Ring um das Zuhause: Nur die Leitung fuehrt hindurch. [chosen] holt eine Station heran,
 * null zeigt den ganzen Weg. Steckt die Quelle hinter Cloudflare, endet der Weg in einer Wolke, siehe [Cloud].
 */
@Composable
fun Globe(state: Protection, killSwitch: Boolean, home: Stop, vpn: Stop, source: Stop, chosen: Hop?, looking: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val (far, near) = remember {
        val bits = context.resources.openRawResource(R.raw.land).use { it.readBytes() }
        Land(bits.copyOfRange(0, FAR_BYTES)) to Land(bits.copyOfRange(FAR_BYTES, bits.size))
    }
    val through = state == Protection.Safe || state == Protection.Open
    val start = remember(home.spot) { Geo.vec(home.spot!!) }
    val exit = vpn.spot?.takeIf { through }?.let(Geo::vec)
    val end = source.spot?.takeIf { !source.cloud }?.let(Geo::vec)
    /** Beim Verbinden und solange [looking] nach dem Ort gefragt wird, sucht die Kugel. */
    val searching = state == Protection.Connecting || through && exit == null && looking
    /** Verbunden, aber niemand hat nach dem Ort des VPN gefragt: Es schwebt frei ueber der Karte. */
    val adrift = through && exit == null && !searching

    val lat = remember { Animatable(start.lat.toFloat() - 24f) }
    val lon = remember { Animatable(start.lon.toFloat() - 70f) }
    val zoom = remember { Animatable(1f) }
    val grow = remember { Animatable(0f) }
    var time by remember { mutableFloatStateOf(Cloud.from) }

    // Der Weg baut sich neu auf, wenn er sich aendert, nicht beim Anwaehlen einer Station.
    LaunchedEffect(state, adrift, exit?.lat, exit?.lon, end?.lat, end?.lon) {
        grow.snapTo(0f)
        if (!searching) grow.animateTo(1f, tween(2200, delayMillis = 500, easing = FastOutSlowInEasing))
    }
    val target = when (chosen) {
        Hop.Home -> start
        Hop.Vpn -> exit
        Hop.Source -> end
        null -> null
    }
    /** Wohin sich die Kugel dreht. */
    val goal = remember(searching, target?.lat, target?.lon, exit?.lat, exit?.lon, end?.lat, end?.lon) {
        val (middle, wide) = Geo.middle(if (target != null) listOf(target) else listOfNotNull(start, exit, end))
        // Kurze Wege heranholen, sonst liegen die Orte aufeinander.
        val close = when {
            target != null -> 2.5f
            searching -> 1f
            wide > 0 -> (.5 / wide).toFloat().coerceIn(1f, 1.9f)
            else -> 1f
        }
        Goal((middle.lat - (if (target != null || wide > 0) 12 else 24) / close).toFloat(), middle.lon.toFloat(), close)
    }
    LaunchedEffect(goal) {
        val ease = tween<Float>(1300, easing = FastOutSlowInEasing)
        launch { zoom.animateTo(goal.zoom, ease) }
        launch { lat.animateTo(goal.lat, ease) }
        if (searching && target == null) {
            var last = 0L
            while (true) withInfiniteAnimationFrameNanos { t ->
                val passed = if (last == 0L) 0f else ((t - last) / 1e9f).coerceAtMost(.1f)
                last = t
                launch { lon.snapTo(lon.value + passed * 38f) }
            }
        } else {
            // Auf dem kuerzeren Weg herumdrehen.
            val turn = ((goal.lon - lon.value) % 360 + 540) % 360 - 180
            lon.animateTo(lon.value + turn, ease)
        }
    }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) withInfiniteAnimationFrameNanos { t ->
            if (last != 0L) time += ((t - last) / 1e9f).coerceAtMost(.1f)
            last = t
        }
    }

    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = Paper, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    val names = listOf(home, vpn, source).map { p -> remember(p.label) { measurer.measure(p.label, style, maxLines = 1) } }

    val question = remember { measurer.measure("?", style.copy(fontWeight = FontWeight.Bold)) }
    val sleep = remember { measurer.measure("z", style.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold)) }

    BoxWithConstraints(modifier.clipToBounds()) {
        val px = with(LocalDensity.current) { 1.dp.toPx() }
        val box = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // Ein Ort, den niemand kennt: Die Wolke schwebt frei, wo sie keine Station verdeckt.
        val (float, free) = remember(goal, box, through, adrift) {
            val view = View(goal.lat, goal.lon, box.minDimension * .46f * goal.zoom, box.center)
            val pins = pins(view, px, start, exit, null, 1f)
            val busy = listOfNotNull(start, exit).mapNotNull { v -> view.at(v)?.plus(pins.shift(v)) }
            val vpnAt = if (adrift) Cloud.place(box, px, busy, left = true) else null
            vpnAt to Cloud.place(box, px, busy + listOfNotNull(vpnAt))
        }
        val cloud by animateOffsetAsState(free, tween(1300, easing = FastOutSlowInEasing), label = "wolke")
        // Eigene Ebene: Steht die Kugel still, muss das Land nicht bei jedem Bild neu gezeichnet werden.
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            ground(if (zoom.value < 1.5f) far else near, View(lat.value, lon.value, size.minDimension * .46f * zoom.value, center), zoom.value)
        }
        Canvas(Modifier.fillMaxSize()) {
            val view = View(lat.value, lon.value, size.minDimension * .46f * zoom.value, center)
            val pins = pins(view, px, start, exit, end, grow.value)
            val at = if (source.cloud) cloud + Offset(0f, sin(time * 1.1f) * 3 * px) else null
            ways(view, pins, zoom.value, state, killSwitch, start, exit, end, at, float, chosen, grow.value, time)
            if (float != null) unknown(float, question, names[1], bright = chosen == Hop.Vpn || chosen == null)
            if (at != null) cloud(at, names[2], sleep, asleep = state == Protection.Blocked, silent = chosen == Hop.Source, fed = grow.value >= 1f && !searching, time)
            val shown = listOfNotNull(
                start to names[0], exit?.takeIf { grow.value > .4f }?.let { it to names[1] }, end?.takeIf { grow.value > .85f || !through }?.let { it to names[2] },
            )
            tags(view, pins, exit, shown, listOfNotNull(at?.let { Cloud.bounds(it, px, names[2]) }, float?.let { Rect(it, 34 * px) }))
        }
    }
}

private data class Goal(val lat: Float, val lon: Float, val zoom: Float)

/** Um wie viel eine Station neben ihrem Ort steht. */
private class Pins(private val moved: Map<Vec, Offset>) {
    fun shift(v: Vec) = moved[v] ?: Offset.Zero
}

/**
 * Liegen die Stationen eng beieinander, stehen sie wie Stecknadeln ueber der Karte: links Zuhause, oben das VPN,
 * rechts die Quelle. Je weiter sie auseinander liegen, desto mehr bleiben sie an ihrem Ort.
 */
private fun pins(view: View, px: Float, home: Vec, vpn: Vec?, source: Vec?, grow: Float): Pins {
    val all = listOfNotNull(home, vpn, source)
    val at = all.map { view.at(it) ?: return Pins(emptyMap()) }
    if (all.size < 2) return Pins(emptyMap())
    val near = at.indices.minOf { i -> at.indices.filter { it != i }.minOf { j -> (at[i] - at[j]).getDistance() } }
    val k = ((1 - near / (70 * px)) * 1.8f).coerceIn(0f, 1f) * (grow * 3).coerceAtMost(1f)
    if (k <= 0f) return Pins(emptyMap())
    val middle = at.reduce(Offset::plus) / at.size.toFloat()
    fun place(v: Vec) = middle + when {
        v === vpn -> Offset(0f, -62 * px)
        v === home -> Offset(if (vpn != null) -78 * px else -62 * px, -14 * px)
        else -> Offset(if (vpn != null) 78 * px else 62 * px, -14 * px)
    }
    return Pins(all.mapIndexed { i, v -> v to (place(v) - at[i]) * k }.toMap())
}

private val dots = Paint().apply { color = android.graphics.Color.WHITE }

private fun DrawScope.ground(land: Land, view: View, zoom: Float) {
    land.used.fill(0)
    val ex = view.east.x.toFloat(); val ey = view.east.y.toFloat()
    val nx = view.north.x.toFloat(); val ny = view.north.y.toFloat(); val nz = view.north.z.toFloat()
    val fx = view.front.x.toFloat(); val fy = view.front.y.toFloat(); val fz = view.front.z.toFloat()
    val halfW = size.width / 2
    val halfH = size.height / 2
    for (i in 0 until land.count) {
        val x = land.x[i]; val y = land.y[i]; val z = land.z[i]
        val depth = x * fx + y * fy + z * fz
        if (depth < .04f) continue
        val sx = (x * ex + y * ey) * view.radius
        val sy = (x * nx + y * ny + z * nz) * view.radius
        if (abs(sx) > halfW || abs(sy) > halfH) continue
        // Zum Rand der Flaeche hin auslaufen, damit die vergroesserte Kugel nicht hart abgeschnitten ist.
        val edge = 1 - maxOf(abs(sx) / halfW, abs(sy) / halfH).let { it * it * it * it }
        val level = (minOf(depth, edge * 1.1f) * Land.LEVELS).toInt().coerceIn(0, Land.LEVELS - 1)
        val at = land.used[level]
        land.lists[level][at] = center.x + sx
        land.lists[level][at + 1] = center.y - sy
        land.used[level] = at + 2
    }
    dots.strokeWidth = (1.05f + .25f * zoom).dp.toPx()
    drawIntoCanvas { c ->
        for (level in 0 until Land.LEVELS) {
            // Zurueckhaltend: Das Land ist nur der Hintergrund fuer die Wege.
            dots.alpha = 24 + 23 * level
            c.nativeCanvas.drawPoints(land.lists[level], 0, land.used[level], dots)
        }
    }
    val rim = (1.6f - zoom).coerceIn(0f, .6f)
    if (rim > 0f) drawCircle(Accent.copy(alpha = rim * .4f), view.radius, center, style = Stroke(1.dp.toPx()))
}

/** Hoehe eines Bogens ueber der Kugel an der Stelle [t]. Lange Wege steigen hoeher. */
private fun lift(far: Double, zoom: Float, t: Double) = 1 + (.05 + far * .22).coerceAtMost(.4) / sqrt(zoom.toDouble()) * sin(PI * t)

/** Ein Weg auf dem Bildschirm, von 0 bis 1. null, wo er hinter der Kugel liegt. */
private typealias Way = (Double) -> Offset?

private fun DrawScope.ways(
    view: View, pins: Pins, zoom: Float, state: Protection, killSwitch: Boolean, home: Vec, server: Vec?, source: Vec?, cloud: Offset?, float: Offset?, chosen: Hop?,
    grow: Float, time: Float,
) {
    val px = 1.dp.toPx()
    val dotted = Stroke(2 * px, cap = StrokeCap.Butt, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * px, 5 * px)))
    /** Ein Sprung: Der Bogen steigt von der Kugel auf und weicht auf dem Bildschirm quer zum Weg aus, sonst waeren kurze Wege nur Striche. */
    fun spot(a: Vec, b: Vec, t: Double): Offset? {
        val far = Geo.apart(a, b)
        val flat = view.at(Geo.between(a, b, t), lift(far, zoom, t)) ?: return null
        val p = flat + pins.shift(a) * (1 - t).toFloat() + pins.shift(b) * t.toFloat()
        val hop = (10 * px + view.radius * far.toFloat() * .3f).coerceAtMost(46 * px)
        val from = (view.at(a) ?: return p) + pins.shift(a)
        val to = (view.at(b) ?: return p) + pins.shift(b)
        val long = hypot(to.x - from.x, to.y - from.y).coerceAtLeast(.001f)
        // Quer zum Weg, und zwar nach oben. Bei senkrechten Wegen bleibt so die Seite.
        val nx = -(to.y - from.y) / long
        val ny = (to.x - from.x) / long
        val k = hop * sin(PI * t).toFloat() * if (ny > 0) -1 else 1
        return Offset(p.x + nx * k, p.y + ny * k)
    }
    fun leg(a: Vec, b: Vec): Way = { t -> spot(a, b, t) }
    fun place(v: Vec) = view.at(v)?.plus(pins.shift(v))
    /** Zu allem, was nicht auf der Karte steht, geht es in einem Bogen ueber sie hinweg. */
    fun up(from: Offset?, to: Offset?): Way {
        if (from == null || to == null) return { null }
        val way = to - from
        val side = if (way.x >= 0) 1 else -1
        val bend = ((from + to) / 2f + Offset(way.y, -way.x) * (.26f * side)).let { it.copy(y = it.y.coerceAtLeast(4 * px)) }
        return { t -> val k = t.toFloat(); from * ((1 - k) * (1 - k)) + bend * (2 * k * (1 - k)) + to * (k * k) }
    }
    /** Einen Weg gezeichnet bis [to] (0 bis 1): So baut er sich beim Verbinden auf. [clear] haelt die Landpunkte darunter frei. */
    fun arc(way: Way, to: Float, alpha: Float, stroke: Stroke, clear: Boolean = true) {
        if (to <= 0f) return
        val path = Path()
        var open = false
        for (i in 0..STEPS) {
            val t = (to * i / STEPS).toDouble()
            val p = way(t)
            if (p == null) {
                open = false
                continue
            }
            if (open) path.lineTo(p.x, p.y) else path.moveTo(p.x, p.y)
            open = true
        }
        if (clear) drawPath(path, Ink.copy(alpha = .85f), style = Stroke(stroke.width + 6 * px, cap = StrokeCap.Round))
        drawPath(path, Accent.copy(alpha = alpha), style = stroke)
    }
    /** Lichtimpulse mit Schweif. Vorn hell und breit, hinten laufen sie aus. */
    fun comets(way: Way, count: Int, speed: Float, until: Float, width: Float, alpha: Float = 1f, phase: Float = 0f) {
        for (n in 0 until count) {
            val head = head(n, count, speed, phase, time)
            var last: Offset? = null
            for (k in 0..PARTS) {
                val s = head - TAIL * (1 - k / PARTS.toFloat())
                val p = if (s < 0 || s > until) null else way(s.toDouble())
                val from = last
                if (from != null && p != null) {
                    val f = k / PARTS.toFloat()
                    drawLine(Accent.copy(alpha = alpha * f * f), from, p, width * (.35f + .65f * f) * px, StrokeCap.Round)
                }
                last = p
            }
            if (head <= until) way(head.toDouble())?.let {
                drawCircle(Accent.copy(alpha = .11f * alpha), width * 2.3f * px, it)
                drawCircle(Accent.copy(alpha = alpha), width * .85f * px, it)
            }
        }
    }
    /** Ist der Server der Quelle nicht bekannt, geht es vom letzten Punkt aus in alle Richtungen. */
    fun fan(a: Vec) = List(FAN) { Geo.away(a, 10.0 + it * 360.0 / FAN, FARS[it] / sqrt(zoom.toDouble())) }
        // Nicht zurueck ueber das eigene Zuhause.
        .filter { a === home || Geo.apart(it, home) > Geo.apart(it, a) }

    /** Wohin es von [a] aus weitergeht. */
    fun onward(a: Vec): List<Way> = when {
        cloud != null -> listOf(up(place(a), cloud))
        source != null -> listOf(leg(a, source))
        else -> fan(a).map { leg(a, it) }
    }
    val known = cloud != null || source != null

    val line = Stroke(2 * px)
    val ring = 11 * px
    val main = if (server != null) leg(home, server) else float?.let { up(place(home), it) }
    when {
        main != null -> {
            val tube = (grow * 2).coerceAtMost(1f)
            // Die geschuetzte Strecke ist ein weicher Lichtstrahl: aussen ein Schein, innen ein heller Kern.
            val out = when {
                server != null -> onward(server)
                cloud != null -> listOf(up(float, cloud))
                source != null -> listOf(up(float, place(source)))
                else -> emptyList()
            }
            val reach = (grow * 2 - 1).coerceAtLeast(0f)
            // Ohne Kill-Switch bleibt der direkte Weg offen und koennte bei einem Ausfall benutzt werden.
            if (!killSwitch) onward(home).forEach { arc(it, 1f, (if (known) .7f else .45f) * grow, dotted) }
            out.forEach { arc(it, reach, if (known) .8f else .55f, line) }
            for ((width, alpha) in listOf(18f to .07f, 11f to .11f, 6f to .18f)) arc(main, tube, alpha, Stroke(width * px, cap = StrokeCap.Round), clear = false)
            arc(main, tube, .9f, Stroke(2.2f * px, cap = StrokeCap.Round), clear = false)
            comets(main, 2, SPEED, tube, 3.6f)
            if (known) comets(out[0], 2, SPEED, reach, 2.8f)
            else out.forEachIndexed { n, w -> comets(w, 1, .26f, reach, 2.2f, .9f, n * .37f) }
        }
        state == Protection.Off -> onward(home).forEachIndexed { n, w ->
            arc(w, grow, if (known) .8f else .55f, line)
            if (known) comets(w, 2, SPEED, grow, 2.8f) else comets(w, 1, .22f, grow, 2.2f, .9f, n * .37f)
        }
        state == Protection.Blocked -> onward(home).forEach { arc(it, 1f, (if (known) .6f else .45f) * grow, dotted) }
    }

    fun mark(v: Vec, bright: Boolean) = view.at(v)?.takeIf { view.depth(v) > 0 }?.let { ground ->
        val p = ground + pins.shift(v)
        if (pins.shift(v) != Offset.Zero) {
            // Fein gepunktet, damit ihn niemand mit einem Weg verwechselt, aber vom Sofa aus zu sehen.
            drawLine(Ink.copy(alpha = .85f), ground, p, 6 * px, StrokeCap.Round)
            drawLine(Dim, ground, p, 1.6f * px, StrokeCap.Butt, PathEffect.dashPathEffect(floatArrayOf(2.5f * px, 3.5f * px)))
            drawCircle(Ink, 4.5f * px, ground)
            drawCircle(Accent, 2.4f * px, ground)
        }
        drawCircle(Ink, 6.5f * px, p)
        drawCircle(if (bright) Accent else Dim, 4 * px, p)
        if (bright) {
            val k = (time * .5f) % 1f
            drawCircle(Accent.copy(alpha = .6f * (1 - k)), (5 + 15 * k) * px, p, style = Stroke(1.3f * px))
        }
    }
    if (source != null) mark(source, bright = chosen == Hop.Source)
    if (server != null && grow > .4f) mark(server, bright = chosen == Hop.Vpn || chosen == null)
    mark(home, bright = chosen == Hop.Home || chosen == null && state == Protection.Off)
    if (killSwitch) view.at(home)?.takeIf { view.depth(home) > 0 }?.let { it + pins.shift(home) }?.let { p ->
        // Blockiert staut es sich innen am Ring.
        if (state == Protection.Blocked) for (i in 0 until FAN * 2) {
            val a = (24 + i * 180.0 / FAN) * PI / 180
            drawCircle(Accent.copy(alpha = .75f), 1.3f * px, Offset(p.x + (cos(a) * ring * .7).toFloat(), p.y + (sin(a) * ring * .7).toFloat()))
        }
        drawCircle(Accent.copy(alpha = .07f), ring + 5 * px, p)
        drawCircle(Accent.copy(alpha = .9f), ring, p, style = Stroke(1.5f * px))
    }
}

/** Beschriftet die Stationen. Liegen zwei nah beieinander, weicht die naechste nach oben oder unten aus. */
private fun DrawScope.tags(view: View, pins: Pins, vpn: Vec?, all: List<Pair<Vec, TextLayoutResult>>, others: List<Rect>) {
    val px = 1.dp.toPx()
    val taken = ArrayList<Rect>()
    taken += others
    // Die suedlichste nach unten, der Rest nach oben: So kreuzen sich die Schilder selten.
    val south = all.minByOrNull { it.first.lat }?.first
    for ((v, text) in all) {
        val p = view.at(v)?.plus(pins.shift(v))?.takeIf { view.depth(v) > 0 && it.x in 0f..size.width && it.y in 0f..size.height } ?: continue
        val w = text.size.width.toFloat()
        val h = text.size.height.toFloat()
        val x = (p.x - w / 2).coerceIn(5 * px, size.width - w - 5 * px)
        val above = p.y - h - 17 * px
        val below = p.y + 17 * px
        // Aufgefaechert steht das VPN oben, dann gehoert sein Schild darueber und die anderen darunter.
        val low = if (pins.shift(v) != Offset.Zero) v !== vpn else v === south
        val order = if (low) listOf(below, above) else listOf(above, below)
        val spots = (order + listOf(above - h - 4 * px, below + h + 4 * px)).map { Rect(Offset(x - 5 * px, it), Size(w + 10 * px, h)) }
        val box = spots.firstOrNull { b -> b.top >= 0 && b.bottom <= size.height && taken.none { it.overlaps(b) } } ?: continue
        taken += box
        drawRect(Ink.copy(alpha = .8f), box.topLeft, box.size)
        drawText(text, topLeft = Offset(x, box.top))
    }
}

/** Das VPN, dessen Ort niemand nachgesehen hat. */
private fun DrawScope.unknown(at: Offset, question: TextLayoutResult, label: TextLayoutResult, bright: Boolean) {
    val px = 1.dp.toPx()
    drawCircle(Ink, 17 * px, at)
    drawCircle(Tile, 13 * px, at)
    drawCircle(if (bright) Accent else Dim, 13 * px, at, style = Stroke(1.7f * px))
    drawText(question, topLeft = at - Offset(question.size.width / 2f, question.size.height / 2f))
    val x = (at.x - label.size.width / 2f).coerceIn(5 * px, (size.width - label.size.width - 5 * px).coerceAtLeast(5 * px))
    drawRect(Ink.copy(alpha = .8f), Offset(x - 5 * px, at.y + 19 * px), Size(label.size.width + 10 * px, label.size.height.toFloat()))
    drawText(label, topLeft = Offset(x, at.y + 19 * px))
}

/** Wo ein Lichtimpuls gerade ist, 1 am Ziel. Etwas laenger als der Weg, damit der Schweif dort noch hineinlaufen kann. */
private fun head(n: Int, count: Int, speed: Float, phase: Float, time: Float) = ((n / count.toFloat() + phase + time * speed) % 1f) * (1 + TAIL)

/** Die Wolke, hinter der sich der Server versteckt. Masse in dp, die Form ist 64 breit und 37 hoch. */
internal object Cloud {
    private const val SIZE = 1.25f
    /** Bei welcher Sekunde die Bewegung anfaengt. In Tests steht die Zeit, dort zeigt das einen anderen Augenblick. */
    var from = 0f
    val shape by lazy {
        PathParser().parsePathString(
            "M14,36C6.5,36 1,30.7 1,24C1,17.5 6,12.8 12.2,12.4C14,5.6 20.4,1 28,1C35.8,1 42.4,5.9 44.5,12.9C46,12.3 47.7,12 49.5,12C56.8,12 62.8,17 62.8,24C62.8,31 57,36 50,36Z",
        ).toPath()
    }

    fun scale(px: Float) = SIZE * px

    /** Die erste freie Ecke, oben rechts zuerst. Ist keine frei, die mit dem meisten Platz. */
    fun place(box: Size, px: Float, busy: List<Offset>, left: Boolean = false): Offset {
        val x = 58 * px
        val corners = listOf(
            Offset(box.width - x, 44 * px), Offset(x, 44 * px), Offset(box.width - x, box.height - 62 * px), Offset(x, box.height - 62 * px),
        ).let { if (left) listOf(it[1], it[0], it[3], it[2]) else it }
        fun room(c: Offset) = busy.minOfOrNull { (it - c).getDistance() } ?: Float.MAX_VALUE
        return corners.firstOrNull { room(it) > 100 * px } ?: corners.maxBy(::room)
    }

    /** Wolke samt Schild darunter. */
    fun bounds(at: Offset, px: Float, label: TextLayoutResult): Rect {
        val w = maxOf(64 * scale(px), label.size.width.toFloat())
        return Rect(at.x - w / 2, at.y - 20 * scale(px), at.x + w / 2, at.y + 20 * scale(px) + label.size.height)
    }

    /** Sekunden bis zum naechsten Paket und seit dem letzten. */
    fun meal(time: Float, count: Int = 2): Pair<Float, Float> {
        val round = 1 / SPEED
        val all = (0 until count).map { (1 - head(it, count, SPEED, 0f, time)) / (1 + TAIL) * round }
        val next = all.minOf { if (it >= 0) it else it + round }
        return next to all.minOf { if (it <= 0) -it else round - it }
    }
}

/**
 * Sie schaut den Paketen entgegen, verschluckt sie und stoesst danach ein Woelkchen aus. Waehlt man sie an, schuettelt sie nur
 * den Kopf: Wo der Server steht, verraet sie nicht. Kommt nichts mehr an, schlaeft sie.
 */
private fun DrawScope.cloud(at: Offset, label: TextLayoutResult, sleep: TextLayoutResult, asleep: Boolean, silent: Boolean, fed: Boolean, time: Float) {
    val px = 1.dp.toPx()
    val k = Cloud.scale(px)
    val (next, since) = if (fed && !asleep) Cloud.meal(time) else 9f to 9f
    val gulp = if (since < .45f) sin(since / .45f * PI.toFloat()) else 0f
    val hungry = next < .4f
    // Kopfschuetteln in Schueben, dazwischen Ruhe.
    val shake = if (silent && time % 2.4f < .9f) sin(time * 15f) * 4 * px else 0f
    val middle = at + Offset(shake, 0f)

    if (since < 1.1f) for (i in -1..1) {
        val t = since / 1.1f
        drawCircle(Accent.copy(alpha = .75f * (1 - t)), (1.6f + 2.6f * t) * px, middle + Offset(i * (7 + 6 * t) * px, -(25 + 15 * t + (if (i == 0) 4 else 0)) * px))
    }
    withTransform({
        translate(middle.x, middle.y)
        // Beim Schlucken wird sie kurz breit und flach.
        scale(k * (1 + .12f * gulp), k * (1 - .1f * gulp), Offset.Zero)
        translate(-32f, -19f)
    }) {
        drawPath(Cloud.shape, Ink, style = Stroke(7f, join = StrokeJoin.Round))
        drawPath(Cloud.shape, Tile)
        drawPath(Cloud.shape, Accent, style = Stroke(1.7f, join = StrokeJoin.Round))
        val face = Stroke(1.7f, cap = StrokeCap.Round)
        val blink = time % 3.7f < .13f
        for (x in listOf(24f, 40f)) {
            if (asleep || silent) drawArc(Accent, 15f, 150f, false, Offset(x - 3, 18f), Size(6f, 5f), style = face)
            else if (blink || gulp > .3f) drawLine(Accent, Offset(x - 2.4f, 21.5f), Offset(x + 2.4f, 21.5f), 1.7f, StrokeCap.Round)
            else drawCircle(Accent, 2.3f, Offset(x + sin(time * .7f) * 1.6f, 21f + if (hungry) 1.4f else 0f))
        }
        when {
            asleep -> drawCircle(Accent, 1.5f, Offset(32f, 28f), style = Stroke(1.4f))
            silent -> drawLine(Accent, Offset(28.5f, 28.5f), Offset(35.5f, 28.5f), 1.7f, StrokeCap.Round)
            hungry -> drawOval(Accent, Offset(28.4f, 25f), Size(7.2f, 7f))
            else -> drawArc(Accent, 20f, 140f, false, Offset(28f, 24f), Size(8f, 6f), style = face)
        }
    }
    if (asleep) for (i in 0..2) {
        val t = (time * .35f + i / 3f) % 1f
        drawText(sleep, Accent, middle + Offset((26 + 16 * t) * px, (-24 - 22 * t) * px), alpha = sin(t * PI).toFloat())
    }
    val y = at.y + 19 * k + 5 * px
    drawRect(Ink.copy(alpha = .8f), Offset(at.x - label.size.width / 2f - 5 * px, y), Size(label.size.width + 10 * px, label.size.height.toFloat()))
    drawText(label, topLeft = Offset(at.x - label.size.width / 2f, y))
}

private const val STEPS = 40
/** Umlaeufe eines Lichtimpulses je Sekunde. */
private const val SPEED = .3f
/** Laenge eines Schweifs als Anteil des Wegs, und aus wie vielen Stuecken er besteht. */
private const val TAIL = .34f
private const val PARTS = 16
/** Laenge des groben Rasters in land.bin, danach kommt das feine. */
private const val FAR_BYTES = 1500
private const val FAN = 7
/** Unterschiedlich weit, sonst sieht es nach Stern aus statt nach Netz. */
private val FARS = doubleArrayOf(.5, .85, .62, 1.0, .7, .9, .58)

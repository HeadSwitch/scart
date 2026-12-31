package de.scart.tv.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import de.scart.tv.R
import de.scart.tv.tr
import kotlinx.coroutines.delay

// Die Farben kommen aus dem Skin und aendern sich mit ihm sofort.
val Ink get() = Skins.now.ink
val Paper get() = Skins.now.paper
/** Fliesstext, etwas leiser als [Paper]. */
val Soft get() = Skins.now.soft
val Dim get() = Skins.now.dim
val Faded get() = Skins.now.faded
val Tile get() = Skins.now.tile
/** Flaeche dessen, was angesteuert oder eingeschaltet ist. Darauf steht [Ink]. */
val Accent get() = Skins.now.accent
val Faint = Color(0x1FFFFFFF)

/** Breite der eingeklappten Menueleiste und Rand zum Bildschirm. */
val Rail = 80.dp
val Edge = 40.dp
val Corner = RoundedCornerShape(8.dp)

/** Fuer alles, was auf einen Tastendruck antwortet: sofort fast am Ziel, dann ruhig auslaufend. */
val Swift = CubicBezierEasing(.23f, 1f, .32f, 1f)

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 14.sp,
    color: Color = Paper,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = 1,
    height: TextUnit = TextUnit.Unspecified,
    align: TextAlign = TextAlign.Start,
    /** Gleich breite Zeichen, fuer Messwerte, die sich aendern. */
    mono: Boolean = false,
) = BasicText(
    text, modifier,
    style = TextStyle(color = color, fontSize = size, fontWeight = weight, lineHeight = height, textAlign = align, fontFamily = if (mono) FontFamily.Monospace else null),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

/** Eigene Liniensymbole, 24er-Raster. */
object Icons {
    val Home = line("M4,11L12,4L20,11V20H14.5V14.5H9.5V20H4Z")
    val Search = line("M10.5,4.5A6,6 0 1,0 10.5,16.5A6,6 0 1,0 10.5,4.5M15,15L20,20")
    val Mic = line("M12,3.5A3,3 0 0,0 9,6.5V11.5A3,3 0 0,0 15,11.5V6.5A3,3 0 0,0 12,3.5M5.5,11.5A6.5,6.5 0 0,0 18.5,11.5M12,18V21")
    val Phone = line("M7.5,3.5H16.5V20.5H7.5ZM11,17.5H13")
    val Movies = line("M4,5H20V19H4ZM8,5V19M16,5V19M4,12H8M16,12H20")
    val Series = line("M3.5,7.5H20.5V19.5H3.5ZM8,3.5L12,7.5L16,3.5")
    val Live = line("M12,11.9V12.1M8.8,8.8A4.5,4.5 0 0,0 8.8,15.2M15.2,8.8A4.5,4.5 0 0,1 15.2,15.2M5.8,5.8A8.8,8.8 0 0,0 5.8,18.2M18.2,5.8A8.8,8.8 0 0,1 18.2,18.2")
    val Heart = line("M12,19.5C5,15 3.5,11.5 3.5,9A4.3,4.3 0 0,1 12,7.5A4.3,4.3 0 0,1 20.5,9C20.5,11.5 19,15 12,19.5Z")
    val HeartFull = fill("M12,20C5,15.3 3.2,11.8 3.2,9A4.5,4.5 0 0,1 12,7.2A4.5,4.5 0 0,1 20.8,9C20.8,11.8 19,15.3 12,20Z")
    val Settings = line("M4,7H13M17,7H20M4,17H7M11,17H20M15,5V9M9,15V19")
    val Play = fill("M7,4.5L19.5,12L7,19.5Z")
    val Pause = fill("M6.5,5H10V19H6.5ZM14,5H17.5V19H14Z")
    val Next = fill("M5,5L15,12L5,19ZM16.5,5H19V19H16.5Z")
    val Restart = line("M5,5V10H10M5.5,10A7,7 0 1,1 5,13.5")
    val Audio = line("M4,9.5V14.5H7.5L12,18.5V5.5L7.5,9.5ZM15.5,9A4,4 0 0,1 15.5,15M18,6.5A8,8 0 0,1 18,17.5")
    val Subtitles = line("M3.5,5.5H20.5V18.5H3.5ZM7,12H11M14,12H17M7,15H14")
    val Shield = line("M12,3.5L19,6V11.5C19,16 16,19 12,20.5C8,19 5,16 5,11.5V6Z")
    val ShieldCheck = line("M12,3.5L19,6V11.5C19,16 16,19 12,20.5C8,19 5,16 5,11.5V6ZM8.7,12L11,14.3L15.3,9.7")
    val ShieldOff = line("M12,3.5L19,6V11.5C19,16 16,19 12,20.5C8,19 5,16 5,11.5V6ZM9.5,9.5L14.5,14.5M14.5,9.5L9.5,14.5")
    val Arrow = line("M9,5L16,12L9,19")
    val Copies = line("M4,8.5H15.5V20H4ZM8.5,8.5V4H20V15.5H15.5")
    val Globe = line("M12,3.5A8.5,8.5 0 1,0 12,20.5A8.5,8.5 0 1,0 12,3.5M3.5,12H20.5M12,3.5C8,7.5 8,16.5 12,20.5M12,3.5C16,7.5 16,16.5 12,20.5")
    val Person = line("M12,4A4,4 0 1,0 12,12A4,4 0 1,0 12,4M4.5,20C4.5,16.5 7.8,14.5 12,14.5C16.2,14.5 19.5,16.5 19.5,20")
    val Moon = line("M19.5,14.2A8,8 0 1,1 9.8,4.5A6.3,6.3 0 0,0 19.5,14.2Z")
    val Lock = line("M6,10.5H18V20H6ZM8.5,10.5V7.5A3.5,3.5 0 0,1 15.5,7.5V10.5")
    val Look = line("M12,3.5A8.5,8.5 0 1,0 12,20.5A8.5,8.5 0 1,0 12,3.5M12,3.5V20.5M12,7.5H19.2M12,12H20.5M12,16.5H19.2")
    val Folder = line("M3.5,6H10L12,8.5H20.5V19H3.5Z")
    /** Wolke mit Abspielpfeil: liegt beim Dienst und laeuft von dort. */
    val Cloud = line("M7.5,18.5H17A4,4 0 0,0 17.8,10.6A6,6 0 0,0 6.3,9.8A4.4,4.4 0 0,0 7.5,18.5M10.7,11V15.4L14.3,13.2Z")
    val Server = line("M4,4.5H20V11H4ZM4,13H20V19.5H4ZM7.5,7.75H7.6M7.5,16.25H7.6M11,7.75H16.5M11,16.25H16.5")
    /** Viele, die etwas teilen. */
    val Swarm = line("M12,4.2A2.3,2.3 0 1,0 12,8.8A2.3,2.3 0 1,0 12,4.2M5.8,15A2.3,2.3 0 1,0 5.8,19.6A2.3,2.3 0 1,0 5.8,15M18.2,15A2.3,2.3 0 1,0 18.2,19.6A2.3,2.3 0 1,0 18.2,15M10.8,8.5L7,15.3M13.2,8.5L17,15.3M8.1,17.3H15.9")
    /** Wolke, in die etwas hineingelegt wird. */
    val Save = line("M8,17.5H7.5A4.4,4.4 0 0,1 6.3,8.8A6,6 0 0,1 17.8,9.6A4,4 0 0,1 17,17.5H16M12,20.5V12M8.8,14.8L12,11.6L15.2,14.8")
    val Feed = line("M5,5A14,14 0 0,1 19,19M5,10.5A8.5,8.5 0 0,1 13.5,19M6.2,16.6A1.2,1.2 0 1,0 6.2,19A1.2,1.2 0 1,0 6.2,16.6")
    val Move = line("M12,4V20M8,8L12,4L16,8M8,16L12,20L16,16")
    val Check = line("M5,12.5L10,17.5L19,7")
    val Erase = line("M9,6H20V18H9L3.5,12ZM12,9.5L17,14.5M17,9.5L12,14.5")

    private fun line(d: String) = vector { addPath(addPathNodes(d), stroke = SolidColor(Color.White), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    private fun fill(d: String) = vector { addPath(addPathNodes(d), fill = SolidColor(Color.White)) }
    private fun vector(block: ImageVector.Builder.() -> Unit) =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply(block).build()
}

@Composable
fun Icon(icon: ImageVector, size: Dp = 20.dp, color: Color = Paper, modifier: Modifier = Modifier) =
    androidx.compose.foundation.Image(
        rememberVectorPainter(icon), null, modifier.size(size),
        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color),
    )

/** Merkt sich das zuletzt angesteuerte Element, damit man aus dem Menue dorthin zurueckkommt. */
class LastFocus {
    var at: FocusRequester? = null
}

val LocalLastFocus = staticCompositionLocalOf { LastFocus() }

/** Alles, was man ansteuern kann. Der Inhalt erfaehrt, ob er den Fokus hat. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Target(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    grow: Float = 1f,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val self = remember { FocusRequester() }
    val last = LocalLastFocus.current
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale = animateFloatAsState(if (focused) grow else 1f, tween(140, easing = Swift), label = "scale")
    val push = animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 80 else 160, easing = Swift), label = "push")
    Box(
        modifier
            .onFocusChanged {
                if (it.isFocused && !focused) {
                    last.at = self
                    onFocus()
                }
                focused = it.isFocused
            }
            .graphicsLayer {
                // Gibt unter OK etwas nach. Breite Zeilen nur wenig, sonst wandern ihre Raender sichtbar.
                val s = scale.value * (1 - push.value * minOf(.06f, 8.dp.toPx() / size.width.coerceAtLeast(1f)))
                scaleX = s
                scaleY = s
            }
            // Sonst nimmt nach einer Beruehrung oder Mausbewegung nichts mehr den Fokus an.
            .focusRequester(self)
            .focusProperties { canFocus = true }
            .combinedClickable(touch, null, onLongClick = onLongClick, onClick = onClick),
    ) { content(focused) }
}

@Composable
fun Pill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    onFocus: () -> Unit = {},
) = Target(onClick, modifier, onFocus = onFocus) { focused ->
    val fg = if (focused) Ink else Paper
    Row(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) Accent else if (selected) Color(0x40FFFFFF) else Faint)
            .height(38.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, 16.dp, fg)
        Txt(label, size = 14.sp, color = fg, weight = FontWeight.Medium)
    }
}

fun Modifier.focusFrame(focused: Boolean) =
    if (focused) border(2.dp, Accent, Corner) else this

/**
 * Steht da, wo ein Bild fehlt. Solange es noch laedt, wartet der Text kurz: Sonst blitzt er beim Blaettern bei jedem Poster auf.
 * Kommt das Bild doch noch, blenden beide ineinander.
 */
@Composable
private fun BoxScope.StandIn(text: String, url: String?, loaded: Boolean, failed: Boolean, size: TextUnit, lines: Int) {
    var early by remember(url) { mutableStateOf(url != null) }
    LaunchedEffect(url) {
        delay(PATIENCE)
        early = false
    }
    val alpha = animateFloatAsState(if (!loaded && (failed || !early)) 1f else 0f, tween(FADE), label = "standin")
    val visible by remember { derivedStateOf { alpha.value > 0f } }
    if (visible) Txt(
        text, Modifier.align(Alignment.Center).padding(10.dp).graphicsLayer { this.alpha = alpha.value },
        size = size, color = Dim, weight = FontWeight.Medium, lines = lines, align = TextAlign.Center,
    )
}

/** So lange darf ein Bild laden, bevor sein Titel erscheint. */
const val PATIENCE = 250L
/** Wie lange Bilder einblenden. */
const val FADE = 180

/** Senderlogo, ganz zu sehen statt beschnitten. Fehlt es, steht der Name da. */
@Composable
fun Logo(url: String?, fallback: String, modifier: Modifier = Modifier, space: Dp = 22.dp) {
    var loaded by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier.background(Tile), Alignment.Center) {
        StandIn(fallback, url, loaded, failed, 13.sp, 3)
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize().padding(space), onSuccess = { loaded = true }, onError = { failed = true }, contentScale = ContentScale.Fit)
    }
}

/** Bild mit Ersatz: Fehlt es oder laedt es nicht, steht der Titel auf dunkler Flaeche. */
@Composable
fun Picture(url: String?, fallback: String, modifier: Modifier = Modifier) {
    var loaded by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier.background(Tile)) {
        StandIn(fallback, url, loaded, failed, 12.sp, 4)
        if (url != null) AsyncImage(
            url, null, Modifier.fillMaxSize(),
            onSuccess = { loaded = true }, onError = { failed = true }, contentScale = ContentScale.Crop,
        )
    }
}

@Composable
fun PosterCard(
    name: String, url: String?, onClick: () -> Unit, modifier: Modifier = Modifier,
    logo: Boolean = false, onLongClick: (() -> Unit)? = null, onFocus: () -> Unit = {},
) = Target(onClick, modifier.size(108.dp, 162.dp).semantics { contentDescription = name }, onLongClick, onFocus, 1.07f) { focused ->
    if (logo) androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().clip(Corner).background(Tile).focusFrame(focused)) {
        Logo(url, "", Modifier.fillMaxWidth().weight(1f), 16.dp)
        Txt(name, Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 8.dp), size = 12.sp, weight = FontWeight.Medium, lines = 2, align = TextAlign.Center)
    } else Picture(url, name, Modifier.fillMaxSize().clip(Corner).focusFrame(focused))
}

@Composable
fun WideCard(
    name: String, note: String?, url: String?, fraction: Float, onClick: () -> Unit, modifier: Modifier = Modifier,
    done: Boolean = false, onLongClick: (() -> Unit)? = null, onFocus: () -> Unit = {},
) = Target(onClick, modifier.size(216.dp, 162.dp).semantics { contentDescription = name }, onLongClick, onFocus, 1.05f) { focused ->
    androidx.compose.foundation.layout.Column {
        Box(Modifier.size(216.dp, 121.dp).clip(Corner).focusFrame(focused)) {
            Picture(url, name, Modifier.fillMaxSize())
            if (done) Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB3000000)).padding(4.dp),
            ) { Icon(Icons.Check, 12.dp) }
            if (fraction > 0f && !done) Bar(fraction, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
        Txt(name, Modifier.padding(top = 7.dp), size = 13.sp, weight = FontWeight.Medium, color = if (focused) Paper else Soft)
        if (note != null) Txt(note, size = 11.sp, color = Dim)
    }
}

@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 3.dp) =
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(2.dp)).background(Color(0x59FFFFFF))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(Accent))
    }

/** Poster mit grosser Platzziffer. Die Ziffer steht nur als Umriss, damit das Poster vorn bleibt. */
@Composable
fun RankCard(
    place: Int, name: String, url: String?, onClick: () -> Unit, modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null, onFocus: () -> Unit = {},
) = Target(
    onClick, modifier.size(if (place > 9) 218.dp else 174.dp, 162.dp).semantics { contentDescription = tr(R.string.rank, place, name) },
    onLongClick, onFocus, 1.05f,
) { focused ->
    BasicText(
        "$place", Modifier.align(Alignment.BottomStart).offset(x = 4.dp, y = 26.dp),
        style = TextStyle(
            color = if (focused) Accent else Faded, fontSize = 150.sp, lineHeight = 150.sp, fontWeight = FontWeight.Black,
            letterSpacing = (-12).sp, drawStyle = Stroke(with(LocalDensity.current) { 2.dp.toPx() }),
        ),
        softWrap = false, maxLines = 1, overflow = TextOverflow.Visible,
    )
    Picture(url, name, Modifier.align(Alignment.CenterEnd).size(108.dp, 162.dp).clip(Corner).focusFrame(focused))
}

/** Kachel am Ende einer Reihe. */
@Composable
fun MoreCard(onClick: () -> Unit, modifier: Modifier = Modifier, onFocus: () -> Unit = {}) =
    Target(onClick, modifier.size(108.dp, 162.dp), onFocus = onFocus, grow = 1.07f) { focused ->
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxSize().clip(Corner).background(Tile).focusFrame(focused),
            Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Arrow, 22.dp)
            Txt(tr(R.string.show_all), size = 12.sp, color = Dim)
        }
    }

/** Haelt das angesteuerte Element immer an derselben Stelle, wie bei Fernseh-Oberflaechen ueblich. */
@OptIn(ExperimentalFoundationApi::class)
class Pin(private val at: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - at
}

/** Rollt nur, wenn das Element nicht mit Rand zu sehen ist. */
@OptIn(ExperimentalFoundationApi::class)
class Margin(private val top: Float, private val bottom: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = when {
        offset < top -> offset - top
        offset + size > containerSize - bottom -> minOf(offset + size - containerSize + bottom, offset - top)
        else -> 0f
    }
}

package de.scart.pc

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import kotlinx.coroutines.delay
import org.jetbrains.skia.Rect

fun clock(s: Double) = s.toInt().coerceAtLeast(0).let { if (it >= 3600) "%d:%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) else "%d:%02d".format(it / 60, it % 60) }

/** Das laufende Bild, so gross wie der Platz dafuer. */
@Composable
private fun Screen(mpv: Mpv, modifier: Modifier) = Canvas(modifier.background(Color.Black).onSizeChanged { mpv.size(it.width, it.height) }) {
    mpv.frame
    val image = mpv.image ?: return@Canvas
    drawIntoCanvas { it.nativeCanvas.drawImageRect(image, Rect.makeWH(size.width, size.height)) }
}

private val Nothing by lazy { PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "leer")) }

/** Wer die Maus ruhen laesst, sieht nur den Film. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(app: App) {
    val item = app.playing ?: return
    val mpv = app.mpv ?: return MissingMpv(app)
    var moved by remember { mutableIntStateOf(0) }
    var awake by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(false) }
    var onBar by remember { mutableStateOf(false) }
    LaunchedEffect(moved, mpv.paused, panel, onBar) {
        awake = true
        if (mpv.paused || panel || onBar) return@LaunchedEffect
        delay(2500)
        awake = false
    }
    LaunchedEffect(mpv.ended) { if (mpv.ended && item.episode != null) app.next() }
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerHoverIcon(if (awake) PointerIcon.Default else Nothing)
            .onPointerEvent(PointerEventType.Move) { moved++ }
            .onPointerEvent(PointerEventType.Scroll) { mpv.volume(mpv.volume - it.changes.first().scrollDelta.y * 5); moved++ },
    ) {
        Screen(mpv, Modifier.fillMaxSize().combinedClickable(remember { MutableInteractionSource() }, null, onDoubleClick = { app.full = !app.full }) { if (panel) panel = false else mpv.toggle() })
        AnimatedVisibility(awake, Modifier.fillMaxSize(), enter = fadeIn(tween(120)), exit = fadeOut(tween(260))) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(130.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .7f), Color.Transparent))))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .85f)))))
                Row(Modifier.padding(18.dp, 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    IconButton("Weiterstöbern, der Film läuft klein weiter", Icons.Back, app::shrink, size = 42.dp, color = Paper, keys = "Esc")
                    Column {
                        Txt(item.name, size = 18.sp, weight = FontWeight.Medium)
                        if (item.sub.isNotEmpty()) Txt(item.sub, Modifier.padding(top = 2.dp), size = 13.sp, color = Soft)
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().onPointerEvent(PointerEventType.Enter) { onBar = true }.onPointerEvent(PointerEventType.Exit) { onBar = false }.padding(24.dp, 0.dp, 24.dp, 16.dp),
                ) {
                    Timeline(mpv)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                        IconButton(if (mpv.paused) "Abspielen" else "Pause", if (mpv.paused || mpv.ended) Icons.Play else Icons.Pause, mpv::toggle, size = 46.dp, color = Paper, keys = "Leertaste")
                        IconButton("10 Sekunden zurück", Icons.Restart, { mpv.skip(-10) }, color = Paper, keys = "←")
                        IconButton("10 Sekunden vor", Icons.Forward, { mpv.skip(10) }, color = Paper, keys = "→")
                        IconButton(if (mpv.muted) "Ton an" else "Ton aus", if (mpv.muted || mpv.volume < 1) Icons.Mute else Icons.Volume, mpv::mute, color = Paper, keys = "M")
                        Slider((if (mpv.muted) 0.0 else mpv.volume / 100).toFloat(), Modifier.width(92.dp)) { mpv.volume(it * 100.0) }
                        Txt("${clock(mpv.position)}  /  ${clock(mpv.duration)}", Modifier.padding(start = 16.dp), size = 13.sp, color = Soft)
                        Spacer(Modifier.weight(1f))
                        if (item.episode != null && item.episode.number < 6) IconButton("Nächste Folge", Icons.Next, { app.next() }, color = Paper, keys = "N")
                        Press("Ton und Untertitel", { panel = !panel }, radius = 19.dp) { hovered ->
                            Txt("Ton und Untertitel", Modifier.background(if (panel || hovered) Color.White.copy(alpha = .14f) else Color.Transparent).padding(14.dp, 10.dp), size = 13.sp)
                        }
                        IconButton("Klein in die Ecke", Icons.Corner, app::shrink, color = Paper, keys = "Esc")
                        IconButton(if (app.full) "Fenster" else "Vollbild", if (app.full) Icons.Small else Icons.Full, { app.full = !app.full }, color = Paper, keys = "F")
                    }
                }
                if (panel) Tracks(mpv, Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 92.dp))
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Timeline(mpv: Mpv) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    var over by remember { mutableStateOf<Float?>(null) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val full = maxWidth
    val at = drag ?: if (mpv.duration > 0) (mpv.position / mpv.duration).toFloat().coerceIn(0f, 1f) else 0f
    val show = drag ?: over
    if (show != null && mpv.duration > 0) Txt(
        clock(show * mpv.duration), Modifier.offset((full * show - 26.dp).coerceIn(0.dp, full - 52.dp), (-6).dp).width(52.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF27272A)).padding(9.dp, 5.dp), size = 12.sp,
    )
    Canvas(
        Modifier.padding(top = 26.dp).fillMaxWidth().height(22.dp).pointerHoverIcon(PointerIcon.Hand)
            .onPointerEvent(PointerEventType.Enter) { over = (it.changes.first().position.x / size.width).coerceIn(0f, 1f) }
            .onPointerEvent(PointerEventType.Move) { over = (it.changes.first().position.x / size.width).coerceIn(0f, 1f) }.onPointerEvent(PointerEventType.Exit) { over = null }
            .pointerInput(Unit) { detectTapGestures { mpv.seek(it.x / size.width * mpv.duration) } }
            .pointerInput(Unit) { detectDragGestures({ drag = it.x / size.width }, { drag?.let { d -> mpv.seek(d * mpv.duration) }; drag = null }, { drag = null }) { c, _ -> drag = (c.position.x / size.width).coerceIn(0f, 1f) } },
    ) {
        val thick = if (show != null) 6.dp.toPx() else 4.dp.toPx()
        val y = (size.height - thick) / 2
        val r = CornerRadius(thick / 2)
        drawRoundRect(Color.White.copy(alpha = .25f), Offset(0f, y), Size(size.width, thick), r)
        over?.let { drawRoundRect(Color.White.copy(alpha = .25f), Offset(0f, y), Size(size.width * it, thick), r) }
        drawRoundRect(Paper, Offset(0f, y), Size(size.width * at, thick), r)
        if (show != null) drawCircle(Paper, 7.dp.toPx(), Offset(size.width * at, size.height / 2))
    }
}

@Composable
private fun Slider(value: Float, modifier: Modifier, onChange: (Float) -> Unit) = Canvas(
    modifier.height(38.dp).pointerHoverIcon(PointerIcon.Hand).pointerInput(Unit) { detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectDragGestures { c, _ -> onChange((c.position.x / size.width).coerceIn(0f, 1f)) } },
) {
    val t = 4.dp.toPx()
    val y = (size.height - t) / 2
    drawRoundRect(Color.White.copy(alpha = .25f), Offset(0f, y), Size(size.width, t), CornerRadius(t))
    drawRoundRect(Paper, Offset(0f, y), Size(size.width * value, t), CornerRadius(t))
    drawCircle(Paper, 5.dp.toPx(), Offset((size.width * value).coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), size.height / 2))
}

@Composable
private fun Tracks(mpv: Mpv, modifier: Modifier) = Column(modifier.width(280.dp).shadow(24.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Panel).padding(10.dp)) {
    @Composable fun Line(name: String, on: Boolean, run: () -> Unit) = Press(name, run, Modifier.fillMaxWidth()) { hovered ->
        Row(Modifier.fillMaxWidth().background(if (hovered) Hover else Color.Transparent).padding(10.dp, 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Txt(name, color = if (on) Paper else Soft)
            if (on) Icon(Icons.Check, 14.dp)
        }
    }
    Txt("Ton", Modifier.padding(10.dp, 6.dp), size = 12.sp, color = Dim)
    if (mpv.audio.isEmpty()) Line("Keine Tonspur", false) {}
    mpv.audio.forEach { Line(it.label, it.selected) { mpv.audio(it.id) } }
    Txt("Untertitel", Modifier.padding(10.dp, 12.dp, 10.dp, 6.dp), size = 12.sp, color = Dim)
    Line("Aus", mpv.texts.none { it.selected }) { mpv.text(null) }
    mpv.texts.forEach { Line(it.label, it.selected) { mpv.text(it.id) } }
}

/** Der Film laeuft in der Ecke weiter, waehrend man stoebert. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BoxScope.Mini(app: App) {
    val item = app.playing ?: return
    val mpv = app.mpv ?: return
    val over = remember { MutableInteractionSource() }
    val hovered by over.collectIsHoveredAsState()
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.align(Alignment.BottomEnd).padding(24.dp).width(340.dp).aspectRatio(16 / 9f).shadow(30.dp, shape).clip(shape).hoverable(over)) {
        Screen(mpv, Modifier.fillMaxSize().pointerHoverIcon(PointerIcon.Hand).combinedClickable(remember { MutableInteractionSource() }, null) { app.big = true })
        AnimatedVisibility(hovered || mpv.paused, Modifier.fillMaxSize(), enter = fadeIn(tween(120)), exit = fadeOut(tween(160))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f))) {
                Txt(item.name, Modifier.align(Alignment.TopStart).padding(16.dp, 14.dp).padding(end = 70.dp), weight = FontWeight.Medium)
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    IconButton("Wieder groß", Icons.Full, { app.big = true }, size = 34.dp, color = Paper)
                    IconButton("Schließen", Icons.Close, app::stop, size = 34.dp, color = Paper)
                }
                IconButton(if (mpv.paused) "Abspielen" else "Pause", if (mpv.paused) Icons.Play else Icons.Pause, mpv::toggle, Modifier.align(Alignment.Center), 54.dp, color = Paper)
            }
        }
        if (mpv.duration > 0) Bar((mpv.position / mpv.duration).toFloat(), Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun MissingMpv(app: App) = Column(Modifier.fillMaxSize().background(Ink), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    Txt("Zum Abspielen fehlt mpv", size = 24.sp, weight = FontWeight.Bold)
    Txt("Installiere das Paket „libmpv2“ oder „mpv“ und starte Scart neu.", size = 15.sp, color = Soft)
    Button("Zurück", Icons.Back, app::stop, Modifier.padding(top = 10.dp))
}

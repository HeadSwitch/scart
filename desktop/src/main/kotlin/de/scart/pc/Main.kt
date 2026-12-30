package de.scart.pc

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.awt.FileDialog
import java.io.File
import java.net.URI
import kotlinx.coroutines.delay

fun main(args: Array<String>) = application {
    val app = remember { App().also { a -> args.firstOrNull()?.let(::File)?.takeIf { it.exists() }?.let(a::play) } }
    val state = rememberWindowState(size = DpSize(1320.dp, 860.dp))
    val search = remember { FocusRequester() }
    var typing by remember { mutableStateOf(false) }
    fun quit() {
        app.mpv?.close()
        exitApplication()
    }
    // Balken auf den Seiten laufen mit, waehrend der Film klein in der Ecke spielt.
    LaunchedEffect(app.playing) {
        while (app.playing != null) {
            delay(1000)
            if (app.mpv?.paused == false) app.remember()
        }
    }
    LaunchedEffect(app.full) { if (app.full) state.placement = WindowPlacement.Fullscreen else if (state.placement == WindowPlacement.Fullscreen) state.placement = WindowPlacement.Floating }
    Window(::quit, state, title = app.playing?.let { "${it.name}, Scart" } ?: "Scart", undecorated = true, onPreviewKeyEvent = { keys(app, it, typing, search) }) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(620, 460) }
        CompositionLocalProvider(LocalContextMenuRepresentation provides ScartMenu) {
            Frame(app, state, search, { typing = it }, ::quit)
        }
    }
}

/** Tasten, wie man sie von anderen Playern kennt. Wer einfach lostippt, sucht. */
private fun keys(app: App, e: KeyEvent, typing: Boolean, search: FocusRequester): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    val mpv = app.mpv
    if (e.isCtrlPressed && (e.key == Key.K || e.key == Key.F)) { app.shrink(); search.requestFocus(); return true }
    if (e.isAltPressed && e.key == Key.DirectionLeft) { app.back(); return true }
    if (e.key == Key.Escape) { if (app.full) app.full = false else app.back(); return true }
    if (e.key == Key.MediaPlayPause) { mpv?.toggle(); return true }
    if (app.playing != null && app.big && mpv != null) {
        when (e.key) {
            Key.Spacebar, Key.K -> mpv.toggle()
            Key.DirectionLeft -> mpv.skip(-10)
            Key.DirectionRight -> mpv.skip(10)
            Key.DirectionUp -> mpv.volume(mpv.volume + 5)
            Key.DirectionDown -> mpv.volume(mpv.volume - 5)
            Key.M -> mpv.mute()
            Key.F -> app.full = !app.full
            Key.N -> app.next()
            else -> return false
        }
        return true
    }
    if (typing || e.isCtrlPressed || e.isAltPressed) return false
    val c = e.utf16CodePoint.toChar()
    if (!c.isLetterOrDigit()) return false
    app.open.clear()
    app.query += c
    search.requestFocus()
    return true
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FrameWindowScope.Frame(app: App, state: WindowState, search: FocusRequester, onTyping: (Boolean) -> Unit, quit: () -> Unit) {
    val drop = remember {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = event.dragData() as? DragData.FilesList ?: return false
                app.play(File(URI(files.readFiles().firstOrNull() ?: return false)))
                return true
            }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Ink).dragAndDropTarget({ true }, drop).onPointerEvent(PointerEventType.Press) { if (it.button == PointerButton.Back) app.back() },
    ) {
        val wide = maxWidth > 960.dp
        if (app.playing == null || !app.big) Row(Modifier.fillMaxSize()) {
            Side(app, wide) { window.pick()?.let(app::play) }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.fillMaxSize()) { Browse(app, 56) }
                Top(app, state, search, onTyping, quit)
                if (app.playing != null) Mini(app)
            }
        } else {
            PlayerScreen(app)
            if (!app.full) WindowDraggableArea(Modifier.align(Alignment.TopCenter).padding(start = 420.dp, end = 130.dp).fillMaxWidth().height(40.dp)) {}
            if (!app.full) Box(Modifier.align(Alignment.TopEnd)) { WindowButtons(state, quit) }
        }
    }
}

private fun java.awt.Window.pick(): File? = FileDialog(this as java.awt.Frame, "Video öffnen").run { isVisible = true; files.firstOrNull() }

/** Links steht immer, wo man ist. Im schmalen Fenster bleiben nur die Symbole. */
@Composable
private fun Side(app: App, wide: Boolean, onOpen: () -> Unit) {
    val width by animateDpAsState(if (wide) 208.dp else 68.dp, tween(200, easing = Swift))
    Column(Modifier.width(width).fillMaxHeight().background(Color.Black.copy(alpha = .28f)).padding(12.dp, 14.dp), Arrangement.spacedBy(4.dp)) {
        Box(Modifier.height(48.dp).padding(start = if (wide) 10.dp else 0.dp).fillMaxWidth(), if (wide) Alignment.TopStart else Alignment.TopCenter) { Plug(if (wide) 86 else 44) }
        for ((place, icon) in listOf(Place.Home to Icons.Home, Place.Movies to Icons.Movies, Place.Series to Icons.Series, Place.Favorites to Icons.Heart)) {
            val here = app.place == place && app.query.isEmpty()
            Entry(place.label, icon, here, wide) { app.go(place) }
        }
        Spacer(Modifier.weight(1f))
        Entry("Video öffnen", Icons.Folder, false, wide, onOpen)
    }
}

@Composable
private fun Entry(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, wide: Boolean, onClick: () -> Unit) = Press(label, onClick, Modifier.fillMaxWidth(), 8.dp) { hovered ->
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(if (on) Color.White.copy(alpha = .1f) else if (hovered) Hover else Color.Transparent).padding(start = 12.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, 20.dp, if (on || hovered) Paper else Dim)
        if (wide) Txt(label, color = if (on || hovered) Paper else Soft, weight = if (on) FontWeight.Medium else FontWeight.Normal)
    }
}

/** Der Stecker aus dem Logo von Scart. */
@Composable
private fun Plug(width: Int) {
    val strokes = remember { PathParser().parsePathString("M76,66h-18a12,12 0,0 0,0 24h6a12,12 0,0 1,0 24h-18M126,66h-10a24,24 0,0 0,0 48h10M196,118.5v-52.5h16a13,13 0,0 1,0 26h-16M238,66h36M256,66v52.5").toPath() }
    val fills = remember { PathParser().parsePathString("M137,118.5L155.5,61.5h9L183,118.5h-9.6l-4.2,-13h-18.4l-4.2,13zM153.7,96.5h12.6L160,77.2zM206,94h10.5L233,118.5h-10.5z").toPath().apply { fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd } }
    val outline = remember { Path().apply { moveTo(2f, 2f); lineTo(204f, 2f); lineTo(238f, 36f); lineTo(238f, 98f); lineTo(2f, 98f); close() } }
    Canvas(Modifier.size(width.dp, (width * 100 / 240f).dp)) {
        val k = size.width / 240f
        scale(k, k, Offset.Zero) { drawPath(outline, Paper, style = Stroke(5f, join = StrokeJoin.Round)) }
        val s = size.width * .66f / 232.5f
        drawContext.transform.translate(center.x - 157.75f * s, center.y - 90f * s)
        scale(s, s, Offset.Zero) { drawPath(strokes, Paper, style = Stroke(11f)); drawPath(fills, Paper) }
    }
}

@Composable
private fun FrameWindowScope.Top(app: App, state: WindowState, search: FocusRequester, onTyping: (Boolean) -> Unit, quit: () -> Unit) = WindowDraggableArea(
    Modifier.fillMaxWidth().height(56.dp).pointerInput(Unit) { detectTapGestures(onDoubleTap = { state.toggle() }) },
) {
    Row(Modifier.fillMaxSize().padding(start = 24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        val deep = app.open.isNotEmpty() || app.query.isNotEmpty() || app.place != Place.Home
        if (deep) IconButton("Zurück", Icons.Back, app::back, size = 34.dp, keys = "Esc")
        Box(Modifier.weight(1f)) { Search(app, search, onTyping, Modifier.widthIn(max = 380.dp).fillMaxWidth()) }
        WindowButtons(state, quit)
    }
}

private fun WindowState.toggle() { placement = if (placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized }

@Composable
private fun WindowButtons(state: WindowState, quit: () -> Unit) = Row(Modifier.padding(10.dp), Arrangement.spacedBy(2.dp)) {
    IconButton("Verkleinern", Icons.Min, { state.isMinimized = true }, size = 32.dp, color = Dim)
    IconButton(if (state.placement == WindowPlacement.Maximized) "Wiederherstellen" else "Maximieren", Icons.Max, { state.toggle() }, size = 32.dp, color = Dim)
    IconButton("Schließen", Icons.Close, quit, size = 32.dp, color = Dim)
}

@Composable
private fun Search(app: App, focus: FocusRequester, onTyping: (Boolean) -> Unit, modifier: Modifier) {
    var on by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue()) }
    // Von aussen geaendert, etwa durch Lostippen: Der Zeiger gehoert dann ans Ende.
    if (field.text != app.query) field = TextFieldValue(app.query, TextRange(app.query.length))
    BasicTextField(
        field, { field = it; if (it.text != app.query) { app.open.clear(); app.query = it.text } },
        modifier.focusRequester(focus).onFocusChanged { on = it.isFocused; onTyping(it.isFocused) },
        singleLine = true, textStyle = TextStyle(color = Paper, fontSize = 14.sp, fontFamily = Roboto), cursorBrush = SolidColor(Paper),
        decorationBox = { inner ->
            Row(
                Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = if (on) .12f else .07f))
                    .border(1.dp, if (on) Color.White.copy(alpha = .3f) else Color.Transparent, RoundedCornerShape(18.dp)).padding(horizontal = 13.dp),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                Icon(Icons.Search, 16.dp, Dim)
                Box(Modifier.weight(1f)) {
                    if (field.text.isEmpty()) Txt("Suchen: einfach lostippen", color = Faded)
                    inner()
                }
            }
        },
    )
}

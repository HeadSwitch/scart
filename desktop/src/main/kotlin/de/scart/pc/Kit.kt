package de.scart.pc

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Alles Anklickbare: Zeiger, Druckgefuehl und ein Rahmen, wenn man mit Tab dorthin kommt. */
@Composable
fun Press(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, radius: Dp = 8.dp, sink: Float = .97f,
    content: @Composable (hovered: Boolean) -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val pressed by touch.collectIsPressedAsState()
    val focused by touch.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed) sink else 1f, tween(if (pressed) 80 else 160, easing = Swift))
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.clip(RoundedCornerShape(radius))
            .then(if (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard) Modifier.border(2.dp, Paper, RoundedCornerShape(radius)) else Modifier)
            .pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick).semantics { contentDescription = label },
    ) { content(hovered) }
}

@Composable
fun Button(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, main: Boolean = false) = Press(label, onClick, modifier, 20.dp) { hovered ->
    val fg = if (main) Ink else Paper
    Row(
        Modifier.background(if (main) (if (hovered) Color.White else Color(0xFFE4E4E7)) else Color.White.copy(alpha = if (hovered) .2f else .12f)).height(38.dp).padding(start = 14.dp, end = 18.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, 16.dp, fg)
        Txt(label, color = fg, weight = FontWeight.Medium)
    }
}

/** Symbol ohne Text, dafuer mit Hinweis beim Stehenbleiben. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IconButton(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 38.dp, on: Boolean = false, color: Color = Soft, keys: String? = null) = TooltipArea(
    {
        Row(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF27272A)).padding(10.dp, 6.dp), Arrangement.spacedBy(10.dp)) {
            Txt(label, size = 12.sp)
            if (keys != null) Txt(keys, size = 12.sp, color = Dim)
        }
    },
    modifier, delayMillis = 500, tooltipPlacement = TooltipPlacement.CursorPoint(DpOffset(0.dp, 18.dp)),
) {
    Press(label, onClick, Modifier.size(size), size / 2) { hovered ->
        Box(Modifier.fillMaxSize().background(if (on) Color.White.copy(alpha = .16f) else if (hovered) Color.White.copy(alpha = .1f) else Color.Transparent), Alignment.Center) {
            Icon(icon, size * .5f, if (hovered || on) Paper else color)
        }
    }
}

@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = .3f))) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(Paper))
}

@Composable
fun Picture(name: String, modifier: Modifier = Modifier) = Image(picture(name), null, modifier, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium)

/** Rechtsklick auf einen Titel, ueberall gleich. */
@Composable
fun TitleMenu(app: App, t: Title, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Box(modifier) { ContextMenuArea({
    listOfNotNull(
        ContextMenuItem(if (t.progress in .001f.. .95f) "Fortsetzen" else "Abspielen") { app.play(t) },
        if (t.progress in .001f.. .95f) ContextMenuItem("Von vorn") { app.play(t, restart = true) } else null,
        ContextMenuItem(if (t.key in Library.favorites) "Aus Favoriten entfernen" else "Zu Favoriten hinzufügen") { app.like(t) },
        if (!t.series) ContextMenuItem(if (t.progress > .95f) "Als nicht gesehen markieren" else "Als gesehen markieren") { app.mark(t) } else null,
    )
}, content = content) }

/** Runder Knopf, der erst beim Zeigen erscheint. */
@Composable
fun PlayDot(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 42.dp) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(if (visible) 120 else 90, easing = Swift))
    if (alpha > 0f) Press("Abspielen", onClick, modifier.size(size).graphicsLayer { this.alpha = alpha; scaleX = .9f + .1f * alpha; scaleY = scaleX }, size / 2) { hovered ->
        Box(Modifier.fillMaxSize().background(if (hovered) Color.White else Paper), Alignment.Center) { Icon(Icons.Play, size * .42f, Ink) }
    }
}

@Composable
fun Poster(app: App, t: Title, modifier: Modifier = Modifier) = TitleMenu(app, t) {
    // Eigene Quelle: Auch ueber dem Abspielknopf bleibt die Karte hervorgehoben.
    val over = remember { MutableInteractionSource() }
    val hovered by over.collectIsHoveredAsState()
    Column(modifier.hoverable(over)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2 / 3f)) {
            Press(t.name, { app.open += t }, Modifier.fillMaxSize(), sink = .985f) {
                val shade by animateFloatAsState(if (hovered) .28f else 0f, tween(140, easing = Swift))
                Picture(t.poster, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = shade)))
            }
            PlayDot(hovered, { app.play(t) }, Modifier.align(Alignment.BottomEnd).padding(10.dp))
            if (t.progress in .001f.. .95f) Bar(t.progress, Modifier.align(Alignment.BottomCenter).padding(start = 10.dp, end = if (hovered) 62.dp else 10.dp, bottom = 10.dp))
            if (t.progress > .95f) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = .7f)).padding(5.dp)) { Icon(Icons.Check, 12.dp) }
        }
        Txt(t.name, Modifier.padding(top = 9.dp), size = 13.sp, weight = FontWeight.Medium, color = if (hovered) Paper else Soft)
        Txt("${t.year}", Modifier.padding(top = 2.dp, bottom = 6.dp), size = 12.sp, color = Faded)
    }
}

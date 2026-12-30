package de.scart.pc

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuRepresentation
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.rememberPopupPositionProviderAtPosition

/** Das Menue zum Rechtsklick, in der Schrift und den Farben von Scart. */
object ScartMenu : ContextMenuRepresentation {
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Representation(state: ContextMenuState, items: () -> List<ContextMenuItem>) {
        val open = state.status as? ContextMenuState.Status.Open ?: return
        fun close() { state.status = ContextMenuState.Status.Closed }
        Popup(
            rememberPopupPositionProviderAtPosition(open.rect.center), ::close, PopupProperties(focusable = true),
            onPreviewKeyEvent = { if (it.key == Key.Escape) { close(); true } else false },
        ) {
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.padding(4.dp).shadow(18.dp, shape).clip(shape).background(Color(0xFF1F1F23)).border(1.dp, Color.White.copy(alpha = .08f), shape).padding(5.dp).width(IntrinsicSize.Max).widthIn(min = 190.dp)) {
                items().forEach { item ->
                    Press(item.label, { close(); item.onClick() }, Modifier.fillMaxWidth(), 6.dp, 1f) { hovered ->
                        Txt(item.label, Modifier.fillMaxWidth().background(if (hovered) Color.White.copy(alpha = .1f) else Color.Transparent).padding(12.dp, 9.dp), size = 13.sp, color = if (hovered) Paper else Soft)
                    }
                }
            }
        }
    }
}

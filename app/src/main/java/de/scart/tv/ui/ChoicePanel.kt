package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.Copy
import de.scart.tv.data.Library
import de.scart.tv.tr

class PanelRow(val label: String, val note: String? = null)

/** Auswahl am rechten Rand. Der Fokus bleibt darin, bis etwas gewaehlt oder "Zurueck" gedrueckt wird. */
@Composable
fun ChoicePanel(title: String, rows: List<PanelRow>, chosen: Int, onPick: (Int) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Nach langem Druecken ist OK noch unten. Erst ein neuer Druck waehlt hier etwas aus.
    var fresh by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxHeight().width(340.dp).background(Skins.now.panel.copy(alpha = .99f)).padding(24.dp, 32.dp)
            .onPreviewKeyEvent { e ->
                if (e.key !in OK_KEYS) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) fresh = true
                !fresh
            }
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
        Arrangement.spacedBy(12.dp),
    ) {
        Txt(title, size = 20.sp, weight = FontWeight.Bold)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(rows) { i, row ->
                Target({ onPick(i) }, (if (i == chosen.coerceAtLeast(0)) Modifier.focusRequester(first) else Modifier).fillMaxWidth()) { focused ->
                    val fg = if (focused) Ink else Paper
                    Row(
                        Modifier.fillMaxWidth().height(if (row.note != null) 58.dp else 42.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (focused) Accent else Color.Transparent).padding(horizontal = 12.dp),
                        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(18.dp)) { if (i == chosen) Icon(Icons.Check, 16.dp, fg) }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Txt(row.label, color = fg)
                            row.note?.let { Txt(it, size = 12.sp, color = if (focused) Color(0xFF52525B) else Dim) }
                        }
                    }
                }
            }
        }
    }
}

/** Alle Fassungen eines Titels. Die echte Aufloesung kommt nach, sobald die Quelle sie nennt. */
@Composable
fun CopyPanel(library: Library, copies: List<Copy>, current: String?, onPick: (Copy) -> Unit) {
    val quality = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(copies) { copies.forEach { quality[it.title.key] = library.quality(it.title) } }
    ChoicePanel(
        tr(R.string.copy_choose),
        copies.map { c -> PanelRow(c.label, listOfNotNull(quality[c.title.key]?.ifEmpty { null }, c.place).joinToString("  ·  ")) },
        copies.indexOfFirst { it.title.key == current },
    ) { onPick(copies[it]) }
}

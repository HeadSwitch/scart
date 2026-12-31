package de.scart.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.torrent.Torrents
import de.scart.tv.tr

/** Wie es dem laufenden Torrent geht: Tempo der letzten Minute, wer mitmacht, welche Abschnitte da sind und wie weit Google Drive ist. */
@Composable
fun TorrentPanel(live: Torrents.Live, position: Long, duration: Long, modifier: Modifier = Modifier) {
    val s = live.status
    Column(
        modifier.width(300.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xD9101012)).padding(18.dp, 16.dp), Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
            Txt(tr(R.string.live_rate, Torrents.rate(s.rate)), size = 22.sp, weight = FontWeight.Bold)
            Txt(
                tr(if (s.checking) R.string.live_checking else if (s.enough) R.string.live_enough else if (s.peers == 0) R.string.live_searching else R.string.live_loading),
                size = 12.sp, color = Soft,
            )
        }
        Curve(live.rates)
        Txt(tr(R.string.live_peers, s.seeds, s.peers), size = 13.sp, color = Soft)
        Map(s.map, if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f)
        Txt(tr(R.string.live_ahead, ahead(s.ahead, live.size, duration)), size = 13.sp, color = Soft)
        when (val d = live.saving) {
            null -> Unit
            is Torrents.Saving.Running -> {
                Bar(d.percent / 100f, Modifier.fillMaxWidth(), 4.dp)
                Txt(tr(R.string.live_drive, d.percent), size = 13.sp, color = Soft)
            }
            Torrents.Saving.Done -> Txt(tr(R.string.live_drive_done), size = 13.sp, color = Soft)
            Torrents.Saving.Waiting -> Txt(tr(R.string.live_drive_waiting), size = 13.sp, color = Soft)
            is Torrents.Saving.Failed -> Txt(d.message, size = 13.sp, color = Paper, lines = 3)
        }
    }
}

/** Minuten sagen mehr als Megabyte. Sie gehen erst, wenn der Player die Laenge kennt. */
private fun ahead(bytes: Long, size: Long, duration: Long): String =
    if (duration <= 0 || size <= 0) Torrents.bytes(bytes) else tr(R.string.live_minutes, (duration.toDouble() * bytes / size / 60_000).toInt())

/** Das Tempo der letzten Minute, rechts ist jetzt. */
@Composable
private fun Curve(rates: List<Int>) = Canvas(Modifier.fillMaxWidth().height(44.dp)) {
    drawLine(Color.White.copy(alpha = .12f), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
    if (rates.size < 2) return@Canvas
    val top = rates.max().coerceAtLeast(100_000).toFloat()
    val step = size.width / (Torrents.MINUTE - 1)
    val left = size.width - step * (rates.size - 1)
    fun at(i: Int) = Offset(left + i * step, size.height - rates[i] / top * (size.height - 3.dp.toPx()))
    val line = Path().apply {
        moveTo(at(0).x, at(0).y)
        for (i in 1 until rates.size) lineTo(at(i).x, at(i).y)
    }
    val area = Path().apply {
        addPath(line)
        lineTo(size.width, size.height)
        lineTo(left, size.height)
        close()
    }
    drawPath(area, Brush.verticalGradient(listOf(Accent.copy(alpha = .35f), Accent.copy(alpha = .04f))))
    drawPath(line, Accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Der ganze Film von links nach rechts. Hell ist, was gerade auf dem Geraet liegt, der Strich ist die Stelle, an der man schaut. */
@Composable
private fun Map(cells: List<Boolean>, at: Float) = Canvas(Modifier.fillMaxWidth().height(14.dp)) {
    val y = 4.dp.toPx()
    val high = 6.dp.toPx()
    drawRoundRect(Color.White.copy(alpha = .14f), Offset(0f, y), Size(size.width, high), CornerRadius(high / 2))
    val wide = size.width / cells.size.coerceAtLeast(1)
    var i = 0
    while (i < cells.size) {
        if (!cells[i]) { i++; continue }
        val from = i
        while (i < cells.size && cells[i]) i++
        drawRoundRect(Accent.copy(alpha = .75f), Offset(from * wide, y), Size((i - from) * wide, high), CornerRadius(high / 2))
    }
    val w = 3.dp.toPx()
    drawRoundRect(Color.White, Offset((at * size.width - w / 2).coerceIn(0f, size.width - w), 0f), Size(w, size.height), CornerRadius(w / 2))
}

package de.scart.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.scart.tv.R
import de.scart.tv.data.LeakTest
import de.scart.tv.data.PublicIp
import de.scart.tv.torrent.TorrentException
import de.scart.tv.tr

/** Unter welcher Adresse gehen die Torrents hinaus, und ist es wirklich die des VPN? */
@Composable
fun LeakScreen(app: Ui) {
    var run by remember { mutableIntStateOf(0) }
    var test by remember { mutableStateOf(LeakTest()) }
    var error by remember { mutableStateOf<String?>(null) }
    val button = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        app.claimFocus()
        button.requestFocus()
    }
    LaunchedEffect(run) {
        error = null
        try {
            app.library.leakTest { test = it }
        } catch (e: TorrentException) {
            error = e.message
            test = test.copy(done = true)
        }
    }
    val result = if (error != null) LeakTest.Result.Failed else test.result
    Row(Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = Edge), Arrangement.spacedBy(56.dp), Alignment.CenterVertically) {
        Column(Modifier.width(330.dp), Arrangement.spacedBy(14.dp)) {
            Icon(
                when (result) {
                    LeakTest.Result.Safe -> Icons.ShieldCheck
                    LeakTest.Result.Running -> Icons.Shield
                    else -> Icons.ShieldOff
                },
                56.dp, Paper,
            )
            Txt(
                tr(when (result) {
                    LeakTest.Result.Running -> R.string.leak_running
                    LeakTest.Result.Safe -> R.string.leak_safe
                    LeakTest.Result.Other -> R.string.leak_other
                    LeakTest.Result.Failed -> R.string.leak_failed
                }),
                size = 30.sp, weight = FontWeight.Bold,
            )
            Txt(
                error ?: tr(when (result) {
                    LeakTest.Result.Running -> R.string.leak_text
                    LeakTest.Result.Safe -> R.string.leak_safe_text
                    LeakTest.Result.Other -> R.string.leak_other_text
                    LeakTest.Result.Failed -> R.string.leak_failed_text
                }),
                size = 15.sp, height = 22.sp, color = Soft, lines = 7,
            )
            Pill(tr(R.string.leak_again), {
                if (test.done) {
                    test = LeakTest()
                    run++
                }
            }, Modifier.padding(top = 6.dp).focusRequester(button), Icons.Restart)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
            // Ist die Messung vorbei, kommt nichts mehr nach.
            fun Boolean.waiting() = tr(if (this || test.done) R.string.leak_no_answer else R.string.leak_running)
            Address(tr(R.string.leak_vpn), test.vpn, (test.asked).waiting())
            Address(tr(R.string.leak_torrent), test.torrent, test.asked.waiting())
            Line(tr(R.string.leak_seen), test.seen.joinToString("  ·  ").ifEmpty { tr(if (test.done) R.string.leak_no_answer else R.string.leak_nobody) }, "")
        }
    }
}

@Composable
private fun Address(name: String, ip: PublicIp?, missing: String) = Line(
    name, ip?.address ?: missing, listOfNotNull(ip?.country?.let { java.util.Locale.Builder().setRegion(it).build().getDisplayCountry(de.scart.tv.Language.locale) }, ip?.provider).joinToString("  ·  "),
)

@Composable
private fun Line(name: String, value: String, note: String) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .06f)).padding(20.dp, 16.dp), Arrangement.spacedBy(4.dp),
) {
    Txt(name, size = 13.sp, color = Dim)
    Txt(value, size = 20.sp, weight = FontWeight.SemiBold, lines = 2)
    if (note.isNotEmpty()) Txt(note, size = 13.sp, color = Soft)
}

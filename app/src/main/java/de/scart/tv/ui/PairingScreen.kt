package de.scart.tv.ui

import android.content.Context
import android.text.TextUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.net.Pairing
import de.scart.tv.tr

/** Welche Texte in den Seiten fuers Handy stehen, dort als {{name}}. */
private val PHONE = mapOf(
    "title" to R.string.phone_title, "code" to R.string.phone_code, "send" to R.string.phone_send, "sending" to R.string.phone_sending,
    "checking" to R.string.checking, "too_big" to R.string.phone_too_big, "unreachable" to R.string.phone_unreachable,
    "vpn_setup" to R.string.vpn_setup, "vpn_intro" to R.string.phone_vpn_intro, "vpn_get" to R.string.phone_vpn_get,
    "vpn_get_text" to R.string.phone_vpn_get_text, "proton" to R.string.phone_proton, "mullvad" to R.string.phone_mullvad,
    "open_account" to R.string.phone_open_account, "other" to R.string.phone_other, "other_text" to R.string.phone_other_text,
    "pick" to R.string.phone_pick, "pick_text" to R.string.phone_pick_text, "pick_button" to R.string.phone_pick_button,
    "speak_title" to R.string.phone_speak_title, "speak_intro" to R.string.phone_speak_intro, "speak_hint" to R.string.search_hint,
    "speak_send" to R.string.speak_send,
    "copy" to R.string.phone_copy,
    "lists" to R.string.lists, "link_intro" to R.string.phone_link_intro, "link_m3u" to R.string.phone_link_m3u,
    "link_m3u_text" to R.string.phone_link_m3u_text, "link_epg" to R.string.phone_link_epg, "link_epg_text" to R.string.phone_link_epg_text,
)

/**
 * Eine Seite fuers Handy in der Sprache des Fernsehers. Die Verschluesselung kommt aus pairing.html, damit es sie nur
 * einmal gibt.
 */
fun phonePage(context: Context, page: Int, ready: Map<String, String> = emptyMap()): ByteArray {
    fun text(id: Int) = context.resources.openRawResource(id).use { String(it.readBytes()) }
    val crypto = text(R.raw.pairing).substringAfter("<script>").substringBefore("if(typeof document")
    return text(page).replace("/*KRYPTO*/", crypto)
        .replace(Regex("\\{\\{(\\w+)\\}\\}")) { m ->
            val name = m.groupValues[1]
            if (name == "lang") Language.code else ready[name] ?: TextUtils.htmlEncode(tr(PHONE.getValue(name)))
        }.toByteArray()
}

/** Ein Feld auf der Seite fuers Handy. Zurueck kommt je Feld eine Zeile "id=Text". */
class FormField(val id: String, val label: String, val hint: String = "", val example: String = "", val type: String = "text", val needed: Boolean = true)

/** Eine Seite fuers Handy mit beliebigen Feldern, dazu auf Wunsch ein Link. */
fun phoneForm(
    context: Context, title: String, intro: String, fields: List<FormField>, link: Pair<String, String>? = null,
    /** Was vorher zu tun ist, der Reihe nach. */
    steps: List<String> = emptyList(),
): ByteArray {
    fun safe(text: String) = TextUtils.htmlEncode(text)
    return phonePage(context, R.raw.form, mapOf(
        "form_title" to safe(title), "form_intro" to safe(intro),
        "form_steps" to if (steps.isEmpty()) "" else steps.joinToString("", "<ol>", "</ol>") { "<li>${safe(it)}</li>" },
        "form_link" to link?.let { (name, url) -> "<a href=\"${safe(url)}\" target=\"_blank\" rel=\"noopener noreferrer\">${safe(name)}</a>" }.orEmpty(),
        "form_fields" to fields.joinToString("\n") { f ->
            val hint = if (f.hint.isEmpty()) "" else "<small>${safe(f.hint)}</small>"
            "<label>${safe(f.label)}$hint<input name=\"${f.id}\" type=\"${f.type}\" placeholder=\"${safe(f.example)}\"${if (f.needed) " data-needed" else ""} autocomplete=\"off\" autocapitalize=\"none\" spellcheck=\"false\"></label>"
        },
    ))
}

/** Drei Schritte links, QR-Code rechts. */
@Composable
fun PairingScreen(pairing: Pairing, title: String, steps: List<Pair<String, String>>, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    BackHandler(onBack = onClose)
    val link = pairing.link
    Row(
        Modifier.fillMaxSize().padding(start = Rail + 12.dp, end = 72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Column(Modifier.width(430.dp)) {
            Txt(title, size = 30.sp, weight = FontWeight.Bold)
            if (link == null) Txt(
                tr(R.string.no_home_network),
                Modifier.padding(top = 14.dp), size = 15.sp, height = 22.sp, color = Soft, lines = 3,
            ) else Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(20.dp)) {
                Step(1, tr(R.string.qr_scan), tr(R.string.qr_scan_text))
                steps.forEachIndexed { i, (name, text) -> Step(i + 2, name, text) }
            }
            Pill(tr(R.string.cancel), onClose, Modifier.padding(top = 30.dp).focusRequester(first))
        }
        if (link != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Skin.Standard.paper).padding(18.dp)) { QrCode(link) }
            Txt(tr(R.string.without_camera), Modifier.padding(top = 18.dp), size = 12.sp, color = Dim)
            Txt(pairing.address.orEmpty().removePrefix("http://").trimEnd('/'), Modifier.padding(top = 3.dp), size = 15.sp, weight = FontWeight.Medium)
            Txt(tr(R.string.code_is, pairing.code.chunked(4).joinToString(" ")), Modifier.padding(top = 2.dp), size = 15.sp, weight = FontWeight.Medium)
        }
    }
}

@Composable
fun Step(number: Int, title: String, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Box(Modifier.size(32.dp).clip(CircleShape).background(Color.White.copy(alpha = .12f)), Alignment.Center) {
        Txt("$number", size = 14.sp, weight = FontWeight.SemiBold)
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Txt(title, size = 17.sp, weight = FontWeight.Medium)
        Txt(text, size = 14.sp, color = Dim)
    }
}

fun qrMatrix(text: String): BitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))

@Composable
internal fun QrCode(text: String) {
    val m = remember(text) { qrMatrix(text) }
    Canvas(Modifier.size(212.dp).semantics { contentDescription = tr(R.string.qr_code) }) {
        // Ganze Pixel je Kaestchen, sonst entstehen helle Fugen.
        val cell = kotlin.math.floor(size.width / m.width)
        val start = (size.width - cell * m.width) / 2
        for (y in 0 until m.height) for (x in 0 until m.width) {
            if (m[x, y]) drawRect(Skin.Standard.ink, Offset(start + x * cell, start + y * cell), Size(cell, cell))
        }
    }
}

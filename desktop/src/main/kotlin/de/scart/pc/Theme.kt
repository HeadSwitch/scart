package de.scart.pc

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.skia.Image as SkiaImage

// Dieselben Farben wie in der App fuer Fire TV (Skins.kt).
val Ink = Color(0xFF0B0B0C)
val Panel = Color(0xFF121214)
val Tile = Color(0xFF1A1A1D)
val Paper = Color(0xFFF4F4F5)
val Soft = Color(0xFFD4D4D8)
val Dim = Color(0xFFA1A1AA)
val Faded = Color(0xFF71717A)
val Hover = Color.White.copy(alpha = .07f)
val Swift = CubicBezierEasing(.23f, 1f, .32f, 1f)

val Roboto = FontFamily(
    Font("fonts/Roboto-Regular.ttf", FontWeight.Normal), Font("fonts/Roboto-Medium.ttf", FontWeight.Medium), Font("fonts/Roboto-Bold.ttf", FontWeight.Bold),
)

@Composable
fun Txt(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 14.sp, color: Color = Paper, weight: FontWeight = FontWeight.Normal,
    lines: Int = 1, height: TextUnit = TextUnit.Unspecified,
) = BasicText(
    text, modifier, TextStyle(color = color, fontSize = size, fontWeight = weight, lineHeight = height, fontFamily = Roboto),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

/** Die Symbole der App, dazu ein paar, die es nur am PC braucht. */
object Icons {
    val Home = line("M4,11L12,4L20,11V20H14.5V14.5H9.5V20H4Z")
    val Search = line("M10.5,4.5A6,6 0 1,0 10.5,16.5A6,6 0 1,0 10.5,4.5M15,15L20,20")
    val Movies = line("M4,5H20V19H4ZM8,5V19M16,5V19M4,12H8M16,12H20")
    val Series = line("M3.5,7.5H20.5V19.5H3.5ZM8,3.5L12,7.5L16,3.5")
    val Heart = line("M12,19.5C5,15 3.5,11.5 3.5,9A4.3,4.3 0 0,1 12,7.5A4.3,4.3 0 0,1 20.5,9C20.5,11.5 19,15 12,19.5Z")
    val HeartFull = fill("M12,20C5,15.3 3.2,11.8 3.2,9A4.5,4.5 0 0,1 12,7.2A4.5,4.5 0 0,1 20.8,9C20.8,11.8 19,15.3 12,20Z")
    val Play = fill("M7,4.5L19.5,12L7,19.5Z")
    val Pause = fill("M6.5,5H10V19H6.5ZM14,5H17.5V19H14Z")
    val Next = fill("M5,5L15,12L5,19ZM16.5,5H19V19H16.5Z")
    val Restart = line("M5,5V10H10M5.5,10A7,7 0 1,1 5,13.5")
    val Forward = line("M19,5V10H14M18.5,10A7,7 0 1,0 19,13.5")
    val Volume = line("M4,9.5V14.5H7.5L12,18.5V5.5L7.5,9.5ZM15.5,9A4,4 0 0,1 15.5,15M18,6.5A8,8 0 0,1 18,17.5")
    val Mute = line("M4,9.5V14.5H7.5L12,18.5V5.5L7.5,9.5ZM16,9.5L21,14.5M21,9.5L16,14.5")
    val Back = line("M15,5L8,12L15,19")
    val Folder = line("M3.5,6H10L12,8.5H20.5V19H3.5Z")
    val Check = line("M5,12.5L10,17.5L19,7")
    val Full = line("M4,9V4H9M15,4H20V9M20,15V20H15M9,20H4V15")
    val Small = line("M9,4V9H4M20,9H15V4M15,20V15H20M4,15H9V20")
    val Corner = line("M20,11V5H4V19H10M13,14H20.5V19.5H13Z")
    val Close = line("M6,6L18,18M18,6L6,18")
    val Max = line("M6,6H18V18H6Z")
    val Min = line("M6,12H18")

    private fun line(d: String) = vector { addPath(addPathNodes(d), stroke = SolidColor(Color.White), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    private fun fill(d: String) = vector { addPath(addPathNodes(d), fill = SolidColor(Color.White)) }
    private fun vector(block: ImageVector.Builder.() -> Unit) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply(block).build()
}

@Composable
fun Icon(icon: ImageVector, size: Dp = 20.dp, color: Color = Paper, modifier: Modifier = Modifier) =
    Image(rememberVectorPainter(icon), null, modifier.size(size), colorFilter = ColorFilter.tint(color))

private val pictures = ConcurrentHashMap<String, ImageBitmap>()

fun picture(name: String): ImageBitmap = pictures.getOrPut(name) {
    SkiaImage.makeFromEncoded(object {}.javaClass.getResourceAsStream("/$name")!!.readBytes()).toComposeImageBitmap()
}

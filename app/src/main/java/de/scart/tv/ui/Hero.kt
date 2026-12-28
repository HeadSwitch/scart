package de.scart.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import de.scart.tv.Language
import de.scart.tv.R
import de.scart.tv.data.Extra
import de.scart.tv.data.LIVE
import de.scart.tv.data.Library
import de.scart.tv.data.Title
import de.scart.tv.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Titel samt nachgeladenen Angaben, fertig zum Anzeigen. */
data class Facts(val title: Title, val extra: Extra?) {
    val backdrop get() = extra?.backdrop ?: title.backdrop
    val poster get() = title.poster ?: extra?.poster
    val plot get() = extra?.plot ?: title.plot
    val year get() = extra?.year ?: title.year
    val rating get() = extra?.rating ?: title.rating

    val meta: String
        get() = listOfNotNull(
            extra?.genre ?: title.genre,
            year?.toString(),
            extra?.minutes?.let(::duration),
            rating?.let { "★ " + String.format(Language.locale, "%.1f", it) },
        ).joinToString("  ·  ")
}

fun duration(minutes: Int) = when {
    minutes < 60 -> tr(R.string.minutes, minutes)
    minutes % 60 == 0 -> tr(R.string.hours, minutes / 60)
    else -> tr(R.string.hours_minutes, minutes / 60, minutes % 60)
}

/**
 * Folgt dem Fokus mit etwas Abstand: Beim schnellen Durchblaettern wird nichts geladen, und Bild,
 * Logo und Text wechseln zusammen statt nacheinander.
 */
@Composable
fun FollowFocus(library: Library, focused: Title?, shown: MutableState<Facts?>) {
    LaunchedEffect(focused) {
        val t = focused ?: return@LaunchedEffect
        if (shown.value?.title?.key == t.key) return@LaunchedEffect
        if (t.kind == LIVE) {
            shown.value = Facts(t, null)
            return@LaunchedEffect
        }
        val known = library.dao.extra(t.key)
        if (shown.value != null) delay(220)
        if (known != null) shown.value = Facts(t, known)
        val quick = withTimeoutOrNull(1200) { library.enrich(t, full = false) }
        shown.value = Facts(t, quick ?: known)
        if (quick == null) shown.value = Facts(t, library.enrich(t, full = false))
    }
}

/** Bild ueber die ganze Flaeche, nach links und unten ins Schwarz auslaufend. */
@Composable
fun Backdrop(facts: Facts?, strength: Float = 1f) {
    val wide = facts?.backdrop
    val slide = LocalSlide.current
    // Gegen die Bewegung des Inhalts, damit das Bild beim Oeffnen des Menues stehen bleibt.
    val still = Modifier.fillMaxSize().graphicsLayer { translationX = -MenuShift.toPx() * slide.value }
    Crossfade(wide ?: facts?.poster, still, tween(450), label = "backdrop") { url ->
        Box(
            Modifier.fillMaxSize().drawWithContent {
                drawContent()
                drawRect(Brush.horizontalGradient(0f to Ink.copy(alpha = .93f), .38f to Ink.copy(alpha = .62f), .78f to Color.Transparent))
                drawRect(Brush.verticalGradient(0f to Ink.copy(alpha = .12f), .35f to Ink.copy(alpha = .16f), .5f to Ink.copy(alpha = .4f), .64f to Ink.copy(alpha = .76f), .78f to Ink.copy(alpha = .96f), 1f to Ink))
            },
        ) {
            // Ein hochkantes Poster waere auf voller Breite unscharf, deshalb nur als Andeutung.
            if (url != null) AsyncImage(
                url, null, Modifier.fillMaxSize().alpha(if (url == wide) strength else .3f * strength),
                alignment = Alignment.TopCenter, contentScale = ContentScale.Crop,
            )
        }
    }
    // Ueber dem Bild, sonst waere vom Motiv hier nichts zu sehen.
    if (wide != null || facts?.poster != null) Ambient(strength = .8f)
}

@Composable
fun HeroInfo(facts: Facts, modifier: Modifier = Modifier, plotLines: Int = 3) =
    Column(modifier.width(470.dp), Arrangement.spacedBy(10.dp)) {
        val name = facts.title.name
        var broken by remember(facts.extra?.logo) { mutableStateOf(false) }
        val logo = facts.extra?.logo
        if (logo != null && !broken) AsyncImage(
            logo, name, Modifier.widthIn(max = 300.dp).heightIn(min = 40.dp, max = 92.dp),
            onError = { broken = true }, alignment = Alignment.BottomStart, contentScale = ContentScale.Fit,
        ) else Txt(name, size = 38.sp, weight = FontWeight.Bold, lines = 2, height = 42.sp)
        if (facts.meta.isNotEmpty()) Txt(facts.meta, size = 13.sp, color = Soft, weight = FontWeight.Medium)
        facts.plot?.let { Txt(it, size = 14.sp, height = 20.sp, color = Soft, lines = plotLines) }
    }

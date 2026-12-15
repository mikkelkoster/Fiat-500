package dk.koster.klar.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R

/**
 * The Varme design system's tokens, from FiatPreheat/Varme/Theme.swift.
 * Tailwind colours only, dark only. Colour means a state and each state has one colour.
 */
object V {
    val ground = Color(0xFF09090B)      // zinc-950: the screen; ink on light fills
    val surface = Color(0xFF18181B)     // zinc-900: cards, tiles, sheets
    val raised = Color(0xFF27272A)      // zinc-800: controls on a surface, every border
    val outline = Color(0xFF3F3F46)     // zinc-700: a line that must show on raised
    val text = Color(0xFFF4F4F5)        // zinc-100: values, body; white fills
    val textMuted = Color(0xFFA1A1AA)   // zinc-400: labels, status line, timestamps
    val textFaint = Color(0xFF71717A)   // zinc-500: pending states only
    val positive = Color(0xFF4ADE80)    // green-400: battery ≥ 40 %, charging, locked, switch on
    val heat = Color(0xFFFB923C)        // orange-400: heating
    val climate = Color(0xFFF4F4F5)     // zinc-100, white: the Climate button and its running state
    val climateLight = Color(0xFFFFFFFF) // white: the light that sweeps through it
    val cool = Color(0xFF38BDF8)        // sky-400: cooling, position, route
    val amber = Color(0xFFFBBF24)       // amber-400: battery 15–39 %, lights on
    val danger = Color(0xFFF87171)      // red-400: battery < 15 %, unlocked, failed, delete
    val scrim = Color(0xFF09090B).copy(alpha = 0.55f)

    val radiusCard = 24.dp
    val radiusSheet = 32.dp
    val gutter = 20.dp
    val cardGap = 12.dp
    val buttonHeight = 60.dp

    /** An active fill: the state colour at 12 % behind a border of the full colour. */
    fun activeFill(state: Color) = state.copy(alpha = 0.12f)

    /** Battery bands: green from 40 %, amber from 15 %, red below. */
    fun batteryColor(soc: Double?): Color = when {
        soc == null -> textMuted
        soc >= 40 -> positive
        soc >= 15 -> amber
        else -> danger
    }

    // Type: Sora, one variable font file; each weight is an instance of its wght axis.
    private val soraWeights = listOf(FontWeight.Thin, FontWeight.ExtraLight, FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)
    val soraFamily = FontFamily(
        soraWeights.map { w -> Font(R.font.sora, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight))) },
    )

    fun sora(size: TextUnit, weight: FontWeight = FontWeight.Normal, tracking: TextUnit = TextUnit.Unspecified) =
        TextStyle(fontFamily = soraFamily, fontSize = size, fontWeight = weight, letterSpacing = tracking)

    val title = sora(26.sp, FontWeight.Light)
    val button = sora(17.sp, FontWeight.SemiBold)
    val body = sora(15.sp)
    val label = sora(13.sp)
    /** Eyebrows: 12 sp, 3 sp tracking, upper case, muted. */
    val eyebrow = sora(12.sp, tracking = 3.sp)
}

private val scheme = darkColorScheme(
    primary = V.text,
    onPrimary = V.ground,
    secondary = V.textMuted,
    onSecondary = V.ground,
    background = V.ground,
    onBackground = V.text,
    surface = V.surface,
    onSurface = V.text,
    surfaceVariant = V.raised,
    onSurfaceVariant = V.textMuted,
    outline = V.outline,
    error = V.danger,
    onError = V.ground,
)

@Composable
fun KlarTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}

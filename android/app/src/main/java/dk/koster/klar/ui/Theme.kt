package dk.koster.klar.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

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

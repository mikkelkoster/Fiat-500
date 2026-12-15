package dk.koster.klar.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val START = 135f
private const val SWEEP = 270f

/**
 * A 270° arc, open at the bottom, glowing in its colour: the value large in the middle and what
 * it is under it. Fills and counts up when shown; while charging, light runs along it.
 */
@Composable
fun ArcGauge(
    fraction: Double,
    color: Color,
    value: Double?,
    unit: String,
    caption: String,
    captionColor: Color,
    @DrawableRes captionIcon: Int?,
    modifier: Modifier = Modifier,
    flowing: Boolean = false,
) {
    // Fill and count share one spring, so the number lands with the arc.
    val shown = remember { Animatable(0f) }
    val target = (value ?: 0.0).toFloat()
    LaunchedEffect(target) { shown.animateTo(target, spring(dampingRatio = 0.86f, stiffness = 30f)) }
    val progress = if (target > 0) shown.value / target else 0f
    val end = (fraction.toFloat() * progress).coerceIn(0.01f, 1f)

    val loop = rememberInfiniteTransition(label = "gauge")
    val sweep by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing)), label = "loading")
    val comet by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(2300, easing = LinearEasing)), label = "comet")
    val breathe by loop.animateFloat(0.3f, 1f, infiniteRepeatable(tween(2300), RepeatMode.Reverse), label = "breathe")

    Box(modifier.size(176.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 8.dp.toPx()
            arc(V.outline.copy(alpha = 0.7f), 0f, 1f, stroke)
            if (value == null) {
                // Loading: a short soft light sweeping along the empty arc.
                val length = 0.22f
                val head = sweep * (1 + length)
                arc(V.text.copy(alpha = 0.35f), (head - length).coerceAtLeast(0f), head.coerceAtMost(1f), stroke)
            } else {
                // The glow: wider, fainter copies under the arc.
                for (i in 10 downTo 1) arc(color.copy(alpha = 0.045f), 0f, end, stroke + i * 3.dp.toPx())
                arc(color, 0f, end, stroke)
                if (flowing && progress >= 0.99f) {
                    // Charge flowing in: a comet of light runs the arc into the knob.
                    arc(color.copy(alpha = 0.12f * breathe), 0f, end, stroke + 10.dp.toPx())
                    val tail = 0.16f
                    val head = -0.02f + (end + tail + 0.02f) * comet
                    val from = (head - tail).coerceAtLeast(0f)
                    val to = min(head, end)
                    if (to > from) {
                        arc(Color.White.copy(alpha = 0.25f), from, to, stroke + 8.dp.toPx())
                        arc(Color.White.copy(alpha = 0.8f), from, to, 4.dp.toPx())
                    }
                }
                // The knob where it ends, riding along as it fills.
                val p = point(end)
                drawCircle(color.copy(alpha = 0.45f), 13.dp.toPx(), p)
                drawCircle(V.text, 8.dp.toPx(), p)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = 4.dp)) {
            if (value == null) {
                Box(
                    Modifier
                        .padding(vertical = 12.dp)
                        .size(88.dp, 46.dp)
                        .graphicsLayer { alpha = 0.45f + 0.45f * breathe }
                        .clip(RoundedCornerShape(10.dp))
                        .background(V.raised),
                )
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "${shown.value.roundToInt()}",
                        style = V.sora(60.sp, FontWeight.Thin, tracking = (-2).sp),
                        color = V.text,
                    )
                    Text(unit, style = V.sora(17.sp), color = V.textMuted, modifier = Modifier.padding(start = 3.dp, bottom = 14.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                captionIcon?.let { PhIcon(it, 14.dp, captionColor) }
                Text(caption, style = V.label, color = captionColor)
            }
        }
    }
}

/** An arc from [from] to [to] (shares of the 270°), inset so wide strokes stay inside. */
private fun DrawScope.arc(color: Color, from: Float, to: Float, width: Float) {
    if (to <= from) return
    val inset = 4.dp.toPx()
    drawArc(
        color = color,
        startAngle = START + SWEEP * from,
        sweepAngle = SWEEP * (to - from),
        useCenter = false,
        topLeft = Offset(inset, inset),
        size = Size(size.width - 2 * inset, size.height - 2 * inset),
        style = Stroke(width, cap = StrokeCap.Round),
    )
}

private fun DrawScope.point(fraction: Float): Offset {
    val inset = 4.dp.toPx()
    val r = (size.minDimension - 2 * inset) / 2
    val a = Math.toRadians((START + SWEEP * fraction).toDouble())
    return Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat())
}

/** Battery and range as pages you swipe between, with the dots up in the arc's opening. */
@Composable
fun GaugePager(state: PagerState, modifier: Modifier = Modifier, page: @Composable (Int) -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy((-4).dp)) {
        HorizontalPager(state, modifier = Modifier.width(250.dp).height(188.dp)) { index ->
            val offset = abs((state.currentPage - index) + state.currentPageOffsetFraction).coerceAtMost(1f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = 1 - 0.1f * offset
                        scaleX = s; scaleY = s
                        alpha = (1 - offset * 2).coerceAtLeast(0f)
                    },
                contentAlignment = Alignment.Center,
            ) { page(index) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            repeat(state.pageCount) { i ->
                val on = 1 - abs(state.currentPage + state.currentPageOffsetFraction - i).coerceAtMost(1f)
                Box(
                    Modifier
                        .height(6.dp)
                        .width(6.dp + 7.dp * on)
                        .clip(CircleShape)
                        .background(if (on > 0.5f) V.text else V.outline),
                )
            }
        }
    }
}

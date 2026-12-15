package dk.koster.klar.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dk.koster.klar.R
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// MARK: Climate

enum class HeatPhase { IDLE, CONNECTING, STARTING, RUNNING, STOPPING }

/**
 * Climate, in one piece from tap to running and back: the white glass turns into the dark capsule
 * with a green edge, the fan into a spinner and then a breathing dot, and Stop grows in on the right.
 */
@Composable
fun HeatControl(phase: HeatPhase, minutesLeft: Int, canStart: Boolean, start: () -> Unit, stop: () -> Unit, modifier: Modifier = Modifier) {
    val active = phase != HeatPhase.IDLE
    val on = V.positive
    val ink by animateColorAsState(if (active) on else V.ground, label = "ink")
    val pulse = rememberInfiniteTransition(label = "pulse")
    val dot by pulse.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "dot")
    Box(
        modifier
            .fillMaxWidth()
            .height(60.dp)
            .graphicsLayer { alpha = if (active || canStart) 1f else 0.5f },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (active) Modifier.clip(CircleShape).background(V.ground).background(V.activeFill(on)).border(1.5.dp, on, CircleShape)
                    else Modifier.glassCapsule(V.climate),
                )
                .pressable(enabled = !active && canStart, onClick = start),
        ) {
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(start = if (active) 22.dp else 0.dp, end = if (active) 100.dp else 0.dp),
                horizontalArrangement = if (active) Arrangement.Start else Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when (phase) {
                        HeatPhase.IDLE -> PhIcon(R.drawable.ph_wind, 20.dp, ink)
                        HeatPhase.RUNNING -> Box(Modifier.size(10.dp).graphicsLayer { alpha = dot; scaleX = 0.9f + 0.2f * dot; scaleY = scaleX }.clip(CircleShape).background(on))
                        else -> CircularProgressIndicator(color = on, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
                val label = when (phase) {
                    HeatPhase.IDLE -> stringResource(R.string.climate)
                    // Same words while sending and while the car answers, so nothing flickers in between.
                    HeatPhase.CONNECTING, HeatPhase.STARTING -> stringResource(R.string.connecting)
                    HeatPhase.RUNNING -> stringResource(R.string.climate_on_min, minutesLeft)
                    HeatPhase.STOPPING -> stringResource(R.string.stopping)
                }
                AnimatedContent(label, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "heat") {
                    Text(it, style = V.button, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        AnimatedVisibility(
            active,
            enter = scaleIn(initialScale = 0.6f) + fadeIn(),
            exit = scaleOut(targetScale = 0.8f) + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
        ) {
            // Nothing to stop until the start command is with the car.
            val enabled = phase != HeatPhase.CONNECTING && phase != HeatPhase.STOPPING
            Box(
                Modifier
                    .height(44.dp)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
                    .clip(CircleShape)
                    .background(V.climate)
                    .pressable(enabled = enabled, onClick = stop)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.stop), style = V.body, color = V.ground)
            }
        }
    }
}

// MARK: Lock slider

/** White (zinc-100) at 0 to red (red-400) at 1. */
private fun mix(t: Float): Color {
    val c = t.coerceIn(0f, 1f)
    fun lerp(a: Int, b: Int) = (a + (b - a) * c) / 255f
    return Color(lerp(244, 248), lerp(244, 113), lerp(245, 113))
}

/**
 * A switch you slide: the knob rests left while the car is locked and right while it's unlocked,
 * so where it sits is the car's state. Slide it across to change it; a finished slide holds there
 * until the car answers. Red only once the car has said it's unlocked. With the state unknown the
 * knob rests in the middle and goes either way.
 *
 * @param locked the car's lock as last reported; null when Fiat didn't say.
 * @param pending while a command is on its way: true when unlocking, false when locking.
 */
@Composable
fun UnlockSlider(locked: Boolean?, pending: Boolean?, busy: Boolean, modifier: Modifier = Modifier, onComplete: (unlock: Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var heading by remember { mutableStateOf<Boolean?>(null) }
    val drag = remember { Animatable(0f) }
    // A new report, or the command finished: the knob goes where the car is.
    LaunchedEffect(locked, busy) { if (!busy) heading = null }

    val side: Boolean? = heading ?: pending ?: locked?.let { !it }
    val unlockedSide = side ?: false
    val red by animateColorAsState(
        if (locked == false && pending == null && heading == null) V.danger else Color.Transparent, tween(600), label = "red",
    )
    val redAmount = red.alpha
    val lockedLabel = stringResource(if (locked == false) R.string.ok_unlocked else R.string.ok_locked)

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(60.dp)
            .graphicsLayer { alpha = if (busy && pending == null) 0.75f else 1f }
            .semantics { contentDescription = lockedLabel },
    ) {
        val density = LocalDensity.current
        val knob = 50.dp
        val travel = with(density) { (maxWidth - knob - 10.dp).toPx() }
        val rest = side?.let { if (it) travel else 0f } ?: (travel / 2)
        val position = (rest + drag.value).coerceIn(0f, travel)
        val along = if (travel > 0) position / travel else 0f
        val away = if (travel > 0) abs(position - rest) / travel else 0f

        Box(
            Modifier
                .fillMaxSize()
                .shadow(if (redAmount > 0) 14.dp * redAmount else 0.dp, CircleShape, ambientColor = V.danger, spotColor = V.danger)
                .glassCapsule()
                .background(V.danger.copy(alpha = 0.10f * redAmount), CircleShape)
                .border(1.5.dp, V.danger.copy(alpha = 0.7f * redAmount), CircleShape),
        )
        // The words sit in the space the knob isn't in.
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = if (side == false) knob else 8.dp, end = if (side == true) knob else 8.dp)
                .graphicsLayer { alpha = (1 - away * 1.6f).coerceIn(0f, 1f) },
            contentAlignment = Alignment.Center,
        ) {
            val style = V.eyebrow
            when {
                pending != null -> Text(stringResource(if (pending) R.string.slider_unlocking else R.string.slider_locking), style = style, color = V.text.copy(alpha = 0.7f))
                side == null -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.slider_lock), style = style, color = V.textMuted, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.width(60.dp))
                    Text(stringResource(R.string.slider_unlock), style = style, color = V.textMuted, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                else -> Text(
                    stringResource(if (unlockedSide) R.string.slider_unlocked else R.string.slider_locked),
                    style = style.copy(letterSpacing = style.letterSpacing * (2f / 3f)),
                    color = if (unlockedSide) V.danger else V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val knobColor = mix(redAmount)
        Box(
            Modifier
                .offset { IntOffset((with(density) { 5.dp.toPx() } + position).roundToInt(), with(density) { 5.dp.toPx() }.roundToInt()) }
                .size(knob)
                .clip(CircleShape)
                .background(knobColor)
                .glassCapsule()
                .draggable(
                    orientation = Orientation.Horizontal,
                    enabled = !busy && heading == null,
                    state = rememberDraggableState { delta -> scope.launch { drag.snapTo(drag.value + delta) } },
                    onDragStopped = {
                        val end = (rest + drag.value).coerceIn(0f, travel)
                        // Right to unlock, left to lock; from the middle, either.
                        val unlock: Boolean? = when {
                            locked != false && end >= travel * 0.85f -> true
                            locked != true && end <= travel * 0.15f -> false
                            else -> null
                        }
                        if (unlock != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            heading = unlock
                            drag.snapTo(0f)
                            onComplete(unlock)
                        } else {
                            drag.animateTo(0f, spring(dampingRatio = 0.8f))
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                pending != null -> CircularProgressIndicator(color = V.ground, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                side == null && abs(drag.value) < 12 -> Row {
                    PhIcon(R.drawable.ph_caret_right, 14.dp, V.ground, Modifier.graphicsLayer { rotationZ = 180f })
                    PhIcon(R.drawable.ph_caret_right, 14.dp, V.ground)
                }
                else -> PhIcon(if (along < 0.5f) R.drawable.ph_lock else R.drawable.ph_lock_open, 20.dp, V.ground)
            }
        }
    }
}

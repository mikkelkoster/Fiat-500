package dk.koster.klar.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R

/** A Phosphor icon (regular weight), tinted like text. */
@Composable
fun PhIcon(@DrawableRes icon: Int, size: Dp = 22.dp, tint: Color = V.text, modifier: Modifier = Modifier) {
    Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

// iOS 26's Liquid Glass has no Android equivalent; a translucent fill with a light edge and a soft
// sheen across the top reads the same on the dark ground.

/** Glass in [shape], optionally tinted. */
fun Modifier.glass(shape: Shape, tint: Color? = null, tintAlpha: Float = 0.85f): Modifier = this
    .clip(shape)
    .background(Color.White.copy(alpha = 0.07f))
    .then(if (tint != null) Modifier.background(tint.copy(alpha = tintAlpha)) else Modifier)
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent)))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.05f))), shape)

fun Modifier.glassCapsule(tint: Color? = null) = glass(CircleShape, tint)

fun Modifier.glassTile(tint: Color? = null) = glass(RoundedCornerShape(V.radiusCard), tint, tintAlpha = 0.18f)

/** Buttons give slightly under the finger. */
@Composable
fun Modifier.pressable(enabled: Boolean = true, role: Role = Role.Button, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "press")
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (pressed) 0.85f else 1f }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/** The app's button: white and bold when prominent, a raised capsule otherwise. */
@Composable
fun VButton(
    title: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    prominent: Boolean = true,
    loading: Boolean = false,
    enabled: Boolean = true,
    height: Dp = V.buttonHeight,
    onClick: () -> Unit,
) {
    val ink = if (prominent) V.ground else V.text
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(CircleShape)
            .background(if (prominent) V.text else V.raised)
            .then(if (prominent) Modifier else Modifier.border(1.dp, V.raised, CircleShape))
            .pressable(enabled = enabled, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(color = ink, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
        } else if (icon != null) {
            PhIcon(icon, 20.dp, ink)
            Spacer(Modifier.width(10.dp))
        }
        Text(title, style = if (prominent) V.button else V.body, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun VCloseButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .glassCapsule()
            .pressable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ph_x), contentDescription = stringResource(R.string.close), tint = V.text, modifier = Modifier.size(18.dp))
    }
}

data class ToastItem(val title: String, val detail: String? = null, val isError: Boolean = false, val id: Long = System.nanoTime())

@Composable
fun VToast(item: ToastItem, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(horizontal = V.gutter)
            .fillMaxWidth()
            .clip(RoundedCornerShape(V.radiusCard))
            .background(V.raised)
            .border(1.dp, V.outline, RoundedCornerShape(V.radiusCard))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (item.isError) V.danger else V.positive))
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = V.body, color = V.text)
            item.detail?.let { Text(it, style = V.label, color = V.textMuted) }
        }
    }
}

/** One of the square buttons under Climate: an icon over a word, glass, coloured by state. */
@Composable
fun ActionTile(
    @DrawableRes icon: Int,
    title: String,
    state: TileState,
    modifier: Modifier = Modifier,
    busyTitle: String? = null,
    onClick: () -> Unit,
) {
    val color = when (state) {
        TileState.ACTIVE -> V.amber
        TileState.ALERT -> V.danger
        TileState.PENDING -> V.textMuted
        TileState.UNAVAILABLE -> V.textFaint
        TileState.IDLE -> V.text
    }
    Column(
        modifier
            .height(78.dp)
            .glassTile(if (state == TileState.ALERT) V.danger else if (state == TileState.ACTIVE) V.amber else null)
            .pressable(enabled = state == TileState.IDLE || state == TileState.ALERT || state == TileState.ACTIVE, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedContent(state == TileState.PENDING, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tile") { pending ->
            Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                if (pending) CircularProgressIndicator(color = V.text, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                else PhIcon(icon, 26.dp, color)
            }
        }
        Text(
            if (state == TileState.PENDING) busyTitle ?: title else title,
            style = V.sora(14.sp),
            color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** `alert`: something left open (the boot unlocked); red, and a tap closes it. */
enum class TileState { IDLE, ACTIVE, ALERT, PENDING, UNAVAILABLE }

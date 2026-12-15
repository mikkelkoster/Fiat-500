package dk.koster.klar.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dk.koster.klar.R
import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.model.Availability
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Where the car last reported itself: Update to ask the car again, the position, Directions
 * (Google Maps, walking) and Flash lights.
 *
 * With a Google Maps API key built in, the position on a map. Without one, a plain card shows the
 * position and opens it in Google Maps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindCarSheet(controller: CarController, state: CarState, now: Instant, onDismiss: () -> Unit, pro: (() -> Unit) -> Unit = { it() }, hasMap: Boolean = false) {
    val context = LocalContext.current
    val location = state.location
    var address by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { controller.loadLocation() }
    LaunchedEffect(location) { address = location?.let { address(context, it) } }
    val flashing = state.isRunning(RemoteCommand.LIGHTS) || state.isRunning(RemoteCommand.HORN_LIGHTS)
    val updating = state.isRunning(RemoteCommand.LOCATE)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = V.gutter).padding(top = 14.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.find_car).uppercase(), style = V.eyebrow, color = V.textMuted)
                    Text(address ?: state.carName, style = V.title, color = V.text)
                    location?.updatedAt?.let { Text(Texts.seen(context, it, now), style = V.label, color = V.textMuted) }
                }
                Spacer(Modifier.width(12.dp))
                VCloseButton(onDismiss)
            }

            Box(
                Modifier
                    .padding(horizontal = V.gutter)
                    .padding(top = 16.dp)
                    .fillMaxWidth()
                    .height(380.dp)
                    .clip(RoundedCornerShape(V.radiusCard))
                    .background(V.raised)
                    .border(1.dp, V.raised, RoundedCornerShape(V.radiusCard)),
            ) {
                if (location != null && hasMap) {
                    KlarMap(car = dk.koster.klar.core.LatLng(location.latitude, location.longitude), destination = null, line = emptyList(), modifier = Modifier.fillMaxSize())
                } else if (location != null) {
                    PositionCard(location) { openInMaps(context, location, state.plate.ifEmpty { state.carName }) }
                } else {
                    Text(
                        state.locationError ?: stringResource(R.string.loading_position),
                        style = V.body, color = V.textMuted,
                        modifier = Modifier.align(Alignment.Center).padding(V.gutter),
                    )
                }
                // Asks the car where it is now.
                Row(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(V.surface.copy(alpha = 0.92f))
                        .border(1.dp, V.raised, CircleShape)
                        .pressable(enabled = !state.isBusy && state.availability(RemoteCommand.LOCATE) == Availability.AVAILABLE) {
                            controller.perform(RemoteCommand.LOCATE)
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (updating) CircularProgressIndicator(color = V.text, strokeWidth = 1.5.dp, modifier = Modifier.size(14.dp))
                    else PhIcon(R.drawable.ph_arrows_clockwise, 14.dp)
                    Text(stringResource(if (updating) R.string.asking_car else R.string.update), style = V.label, color = V.text)
                }
            }

            Row(
                Modifier.padding(horizontal = V.gutter).padding(top = 14.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VButton(
                    stringResource(R.string.directions), Modifier.weight(1f), icon = R.drawable.ph_navigation_arrow,
                    enabled = location != null,
                ) { location?.let { directions(context, it) } }
                VButton(
                    stringResource(if (flashing) R.string.flashing else R.string.flash_lights), Modifier.weight(1f),
                    icon = R.drawable.ph_sun, prominent = false, loading = flashing,
                    enabled = !state.isBusy && state.availability(state.findCommand) == Availability.AVAILABLE,
                ) { pro { controller.perform(state.findCommand) } }
            }
        }
    }
}

/** The position on a quiet grid, the car in the middle, and where to open it. */
@Composable
private fun PositionCard(location: CarLocation, onOpen: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 36.dp.toPx()
            val line = V.outline.copy(alpha = 0.35f)
            var x = (size.width / 2) % step
            while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
            var y = (size.height / 2) % step
            while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += step }
            // A ring around the car: the position is within a few metres, or approximate.
            drawCircle(V.cool.copy(alpha = 0.10f), 70.dp.toPx(), center)
            drawCircle(V.cool.copy(alpha = 0.5f), 70.dp.toPx(), center, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 10f))))
        }
        Box(
            Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape).background(V.text),
            contentAlignment = Alignment.Center,
        ) { PhIcon(R.drawable.ph_car, 22.dp, V.ground) }
        Column(
            Modifier.align(Alignment.BottomStart).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "%.5f, %.5f".format(Locale.ROOT, location.latitude, location.longitude),
                style = V.label, color = V.textMuted,
            )
            Row(
                Modifier.pressable(onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.open_in_maps), style = V.body.copy(textDecoration = TextDecoration.Underline), color = V.text)
                PhIcon(R.drawable.ph_arrow_up_right, 14.dp)
            }
        }
    }
}

/** Google Maps, walking from wherever the phone is (Apple Maps with dirflg=w on iOS). */
private fun directions(context: Context, location: CarLocation) = open(
    context,
    Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${location.latitude},${location.longitude}&travelmode=walking"),
)

/** The position in whatever maps app the phone has, Google Maps first. */
private fun openInMaps(context: Context, location: CarLocation, label: String) = open(
    context,
    Uri.parse("geo:${location.latitude},${location.longitude}?q=${location.latitude},${location.longitude}(${Uri.encode(label)})"),
)

private fun open(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // No maps app: the web address opens in a browser.
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=${uri.schemeSpecificPart.substringBefore('?')}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** The street and number the car stands at, or the town; null where the phone has no geocoder. */
private suspend fun address(context: Context, location: CarLocation): String? {
    if (!Geocoder.isPresent()) return null
    val geocoder = Geocoder(context, Locale.getDefault())
    val found = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            suspendCancellableCoroutine { cont ->
                geocoder.getFromLocation(location.latitude, location.longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<android.location.Address>) { cont.resume(addresses.firstOrNull()) }
                    override fun onError(errorMessage: String?) { cont.resume(null) }
                })
            }
        } else {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(location.latitude, location.longitude, 1)?.firstOrNull()
            }
        }
    }.getOrNull() ?: return null
    return listOfNotNull(found.thoroughfare, found.subThoroughfare).joinToString(" ").ifEmpty { null } ?: found.locality
}

package dk.koster.klar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.MarkerComposable
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import dk.koster.klar.R
import dk.koster.klar.core.LatLng
import com.google.android.gms.maps.model.LatLng as GLatLng

/**
 * A map for looking, not panning (Find car, the route of a trip): the car, the destination and
 * the route's line, framed to fit, dark like the rest of Klar. Only drawn when a Maps API key is
 * built in; callers show their map-less card otherwise.
 */
@Composable
fun KlarMap(car: LatLng?, destination: LatLng?, line: List<LatLng>, modifier: Modifier = Modifier) {
    val points = (listOfNotNull(car, destination) + line).map { GLatLng(it.latitude, it.longitude) }
    if (points.isEmpty()) return
    val camera = rememberCameraPositionState { position = CameraPosition.fromLatLngZoom(points.first(), 15f) }
    val properties = remember { MapProperties(mapStyleOptions = MapStyleOptions(DARK_STYLE)) }
    val ui = remember {
        MapUiSettings(
            compassEnabled = false, mapToolbarEnabled = false, myLocationButtonEnabled = false,
            rotationGesturesEnabled = false, scrollGesturesEnabled = false, tiltGesturesEnabled = false,
            zoomControlsEnabled = false, zoomGesturesEnabled = false, indoorLevelPickerEnabled = false,
        )
    }
    GoogleMap(
        modifier = modifier,
        cameraPositionState = camera,
        properties = properties,
        uiSettings = ui,
        onMapLoaded = {
            if (points.size > 1) {
                val bounds = LatLngBounds.builder().apply { points.forEach { include(it) } }.build()
                camera.move(CameraUpdateFactory.newLatLngBounds(bounds, 160))
            }
        },
    ) {
        if (line.size >= 2) Polyline(points = line.map { GLatLng(it.latitude, it.longitude) }, color = V.cool, width = 14f)
        car?.let { pin(it, R.drawable.ph_car, V.text) }
        destination?.let { pin(it, R.drawable.ph_map_pin, V.cool) }
    }
}

@Composable
private fun pin(at: LatLng, icon: Int, fill: androidx.compose.ui.graphics.Color) {
    val state = remember(at) { MarkerState(position = GLatLng(at.latitude, at.longitude)) }
    MarkerComposable(keys = arrayOf(at, icon), state = state, anchor = androidx.compose.ui.geometry.Offset(0.5f, 0.5f)) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            PhIcon(icon, 16.dp, V.ground)
        }
    }
}

/** Google's dark map style, with points of interest left out (iOS: `.excludingAll`). */
private const val DARK_STYLE = """[
  {"elementType":"geometry","stylers":[{"color":"#18181b"}]},
  {"elementType":"labels.text.fill","stylers":[{"color":"#a1a1aa"}]},
  {"elementType":"labels.text.stroke","stylers":[{"color":"#09090b"}]},
  {"featureType":"poi","stylers":[{"visibility":"off"}]},
  {"featureType":"transit","stylers":[{"visibility":"off"}]},
  {"featureType":"road","elementType":"geometry","stylers":[{"color":"#3f3f46"}]},
  {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#52525b"}]},
  {"featureType":"water","elementType":"geometry","stylers":[{"color":"#0c1a24"}]}
]"""

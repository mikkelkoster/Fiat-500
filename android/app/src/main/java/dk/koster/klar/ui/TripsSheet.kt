package dk.koster.klar.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.core.Trip
import dk.koster.klar.core.UconnectException
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The car's recent drives from Fiat's eco-coaching (TripsSheet.swift): the last seven days, then
 * each trip with whichever of distance, time, energy and score the car reports.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripsSheet(controller: CarController, state: CarState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var trips by remember { mutableStateOf<List<Trip>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            trips = controller.loadTrips()
        } catch (e: UconnectException.RequestFailed) {
            error = if (e.code in setOf(400, 403, 404)) context.getString(R.string.no_trips_shared) else e.message
        } catch (e: Exception) {
            error = e.message ?: context.getString(R.string.toast_couldnt_reach)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            VSheetHeader(stringResource(R.string.trips), state.carName, onDismiss)
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = V.gutter).padding(top = 20.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.status?.tripMeters?.takeIf { it.isNotEmpty() }?.let { meters ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        meters.forEach { Stat(stringResource(R.string.trip_meter, it.name), Texts.distance(it.km, state.useMiles), null, Modifier.weight(1f)) }
                    }
                }
                val list = trips
                when {
                    list != null && list.isNotEmpty() -> {
                        if (list.any { it.distanceKm != null }) Summary(list, state.useMiles)
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised)) {
                            list.forEachIndexed { i, trip ->
                                if (i > 0) HorizontalDivider(Modifier.padding(start = 18.dp), color = V.outline)
                                TripRow(trip, state.useMiles)
                            }
                        }
                        val reply = controller.lastTripsReply
                        if (list.any { it.distanceKm == null } && reply != null) {
                            Column(Modifier.fillMaxWidth().padding(top = 12.dp, start = 8.dp, end = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.some_trip_details), style = V.label, color = V.textMuted, textAlign = TextAlign.Center)
                                Text(
                                    stringResource(if (copied) R.string.copied else R.string.copy_reply), style = V.label, color = V.text,
                                    modifier = Modifier.clip(CircleShape).border(1.dp, V.outline, CircleShape).pressable {
                                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Fiat", reply))
                                        copied = true
                                    }.padding(horizontal = 16.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                    error != null -> Message(error!!)
                    list != null -> Message(stringResource(R.string.no_trips_yet))
                    else -> Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = V.text) }
                }
            }
        }
    }
}

@Composable
private fun Summary(trips: List<Trip>, miles: Boolean) {
    val since = Instant.now().minusSeconds(7 * 86_400)
    val week = trips.filter { (it.start ?: Instant.MIN) > since }
    val distance = week.mapNotNull { it.distanceKm }.sum()
    val consumptions = week.mapNotNull { t -> t.consumption?.let { it to (t.distanceKm ?: 1.0) } }
    val weighted = if (consumptions.isEmpty()) null else consumptions.sumOf { it.first * it.second } / consumptions.sumOf { it.second }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Stat(stringResource(R.string.last_7_days), Texts.distance(distance, miles), null, Modifier.weight(1f))
        if (weighted != null) Stat(stringResource(R.string.average), "%.1f".format(Locale.getDefault(), weighted), "kWh/100 km", Modifier.weight(1f))
    }
}

@Composable
private fun Stat(label: String, value: String, unit: String?, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(V.radiusCard)).background(V.raised).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = V.label, color = V.textMuted)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = V.sora(30.sp, FontWeight.Light, (-1).sp), color = V.text, maxLines = 1)
            unit?.let { Text(it, style = V.label, color = V.textMuted, modifier = Modifier.padding(bottom = 6.dp)) }
        }
    }
}

private val rowDate: DateTimeFormatter
    get() = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())

@Composable
private fun TripRow(trip: Trip, miles: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(trip.start?.let { rowDate.format(it.atZone(ZoneId.systemDefault())) } ?: stringResource(R.string.trip), style = V.label, color = V.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                trip.distanceKm?.let { Text(Texts.distance(it, miles), style = V.body, color = V.text) }
                trip.minutes?.let { Text("· ${Math.round(it)} min", style = V.body, color = V.textMuted) }
            }
        }
        trip.consumption?.let { c ->
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("%.1f kWh".format(Locale.getDefault(), c), style = V.body, color = V.text)
                Text(stringResource(R.string.per_100_km), style = V.label, color = V.textMuted)
            }
        }
        trip.score?.let { score ->
            val fill = if (score >= 70) V.positive else if (score >= 40) V.amber else V.danger
            val label = context.getString(R.string.eco_score, score.toInt())
            Box(Modifier.size(34.dp).clip(CircleShape).background(fill).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Text("${score.toInt()}", style = V.sora(13.sp, FontWeight.SemiBold), color = V.ground)
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, style = V.body, color = V.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 60.dp, start = 20.dp, end = 20.dp))
}

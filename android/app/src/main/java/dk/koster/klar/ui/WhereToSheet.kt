package dk.koster.klar.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dk.koster.klar.AppGraph
import dk.koster.klar.R
import dk.koster.klar.core.ArrivalEstimate
import dk.koster.klar.core.LatLng
import dk.koster.klar.core.Place
import dk.koster.klar.core.PlaceSuggestion
import dk.koster.klar.core.Route
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import dk.koster.klar.model.DemoOptions
import dk.koster.klar.model.SavedPlaces
import dk.koster.klar.model.TripState
import dk.koster.klar.model.UnlockController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.max
import kotlin.math.min

/**
 * Where to, and what's left when you get there (WhereToSheet.swift): pick a favourite, a recent
 * place or search, see the charge the car should arrive with, then Start trip hands the route to
 * Google Maps or Waze while the arrival charge follows along in a notification.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhereToSheet(
    controller: CarController,
    state: CarState,
    graph: AppGraph,
    unlock: UnlockController,
    now: Instant,
    demo: DemoOptions?,
    onUnlock: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tracker = graph.trips
    val trip by tracker.state.collectAsStateWithLifecycle()
    val favoritesStore = remember { SavedPlaces.favorites(graph.settings) }
    val recentsStore = remember { SavedPlaces.recents(graph.settings) }
    var favorites by remember { mutableStateOf(favoritesStore.load()) }
    var recents by remember { mutableStateOf(recentsStore.load()) }
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<PlaceSuggestion>>(emptyList()) }
    var destination by remember { mutableStateOf<Place?>(null) }
    var route by remember { mutableStateOf<Route?>(null) }
    var routing by remember { mutableStateOf(false) }
    var routeError by remember { mutableStateOf<String?>(null) }
    var navApp by remember { mutableStateOf(NavApp.chosen(context, graph.settings)) }
    val car = state.location?.let { LatLng(it.latitude, it.longitude) }

    fun choose(place: Place) {
        destination = place
        route = null
        routeError = null
        routing = true
        if (!state.isDemo) {
            recentsStore.add(place)
            recents = recentsStore.load()
        }
        scope.launch {
            // From the car, where it's parked: the trip starts there, wherever the phone is now.
            val from = car
            if (from == null) {
                routeError = context.getString(R.string.needs_position)
            } else {
                route = runCatching { graph.routing.route(from, place.position) }.getOrNull()
                if (route == null) routeError = context.getString(R.string.no_route)
                // Screenshots and checks: demoStartTrip starts it as if tapped (no maps app opens).
                if (route != null && demo?.startTrip == true && !tracker.isActive) {
                    tracker.start(place, route, demo = true)
                    destination = null
                }
            }
            routing = false
        }
    }

    fun pick(suggestion: PlaceSuggestion) {
        routing = true
        destination = Place(suggestion.title, suggestion.subtitle, 0.0, 0.0)
        scope.launch {
            val place = runCatching { graph.routing.place(suggestion) }.getOrNull()
            if (place != null) choose(place) else {
                routing = false
                routeError = context.getString(R.string.couldnt_find_place)
            }
        }
    }

    // The sample car's trip for screenshots (iOS -demoDestination).
    LaunchedEffect(Unit) {
        val name = demo?.destination ?: return@LaunchedEffect
        if (tracker.isActive) return@LaunchedEffect
        graph.routing.suggestions(name, car).firstOrNull()?.let { s -> graph.routing.place(s)?.let(::choose) }
    }

    // As you type, after a moment's pause: the geocoder and Google both prefer fewer requests.
    LaunchedEffect(query) {
        if (query.isBlank()) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(if (graph.routing.approximate) 450 else 250)
        suggestions = runCatching { graph.routing.suggestions(query.trim(), car) }.getOrDefault(emptyList())
    }

    // Location for following the trip: asked for at Start trip, the trip starts either way.
    var pendingStart by remember { mutableStateOf<Place?>(null) }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingStart?.let { place ->
            tracker.start(place, route)
            navApp.open(context, place)
            onDismiss()
        }
        pendingStart = null
        tracker.locationAllowed()
    }

    fun start(place: Place) {
        if (!unlock.isUnlocked(state.isDemo)) {
            onUnlock()
            return
        }
        if (state.isDemo) {
            tracker.start(place, route, demo = true)
            destination = null
            return
        }
        if (!hasLocation(context)) {
            pendingStart = place
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        tracker.start(place, route)
        navApp.open(context, place)
        onDismiss()
    }

    fun changeDestination() {
        destination = null
        route = null
        routeError = null
        query = ""
    }

    val title = destination?.name ?: trip.plan?.takeIf { trip.isActive }?.name ?: stringResource(R.string.where_to)
    val subtitle = if (destination == null && trip.isActive) stringResource(R.string.under_way_car, state.carName) else null

    val starPlace = destination?.takeIf { !routing && it.latitude != 0.0 && !state.isDemo }
    val starFor: (@Composable () -> Unit)? = starPlace?.let { place ->
        {
            val saved = favorites.firstOrNull { f -> f.isSamePlace(place) }
            FavoriteStar(saved != null) {
                favorites = if (saved != null) favorites - saved else favorites + place
                favoritesStore.save(favorites)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding().imePadding()) {
            Header(
                title, subtitle, onDismiss,
                favorite = starFor,
            )
            val shown = destination
            when {
                trip.isActive && shown == null -> ActiveTrip(state, trip, graph.hasMapsKey, car, navApp, onAllowLocation = {
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { tracker.end(); onDismiss() }
                shown != null -> Planned(
                    state, graph, shown, route, routing, routeError, car, navApp,
                    unlocked = unlock.isUnlocked(state.isDemo),
                    onNavApp = { navApp = it; graph.settings.putString(NavApp.KEY, it.name) },
                    onStart = { start(shown) },
                    onChange = ::changeDestination,
                )
                else -> SearchList(
                    query, { query = it }, suggestions, favorites, recents,
                    onPick = ::pick, onChoose = ::choose,
                    onRemoveFavorite = { p -> favorites = favorites - p; favoritesStore.save(favorites) },
                    onRemoveRecent = { p -> recents = recents.filterNot { it.isSamePlace(p) }; recentsStore.save(recents) },
                    autoFocus = demo?.destination == null,
                )
            }
        }
    }
}

@Composable
private fun Header(title: String, subtitle: String?, onClose: () -> Unit, favorite: (@Composable () -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = V.gutter).padding(top = 14.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.trip).uppercase(), style = V.eyebrow, color = V.textMuted)
            Text(title, style = V.title, color = V.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = V.label, color = V.textMuted) }
        }
        Spacer(Modifier.width(12.dp))
        if (favorite != null) {
            favorite()
            Spacer(Modifier.width(8.dp))
        }
        VCloseButton(onClose)
    }
}

@Composable
private fun FavoriteStar(saved: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    Box(
        Modifier.size(44.dp).glassCapsule().pressable(onClick = onClick)
            .semantics { contentDescription = context.getString(if (saved) R.string.remove_favourite else R.string.save_favourite) },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (saved) "★" else "☆", style = V.sora(20.sp), color = if (saved) V.amber else V.text)
    }
}

// MARK: Search

@Composable
private fun SearchList(
    query: String,
    onQuery: (String) -> Unit,
    suggestions: List<PlaceSuggestion>,
    favorites: List<Place>,
    recents: List<Place>,
    onPick: (PlaceSuggestion) -> Unit,
    onChoose: (Place) -> Unit,
    onRemoveFavorite: (Place) -> Unit,
    onRemoveRecent: (Place) -> Unit,
    autoFocus: Boolean,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (autoFocus) runCatching { focus.requestFocus() } }
    val recentOnly = recents.filter { r -> favorites.none { it.isSamePlace(r) } }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = V.gutter),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item {
            Row(
                Modifier.padding(top = 16.dp, bottom = 18.dp).fillMaxWidth().height(52.dp).clip(CircleShape).background(V.raised).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PhIcon(R.drawable.ph_map_pin, 18.dp, V.textMuted)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(stringResource(R.string.search_place), style = V.body, color = V.textFaint, maxLines = 1)
                    BasicTextField(
                        query, onQuery,
                        textStyle = V.body.copy(color = V.text),
                        cursorBrush = SolidColor(V.text),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onSearch = { suggestions.firstOrNull()?.let { focusManager.clearFocus(); onPick(it) } }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(Modifier.size(28.dp).pressable { onQuery("") }, contentAlignment = Alignment.Center) { PhIcon(R.drawable.ph_x, 14.dp, V.textMuted) }
                }
            }
        }
        if (query.isEmpty()) {
            if (favorites.isNotEmpty()) {
                item { ListHeader(stringResource(R.string.favourites)) }
                item {
                    Group(favorites) { place ->
                        PlaceRow(place.name, place.subtitle, star = true, onRemove = { onRemoveFavorite(place) }) { focusManager.clearFocus(); onChoose(place) }
                    }
                }
            }
            if (recentOnly.isNotEmpty()) {
                item { ListHeader(stringResource(R.string.recent), top = if (favorites.isNotEmpty()) 18.dp else 0.dp) }
                item {
                    Group(recentOnly) { place ->
                        PlaceRow(place.name, place.subtitle, star = false, onRemove = { onRemoveRecent(place) }) { focusManager.clearFocus(); onChoose(place) }
                    }
                }
            }
            if (favorites.isEmpty() && recentOnly.isEmpty()) {
                item { Text(stringResource(R.string.trip_intro), style = V.body, color = V.textMuted, modifier = Modifier.padding(horizontal = 4.dp)) }
            }
        } else if (suggestions.isNotEmpty()) {
            item {
                Group(suggestions.take(8)) { s ->
                    PlaceRow(s.title, s.subtitle, star = false, onRemove = null) { focusManager.clearFocus(); onPick(s) }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun ListHeader(text: String, top: androidx.compose.ui.unit.Dp = 0.dp) {
    Text(text.uppercase(), style = V.eyebrow, color = V.textMuted, modifier = Modifier.padding(start = 4.dp, top = top, bottom = 8.dp))
}

@Composable
private fun <T> Group(items: List<T>, row: @Composable (T) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised)) {
        items.forEachIndexed { i, item ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 50.dp), color = V.outline)
            row(item)
        }
    }
}

/** One row: icon, name, the address under it. Tap to go there; the cross takes it off the list. */
@Composable
private fun PlaceRow(title: String, subtitle: String, star: Boolean, onRemove: (() -> Unit)?, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).pressable(onClick = onClick).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
            if (star) Text("★", style = V.sora(15.sp), color = V.amber) else PhIcon(R.drawable.ph_map_pin, 18.dp, V.textMuted)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = V.body, color = V.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, style = V.label, color = V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onRemove != null) {
            Box(
                Modifier.size(36.dp).pressable(onClick = onRemove).semantics { contentDescription = context.getString(R.string.remove) },
                contentAlignment = Alignment.Center,
            ) { PhIcon(R.drawable.ph_x, 12.dp, V.textFaint) }
        }
    }
}

// MARK: The estimate

private class Planned(val estimate: ArrivalEstimate, val soc: Double, val route: Route)

/** The route found, and what the car should arrive with on it. */
private fun plannedFor(state: CarState, graph: AppGraph, route: Route?): Planned? {
    route ?: return null
    val soc = state.status?.stateOfCharge ?: return null
    val perPercent = ArrivalEstimate.kmPerPercent(soc, state.rangeKm, state.bestFullRangeKm) ?: return null
    val outside = state.outsideTemperature
    val estimate = ArrivalEstimate.estimate(
        soc, perPercent, route.distanceKm, factor = route.factor,
        correction = graph.learning.correction * ArrivalEstimate.temperatureFactor(outside),
        startCost = ArrivalEstimate.startCost(outside),
    )
    return Planned(estimate, soc, route)
}

@Composable
private fun note(estimate: ArrivalEstimate, now: Double, miles: Boolean): String {
    estimate.kmShort?.let { return stringResource(R.string.runs_out, Texts.distance(it, miles)) }
    return if (estimate.percent < 10) stringResource(R.string.tight, now.toInt()) else stringResource(R.string.from_now, now.toInt())
}

/** The number, the route (on a map with a key), then the choices at the bottom where the thumb is. */
@Composable
private fun ColumnScope.Planned(
    state: CarState,
    graph: AppGraph,
    place: Place,
    route: Route?,
    routing: Boolean,
    routeError: String?,
    car: LatLng?,
    navApp: NavApp,
    unlocked: Boolean,
    onNavApp: (NavApp) -> Unit,
    onStart: () -> Unit,
    onChange: () -> Unit,
) {
    val plan = plannedFor(state, graph, route)
    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = V.gutter).padding(top = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            routing -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = V.text) }
            plan != null -> {
                val caption = if (plan.route.approximate) {
                    stringResource(R.string.about_distance, Texts.distance(plan.route.distanceKm, state.useMiles), Texts.duration(plan.route.travelSeconds))
                } else "${Texts.distance(plan.route.distanceKm, state.useMiles)} · ${Texts.duration(plan.route.travelSeconds)}"
                EstimateCard(plan.estimate, caption, note(plan.estimate, plan.soc, state.useMiles))
                RouteBox(graph.hasMapsKey, car, place, plan.route, state, Modifier.weight(1f).heightIn(min = 90.dp))
                NavAppPicker(navApp, onNavApp)
                if (!unlocked) Text(stringResource(R.string.following_is_paid), style = V.label, color = V.textMuted)
                VButton(stringResource(R.string.start_trip), icon = R.drawable.ph_navigation_arrow, onClick = onStart)
                VButton(stringResource(R.string.change_destination), prominent = false, height = 52.dp, onClick = onChange)
            }
            else -> {
                Text(
                    routeError ?: stringResource(if (state.status?.stateOfCharge == null) R.string.needs_battery_level else R.string.needs_range),
                    style = V.body, color = V.textMuted,
                )
                Spacer(Modifier.weight(1f))
                VButton(stringResource(R.string.change_destination), prominent = false, height = 52.dp, onClick = onChange)
            }
        }
    }
}

/**
 * The route: on a map with a Maps key; without one, where from and where to, and a word that the
 * distance is worked out from the straight line.
 */
@Composable
private fun RouteBox(hasMap: Boolean, car: LatLng?, place: Place, route: Route, state: CarState, modifier: Modifier) {
    val shape = RoundedCornerShape(V.radiusCard)
    if (hasMap) {
        Box(modifier.fillMaxWidth().clip(shape).border(1.dp, V.raised, shape)) {
            KlarMap(car, place.position, if (route.approximate) emptyList() else route.line, Modifier.fillMaxSize())
        }
        return
    }
    Column(
        modifier.fillMaxWidth().clip(shape).border(1.dp, V.raised, shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Endpoint(R.drawable.ph_car, V.text, state.plate.ifEmpty { state.carName })
        Box(Modifier.padding(start = 14.dp).width(2.dp).weight(1f, fill = false).heightIn(min = 8.dp, max = 40.dp).background(V.outline))
        Endpoint(R.drawable.ph_map_pin, V.cool, place.subtitle.ifEmpty { place.name })
        if (route.approximate) {
            Spacer(Modifier.weight(1f))
            Text(stringResource(R.string.approximate_note), style = V.label, color = V.textMuted)
        }
    }
}

@Composable
private fun Endpoint(icon: Int, fill: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) { PhIcon(icon, 16.dp, V.ground) }
        Text(text, style = V.body, color = V.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The charge at arrival, as big as the battery on the home screen. */
@Composable
private fun EstimateCard(estimate: ArrivalEstimate, caption: String, note: String, modifier: Modifier = Modifier) {
    val r = estimate.rounded
    val short = estimate.kmShort != null
    val color = if (short) V.danger else V.batteryColor(estimate.percent)
    val start = estimate.percent + estimate.usedPercent
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(if (short) R.string.not_enough_charge else R.string.arrive_with_about).uppercase(), style = V.eyebrow, color = V.textMuted)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 0.dp)) {
            Text(
                if (short) "0" else "${r.arrival}",
                style = V.sora(96.sp, FontWeight.ExtraLight, (-4).sp), color = color, maxLines = 1,
                modifier = Modifier.padding(bottom = 0.dp),
            )
            Text("%", style = V.sora(28.sp), color = V.textMuted, modifier = Modifier.padding(bottom = 18.dp))
        }
        ChargeBar(start, max(0.0, estimate.percent), color)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(caption, style = V.sora(16.sp, FontWeight.SemiBold), color = V.text, modifier = Modifier.weight(1f))
            if (!short) Text(if (r.low == r.high) "${r.arrival} %" else "${r.low}–${r.high} %", style = V.label, color = V.textMuted)
        }
        Text(note, style = V.label, color = if (short || estimate.percent < 10) color else V.textMuted)
    }
}

/** Now and at arrival, on one bar: the part the trip uses, faded. */
@Composable
private fun ChargeBar(now: Double, arrival: Double, color: Color) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(V.surface)) {
        val w = maxWidth
        Box(Modifier.width(w * min(1.0, max(0.0, now / 100)).toFloat()).fillMaxHeight().clip(CircleShape).background(color.copy(alpha = 0.3f)))
        val arrivalWidth = w * min(1.0, max(0.0, arrival / 100)).toFloat()
        Box(Modifier.width(if (arrival > 0) maxOf(arrivalWidth, 8.dp) else 0.dp).fillMaxHeight().clip(CircleShape).background(color))
    }
}

// MARK: Under way

@Composable
private fun ColumnScope.ActiveTrip(
    state: CarState,
    trip: TripState,
    hasMap: Boolean,
    car: LatLng?,
    navApp: NavApp,
    onAllowLocation: () -> Unit,
    onEnd: () -> Unit,
) {
    val context = LocalContext.current
    val plan = trip.plan ?: return
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = V.gutter).padding(top = 20.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        trip.estimate?.let { e ->
            val caption = trip.remainingKm?.let { stringResource(R.string.to_go, Texts.distance(it, state.useMiles)) } ?: stringResource(R.string.under_way)
            EstimateCard(e, caption, note(e, plan.anchorSoc, state.useMiles))
        }
        if (hasMap) {
            val shape = RoundedCornerShape(V.radiusCard)
            Box(Modifier.fillMaxWidth().height(220.dp).clip(shape).border(1.dp, V.raised, shape)) {
                KlarMap(car, plan.position, emptyList(), Modifier.fillMaxSize())
            }
        }
        if (!trip.following && !state.isDemo) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(V.amber.copy(alpha = 0.12f))
                    .border(1.dp, V.amber.copy(alpha = 0.35f), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.location_off_trip), style = V.label, color = V.text, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.turn_on), style = V.sora(14.sp, FontWeight.SemiBold), color = V.ground,
                    modifier = Modifier.clip(CircleShape).background(V.amber).pressable(onClick = onAllowLocation).padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
        if (!state.isDemo) {
            VButton(stringResource(R.string.open_in_app, navApp.label(context)), icon = R.drawable.ph_navigation_arrow) {
                navApp.open(context, dk.koster.klar.core.Place(plan.name, "", plan.latitude, plan.longitude))
            }
        }
        VButton(stringResource(R.string.end_trip), prominent = false, height = 52.dp, onClick = onEnd)
    }
}

// MARK: Which maps app

/** The maps apps Klar can hand the route to (NavApp in the Swift; Apple Maps becomes "any maps app"). */
enum class NavApp(private val pkg: String?) {
    GOOGLE("com.google.android.apps.maps"),
    WAZE("com.waze");

    fun isInstalled(context: Context): Boolean = pkg != null && runCatching {
        context.packageManager.getPackageInfo(pkg!!, 0); true
    }.getOrDefault(false)

    fun label(context: Context): String = when (this) {
        GOOGLE -> "Google Maps"
        WAZE -> "Waze"
    }

    /** Turn-by-turn to the place; without the app, whatever handles a map link. */
    fun open(context: Context, place: Place) {
        val lat = place.latitude
        val lon = place.longitude
        val intent = when (this) {
            GOOGLE -> Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon&mode=d")).setPackage(pkg)
            WAZE -> Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes")).setPackage(pkg)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=driving"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    companion object {
        const val KEY = "navApp"

        fun installed(context: Context) = entries.filter { it.isInstalled(context) }

        fun chosen(context: Context, settings: dk.koster.klar.model.Settings): NavApp {
            val saved = settings.getString(KEY)?.let { name -> entries.firstOrNull { it.name == name } }
            return saved?.takeIf { it.isInstalled(context) } ?: installed(context).firstOrNull() ?: GOOGLE
        }
    }
}

/** The installed maps apps as one segmented control, when there's a choice. */
@Composable
private fun NavAppPicker(selected: NavApp, onSelect: (NavApp) -> Unit) {
    val context = LocalContext.current
    val apps = remember { NavApp.installed(context) }
    if (apps.size < 2) return
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).background(V.raised).border(1.dp, V.outline.copy(alpha = 0.6f), CircleShape).padding(4.dp),
    ) {
        for (app in apps) {
            val on = app == selected
            Box(
                Modifier.weight(1f).height(44.dp).clip(CircleShape).background(if (on) V.text else Color.Transparent).pressable { onSelect(app) },
                contentAlignment = Alignment.Center,
            ) {
                Text(app.label(context), style = V.sora(16.sp, FontWeight.Medium), color = if (on) V.ground else V.textMuted)
            }
        }
    }
}

private fun hasLocation(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

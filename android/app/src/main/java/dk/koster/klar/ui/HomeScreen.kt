package dk.koster.klar.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dk.koster.klar.AppGraph
import dk.koster.klar.R
import dk.koster.klar.core.Brand
import dk.koster.klar.model.DemoOptions
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.model.Availability
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import dk.koster.klar.model.CommandState
import dk.koster.klar.model.RefreshOutcome
import dk.koster.klar.model.UnlockController
import dk.koster.klar.model.CarAlerts
import dk.koster.klar.background.Notifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** The 500e won't run remote climate unplugged under about 20 %. */
private const val CLIMATE_LOW_SOC = 20.0

/** CarAlerts.lowVolts: under this the 12 V battery shows in red. */
private const val LOW_VOLTS = 12.0

private enum class Sheet { FIND, SETTINGS, SCHEDULE, UNLOCK, TRIP, TRIPS }

private fun sheetNamed(name: String?): Sheet? = when (name) {
    "find" -> Sheet.FIND
    "schedule" -> Sheet.SCHEDULE
    "settings" -> Sheet.SETTINGS
    "unlock" -> Sheet.UNLOCK
    "trip" -> Sheet.TRIP
    "trips" -> Sheet.TRIPS
    else -> null
}

/**
 * The one screen: the car's name, battery and range on a swipeable gauge, Climate, the action
 * tiles and the lock slider. Pull down to refresh.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    controller: CarController,
    state: CarState,
    unlock: UnlockController,
    notifier: Notifier,
    alerts: CarAlerts,
    graph: AppGraph,
    initialSheet: String? = null,
    demo: DemoOptions? = null,
    requestedSheet: String? = null,
    onRequestHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unlockState by unlock.state.collectAsStateWithLifecycle()
    val trip by graph.trips.state.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(sheetNamed(initialSheet)) }
    // The trip notification, tapped while Klar was open.
    LaunchedEffect(requestedSheet) {
        sheetNamed(requestedSheet)?.let { sheet = it }
        if (requestedSheet != null) onRequestHandled()
    }
    var toast by remember { mutableStateOf<ToastItem?>(null) }
    var confirmLowClimate by remember { mutableStateOf(false) }
    // Ticks, so the climate countdown and the charge estimate move on their own.
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = Instant.now()
        }
    }

    // Read Fiat whenever the app comes to the front, then every minute while it's open.
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        var leftAt: Instant? = null
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            now = Instant.now()
            // A purchase approved or made elsewhere while Klar was away.
            launch { unlock.refresh() }
            try {
                controller.whileInForeground(leftAt?.let { Duration.between(it, Instant.now()).seconds })
            } finally {
                leftAt = Instant.now()
            }
        }
    }

    // A finished command says how it went.
    LaunchedEffect(state.commandState) {
        Texts.toast(context, state.commandState, state.status)?.let { item ->
            toast = item
            delay(if (item.isError) 6_000 else 3_500)
            if (toast?.id == item.id) toast = null
        }
    }

    fun show(item: ToastItem) {
        toast = item
        scope.launch {
            delay(if (item.isError) 6_000 else 3_500)
            if (toast?.id == item.id) toast = null
        }
    }

    /** Runs a control that needs Klar unlocked, or offers the unlock instead. */
    fun pro(action: () -> Unit) {
        if (unlock.isUnlocked(state.isDemo)) action() else sheet = Sheet.UNLOCK
    }

    fun startClimate() = pro {
        val s = state.status
        if (s != null && s.isPluggedIn != true && (s.stateOfCharge ?: 100.0) < CLIMATE_LOW_SOC) confirmLowClimate = true
        else controller.perform(RemoteCommand.PRECONDITION_ON)
    }

    Box(Modifier.fillMaxSize().background(V.ground)) {
        // The soft pool of light behind the name; it stays put while the page is pulled.
        Box(
            Modifier
                .fillMaxWidth()
                .height(236.dp)
                .drawBehind {
                    drawRect(Brush.radialGradient(listOf(V.outline, V.surface, V.ground), center = Offset(size.width / 2, size.height * 0.7f), radius = 320.dp.toPx()))
                    drawRect(Brush.verticalGradient(0.5f to Color.Transparent, 1f to V.ground))
                },
        )

        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = {
                scope.launch {
                    when (val outcome = controller.refresh()) {
                        RefreshOutcome.Ok -> Unit
                        RefreshOutcome.Slow -> show(ToastItem(context.getString(R.string.fiat_slow), context.getString(R.string.fiat_slow_detail), isError = true))
                        is RefreshOutcome.Failed -> show(ToastItem(context.getString(R.string.couldnt_update), outcome.message, isError = true))
                    }
                }
            },
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val minHeight = maxHeight
                // The page fits the screen, so it normally doesn't scroll; where it can't fit, it scrolls.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .height(max(minHeight.value, 640f).dp)
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(V.cardGap),
                ) {
                    Hero(controller, state, now, compact = minHeight < 720.dp, onSettings = { sheet = Sheet.SETTINGS })
                    Gauges(state, now, Modifier.weight(1f).graphicsLayer { alpha = if (Texts.reportDays(state, now)) 0.45f else 1f })
                    Facts(state)
                    Controls(controller, state, now, onClimate = ::startClimate, onFind = { sheet = Sheet.FIND }, onSchedule = { pro { sheet = Sheet.SCHEDULE } }, pro = ::pro) {
                        val since = Texts.reportSince(state, now)
                        when {
                            // An estimate from a month-old charge would be wrong, so the warning takes its place.
                            since != null && !trip.isActive -> StaleCard(since.first, since.second)
                            state.needsBrandPlan -> PackageCard(state.brand ?: Brand.FIAT)
                            state.status?.stateOfCharge != null -> TripPill(trip, compact = minHeight < 720.dp) { sheet = Sheet.TRIP }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            toast != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            toast?.let { VToast(it) }
        }
    }

    if (confirmLowClimate) {
        val soc = state.status?.stateOfCharge?.toInt() ?: 0
        AlertDialog(
            onDismissRequest = { confirmLowClimate = false },
            containerColor = V.surface,
            title = { Text(stringResource(R.string.low_battery_title, "$soc"), style = V.title, color = V.text) },
            text = { Text(stringResource(R.string.low_battery_message, CLIMATE_LOW_SOC.toInt()), style = V.body, color = V.textMuted) },
            confirmButton = {
                TextButton(onClick = { confirmLowClimate = false; controller.perform(RemoteCommand.PRECONDITION_ON) }) {
                    Text(stringResource(R.string.try_anyway), style = V.body, color = V.text)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLowClimate = false }) { Text(stringResource(R.string.cancel), style = V.body, color = V.textMuted) }
            },
        )
    }

    val askNotifications = rememberNotificationAsk(notifier)
    when (sheet) {
        Sheet.FIND -> FindCarSheet(controller, state, now, onDismiss = { sheet = null }, pro = ::pro, hasMap = graph.hasMapsKey)
        Sheet.SETTINGS -> SettingsSheet(controller, state, unlockState, alerts, notifier, now, onUnlock = { sheet = Sheet.UNLOCK }, onTrips = { sheet = Sheet.TRIPS }, onDismiss = { sheet = null })
        Sheet.SCHEDULE -> ScheduleSheet(controller, state, onDismiss = { sheet = null }, askNotifications = askNotifications)
        Sheet.UNLOCK -> UnlockSheet(unlock, unlockState, now, onDismiss = { sheet = null })
        Sheet.TRIP -> WhereToSheet(
            controller, state, graph, unlock, now,
            demo = demo,
            onUnlock = { sheet = Sheet.UNLOCK },
            onDismiss = { sheet = null },
        )
        Sheet.TRIPS -> TripsSheet(controller, state, onDismiss = { sheet = null })
        null -> Unit
    }
}

/** The plate and when the car last reported, settings, and the car's name. */
@Composable
private fun Hero(controller: CarController, state: CarState, now: Instant, compact: Boolean, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = V.gutter).padding(top = 4.dp, bottom = if (compact) 0.dp else 20.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val chip = state.plate.ifEmpty { state.carName }
                if (chip.isNotEmpty() || state.vehicles.size > 1) {
                    Box {
                        Row(
                            Modifier
                                .height(24.dp)
                                .clip(CircleShape)
                                .background(V.scrim)
                                .border(1.dp, V.outline, CircleShape)
                                .then(if (state.vehicles.size > 1) Modifier.pressable { switching = true } else Modifier)
                                .padding(horizontal = 10.dp)
                                .semantics { if (state.vehicles.size > 1) contentDescription = context.getString(R.string.switch_car) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(chip, style = V.sora(12.sp, FontWeight.Medium, 0.5.sp), color = V.text, maxLines = 1)
                            if (state.vehicles.size > 1) PhIcon(R.drawable.ph_caret_down, 10.dp)
                        }
                        DropdownMenu(switching, onDismissRequest = { switching = false }, containerColor = V.raised) {
                            for (v in state.vehicles) {
                                val name = if (v.vin == state.selectedVin) state.carName
                                else controller.savedName(v) ?: v.nickname ?: v.model ?: stringResource(R.string.car)
                                DropdownMenuItem(text = { Text(name, style = V.body, color = V.text) }, onClick = {
                                    switching = false
                                    scope.launch { controller.switchCar(v.vin) }
                                })
                            }
                        }
                    }
                }
                Text(Texts.statusLine(context, state, now), style = V.label, color = V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                Modifier
                    .size(44.dp)
                    .glassCapsule()
                    .pressable(onClick = onSettings)
                    .semantics { contentDescription = context.getString(R.string.settings) },
                contentAlignment = Alignment.Center,
            ) { PhIcon(R.drawable.ph_gear, 20.dp) }
        }
        Text(
            state.carName,
            style = V.sora(if (compact) 34.sp else 42.sp, FontWeight.ExtraLight, (-1.2).sp),
            color = V.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

private enum class GaugePage { BATTERY, FUEL, RANGE }

/** Battery and range as two gauges you swipe between, read-only. */
@Composable
private fun Gauges(state: CarState, now: Instant, modifier: Modifier) {
    val status = state.status
    val charging = status?.isCharging == true
    // While charging, where the battery is by now rather than at the car's last report.
    val soc = state.estimatedCharge(now) ?: status?.stateOfCharge
    val color = if (charging) V.positive else V.batteryColor(soc)
    val fuel = status?.fuelLevel
    val pages = buildList {
        if (status?.stateOfCharge != null || fuel == null) add(GaugePage.BATTERY)
        if (fuel != null) add(GaugePage.FUEL)
        add(GaugePage.RANGE)
    }
    // Plugged in, not charging, not full: something has paused it.
    val paused = status != null && status.isPluggedIn == true && status.isCharging == false && (status.stateOfCharge ?: 100.0) < 95
    val range = state.rangeKm?.let { if (state.useMiles) it / 1.609 else it }
    val rangeColor = if (soc == null && fuel != null) V.batteryColor(fuel) else color
    val pager = rememberPagerState { pages.size }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // From 60 % of its natural size up to 60 % over it, with a little air around it.
        val scale = min(1.6f, max(0.6f, maxHeight.value * 0.98f / 200f))
        Box(Modifier.requiredSize(width = maxWidth / scale, height = 200.dp).graphicsLayer { scaleX = scale; scaleY = scale }, contentAlignment = Alignment.Center) {
            // A soft dark pool behind the gauge.
            Box(Modifier.size(300.dp).background(Brush.radialGradient(listOf(V.ground.copy(alpha = 0.9f), V.ground.copy(alpha = 0f)))))
            GaugePager(pager) { index ->
                when (pages[index]) {
                    GaugePage.BATTERY -> ArcGauge(
                        fraction = (soc ?: 0.0) / 100, color = color, value = soc, unit = "%",
                        caption = stringResource(if (charging) R.string.charging else if (paused) R.string.not_charging else R.string.battery),
                        captionColor = if (charging) V.positive else if (paused) V.amber else V.textMuted,
                        captionIcon = if (charging) R.drawable.ph_lightning else R.drawable.ph_battery,
                        flowing = charging,
                    )
                    GaugePage.FUEL -> ArcGauge(
                        fraction = (fuel ?: 0.0) / 100, color = V.batteryColor(fuel), value = fuel, unit = "%",
                        caption = stringResource(R.string.fuel), captionColor = V.textMuted, captionIcon = R.drawable.ph_gas_pump,
                    )
                    GaugePage.RANGE -> ArcGauge(
                        fraction = state.rangeFraction, color = rangeColor, value = range,
                        unit = if (state.useMiles) "mi" else "km", caption = stringResource(R.string.range),
                        captionColor = V.textMuted, captionIcon = R.drawable.ph_road,
                    )
                }
            }
        }
    }
}

/**
 * One quiet line under the gauge: the temperature where the car reports it, the odometer, and a
 * low 12 V battery in red.
 */
@Composable
private fun Facts(state: CarState) {
    val status = state.status
    val facts = buildList {
        val inside = status?.cabinTemperature
        (inside ?: state.outsideTemperature)?.let { c ->
            val text = if (inside != null) stringResource(R.string.inside_temp, Texts.degrees(c, state.useFahrenheit)) else stringResource(R.string.outside_temp, Texts.degrees(c, state.useFahrenheit))
            add(Triple(R.drawable.ph_thermometer, text, if (c < 5) V.cool else if (c > 25) V.heat else V.textMuted))
        }
        status?.odometerKm?.let { km ->
            val v = if (state.useMiles) km / 1.609 else km
            add(Triple(R.drawable.ph_road, "%,d %s".format(Locale.getDefault(), Math.round(v), if (state.useMiles) "mi" else "km"), V.textMuted))
        }
        status?.auxBatteryVolts?.takeIf { it < LOW_VOLTS }?.let { v ->
            add(Triple(R.drawable.ph_battery, stringResource(R.string.low_12v, "%.1f".format(Locale.getDefault(), v)), V.danger))
        }
    }
    Row(
        Modifier.fillMaxWidth().height(20.dp).padding(horizontal = V.gutter),
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((icon, text, color) in facts) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                PhIcon(icon, 16.dp, color)
                Text(text, style = V.sora(15.sp), color = color, maxLines = 1)
            }
        }
    }
}

/** Climate (and Charge now), the action tiles and the lock slider. */
@Composable
private fun Controls(
    controller: CarController,
    state: CarState,
    now: Instant,
    onClimate: () -> Unit,
    onFind: () -> Unit,
    onSchedule: () -> Unit,
    pro: (() -> Unit) -> Unit,
    card: @Composable () -> Unit = {},
) {
    // A car that doesn't list a command at all doesn't get its button.
    fun offers(command: RemoteCommand) = state.availability(command) != Availability.UNSUPPORTED
    fun tile(command: RemoteCommand): TileState = when {
        state.isRunning(command) -> TileState.PENDING
        state.availability(command) == Availability.AVAILABLE -> TileState.IDLE
        else -> TileState.UNAVAILABLE
    }
    val status = state.status
    val canChargeNow = if (status != null && status.isPluggedIn == true && status.isCharging != true && (status.stateOfCharge ?: 0.0) < 100) {
        state.availability(RemoteCommand.CHARGE_NOW) == Availability.AVAILABLE
    } else state.isRunning(RemoteCommand.CHARGE_NOW)

    Column(Modifier.padding(horizontal = V.gutter), verticalArrangement = Arrangement.spacedBy(V.cardGap)) {
        card()
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (offers(RemoteCommand.PRECONDITION_ON)) {
                // Stop works as soon as the car has the start command, even before it confirms.
                val c = state.commandState
                val phase = when {
                    state.isRunning(RemoteCommand.PRECONDITION_OFF) -> HeatPhase.STOPPING
                    c is CommandState.Sending && c.command == RemoteCommand.PRECONDITION_ON -> HeatPhase.CONNECTING
                    c is CommandState.WaitingForCar && c.command == RemoteCommand.PRECONDITION_ON -> HeatPhase.STARTING
                    state.isPreheating(now) -> HeatPhase.RUNNING
                    else -> HeatPhase.IDLE
                }
                HeatControl(
                    phase = phase,
                    minutesLeft = state.preheatMinutesLeft(now),
                    canStart = state.availability(RemoteCommand.PRECONDITION_ON) == Availability.AVAILABLE && !state.isBusy,
                    start = onClimate,
                    stop = { controller.perform(RemoteCommand.PRECONDITION_OFF) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (canChargeNow) {
                Box(
                    Modifier.size(60.dp).glassCapsule().pressable(enabled = !state.isRunning(RemoteCommand.CHARGE_NOW)) {
                        pro { controller.perform(RemoteCommand.CHARGE_NOW) }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.isRunning(RemoteCommand.CHARGE_NOW)) CircularProgressIndicator(color = V.positive, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    else PhIcon(R.drawable.ph_lightning, 24.dp, V.positive)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val find = state.findCommand
            if (offers(find)) {
                val horn = find == RemoteCommand.HORN_LIGHTS
                ActionTile(
                    R.drawable.ph_sun, stringResource(if (horn) R.string.horn_lights_tile else R.string.flash_lights), tile(find), Modifier.weight(1f),
                    busyTitle = stringResource(if (horn) R.string.honking else R.string.flashing),
                ) { pro { controller.perform(find) } }
            }
            if (offers(RemoteCommand.LOCATE)) {
                ActionTile(R.drawable.ph_map_pin, stringResource(R.string.find), tile(RemoteCommand.LOCATE), Modifier.weight(1f), busyTitle = stringResource(R.string.locating), onClick = onFind)
            }
            val open = state.bootUnlockCommand
            if (offers(open)) {
                // A boot that locks only with the car can report "unlocked" with every door locked; locked doors win.
                val lockedWithCar = state.bootLockCommand == RemoteCommand.LOCK && status?.isLocked == true
                val unlocked = status?.isTrunkLocked == false && !lockedWithCar
                val locking = state.isRunning(RemoteCommand.TRUNK_LOCK) || state.isRunning(RemoteCommand.LIFTGATE_LOCK) || (unlocked && state.isRunning(RemoteCommand.LOCK))
                val tileState = if (state.isRunning(open) || locking) TileState.PENDING else if (unlocked) TileState.ALERT else tile(open)
                ActionTile(
                    R.drawable.ph_boot,
                    stringResource(if (unlocked) R.string.unlocked_tile else if (open == RemoteCommand.LIFTGATE_UNLOCK) R.string.liftgate else R.string.boot),
                    tileState, Modifier.weight(1f),
                    busyTitle = stringResource(if (locking) R.string.locking_tile else R.string.unlocking_tile),
                ) { pro { controller.perform(if (unlocked) state.bootLockCommand else open) } }
            }
            // Schedules start the heating, so they go where the heating does.
            if (offers(RemoteCommand.PRECONDITION_ON)) ScheduleTile(state, now, Modifier.weight(1f), onSchedule)
        }

        // Not known (Fiat sent no doors): never guess "locked", or locking takes an unlock first.
        UnlockSlider(
            locked = if (state.lockKnown(now)) status?.isLocked else null,
            pending = if (state.isRunning(RemoteCommand.UNLOCK)) true else if (state.isRunning(RemoteCommand.LOCK)) false else null,
            busy = state.isBusy || state.availability(RemoteCommand.LOCK) != Availability.AVAILABLE,
        ) { unlock ->
            // The full slide is the confirmation; no question on top of it.
            pro { controller.perform(if (unlock) RemoteCommand.UNLOCK else RemoteCommand.LOCK) }
        }
    }
}

/** The next schedule's ready time and day, "Off" when none is on, or "Schedule" to set the first. */
@Composable
private fun ScheduleTile(state: CarState, now: Instant, modifier: Modifier, onClick: () -> Unit) {
    val next = state.nextSchedule(now)
    Column(
        modifier.height(78.dp).glassTile().pressable(onClick = onClick).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            next != null -> {
                Text(next.first.readyTimeText, style = V.sora(19.sp, FontWeight.SemiBold, (-0.5).sp), color = V.text, maxLines = 1)
                Text(
                    DateTimeFormatter.ofPattern("EEE", Locale.getDefault()).format(next.second.atZone(ZoneId.systemDefault())),
                    style = V.sora(14.sp), color = V.textMuted, maxLines = 1,
                )
            }
            state.schedules.isNotEmpty() -> {
                PhIcon(R.drawable.ph_clock, 26.dp, V.textFaint)
                Text(stringResource(R.string.off), style = V.sora(14.sp), color = V.textMuted, maxLines = 1)
            }
            else -> {
                PhIcon(R.drawable.ph_clock, 26.dp)
                Text(stringResource(R.string.schedule), style = V.sora(14.sp), color = V.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

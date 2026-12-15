package dk.koster.klar.model

import dk.koster.klar.core.ArrivalEstimate
import dk.koster.klar.core.Geo
import dk.koster.klar.core.LatLng
import dk.koster.klar.core.Place
import dk.koster.klar.core.Route
import dk.koster.klar.core.Routing
import dk.koster.klar.core.TripPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import kotlin.math.max
import kotlin.math.min

/** One position from the phone. */
data class Fix(val position: LatLng, val accuracyM: Double, val speedMps: Double?, val at: Instant)

/** Follows the phone's position while a trip is under way (a foreground service on Android). */
interface PositionFollower {
    /** Starts following; false when it can't (no permission). */
    fun start(): Boolean
    fun stop()
}

/** What the trip screens show. */
data class TripState(
    val plan: TripPlan? = null,
    val estimate: ArrivalEstimate? = null,
    val remainingKm: Double? = null,
    val arrived: Boolean = false,
    /** Following the phone's position: false when location isn't allowed, so the estimate stays the start's. */
    val following: Boolean = false,
) {
    val isActive: Boolean get() = plan != null && !arrived
}

/**
 * Follows a trip from start to arrival (TripTracker.swift without the Live Activity and CarPlay):
 * the phone's position for the distance left (asking for the route again now and then when real
 * routing is on), the brand's numbers when the car sends new ones, and the arrival rules.
 *
 * Fed by [moved] (each position) and [tick] (every few seconds, for a parked phone that sends few
 * positions); both are plain calls, so the rules run in JVM tests.
 */
class TripTracker(
    private val car: CarController,
    private val settings: Settings,
    private val learning: TripLearning,
    private val scope: CoroutineScope,
    private val routing: () -> Routing,
    private val follower: () -> PositionFollower?,
    private val now: () -> Instant = Instant::now,
    private val log: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(TripState())
    val state: StateFlow<TripState> = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }

    /** The plan being worked on; the state gets a copy each time, so it never changes under the screens. */
    private var working: TripPlan? = null
    private var plan: TripPlan?
        get() = working
        set(value) {
            working = value
            settings.putString(PLAN_KEY, value?.let { json.encodeToString(TripPlan.serializer(), it) })
            _state.value = _state.value.copy(plan = value?.copy())
        }

    private var remainingKm: Double? = null
    private var lastFix: Fix? = null
    /** Within [ARRIVAL_RADIUS], standing still or crawling since then: parked near the destination. */
    private var slowNearSince: Instant? = null
    /** The route's length the last time it was asked for, and how far the car had come then. */
    private var routeKm: Double? = null
    private var routeAskedAt: Instant? = null
    private var drivenAtRoute = 0.0
    private var routeJob: Job? = null
    private var routeLine: List<LatLng> = emptyList()
    private var offRouteFixes = 0
    /** The nearest the car has been to the destination since the last route. */
    private var closestSinceRoute: Double? = null
    private var lastCarRead: Instant? = null
    private var carReads = 0
    private var carCharging = false
    private var fixes = 0

    val isActive: Boolean get() = _state.value.isActive

    // MARK: Start and end

    /** Starts following a trip the owner planned. False when the car's numbers aren't enough to work it out. */
    fun start(destination: Place, route: Route?, demo: Boolean = false): Boolean {
        val s = car.state.value
        val status = s.status ?: return false
        val soc = status.stateOfCharge ?: return false
        val perPercent = ArrivalEstimate.kmPerPercent(soc, s.rangeKm, s.bestFullRangeKm) ?: return false
        end()
        // A trip still waiting for the car's report: what the car says now is the last word on it,
        // and from here on its reports belong to this trip.
        learning.carReported(status.stateOfCharge, status.isCharging, status.reportedAt ?: status.updatedAt)
        learning.pending = null
        val average = route?.averageKmh
        val outside = s.outsideTemperature
        val p = TripPlan(
            name = destination.name, latitude = destination.latitude, longitude = destination.longitude,
            startedAt = now(), kmPerPercent = perPercent, averageKmh = average,
            anchorSoc = soc, anchorAt = status.reportedAt ?: status.updatedAt,
            drivenWeightedKm = 0.0, anchorDrivenWeightedKm = 0.0,
            aheadAverageKmh = average, aheadFactor = route?.factor,
            correction = learning.correction,
            temperatureFactor = ArrivalEstimate.temperatureFactor(outside),
            startCost = ArrivalEstimate.startCost(outside),
            approximate = route?.approximate ?: true,
        )
        routeKm = route?.distanceKm
        routeAskedAt = now()
        drivenAtRoute = 0.0
        closestSinceRoute = null
        lastFix = null
        slowNearSince = null
        // The level Klar knows may be older than the car's: read the brand at once, again a minute
        // in (the car often reports when it's switched on), then every few minutes.
        lastCarRead = null
        carReads = 0
        carCharging = false
        remainingKm = routeKm
        fixes = 0
        routeLine = route?.takeUnless { it.approximate }?.line ?: emptyList()
        offRouteFixes = 0
        _state.value = TripState()
        plan = p
        log("trip to ${p.name}: ${soc.toInt()} %, ${"%.2f".format(perPercent)} km a percent, correction ${"%.2f".format(learning.correction)}")
        recompute()
        if (!demo) follow()
        return true
    }

    /** The owner ended the trip, or it ran its course. */
    fun end() {
        follower()?.stop()
        routeJob?.cancel()
        routeJob = null
        plan = null
        remainingKm = null
        _state.value = TripState()
    }

    /** At launch: carry on with a trip Android interrupted, or drop one that's long over. */
    fun resume(demo: Boolean) {
        if (plan != null) return
        val saved = settings.getString(PLAN_KEY)?.let { runCatching { json.decodeFromString(TripPlan.serializer(), it) }.getOrNull() } ?: return
        if (demo || Duration.between(saved.startedAt, now()).toHours() >= 12) {
            settings.remove(PLAN_KEY)
            return
        }
        plan = saved
        lastCarRead = now()
        remainingKm = saved.remainingKm
        recompute()
        follow()
    }

    private fun follow() {
        val following = follower()?.start() == true
        _state.value = _state.value.copy(following = following)
    }

    /** Location was allowed after the trip started: follow it now. */
    fun locationAllowed() {
        if (isActive && !_state.value.following) follow()
    }

    // MARK: Updates

    fun moved(fix: Fix) {
        val p = plan ?: return
        if (_state.value.arrived || fix.accuracyM < 0 || fix.accuracyM >= 100) return
        fixes += 1
        val straight = Geo.distance(fix.position, p.position)
        // Near isn't there: arrived at the door, or parked close by, not when a road merely passes
        // nearby. Checked before the jitter filter below, because a parked car's fixes barely move.
        val slow = fix.speedMps != null && fix.speedMps >= 0 && fix.speedMps * 3.6 < 8
        slowNearSince = if (straight < ARRIVAL_RADIUS && slow) slowNearSince ?: fix.at else null
        val reason = arrivalReason(straight, fix.at)
        lastFix?.let { last ->
            val step = Geo.distance(fix.position, last.position)
            if (step > 20) {
                val seconds = Duration.between(last.at, fix.at).toMillis() / 1000.0
                val kmh = fix.speedMps?.takeIf { it >= 0 }?.let { it * 3.6 } ?: if (seconds > 0) step / seconds * 3.6 else null
                p.drove(step / 1000, kmh)
            }
        }
        if (reason != null) {
            plan = p
            log("arrived ${straight.toInt()} m from ${p.name}, $reason")
            arrive()
            return
        }
        // GPS jitter at a standstill isn't driving.
        lastFix?.let { last ->
            if (Geo.distance(fix.position, last.position) <= 20) {
                plan = p
                return
            }
        }
        lastFix = fix
        plan = p
        // Between route checks: the last route's length less what's been driven since, never
        // shorter than the straight line. Without a route, the straight line times the road factor.
        remainingKm = routeKm?.let { max(straight / 1000, it - (p.drivenKm - drivenAtRoute)) }
            ?: (straight / 1000 * dk.koster.klar.core.StraightLineRouting.ROAD_FACTOR)
        recompute()
        // Off the line by more than a street's width twice running, or heading away: a detour.
        val off = Geo.distanceToLine(fix.position, routeLine)
        offRouteFixes = if (off != null && off > 80) offRouteFixes + 1 else 0
        val wrongWay = offRouteFixes >= 2 || (closestSinceRoute?.let { straight > it + 300 } ?: false)
        closestSinceRoute = min(closestSinceRoute ?: straight, straight)
        askRouteIfDue(fix.position, wrongWay)
        readCarIfDue()
    }

    /** Every few seconds: a parked phone sends few positions, so look again at the last one. */
    fun tick() {
        val p = plan ?: return
        val fix = lastFix ?: return
        if (_state.value.arrived) return
        val straight = Geo.distance(fix.position, p.position)
        arrivalReason(straight, now())?.let { reason ->
            log("arrived ${straight.toInt()} m from ${p.name}, $reason")
            arrive()
        }
    }

    /**
     * With real routing: every 5 km or 5 minutes, and at once after a wrong turn, the route from
     * here (it follows detours and missed turns). Less often than iOS's free MapKit: each request
     * is billed to the API key. With the straight line there is nothing to ask.
     */
    private fun askRouteIfDue(from: LatLng, now: Boolean) {
        val p = plan ?: return
        val r = routing()
        if (r.approximate || routeJob?.isActive == true) return
        val since = Duration.between(routeAskedAt ?: Instant.EPOCH, now()).seconds
        val due = (p.drivenKm - drivenAtRoute) > 5 || since > 300 || (now && since > 30)
        if (!due) return
        routeAskedAt = now()
        val driven = p.drivenKm
        routeJob = scope.launch {
            val route = runCatching { r.route(from, p.position) }.getOrNull() ?: return@launch
            if (plan == null) return@launch
            routeKm = route.distanceKm
            routeLine = route.line
            offRouteFixes = 0
            drivenAtRoute = driven
            closestSinceRoute = null
            remainingKm = route.distanceKm
            plan?.let { current ->
                route.averageKmh?.let { current.aheadAverageKmh = it }
                current.aheadFactor = route.factor
                plan = current
            }
            recompute()
        }
    }

    /** Every 3 minutes (every minute at first, or while charging), the brand's numbers. Reads, never wakes. */
    private fun readCarIfDue() {
        val interval = if (carReads == 0) 0L else if (carReads == 1 || carCharging) 60L else 180L
        if (Duration.between(lastCarRead ?: Instant.EPOCH, now()).seconds <= interval) return
        lastCarRead = now()
        carReads += 1
        scope.launch {
            car.refreshStatus()
            carReport()
        }
    }

    /** Counts from the car's newer level, if it has sent one. */
    internal fun carReport() {
        val p = plan ?: return
        val s = car.state.value
        val status = s.status ?: return
        val soc = status.stateOfCharge ?: return
        val before = p.anchorAt
        p.carReported(soc, s.rangeKm, status.reportedAt ?: status.updatedAt)
        if (p.anchorAt != before) log("car reported ${soc.toInt()} % during the trip, trip factor ${"%.2f".format(p.tripCorrection)}")
        carCharging = status.isCharging == true
        plan = p
        recompute()
    }

    private fun recompute() {
        val p = plan ?: return
        val remaining = remainingKm
        if (remaining != null && p.remainingKm != remaining) {
            p.remainingKm = remaining
            plan = p
        }
        _state.value = _state.value.copy(estimate = p.estimate(remaining ?: 0.0), remainingKm = remaining)
    }

    private fun arrive() {
        val p = plan
        if (p != null) {
            // With the cold counted in, so the learning only takes up what speed and weather don't explain.
            val used = (p.drivenWeightedSinceAnchor + ARRIVAL_RADIUS / 1000) / p.kmPerPercent * (p.temperatureFactor ?: 1.0)
            learning.pending = TripLearning.Pending(p.anchorSoc, p.anchorAt, used, now(), p.startCostAhead)
            log("arrived after ${"%.1f".format(p.drivenKm)} km and $fixes positions")
        }
        remainingKm = 0.0
        recompute()
        val final = _state.value
        follower()?.stop()
        routeJob?.cancel()
        settings.remove(PLAN_KEY)
        _state.value = final.copy(arrived = true, remainingKm = 0.0, following = false)
    }

    /**
     * Why the car is there now, or null. Never while it's still driving: a pin on the road you
     * drive past to the car park was "arrived" 45–50 m out at 20 km/h. At the door after ten
     * seconds still; near it, two minutes still (longer than a red light).
     */
    private fun arrivalReason(straight: Double, at: Instant): String? {
        val stillFor = slowNearSince?.let { Duration.between(it, at).seconds } ?: -1
        if (straight < DOOR_RADIUS && stillFor >= 10) return "stopped at the door"
        if (stillFor >= PARKED_AFTER) return "parked"
        return null
    }

    companion object {
        private const val PLAN_KEY = "tripPlan"
        /** Within this of the destination counts as there. */
        const val ARRIVAL_RADIUS = 250.0
        /** Closer than this is there, moving or not (after ten seconds still). */
        const val DOOR_RADIUS = 50.0
        /** Standing still near the destination for this long is parked, not waiting at a light. */
        const val PARKED_AFTER = 120L
    }
}

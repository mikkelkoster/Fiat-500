package dk.koster.klar.core

import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The arithmetic of TripTracker.swift: the charge a car should arrive with, a trip under way that
// picks up the car's newer numbers, and the distance from a position to a route's line.

/**
 * The charge the car should arrive with: a best guess and a band around it, in percent.
 *
 * It leans on the car's own range: range ÷ charge is how far one percent goes, as the car itself
 * sees it after its recent driving and in today's weather. Fast roads use more than the mix that
 * figure comes from, so a route with a high average speed costs a little extra. Nothing knows the
 * wind, the hills or the heater, so the band widens with the share of the battery the trip uses.
 */
data class ArrivalEstimate(
    /** May be below zero: then the car doesn't get there. */
    val percent: Double,
    val low: Double,
    val high: Double,
    /** How much of the battery the trip uses. */
    val usedPercent: Double,
    /** When the charge runs out first, about how far short of the destination. */
    val kmShort: Double?,
) {
    data class Rounded(val arrival: Int, val low: Int, val high: Int)

    /** Whole percents for the screen, never below zero: "38–45". */
    val rounded: Rounded
        get() = Rounded(max(0, swiftRound(percent)), max(0, swiftRound(low)), max(0, swiftRound(high)))

    companion object {
        /**
         * Below this level the car's range figure turns cautious and jumpy, so range ÷ charge no
         * longer says how far a percent really goes.
         */
        const val STEADY_LEVEL = 20.0

        /**
         * How far one percent goes. The car's range and level when the level is high enough for
         * their ratio to be steady; below that, the best full charge seen, a little worn down.
         */
        fun kmPerPercent(stateOfCharge: Double?, rangeKm: Double?, bestFullRangeKm: Double?): Double? {
            val soc = stateOfCharge
            val km = rangeKm
            if (soc != null && soc >= STEADY_LEVEL && km != null && km > 0) return km / soc
            if (bestFullRangeKm != null && bestFullRangeKm > 0) return bestFullRangeKm / 100 * 0.9
            if (soc != null && soc > 0 && km != null && km > 0) return km / soc
            return null
        }

        /**
         * What a kilometre costs at this speed, against town driving. Air resistance grows with the
         * square of the speed: 1 up to 50 km/h, about 1.16 at 80, 1.5 at 120, never above 1.8.
         */
        fun speedFactor(averageKmh: Double?): Double {
            val v = averageKmh ?: return 1.0
            if (!v.isFinite() || v <= 50) return 1.0
            return min(1.8, 1 + 0.5 * (v * v - 2500) / (14400 - 2500))
        }

        /**
         * The speed cost of a whole route. A route's average hides its motorway: Silkeborg to
         * Aarhus averages 64 km/h, but three quarters of it is driven at 110–130. So a route with
         * motorway is read as town at 30 km/h plus motorway at 110, the share that fits its
         * average, and the motorway part costs what 120 does. Without motorway the average is the speed.
         */
        fun routeFactor(distanceKm: Double, travelSeconds: Double, hasHighways: Boolean): Double {
            if (distanceKm <= 0 || travelSeconds <= 0) return 1.0
            val average = distanceKm / (travelSeconds / 3600)
            if (!hasHighways) return speedFactor(average)
            val motorway = min(1.0, max(0.0, (1.0 / 30 - 1 / average) / (1.0 / 30 - 1.0 / 110)))
            return (1 - motorway) + motorway * speedFactor(120.0)
        }

        fun estimate(stateOfCharge: Double, kmPerPercent: Double, distanceKm: Double, averageKmh: Double?, correction: Double = 1.0) =
            estimate(stateOfCharge, kmPerPercent, distanceKm, factor = speedFactor(averageKmh), correction = correction)

        fun estimate(
            stateOfCharge: Double,
            kmPerPercent: Double,
            distanceKm: Double,
            factor: Double,
            correction: Double = 1.0,
            startCost: Double = 0.0,
        ) = estimate(stateOfCharge, kmPerPercent, weightedKm = max(0.0, distanceKm) * factor, aheadFactor = factor, correction = correction, startCost = startCost)

        /**
         * [weightedKm] is the distance with each stretch weighted for its speed; [correction] is
         * what finished trips have taught (above 1: this car uses more than its range figure
         * says). [evidence] is how many percent of this very trip have been measured against the
         * plan: the more, the less guessing is left and the narrower the band. A low level widens
         * it instead, because the car's own figures are least steady there.
         */
        fun estimate(
            stateOfCharge: Double,
            kmPerPercent: Double,
            weightedKm: Double,
            aheadFactor: Double,
            correction: Double,
            startCost: Double = 0.0,
            evidence: Double = 0.0,
        ): ArrivalEstimate {
            val soc = stateOfCharge
            val used = max(0.0, weightedKm) / kmPerPercent * correction + max(0.0, startCost)
            val lowLevel = if (soc < STEADY_LEVEL) 1 + (STEADY_LEVEL - max(0.0, soc)) / STEADY_LEVEL else 1.0
            val confidence = max(0.6, 1 - max(0.0, evidence) / 60)
            val spread = (used * 0.15 * confidence + 1) * lowLevel
            val arrival = soc - used
            return ArrivalEstimate(
                percent = arrival,
                low = arrival - spread,
                high = min(soc, arrival + spread),
                usedPercent = used,
                kmShort = if (arrival < 0) -arrival * kmPerPercent / (aheadFactor * correction) else null,
            )
        }

        /** What the cold costs: 1 from 15 °C up, about 1.16 at 5 °C, 1.24 at 0 °C, at most 1.45. */
        fun temperatureFactor(celsius: Double?): Double {
            val t = celsius ?: return 1.0
            if (!t.isFinite()) return 1.0
            return min(1.45, max(1.0, 1 + 0.016 * (15 - t)))
        }

        /**
         * What a cold start costs on top of the distance, in percent: the heater bringing a cold
         * cabin (and battery) up to temperature. Nothing from 10 °C up, about 1.2 at 0 °C, at most 2.5.
         */
        fun startCost(celsius: Double?): Double {
            val t = celsius ?: return 0.0
            if (!t.isFinite()) return 0.0
            return min(2.5, max(0.0, (10 - t) * 0.12))
        }

        /** Swift's `rounded()`: half away from zero. */
        private fun swiftRound(v: Double): Int = if (v >= 0) kotlin.math.floor(v + 0.5).toInt() else -kotlin.math.floor(-v + 0.5).toInt()
    }
}

/**
 * A trip under way: where to, and what's known about the charge. Kept on disk, so a trip carries
 * on when Android restarts the app.
 */
@Serializable
data class TripPlan(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    @Serializable(with = EpochMillisSerializer::class) val startedAt: Instant,
    var kmPerPercent: Double,
    /** The route's average speed, for the motorway allowance. */
    val averageKmh: Double? = null,
    /** The last charge level known, when, and how far the car had come by then. */
    var anchorSoc: Double,
    @Serializable(with = EpochMillisSerializer::class) var anchorAt: Instant,
    var anchorDrivenKm: Double = 0.0,
    /** Driven since the start, from the phone's position. */
    var drivenKm: Double = 0.0,
    /** The same, each stretch weighted for the speed it was driven at (motorway costs more). */
    var drivenWeightedKm: Double? = null,
    var anchorDrivenWeightedKm: Double? = null,
    /** The average speed of the route still ahead, from the latest route. */
    var aheadAverageKmh: Double? = null,
    /** The speed cost of the route still ahead (see [ArrivalEstimate.routeFactor]). */
    var aheadFactor: Double? = null,
    /** What finished trips have taught about this car, when the trip started. */
    var correction: Double? = null,
    /** What the cold costs today (see [ArrivalEstimate.temperatureFactor]). */
    var temperatureFactor: Double? = null,
    /** What was left at the last count, so a trip Android interrupted shows its number straight away. */
    var remainingKm: Double? = null,
    /** What warming up costs; once the car reports during the trip, its level already has it in. */
    var startCost: Double? = null,
    /** What this trip has used against what the plan said, in percent, over the car's reports. */
    var measuredPredicted: Double? = null,
    var measuredActual: Double? = null,
    /** The car has been charged during the trip. */
    var charged: Boolean? = null,
    /** The route came from straight-line distance, not a routing service. */
    val approximate: Boolean = false,
) {
    val startCostAhead: Double get() = if (!anchorAt.isAfter(startedAt)) startCost ?: 0.0 else 0.0

    /**
     * What the trip itself has shown: above 1, it uses more than the plan said. Pulled towards 1
     * until a few percent have been measured, so a short stretch or whole-percent rounding can't swing it.
     */
    val tripCorrection: Double
        get() {
            val prior = 4.0
            val ratio = ((measuredActual ?: 0.0) + prior) / ((measuredPredicted ?: 0.0) + prior)
            return min(1.5, max(0.7, ratio))
        }

    val position: LatLng get() = LatLng(latitude, longitude)

    /** From the last known level, over what's been driven since and what's left. */
    fun estimate(remainingKm: Double): ArrivalEstimate {
        val ahead = aheadFactor ?: ArrivalEstimate.speedFactor(aheadAverageKmh ?: averageKmh)
        return ArrivalEstimate.estimate(
            stateOfCharge = anchorSoc,
            kmPerPercent = kmPerPercent,
            weightedKm = drivenWeightedSinceAnchor + max(0.0, remainingKm) * ahead,
            aheadFactor = ahead,
            correction = (correction ?: 1.0) * (temperatureFactor ?: 1.0) * tripCorrection,
            startCost = startCostAhead,
            evidence = measuredPredicted ?: 0.0,
        )
    }

    /** Driven since the last known level, weighted for speed. */
    val drivenWeightedSinceAnchor: Double
        get() {
            drivenWeightedKm?.let { return max(0.0, it - (anchorDrivenWeightedKm ?: 0.0)) }
            return max(0.0, drivenKm - anchorDrivenKm) * ArrivalEstimate.speedFactor(averageKmh)
        }

    /** The phone moved [km] at about [kmh]. */
    fun drove(km: Double, kmh: Double?) {
        drivenKm += km
        drivenWeightedKm = (drivenWeightedKm ?: 0.0) + km * ArrivalEstimate.speedFactor(kmh)
    }

    /** The car sent a newer level: start counting from it, and take its range as the new measure. */
    fun carReported(stateOfCharge: Double, rangeKm: Double?, at: Instant) {
        val soc = stateOfCharge
        if (!at.isAfter(anchorAt) || soc < 1) return
        if (soc > anchorSoc + 0.5) {
            // Higher than before: the car has been charged, and the drop says nothing about the drive.
            charged = true
        } else {
            // What the plan said this stretch would use, against what the car says it used. The
            // warm-up is counted on its own, so it doesn't pass for the road.
            val predicted = drivenWeightedSinceAnchor / kmPerPercent * (correction ?: 1.0) * (temperatureFactor ?: 1.0)
            val actual = anchorSoc - soc - startCostAhead
            if (predicted > 0) {
                measuredPredicted = (measuredPredicted ?: 0.0) + predicted
                measuredActual = (measuredActual ?: 0.0) + max(0.0, actual)
            }
        }
        anchorSoc = soc
        anchorAt = at
        anchorDrivenKm = drivenKm
        anchorDrivenWeightedKm = drivenWeightedKm
        // Only when the level is high enough for the car's range to be a steady measure.
        if (rangeKm != null && rangeKm > 0 && soc >= ArrivalEstimate.STEADY_LEVEL) kmPerPercent = rangeKm / soc
    }
}

/** A position in degrees. */
@Serializable
data class LatLng(val latitude: Double, val longitude: Double)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance in metres. */
    fun distance(a: LatLng, b: LatLng): Double {
        val lat1 = a.latitude * PI / 180
        val lat2 = b.latitude * PI / 180
        val dLat = lat2 - lat1
        val dLon = (b.longitude - a.longitude) * PI / 180
        val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /**
     * Metres from a position to the nearest part of a line; null without a line. The line is
     * flattened around the position (equirectangular), which is exact enough for the few hundred
     * metres that matter here (MKMapPoint in the Swift).
     */
    fun distanceToLine(point: LatLng, line: List<LatLng>): Double? {
        if (line.size < 2) return null
        val metresPerDegLat = 111_132.954
        val metresPerDegLon = metresPerDegLat * cos(point.latitude * PI / 180)
        fun xy(p: LatLng) = Pair((p.longitude - point.longitude) * metresPerDegLon, (p.latitude - point.latitude) * metresPerDegLat)
        var best = Double.MAX_VALUE
        for (i in 1 until line.size) {
            val (ax, ay) = xy(line[i - 1])
            val (bx, by) = xy(line[i])
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length > 0) max(0.0, min(1.0, ((0 - ax) * dx + (0 - ay) * dy) / length)) else 0.0
            val nx = ax + t * dx
            val ny = ay + t * dy
            best = min(best, sqrt(nx * nx + ny * ny))
        }
        return best
    }

    /** Whether a card would show another distance: tenths of a km below 10, whole km above. */
    fun distanceShowsDifferently(a: Double?, b: Double?): Boolean {
        if (a == null || b == null) return (a == null) != (b == null)
        val step = if (min(a, b) < 10) 0.1 else 1.0
        return (a / step).roundToInt() != (b / step).roundToInt()
    }
}

/** An instant as Unix milliseconds. */
object EpochMillisSerializer : kotlinx.serialization.KSerializer<Instant> {
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor("EpochMillis", kotlinx.serialization.descriptors.PrimitiveKind.LONG)
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Instant) = encoder.encodeLong(value.toEpochMilli())
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Instant = Instant.ofEpochMilli(decoder.decodeLong())
}

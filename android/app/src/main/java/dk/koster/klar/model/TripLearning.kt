package dk.koster.klar.model

import dk.koster.klar.core.Place
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import kotlin.math.max
import kotlin.math.min

/**
 * After a trip, the car's next report says what the drive really used. Klar compares that with
 * what it worked out for the same distance, and keeps a running correction for the next trips
 * (TripLearning in TripTracker.swift; the same keys).
 */
class TripLearning(private val settings: Settings) {
    /** A finished trip waiting for the car's next report. */
    data class Pending(
        val startSoc: Double,
        val startedAt: Instant,
        /** What Klar worked out for the distance actually driven, before any correction. */
        val predictedUsed: Double,
        val arrivedAt: Instant,
        /** The warm-up's share of the trip, which the correction leaves alone. */
        val startCost: Double? = null,
    )

    val correction: Double get() = settings.getDouble(CORRECTION)?.takeIf { it > 0 } ?: 1.0
    val learnedTrips: Int get() = settings.getString(TRIPS)?.toIntOrNull() ?: 0

    var pending: Pending?
        get() {
            val parts = settings.getString(PENDING)?.split(";") ?: return null
            if (parts.size < 4) return null
            return runCatching {
                Pending(
                    parts[0].toDouble(), Instant.ofEpochMilli(parts[1].toLong()), parts[2].toDouble(),
                    Instant.ofEpochMilli(parts[3].toLong()), parts.getOrNull(4)?.toDoubleOrNull(),
                )
            }.getOrNull()
        }
        set(value) {
            settings.putString(
                PENDING,
                value?.let { "${it.startSoc};${it.startedAt.toEpochMilli()};${it.predictedUsed};${it.arrivedAt.toEpochMilli()};${it.startCost ?: ""}" },
            )
        }

    /** The car's report after a finished trip: learn from it, once. */
    fun carReported(stateOfCharge: Double?, isCharging: Boolean?, at: Instant) {
        val trip = pending ?: return
        if (!at.isAfter(trip.arrivedAt)) return
        pending = null
        // Hours later, or after a charge, the drop says nothing about the drive.
        val soc = stateOfCharge ?: return
        if (isCharging == true || Duration.between(trip.arrivedAt, at).seconds >= 3 * 3600) return
        val predicted = (settings.getDouble(POOL_PREDICTED) ?: 0.0) + trip.predictedUsed
        val actual = (settings.getDouble(POOL_ACTUAL) ?: 0.0) + max(-1.0, trip.startSoc - soc - (trip.startCost ?: 0.0))
        val next = updated(correction, learnedTrips, predicted, actual)
        if (next == null) {
            // Too little yet: keep it for the next trips, unless it's gone strange.
            val keep = predicted < 4 && actual > -2
            settings.putDouble(POOL_PREDICTED, if (keep) predicted else 0.0)
            settings.putDouble(POOL_ACTUAL, if (keep) actual else 0.0)
            return
        }
        settings.putDouble(POOL_PREDICTED, 0.0)
        settings.putDouble(POOL_ACTUAL, 0.0)
        settings.putDouble(CORRECTION, next)
        settings.putString(TRIPS, (learnedTrips + 1).toString())
    }

    companion object {
        private const val CORRECTION = "trip.correction"
        private const val TRIPS = "trip.learnedTrips"
        private const val PENDING = "trip.pendingLearning"
        /** Short trips added up until together they're long enough to learn from. */
        private const val POOL_PREDICTED = "trip.poolPredicted"
        private const val POOL_ACTUAL = "trip.poolActual"

        /**
         * The new correction: drifts towards what this trip showed, more at first, never wildly.
         * Null when the trip was too short to say anything (a few percent is mostly rounding).
         */
        fun updated(correction: Double, trips: Int, predictedUsed: Double, actualUsed: Double): Double? {
            if (predictedUsed < 4 || actualUsed <= 0) return null
            val ratio = min(1.5, max(0.67, actualUsed / predictedUsed))
            val weight = if (trips == 0) 0.6 else if (trips < 4) 0.4 else 0.25
            return min(1.4, max(0.7, correction + (ratio - correction) * weight))
        }
    }
}

/** The favourites, in the owner's order, and the last few places a trip went to (SavedPlaces). */
class SavedPlaces(private val settings: Settings, private val key: String, private val limit: Int) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<Place> = settings.getString(key)
        ?.let { runCatching { json.decodeFromString(ListSerializer(Place.serializer()), it) }.getOrNull() }
        ?: emptyList()

    fun save(places: List<Place>) = settings.putString(key, json.encodeToString(ListSerializer(Place.serializer()), places.take(limit)))

    /** Newest first, once each. */
    fun add(place: Place) = save(listOf(place) + load().filterNot { it.isSamePlace(place) })

    companion object {
        fun favorites(settings: Settings) = SavedPlaces(settings, "favoritePlaces", 20)
        fun recents(settings: Settings) = SavedPlaces(settings, "recentPlaces", 5)
    }
}

package dk.koster.klar.core

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

// Where-to search and driving routes, behind one interface. iOS has MapKit for both, free and
// keyless; Android has two ways:
//
//  - [GoogleRouting]: Google's Places (New) autocomplete and Routes API, with an API key the
//    developer supplies (MAPS_API_KEY in local.properties). Real roads, real times.
//  - [StraightLineRouting]: no key, no service of Klar's. Search is the phone's own geocoder and
//    the distance is the straight line times [StraightLineRouting.ROAD_FACTOR], so the screen says
//    it's approximate.

/** A search result as the list shows it; [position] is known already for geocoder results. */
data class PlaceSuggestion(val id: String, val title: String, val subtitle: String, val position: LatLng? = null)

/** A destination. */
@Serializable
data class Place(val name: String, val subtitle: String, val latitude: Double, val longitude: Double) {
    val position: LatLng get() = LatLng(latitude, longitude)

    /** Within 75 m counts as the same place, whatever it's called (SavedPlace.isSamePlace). */
    fun isSamePlace(other: Place): Boolean = Geo.distance(position, other.position) < 75
}

/** A driving route: how far, how long, whether it takes the motorway, and its line. */
data class Route(
    val distanceKm: Double,
    val travelSeconds: Double,
    val hasHighways: Boolean,
    val line: List<LatLng>,
    /** Worked out from the straight line, not a routing service. */
    val approximate: Boolean,
) {
    /** The speed cost of the whole route (ArrivalEstimate.routeFactor(MKRoute)). */
    val factor: Double get() = ArrivalEstimate.routeFactor(distanceKm, travelSeconds, hasHighways)
    val averageKmh: Double? get() = if (travelSeconds > 0) distanceKm / (travelSeconds / 3600) else null
}

interface Routing {
    /** Distances are estimates from the straight line: the screen says so. */
    val approximate: Boolean
    suspend fun suggestions(query: String, near: LatLng?): List<PlaceSuggestion>
    suspend fun place(suggestion: PlaceSuggestion): Place?
    suspend fun route(from: LatLng, to: LatLng): Route?
}

/** Looks a place up by name: the phone's geocoder on Android, a fixed list for the sample car. */
fun interface PlaceLookup {
    suspend fun search(query: String, near: LatLng?): List<Place>
}

/**
 * No routing service: the phone's geocoder finds the place, and the road is taken to be
 * [ROAD_FACTOR] times the straight line. 1.3 is the factor TripTracker.swift itself falls back to
 * when it has no route, and sits in the 1.2–1.4 that road networks in Europe and North America
 * usually show (longer in hills, fjords and around water, shorter on long motorway trips).
 *
 * Without a timetable the speed is a guess too: town speed (40 km/h) up to 10 km, motorway
 * averages (70 km/h, read as part town, part motorway) from 40 km, in between linearly. Over
 * 47 km that gives the same 1.37 speed cost Apple's real route did for Silkeborg–Aarhus.
 */
class StraightLineRouting(private val lookup: PlaceLookup) : Routing {
    override val approximate = true

    override suspend fun suggestions(query: String, near: LatLng?): List<PlaceSuggestion> =
        lookup.search(query, near).mapIndexed { i, p -> PlaceSuggestion("geo-$i-${p.latitude},${p.longitude}", p.name, p.subtitle, p.position) }

    override suspend fun place(suggestion: PlaceSuggestion): Place? =
        suggestion.position?.let { Place(suggestion.title, suggestion.subtitle, it.latitude, it.longitude) }

    override suspend fun route(from: LatLng, to: LatLng): Route = approximateRoute(from, to)

    companion object {
        const val ROAD_FACTOR = 1.3

        fun approximateRoute(from: LatLng, to: LatLng): Route {
            val km = Geo.distance(from, to) / 1000 * ROAD_FACTOR
            val average = assumedAverageKmh(km)
            return Route(
                distanceKm = km,
                travelSeconds = if (km > 0) km / average * 3600 else 0.0,
                hasHighways = km > 20,
                line = listOf(from, to),
                approximate = true,
            )
        }

        fun assumedAverageKmh(km: Double): Double = when {
            km <= 10 -> 40.0
            km >= 40 -> 70.0
            else -> 40 + (km - 10) / 30 * 30
        }
    }
}

/**
 * Google's Places (New) autocomplete and details, and the Routes API, with the developer's API
 * key. Only used when a key is built in; never with the owner's own Google account.
 *
 * Routes doesn't say which roads are motorways, so a step averaging 85 km/h or more over at
 * least 2 km counts as one (Apple's `hasHighways`).
 */
class GoogleRouting(
    private val apiKey: String,
    private val http: HttpSession,
    private val language: String = Locale.getDefault().language,
    private val androidPackage: String? = null,
    private val androidCert: String? = null,
) : Routing {
    override val approximate = false

    /** One token per search, ended by the details read (Google bills the pair as one session). */
    private var session = UUID.randomUUID().toString()

    private fun headers(fieldMask: String?): Map<String, String> = buildMap {
        put("X-Goog-Api-Key", apiKey)
        put("Content-Type", "application/json")
        if (fieldMask != null) put("X-Goog-FieldMask", fieldMask)
        // A key restricted to Android apps checks these two.
        androidPackage?.let { put("X-Android-Package", it) }
        androidCert?.let { put("X-Android-Cert", it) }
    }

    override suspend fun suggestions(query: String, near: LatLng?): List<PlaceSuggestion> {
        val body = buildMap<String, Any?> {
            put("input", query)
            put("languageCode", language)
            put("sessionToken", session)
            if (near != null) {
                put("locationBias", mapOf("circle" to mapOf("center" to mapOf("latitude" to near.latitude, "longitude" to near.longitude), "radius" to 50_000.0)))
            }
        }
        val reply = post("https://places.googleapis.com/v1/places:autocomplete", body, null) ?: return emptyList()
        return parseSuggestions(reply)
    }

    override suspend fun place(suggestion: PlaceSuggestion): Place? {
        val url = "https://places.googleapis.com/v1/places/${suggestion.id}?sessionToken=$session&languageCode=$language"
        val response = http.execute(HttpRequest("GET", url, headers("displayName,formattedAddress,location")))
        session = UUID.randomUUID().toString()
        if (response.code !in 200..299) return null
        return parsePlace(JsonValue.parseObject(response.body.toString(Charsets.UTF_8)) ?: return null, suggestion)
    }

    override suspend fun route(from: LatLng, to: LatLng): Route? {
        fun waypoint(p: LatLng) = mapOf("location" to mapOf("latLng" to mapOf("latitude" to p.latitude, "longitude" to p.longitude)))
        val body = mapOf(
            "origin" to waypoint(from), "destination" to waypoint(to),
            "travelMode" to "DRIVE", "routingPreference" to "TRAFFIC_UNAWARE", "languageCode" to language,
        )
        val reply = post(
            "https://routes.googleapis.com/directions/v2:computeRoutes", body,
            "routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline,routes.legs.steps.distanceMeters,routes.legs.steps.staticDuration",
        ) ?: return null
        return parseRoute(reply)
    }

    private suspend fun post(url: String, body: Map<String, Any?>, fieldMask: String?): Map<String, Any?>? {
        val response = http.execute(HttpRequest("POST", url, headers(fieldMask), JsonValue.stringify(body).toByteArray()))
        if (response.code !in 200..299) return null
        return JsonValue.parseObject(response.body.toString(Charsets.UTF_8))
    }

    companion object {
        fun parseSuggestions(reply: Map<String, Any?>): List<PlaceSuggestion> =
            (reply["suggestions"].asMapList() ?: emptyList()).mapNotNull { s ->
                val p = s["placePrediction"].asMap() ?: return@mapNotNull null
                val id = p["placeId"].asString() ?: return@mapNotNull null
                val format = p["structuredFormat"].asMap()
                val main = format?.get("mainText").asMap()?.get("text").asString()
                val secondary = format?.get("secondaryText").asMap()?.get("text").asString()
                val text = p["text"].asMap()?.get("text").asString()
                PlaceSuggestion(id, main ?: text ?: return@mapNotNull null, secondary ?: "")
            }

        fun parsePlace(reply: Map<String, Any?>, suggestion: PlaceSuggestion): Place? {
            val location = reply["location"].asMap() ?: return null
            val lat = number(location["latitude"]) ?: return null
            val lon = number(location["longitude"]) ?: return null
            val name = reply["displayName"].asMap()?.get("text").asString() ?: suggestion.title
            return Place(name, reply["formattedAddress"].asString() ?: suggestion.subtitle, lat, lon)
        }

        fun parseRoute(reply: Map<String, Any?>): Route? {
            val route = reply["routes"].asMapList()?.firstOrNull() ?: return null
            val metres = number(route["distanceMeters"]) ?: return null
            val seconds = seconds(route["duration"]) ?: return null
            val steps = route["legs"].asMapList().orEmpty().flatMap { it["steps"].asMapList().orEmpty() }
            val highways = steps.any { step ->
                val m = number(step["distanceMeters"]) ?: 0.0
                val s = seconds(step["staticDuration"]) ?: 0.0
                m >= 2000 && s > 0 && m / s * 3.6 >= 85
            }
            val line = route["polyline"].asMap()?.get("encodedPolyline").asString()?.let(::decodePolyline).orEmpty()
            return Route(metres / 1000, seconds, highways, line, approximate = false)
        }

        /** "1234s" → 1234. */
        private fun seconds(value: Any?): Double? = value.asString()?.removeSuffix("s")?.toDoubleOrNull() ?: number(value)

        /** Google's encoded polyline format. */
        fun decodePolyline(encoded: String): List<LatLng> {
            val points = ArrayList<LatLng>()
            var index = 0
            var lat = 0
            var lng = 0
            while (index < encoded.length) {
                for (axis in 0..1) {
                    var result = 0
                    var shift = 0
                    var b: Int
                    do {
                        b = encoded[index++].code - 63
                        result = result or ((b and 0x1f) shl shift)
                        shift += 5
                    } while (b >= 0x20 && index < encoded.length)
                    val delta = if (result and 1 != 0) (result shr 1).inv() else result shr 1
                    if (axis == 0) lat += delta else lng += delta
                }
                points += LatLng(lat / 1e5, lng / 1e5)
            }
            return points
        }
    }
}

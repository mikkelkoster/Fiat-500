package dk.koster.klar.core

import java.util.Locale

/** The temperature outside where the car is parked, for cars that don't report it (Apple Weather on iOS). */
fun interface Weather {
    /** °C, or null when there's no answer. */
    suspend fun temperature(at: LatLng): Double?
}

/**
 * Open-Meteo's free forecast API: no key, no account. Only the car's position goes out, rounded to
 * two decimals (about a kilometre), which is plenty for the weather.
 */
class OpenMeteoWeather(private val http: HttpSession) : Weather {
    override suspend fun temperature(at: LatLng): Double? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&current=temperature_2m"
            .format(Locale.ROOT, at.latitude, at.longitude)
        val response = runCatching { http.execute(HttpRequest("GET", url)) }.getOrNull() ?: return null
        if (response.code !in 200..299) return null
        return parse(response.body.toString(Charsets.UTF_8))
    }

    companion object {
        fun parse(text: String): Double? =
            runCatching { number(JsonValue.parseObject(text)?.get("current").asMap()?.get("temperature_2m")) }.getOrNull()
    }
}

package dk.koster.klar.core

import kotlinx.serialization.Serializable
import java.time.Instant

// The value types at the top of UconnectClient.swift.

data class UconnectAccount(
    val email: String,
    val password: String,
    val pin: String,
    val brand: Brand = Brand.FIAT,
    val region: Brand.Region = Brand.Region.EUROPE,
) {
    val config: UconnectConfig get() = brand.config(region)

    // Never print the password or PIN.
    override fun toString(): String = "UconnectAccount(email=$email, brand=$brand, region=$region)"
}

@Serializable
data class Vehicle(
    val vin: String,
    val nickname: String? = null,
    val model: String? = null,
    /**
     * Service codes the car is capable of and has enabled (e.g. "ROPRECOND", "RDL").
     * Remote commands outside this list are refused with SERVICE_NOT_SUPPORTED.
     */
    val services: List<String> = emptyList(),
    /** Service codes the car is capable of but which are not enabled on the account. */
    val disabledServices: List<String> = emptyList(),
    /** Fiat's own picture of this car, when the vehicle list includes one. */
    val imageURL: String? = null,
) {
    val id: String get() = vin
}

/**
 * How a car's own timers are changed. Each generation of Stellantis EV has its own schedule
 * service, endpoint and field; the car's timers are read from its status (`evInfo`) under the
 * same field.
 */
data class ScheduleService(
    val command: String,
    val version: String,
    val path: String,
    val field: String,
) {
    companion object {
        /** In order of preference: the first one a car lists is the one to use. */
        val all: List<ScheduleService> = listOf(
            ScheduleService("CPCOOP", "v4", "ev/schedule/", "chargeSchedulesV4"),
        ) + listOf("BCPCHRG", "BCPPLUS", "CPCHRG2", "CPPLUSPHEV", "CPPLUSBEV").map {
            ScheduleService(it, "v3", "ev/schedule/", "chargeSchedulesV3")
        } + listOf(
            ScheduleService("CPPLUS", "v2", "ev/schedule/", "schedules"),
            ScheduleService("CP", "v1", "ev/chargeschedule/", "chargeSchedules"),
        )

        /** The car's own, from the services it lists; failing that, wherever its status keeps timers. */
        fun of(services: List<String>, evInfo: Map<String, Any?>?): ScheduleService? {
            all.firstOrNull { it.command in services }?.let { return it }
            return all.firstOrNull { evInfo?.get(it.field).asList()?.isNotEmpty() == true }
        }
    }
}

@Serializable
data class VehicleStatus(
    val stateOfCharge: Double? = null,
    val range: Double? = null,
    val rangeUnit: String? = null,
    val isCharging: Boolean? = null,
    val isPluggedIn: Boolean? = null,
    @Serializable(with = SwiftDateSerializer::class)
    val updatedAt: Instant,
    /** All doors locked, from the car's last remote status report. Null when it hasn't said. */
    val isLocked: Boolean? = null,
    val isTrunkLocked: Boolean? = null,
    /** When the car itself last reported, which can be long before `updatedAt` while it sleeps. */
    @Serializable(with = SwiftDateSerializer::class)
    val reportedAt: Instant? = null,
    /** Fiat's estimate while charging, in minutes, when it sends one. */
    val minutesToFull: Double? = null,
    /** Petrol, diesel and plug-in hybrid cars: the tank in percent, and the range on it. */
    val fuelLevel: Double? = null,
    val fuelRange: Double? = null,
    val fuelRangeUnit: String? = null,
    /** Inside and outside the car, in °C, on cars that report them. */
    val cabinTemperature: Double? = null,
    val outsideTemperature: Double? = null,
    /** The climate's own setting, where a car reports it: what pre-conditioning heats or cools to. */
    val targetTemperature: Double? = null,
    /** From vehicleInfo: the odometer, the next service, the 12 V battery and the car's trip meters. */
    val odometerKm: Double? = null,
    val serviceDays: Double? = null,
    val serviceKm: Double? = null,
    val auxBatteryVolts: Double? = null,
    val tripMeters: List<TripMeter>? = null,
) {
    /** Reads the doors and boot out of `/remote/status`. */
    fun applyingRemoteStatus(json: Map<String, Any?>): VehicleStatus {
        var out = this
        json["doors"].asMap()?.let { doors ->
            val states = doors.values.mapNotNull { it.asMap()?.get("status").asString() }
            out = out.copy(isLocked = if (states.isEmpty()) null else states.all { it == "LOCKED" })
        }
        // Swift's `json["trunk"] ?? json["liftgate"]`: a trunk key holding null still wins.
        val trunkValue = if (json.containsKey("trunk")) json["trunk"] else json["liftgate"]
        trunkValue.asMap()?.get("status").asString()?.let { trunk ->
            out = out.copy(isTrunkLocked = trunk == "LOCKED")
        }
        return out
    }

    /**
     * Fiat sometimes reports a battery of 0 % beside a perfectly good range (a 500e at 0 % with
     * 165 km left, seen 2026-11-11): a blank in its report, not an empty car. Such a reading keeps
     * the last real level instead, or none, so it neither shows nor sets off the low-battery alert.
     */
    fun withoutGlitchedCharge(previous: VehicleStatus?): VehicleStatus {
        val soc = stateOfCharge
        if (soc == null || soc >= 1 || (range ?: 0.0) <= 5) return this
        return copy(stateOfCharge = previous?.stateOfCharge?.takeIf { it >= 1 })
    }
}

/** One of the car's own trip meters (A, B), as the dashboard shows it. */
@Serializable
data class TripMeter(val name: String, val km: Double)

/** Where the car last reported itself. */
data class CarLocation(
    val latitude: Double,
    val longitude: Double,
    val updatedAt: Instant?,
    val isApproximate: Boolean = false,
) {
    companion object {
        /** Parses `/location/lastknown`. Fiat sends numbers or numeric strings and a millisecond timestamp. */
        fun fromJson(json: Map<String, Any?>): CarLocation? {
            val latitude = number(json["latitude"]) ?: return null
            val longitude = number(json["longitude"]) ?: return null
            if (latitude == 0.0 && longitude == 0.0) return null
            return CarLocation(
                latitude = latitude,
                longitude = longitude,
                updatedAt = number(json["timeStamp"])?.let { instantOfSeconds(it / 1000) },
                isApproximate = json["isLocationApprox"].asBool() ?: false,
            )
        }
    }
}

enum class OperationResult { SUCCEEDED, FAILED, UNKNOWN }

/** UconnectError. [message] is the text for the owner (Swift's `errorDescription`). */
sealed class UconnectException(message: String) : Exception(message) {
    class MissingAccount : UconnectException(KlarText.strings.missingAccount)

    class LoginFailed(val reason: String) : UconnectException(
        if (reason.contains("invalid loginID", ignoreCase = true) || reason.contains("invalid password", ignoreCase = true))
            KlarText.strings.wrongEmailOrPassword
        else KlarText.strings.loginFailed(reason),
    )

    class RequestFailed(val code: Int, val body: String) : UconnectException(
        if (body.contains("SERVICE_NOT_SUPPORTED")) KlarText.strings.serviceNotSupported
        else KlarText.strings.serverReturned(code, body.take(200)),
    )

    class CommandRejected(val reason: String) : UconnectException(KlarText.strings.commandRejected(reason))

    class UnexpectedResponse(val detail: String) : UconnectException(KlarText.strings.unexpectedResponse(detail.take(200)))
}

package dk.koster.klar.model

import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.Place
import dk.koster.klar.core.PlaceLookup
import dk.koster.klar.core.Trip
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.TripMeter
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import java.time.Instant

/**
 * Sample data (Demo.swift): the app on a made-up 500e, with no account and no network. Reached
 * from "Try with a sample car" on the welcome screen, or for emulator runs and screenshots with
 * intent extras (the iOS launch arguments):
 *
 *   adb shell am start -n dk.koster.klar/.MainActivity --ez preheatDemo true \
 *       [--es demoScreen home|find|charging|preheating|onboarding] [--es demoSoc 24] \
 *       [--ez demoUnlocked true] [--ez demoUnplugged true] [--ez demoLoading true] [--es demoLock unknown]
 *       [--es demoScreen schedule|unlock|settings] [--ez demoLocked true] [--ez demoNoProducts true] [--ez demoOtherTimer true]
 *       [--es demoScreen trip|trips] [--es demoDestination Roskilde] [--ez demoStartTrip true] [--ez demoNoPlan true]
 */
data class DemoOptions(
    /** Launched as the demo (`-preheatDemo`), not chosen on the welcome screen. */
    val launched: Boolean = false,
    val screen: String = "home",
    val soc: Double? = null,
    val range: Double? = null,
    val unplugged: Boolean = false,
    val unlocked: Boolean = false,
    val lockUnknown: Boolean = false,
    val loading: Boolean = false,
    val fuel: Double? = null,
    val name: String? = null,
    val reportAgeHours: Double = 0.0,
    /** The sample car as someone who hasn't paid (iOS `demoLocked`), for the paywall. */
    val locked: Boolean = false,
    /** Debug builds: the pretend store has no products, as before the Play Console has them. */
    val noProducts: Boolean = false,
    /** A timer set in the car that isn't Klar's (iOS `-demoOtherTimer`). */
    val otherTimer: Boolean = false,
    /** With `demoScreen trip`: plans a trip to one of [Demo.places] (iOS `-demoDestination`). */
    val destination: String? = null,
    /** And starts it as if tapped, with no maps app (iOS `demoStartTrip`). */
    val startTrip: Boolean = false,
    /** The brand's remote-control plan is off: the controls are listed but disabled (the package card). */
    val noPlan: Boolean = false,
)

object Demo {
    val account = UconnectAccount(email = "driver@example.com", password = "password", pin = "1234")
    private val allServices = RemoteCommand.entries.map { it.rawValue }
    val vehicle = Vehicle(vin = "ZFAEFAC39MX000000", nickname = "500e", model = "New 500", services = allServices)

    /** A second car, to show switching. */
    val vehicles = listOf(vehicle, Vehicle(vin = "ZARNAAG00R0000000", nickname = null, model = "Alfa Romeo Junior Elettrica", services = allServices))

    /** Without the brand's plan, the car lists only reading the battery; the commands are switched off. */
    fun vehicles(options: DemoOptions): List<Vehicle> {
        if (!options.noPlan) return vehicles
        val reading = listOf(RemoteCommand.DEEP_REFRESH.rawValue)
        return listOf(vehicle.copy(services = reading, disabledServices = allServices - reading.toSet())) + vehicles.drop(1)
    }

    fun trips(now: Instant): List<Trip> {
        val day = 86_400L
        return listOf(
            Trip(0, now.minusSeconds(3 * 3600), 14.2, 24.0, 13.1, 82.0),
            Trip(1, now.minusSeconds(day + 5 * 3600), 38.6, 41.0, 15.8, 74.0),
            Trip(2, now.minusSeconds(day + 9 * 3600), 6.1, 13.0, 17.4, 69.0),
            Trip(3, now.minusSeconds(3 * day), 92.3, 68.0, 16.2, 88.0),
        )
    }

    /** Where the sample car can go: the search finds these, nothing is looked up anywhere. */
    val places = listOf(
        Place("Roskilde Domkirke", "Domkirkepladsen 3, 4000 Roskilde", 55.6427, 12.0805),
        Place("Helsingør Station", "Jernbanevej 2, 3000 Helsingør", 56.0352, 12.6118),
        Place("Odense Banegård", "Østre Stationsvej 27, 5000 Odense", 55.4017, 10.3871),
        Place("Aarhus Rådhus", "Rådhuspladsen 2, 8000 Aarhus", 56.1530, 10.2030),
        Place("Tivoli", "Vesterbrogade 3, 1630 København", 55.6737, 12.5681),
    )

    val placeLookup = PlaceLookup { query, _ ->
        val q = query.trim().lowercase()
        if (q.isEmpty()) emptyList() else places.filter { it.name.lowercase().contains(q) || it.subtitle.lowercase().contains(q) }
    }

    fun status(options: DemoOptions, now: Instant): VehicleStatus {
        val charging = options.screen == "charging"
        val soc = options.soc
        return VehicleStatus(
            stateOfCharge = soc ?: if (charging) 76.0 else 100.0,
            range = options.range ?: soc?.let { it * 2.6 } ?: if (charging) 198.0 else 260.0,
            rangeUnit = "km",
            isCharging = charging,
            isPluggedIn = !options.unplugged,
            updatedAt = now.minusSeconds((3600 * options.reportAgeHours).toLong()),
            isLocked = if (options.lockUnknown) null else !options.unlocked,
            minutesToFull = if (charging) 150.0 else null,
            odometerKm = 23_486.0,
            serviceDays = 185.0,
            serviceKm = 9_123.0,
            auxBatteryVolts = 12.6,
            tripMeters = listOf(TripMeter("A", 1_869.0), TripMeter("B", 42.0)),
            fuelLevel = options.fuel,
            fuelRange = options.fuel?.let { it * 7.5 },
            fuelRangeUnit = options.fuel?.let { "km" },
        )
    }

    /** Weekday mornings, and a later weekend one that runs plugged in or not. */
    fun schedules() = listOf(
        PreheatSchedule(readyHour = 7, readyMinute = 30, leadMinutes = 20, weekdays = setOf(2, 3, 4, 5, 6)),
        PreheatSchedule(readyHour = 9, readyMinute = 0, leadMinutes = 20, weekdays = setOf(1, 7), onlyWhenPluggedIn = false),
    )

    /** Kongens Nytorv, Copenhagen. */
    fun location(now: Instant) = CarLocation(latitude = 55.6805, longitude = 12.5853, updatedAt = now.minusSeconds(12 * 60))
}

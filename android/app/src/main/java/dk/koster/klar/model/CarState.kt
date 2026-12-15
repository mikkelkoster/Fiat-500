package dk.koster.klar.model

import dk.koster.klar.core.Brand
import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.CarTimerSlot
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

sealed interface CommandState {
    data object Idle : CommandState
    data class Sending(val command: RemoteCommand) : CommandState
    data class WaitingForCar(val command: RemoteCommand) : CommandState
    data class Done(val command: RemoteCommand, val result: OperationResult, val at: Instant) : CommandState
    data class Failed(val message: String) : CommandState
}

/** Whether the car offers a command and whether the account has it switched on. */
enum class Availability { AVAILABLE, NEEDS_SUBSCRIPTION, UNSUPPORTED }

/** One of this charge's reports from the car: when, and what it said. */
data class ChargeSample(val at: Instant, val soc: Double)

/** Pull to refresh: done, Fiat too slow (the numbers still update if it answers), or failed. */
sealed interface RefreshOutcome {
    data object Ok : RefreshOutcome
    data object Slow : RefreshOutcome
    data class Failed(val message: String) : RefreshOutcome
}

/**
 * Everything the screens show, as one value (CarModel's observable properties). The derived
 * values below are CarModel's computed properties; the ones that depend on the time take it.
 */
data class CarState(
    /** The stored account and settings have been read. Until then nothing is shown. */
    val loaded: Boolean = false,
    val hasAccount: Boolean = false,
    /** The sample car (Demo.isActive): pretend data, nothing sent anywhere. */
    val isDemo: Boolean = false,
    /** The sample car chosen on the welcome screen (Demo.isSample), as opposed to a screenshot run. */
    val isSample: Boolean = false,
    val vehicles: List<Vehicle> = emptyList(),
    val selectedVin: String? = null,
    val status: VehicleStatus? = null,
    val commandState: CommandState = CommandState.Idle,
    val lastPreheatStart: Instant? = null,
    val statusError: String? = null,
    val location: CarLocation? = null,
    val locationError: String? = null,
    val carName: String = "",
    val plate: String = "",
    val useMiles: Boolean = false,
    /** The longest range a full charge has given this car, learned from status reads. */
    val bestFullRangeKm: Double? = null,
    /** When Klar itself last locked or unlocked the car and the car confirmed it. */
    val lockSetAt: Instant? = null,
    val chargeSamples: List<ChargeSample> = emptyList(),
    val refreshing: Boolean = false,
    val schedules: List<PreheatSchedule> = emptyList(),
    /** Schedules the car keeps in its own timers; the rest are Klar's to start. */
    val schedulesInCar: Set<UUID> = emptySet(),
    val carTimerSync: CarTimerSync = CarTimerSync.Idle,
    /** Whether this car keeps Klar's schedules itself, as of the last time Klar looked. */
    val carKeepsTimers: Boolean = false,
    /** Timers switched on in the car that aren't Klar's schedules, as of the last look. */
    val otherCarTimers: List<CarTimerSlot.Info> = emptyList(),
    /** The signed-in account's brand and email, for Settings (never the password or PIN). */
    val brand: Brand? = null,
    val email: String? = null,
    /** Temperatures in °F rather than °C. */
    val useFahrenheit: Boolean = false,
    /** Outside at the car from Open-Meteo, for cars that don't report it themselves. */
    val weatherCelsius: Double? = null,
) {
    /** Outside the car in °C: the car's own reading, else the weather at its last position. */
    val outsideTemperature: Double? get() = status?.outsideTemperature ?: weatherCelsius

    /** The brand's remote-control plan is off for this car: commands it lists but can't use. */
    val needsBrandPlan: Boolean
        get() = availability(RemoteCommand.LOCK) == Availability.NEEDS_SUBSCRIPTION ||
            availability(RemoteCommand.PRECONDITION_ON) == Availability.NEEDS_SUBSCRIPTION

    /** The schedules Klar starts itself: switched on and not kept by the car. */
    val reminderSchedules: List<PreheatSchedule> get() = schedules.filter { it.isEnabled && it.id !in schedulesInCar }

    /** The schedule that runs next and when the car will be warm. */
    fun nextSchedule(now: Instant): Pair<PreheatSchedule, Instant>? = ScheduleTiming.nextReady(schedules, now)

    val syncNote: SyncNote? get() = SyncNote.of(schedules, schedulesInCar, carTimerSync, carKeepsTimers)

    val vehicle: Vehicle? get() = vehicles.firstOrNull { it.vin == selectedVin }

    /** Range left in km, from the status in whatever unit Fiat sent; the tank's where there's no battery range. */
    val rangeKm: Double?
        get() {
            val s = status ?: return null
            s.range?.let { return if (isMiles(s.rangeUnit)) it * 1.609 else it }
            val fuel = s.fuelRange ?: return null
            return if (isMiles(s.fuelRangeUnit)) fuel * 1.609 else fuel
        }

    /** Range as a share of the best full-charge range seen; falls back to the battery level. */
    val rangeFraction: Double
        get() {
            val km = rangeKm
            val soc = status?.stateOfCharge
            if (km == null || soc == null || soc <= 0) return (status?.stateOfCharge ?: status?.fuelLevel ?: 0.0) / 100
            val full = max(bestFullRangeKm ?: 0.0, km * 100 / soc)
            return if (full > 0) min(1.0, km / full) else soc / 100
        }

    val isBusy: Boolean get() = commandState is CommandState.Sending || commandState is CommandState.WaitingForCar

    fun isRunning(command: RemoteCommand): Boolean = when (val c = commandState) {
        is CommandState.Sending -> c.command == command
        is CommandState.WaitingForCar -> c.command == command
        else -> false
    }

    fun isPreheating(now: Instant): Boolean {
        val start = lastPreheatStart ?: return false
        return Duration.between(start, now).seconds < CLIMATE_DURATION_SECONDS
    }

    fun preheatMinutesLeft(now: Instant): Int {
        val start = lastPreheatStart ?: return 0
        return max(0, ((CLIMATE_DURATION_SECONDS - Duration.between(start, now).seconds) / 60).toInt())
    }

    /** A car that lists nothing gets every command, so an account that doesn't send the list isn't locked out. */
    fun availability(command: RemoteCommand): Availability {
        val v = vehicle ?: return Availability.AVAILABLE
        if (v.services.isEmpty() && v.disabledServices.isEmpty()) return Availability.AVAILABLE
        if (command.rawValue in v.services) return Availability.AVAILABLE
        if (command.rawValue in v.disabledServices) return Availability.NEEDS_SUBSCRIPTION
        return Availability.UNSUPPORTED
    }

    private fun lists(command: RemoteCommand) = vehicle?.services?.contains(command.rawValue) == true

    /** Boot or liftgate, whichever the car lists (boot when it lists neither). */
    val bootUnlockCommand: RemoteCommand
        get() = if (!lists(RemoteCommand.TRUNK_UNLOCK) && lists(RemoteCommand.LIFTGATE_UNLOCK)) RemoteCommand.LIFTGATE_UNLOCK else RemoteCommand.TRUNK_UNLOCK

    /** What locks the boot again: its own command where the car lists it, else locking the car. */
    val bootLockCommand: RemoteCommand
        get() {
            if (bootUnlockCommand == RemoteCommand.LIFTGATE_UNLOCK) {
                return if (lists(RemoteCommand.LIFTGATE_LOCK)) RemoteCommand.LIFTGATE_LOCK else RemoteCommand.LOCK
            }
            return if (lists(RemoteCommand.TRUNK_LOCK)) RemoteCommand.TRUNK_LOCK else RemoteCommand.LOCK
        }

    /** Lights alone where the car offers it; horn and lights where that's all it offers. */
    val findCommand: RemoteCommand
        get() = if (!lists(RemoteCommand.LIGHTS) && lists(RemoteCommand.HORN_LIGHTS)) RemoteCommand.HORN_LIGHTS else RemoteCommand.LIGHTS

    /** The car's own report is older than half an hour. */
    fun isStale(now: Instant): Boolean {
        val reported = status?.let { it.reportedAt ?: it.updatedAt } ?: return true
        return Duration.between(reported, now).seconds > 30 * 60
    }

    /** Whether the lock shown is how the car is now: a key fob changes the doors without telling Fiat. */
    fun lockKnown(now: Instant): Boolean {
        lockSetAt?.let { if (Duration.between(it, now).seconds < 30 * 60) return true }
        return !isStale(now)
    }

    /**
     * While charging, where the battery is by now rather than at the car's last report: from this
     * charge's own reports when there are two a few minutes apart, else from Fiat's time to full,
     * at full speed to 85 % and half speed after. Held at 99; null when there's nothing to go on
     * or it says the same as the report.
     */
    fun estimatedCharge(now: Instant): Double? {
        val s = status ?: return null
        if (s.isCharging != true) return null
        val soc = s.stateOfCharge ?: return null
        if (soc >= 99) return null
        val reported = s.reportedAt ?: s.updatedAt
        val knee = 85.0
        var rate: Double? = null
        val first = chargeSamples.firstOrNull()
        val last = chargeSamples.lastOrNull()
        if (first != null && last != null && seconds(first.at, last.at) >= 5 * 60 && last.soc - first.soc >= 1) {
            val measured = (last.soc - first.soc) / seconds(first.at, last.at)
            // Measured above the knee is already the slow speed.
            rate = if (first.soc >= knee) measured * 2 else measured
        } else {
            val minutes = s.minutesToFull
            if (minutes != null && minutes > 0) {
                val fastPart = max(0.0, knee - soc)
                val slowPart = 100 - max(soc, knee)
                rate = (fastPart + 2 * slowPart) / (minutes * 60)
            }
        }
        if (rate == null || rate <= 0) return null
        var elapsed = max(0.0, seconds(reported, now))
        var estimate = soc
        if (estimate < knee) {
            val toKnee = (knee - estimate) / rate
            val step = min(elapsed, toKnee)
            estimate += rate * step
            elapsed -= step
        }
        estimate += rate / 2 * elapsed
        estimate = min(99.0, estimate)
        return if (floor(estimate) > floor(soc)) floor(estimate) else null
    }

    companion object {
        /** The 500e stops preconditioning on its own; treat it as running for this long (CarSnapshot.climateDuration). */
        const val CLIMATE_DURATION_SECONDS = 15 * 60L

        internal fun isMiles(unit: String?) = unit?.lowercase(Locale.ROOT)?.startsWith("mi") == true

        private fun seconds(from: Instant, to: Instant): Double = Duration.between(from, to).toMillis() / 1000.0
    }
}

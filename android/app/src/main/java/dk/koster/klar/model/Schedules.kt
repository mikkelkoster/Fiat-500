package dk.koster.klar.model

import dk.koster.klar.core.PreheatSchedule
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Which schedule fires when (the platform-free part of ScheduleCoordinator.swift).
 *
 * Schedules the car keeps in its own timers run on the car's clock with the phone off; Klar does
 * nothing for them. The rest (a car without timers, more schedules than slots, a save that
 * failed) are Klar's to start: on Android an alarm at the start time runs the preheat itself,
 * and only if that can't go out does a "Start now" notification ask the owner.
 */
object ScheduleTiming {
    /** A wake-up within this window of a start time counts as on time. */
    const val EARLY_SECONDS = 10 * 60L
    const val LATE_SECONDS = 5 * 60L

    data class Due(val start: Instant, val schedule: PreheatSchedule)

    /** The start a wake-up at [now] should act on, if any. */
    fun due(schedules: List<PreheatSchedule>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Due? =
        schedules
            .flatMap { s -> s.upcomingStarts(now.minusSeconds(LATE_SECONDS), zone).map { Due(it, s) } }
            .filter { Duration.between(now, it.start).seconds <= EARLY_SECONDS }
            .minByOrNull { it.start }

    /** The next start of any of [schedules] after [now]: when the next alarm goes. */
    fun next(schedules: List<PreheatSchedule>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Due? =
        schedules.flatMap { s -> s.upcomingStarts(now, zone).take(1).map { Due(it, s) } }.minByOrNull { it.start }

    /** A start already acted on, by the alarm or a "Start now" tap: within the same window. */
    fun alreadyFired(lastFired: Instant?, start: Instant): Boolean {
        val last = lastFired ?: return false
        return Math.abs(Duration.between(last, start).seconds) < EARLY_SECONDS + LATE_SECONDS
    }

    /** A first schedule is weekday mornings; a second starts as the weekend one. */
    fun newSchedule(existing: List<PreheatSchedule>): PreheatSchedule =
        if (existing.any { it.weekdays == setOf(2, 3, 4, 5, 6) }) PreheatSchedule(weekdays = setOf(1, 7), readyHour = 9, readyMinute = 0)
        else PreheatSchedule()

    /** The schedule that runs next and when the car will be warm, for the home screen. */
    fun nextReady(schedules: List<PreheatSchedule>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Pair<PreheatSchedule, Instant>? =
        schedules.mapNotNull { s -> s.upcomingStarts(now, zone).firstOrNull()?.let { s to it.plusSeconds(s.leadMinutes * 60L) } }
            .minByOrNull { it.second }
}

/** Where the car's timers stand (CarModel.CarTimerSync). */
sealed interface CarTimerSync {
    data object Idle : CarTimerSync
    data object Saving : CarTimerSync
    data object Saved : CarTimerSync
    /** The car has no timers Klar can use. */
    data object Unsupported : CarTimerSync
    data class Failed(val reason: String) : CarTimerSync
}

/** The line under the schedules: where they live, in the car or as Klar's own. */
sealed interface SyncNote {
    data object Saving : SyncNote
    data class Failed(val reason: String) : SyncNote
    data object Unsupported : SyncNote
    data object AllInCar : SyncNote
    data class SomeInCar(val count: Int) : SyncNote
    data object Reminders : SyncNote

    companion object {
        fun of(schedules: List<PreheatSchedule>, inCar: Set<UUID>, sync: CarTimerSync, carKeepsTimers: Boolean): SyncNote? {
            val on = schedules.filter { it.isEnabled }
            if (on.isEmpty()) return null
            return when (sync) {
                CarTimerSync.Saving -> Saving
                is CarTimerSync.Failed -> Failed(sync.reason)
                CarTimerSync.Unsupported -> Unsupported
                CarTimerSync.Idle, CarTimerSync.Saved -> {
                    val count = on.count { it.id in inCar }
                    when {
                        count == on.size -> AllInCar
                        count > 0 -> SomeInCar(count)
                        carKeepsTimers -> null
                        else -> Reminders
                    }
                }
            }
        }
    }
}

/** Starts the schedules the car doesn't keep (ScheduleCoordinator.reschedule): alarms in the app, nothing in tests. */
fun interface ScheduleReminders {
    fun reschedule(schedules: List<PreheatSchedule>)
}

/** What a scheduled start did. */
enum class ScheduledOutcome { SENT, NOT_FOUND, NOT_PLUGGED_IN, FAILED }

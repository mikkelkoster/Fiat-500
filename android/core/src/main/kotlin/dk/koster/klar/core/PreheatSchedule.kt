package dk.koster.klar.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * "Have the car warm by 07:30 on weekdays." The app starts preheating `leadMinutes` before.
 *
 * Swift's `Calendar` parameter is a time zone here ([ZoneId]); the calendar is always Gregorian.
 * JSON matches Swift's Codable: the id as an upper-case UUID string, `onceOn` as seconds since 2001.
 */
@Serializable
data class PreheatSchedule(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val readyHour: Int = 7,
    val readyMinute: Int = 30,
    val leadMinutes: Int = 20,
    /** Calendar weekday numbers: 1 = Sunday … 7 = Saturday. */
    val weekdays: Set<Int> = setOf(2, 3, 4, 5, 6),
    val isEnabled: Boolean = true,
    /** Skip a run when the cable isn't in, so the heat comes from the wall, not the battery. */
    val onlyWhenPluggedIn: Boolean = true,
    /** A one-off: the day it's for. Repeating schedules leave it empty and use `weekdays`. */
    @Serializable(with = SwiftDateSerializer::class)
    val onceOn: Instant? = null,
) {
    val isOnce: Boolean get() = onceOn != null

    /** When a one-off wants the car ready. */
    fun onceReady(zone: ZoneId = ZoneId.systemDefault()): Instant? =
        onceOn?.let { resolve(it.atZone(zone).toLocalDate().atTime(readyHour, readyMinute), zone) }

    /** A one-off whose time has come and gone. */
    fun hasPassed(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
        onceReady(zone)?.let { it <= now } ?: false

    /** The days to tell the car: the one-off's own weekday, or the repeating ones. */
    fun carWeekdays(zone: ZoneId = ZoneId.systemDefault()): Set<Int> =
        onceOn?.let { setOf(Weekdays.of(it.atZone(zone).dayOfWeek)) } ?: weekdays

    /** Hour/minute at which the preheat command is sent. */
    val start: Pair<Int, Int>
        get() {
            val total = (readyHour * 60 + readyMinute - leadMinutes + 24 * 60) % (24 * 60)
            return total / 60 to total % 60
        }

    /** Weekday on which the command is sent; differs from the ready day when it crosses midnight. */
    fun startWeekday(readyWeekday: Int): Int =
        if (readyHour * 60 + readyMinute >= leadMinutes) readyWeekday else (readyWeekday + 5) % 7 + 1

    /** Next moments the preheat command should be sent, soonest first. */
    fun upcomingStarts(after: Instant, zone: ZoneId = ZoneId.systemDefault()): List<Instant> {
        if (!isEnabled) return emptyList()
        onceReady(zone)?.let { ready ->
            val start = ready.minusSeconds(leadMinutes * 60L)
            return if (start > after) listOf(start) else emptyList()
        }
        return weekdays.mapNotNull { weekday ->
            nextDate(after, start.first, start.second, startWeekday(weekday), zone)
        }.sorted()
    }

    val readyTimeText: String get() = "%02d:%02d".format(Locale.ROOT, readyHour, readyMinute)

    /** "Mon – Fri", or for a one-off "Today", "Tomorrow" or "Fri 13 Nov". */
    fun daysText(
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val once = onceOn ?: return Weekdays.text(weekdays, locale)
        val day = once.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        if (day == today) return KlarText.strings.today
        if (day == today.plusDays(1)) return KlarText.strings.tomorrow
        return DateTimeFormatter.ofPattern("EEE d MMM", locale).format(day)
    }

    companion object {
        /** Monday-first display order. */
        val weekOrder: List<Int> = Weekdays.order

        /**
         * `Calendar.nextDate(after:matching: hour, minute, weekday, matchingPolicy: .nextTime)`:
         * the first such moment strictly after `after`. A time that a clock change skips becomes
         * the moment the clock jumps (the next existing time).
         */
        internal fun nextDate(after: Instant, hour: Int, minute: Int, weekday: Int, zone: ZoneId): Instant? {
            val from = after.atZone(zone).toLocalDate()
            for (offset in 0L..14L) {
                val day: LocalDate = from.plusDays(offset)
                if (Weekdays.of(day.dayOfWeek) != weekday) continue
                val candidate = resolve(day.atTime(hour, minute), zone)
                if (candidate > after) return candidate
            }
            return null
        }

        /** A wall-clock time in a zone; in a spring-forward gap, the moment the clock jumps. */
        internal fun resolve(local: LocalDateTime, zone: ZoneId): Instant {
            val transition = zone.rules.getTransition(local)
            if (transition != null && transition.isGap) return transition.instant
            return local.atZone(zone).toInstant()
        }
    }
}

package dk.koster.klar.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

// Fiat doesn't document these replies, so both readers look for the fields they need wherever
// they sit, and the timers are written back in exactly the shape they came in, with only the
// fields the app understands changed.

// MARK: - The car's own timers

/** One of the timers stored in the car (charging or climate). They run even with the phone off. */
data class CarTimer(
    val id: Int,
    val kind: Kind,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int?,
    val endMinute: Int?,
    val isOn: Boolean,
    /** Calendar weekday numbers: 1 = Sunday … 7 = Saturday. */
    val weekdays: Set<Int>,
) {
    sealed interface Kind {
        data object Charge : Kind
        data object Climate : Kind
        data class Other(val name: String) : Kind
    }

    val title: String
        get() = when (kind) {
            Kind.Charge -> KlarText.strings.charging
            Kind.Climate -> KlarText.strings.climate
            is Kind.Other -> capitalized(kind.name)
        }

    val timeText: String
        get() {
            val start = "%02d:%02d".format(Locale.ROOT, startHour, startMinute)
            if (endHour == null || endMinute == null) return start
            return start + " – " + "%02d:%02d".format(Locale.ROOT, endHour, endMinute)
        }

    fun daysText(locale: Locale = Locale.getDefault()): String = Weekdays.text(weekdays, locale)

    companion object {
        /** Stands in while no timer is being edited. */
        val placeholder = CarTimer(-1, Kind.Charge, 0, 0, null, null, false, emptySet())

        /** Swift's `String.capitalized`: each word's first letter up, the rest down. */
        internal fun capitalized(text: String): String = buildString {
            var startOfWord = true
            for (c in text) {
                append(if (startOfWord) c.uppercaseChar() else c.lowercaseChar())
                startOfWord = c.isWhitespace()
            }
        }
    }
}

/** Calendar weekday numbers (1 = Sunday … 7 = Saturday) as short text. */
object Weekdays {
    /** Monday-first display order. */
    val order = listOf(2, 3, 4, 5, 6, 7, 1)

    /** Calendar weekday (1 = Sunday) for a java.time day. */
    fun of(day: DayOfWeek): Int = day.value % 7 + 1

    fun dayOfWeek(weekday: Int): DayOfWeek = DayOfWeek.of((weekday + 5) % 7 + 1)

    /** `Calendar.shortWeekdaySymbols`, Sunday first. */
    fun shortSymbols(locale: Locale): List<String> =
        (1..7).map { dayOfWeek(it).getDisplayName(TextStyle.SHORT, locale) }

    fun text(weekdays: Set<Int>, locale: Locale = Locale.getDefault()): String {
        val symbols = shortSymbols(locale)
        return when (weekdays) {
            setOf(2, 3, 4, 5, 6) -> "${symbols[1]} – ${symbols[5]}"
            setOf(1, 7) -> KlarText.strings.weekends
            (1..7).toSet() -> KlarText.strings.everyDay
            else -> {
                // Runs of three or more days read as a range: "Mon – Sat", "Mon – Wed, Fri".
                val runs = mutableListOf<MutableList<Int>>()
                for (day in order) {
                    if (day !in weekdays) continue
                    val last = runs.lastOrNull()?.lastOrNull()
                    if (last != null && order.indexOf(last) + 1 == order.indexOf(day)) {
                        runs.last().add(day)
                    } else {
                        runs.add(mutableListOf(day))
                    }
                }
                runs.joinToString(", ") { run ->
                    if (run.size >= 3) "${symbols[run.first() - 1]} – ${symbols[run.last() - 1]}"
                    else run.joinToString(", ") { symbols[it - 1] }
                }
            }
        }
    }
}

/** The car's timers plus the reply they came from, so a change can be written back faithfully. */
class CarTimers private constructor(
    timers: List<CarTimer>,
    private val reply: Map<String, Any?>,
    private val listKey: String?,
    private val rawList: List<Map<String, Any?>>,
) {
    var timers: List<CarTimer> = timers
        private set

    fun update(timer: CarTimer) {
        val index = timers.indexOfFirst { it.id == timer.id }
        if (index < 0) return
        timers = timers.toMutableList().also { it[index] = timer }
    }

    /** The reply with the changed timers written into it, ready to send back. */
    val body: Map<String, Any?>
        get() {
            val list = rawList.toMutableList()
            for (timer in timers) {
                val item = LinkedHashMap(list[timer.id])
                item["startTime"] = format(timer.startHour, timer.startMinute, like = item["startTime"])
                if (timer.endHour != null && timer.endMinute != null) {
                    item["endTime"] = format(timer.endHour, timer.endMinute, like = item["endTime"])
                }
                // `!= nil` in the Swift: a key that is present counts, even holding null.
                if (item.containsKey("enableScheduleType") || (!item.containsKey("enabled") && !item.containsKey("active"))) {
                    item["enableScheduleType"] = timer.isOn
                } else if (item.containsKey("enabled")) {
                    item["enabled"] = timer.isOn
                } else {
                    item["active"] = timer.isOn
                }
                val days = LinkedHashMap(item["scheduledDays"].asMap() ?: emptyMap())
                for ((key, weekday) in dayKeys) days[key] = weekday in timer.weekdays
                item["scheduledDays"] = days
                list[timer.id] = item
            }
            val out = LinkedHashMap(reply)
            out[listKey ?: "schedules"] = list
            return out
        }

    companion object {
        val dayKeys: List<Pair<String, Int>> = listOf(
            "sunday" to 1, "monday" to 2, "tuesday" to 3, "wednesday" to 4, "thursday" to 5, "friday" to 6, "saturday" to 7,
        )

        /** Null when the reply holds no timers. */
        fun from(reply: Map<String, Any?>): CarTimers? {
            // Usually `schedules` at the top; otherwise the first list of things that have a start time.
            val found: Pair<String?, List<Map<String, Any?>>>? = reply["schedules"].asMapList()?.let { "schedules" to it }
                ?: reply.entries.firstNotNullOfOrNull { (key, value) ->
                    val list = value.asMapList() ?: return@firstNotNullOfOrNull null
                    if (list.any { it.containsKey("startTime") }) key to list else null
                }
            if (found == null || found.second.isEmpty()) return null
            val (key, list) = found
            val timers = list.mapIndexedNotNull { index, item -> timer(index, item) }
            if (timers.isEmpty()) return null
            return CarTimers(timers, reply, key, list)
        }

        private fun timer(index: Int, item: Map<String, Any?>): CarTimer? {
            val start = clock(item["startTime"]) ?: return null
            val end = clock(item["endTime"])
            val type = (item["scheduleType"].asString() ?: "").uppercase(Locale.ROOT)
            val kind: CarTimer.Kind = when {
                type.contains("CHARGE") -> CarTimer.Kind.Charge
                type.contains("CLIMATE") || type.contains("PRECOND") || type.contains("CABIN") -> CarTimer.Kind.Climate
                else -> CarTimer.Kind.Other(if (type.isEmpty()) KlarText.strings.timer else type.lowercase(Locale.ROOT))
            }
            val days = item["scheduledDays"].asMap() ?: emptyMap()
            val weekdays = dayKeys.filter { days[it.first].asBool() == true }.map { it.second }.toSet()
            val on = item["enableScheduleType"].asBool() ?: item["enabled"].asBool() ?: item["active"].asBool() ?: false
            return CarTimer(index, kind, start.first, start.second, end?.first, end?.second, on, weekdays)
        }

        /** "07:30" or "07:30:00". */
        fun clock(value: Any?): Pair<Int, Int>? {
            val text = value.asString() ?: return null
            val parts = text.split(":").filter { it.isNotEmpty() }.mapNotNull { swiftInt(it) }
            if (parts.size < 2 || parts[0] !in 0 until 24 || parts[1] !in 0 until 60) return null
            return parts[0] to parts[1]
        }

        private fun format(hour: Int, minute: Int, like: Any?): String {
            val base = "%02d:%02d".format(Locale.ROOT, hour, minute)
            return if (like.asString()?.split(":")?.filter { it.isNotEmpty() }?.size == 3) "$base:00" else base
        }
    }
}

/** Swift's `Int(String)`: an optional sign and digits, nothing else. */
internal fun swiftInt(text: String): Int? = if (Regex("^[+-]?\\d+$").matches(text)) text.toIntOrNull() else null

// MARK: - Trips

/** One drive from the eco-coaching list. Every field is optional: the reply differs by car. */
data class Trip(
    val id: Int,
    val start: Instant? = null,
    val distanceKm: Double? = null,
    val minutes: Double? = null,
    /** kWh per 100 km, when the car reports energy. */
    val consumption: Double? = null,
    /** Fiat's eco score, 0–100. */
    val score: Double? = null,
) {
    companion object {
        /** Reads whichever list in the reply has distances in it. */
        fun list(reply: Map<String, Any?>): List<Trip> {
            // A single trip (the last-trip reply) counts as a list of one.
            val items = firstList(reply) ?: singleTrip(reply)?.let { listOf(it) } ?: return emptyList()
            return items.mapIndexed { index, item -> trip(index, flatten(item)) }
                .filter { it.distanceKm != null || it.start != null }
                .sortedByDescending { it.start ?: Instant.MIN }
        }

        private fun isTripKey(key: String): Boolean =
            key.contains("distance") || key.contains("mileage") || key.contains("odometer")

        private fun singleTrip(value: Any?): Map<String, Any?>? {
            val d = value.asMap() ?: return null
            if (flatten(d).keys.any(::isTripKey)) return d
            return d.values.firstNotNullOfOrNull { singleTrip(it) }
        }

        private fun firstList(value: Any?): List<Map<String, Any?>>? {
            val list = value.asMapList()
            if (list != null && list.any { item -> flatten(item).keys.any(::isTripKey) }) return list
            value.asMap()?.let { d -> return d.values.firstNotNullOfOrNull { firstList(it) } }
            value.asList()?.let { a -> return a.firstNotNullOfOrNull { firstList(it) } }
            return null
        }

        /**
         * Every level of nesting folded in, keys lower-cased:
         * {"summary": {"distance": {"value": 12}}} → "summary.distance.value".
         */
        private fun flatten(item: Map<String, Any?>, prefix: String = ""): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            for ((key, value) in item) {
                val k = prefix + key.lowercase(Locale.ROOT)
                val inner = value.asMap()
                if (inner != null) {
                    for ((ik, iv) in flatten(inner, "$k.")) if (!out.containsKey(ik)) out[ik] = iv
                } else {
                    out[k] = value
                }
            }
            return out
        }

        private fun date(value: Any?): Instant? {
            number(value)?.let { n -> return instantOfSeconds(if (n > 1e11) n / 1000 else n) }
            val s = value.asString() ?: return null
            // ISO 8601 with a zone, with or without fractional seconds.
            return runCatching { OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant() }.getOrNull()
        }

        private fun trip(index: Int, f: Map<String, Any?>): Trip {
            fun first(match: (String) -> Boolean): Pair<String, Any?>? =
                f.entries.filter { match(it.key) }.sortedBy { it.key.length }.firstOrNull()?.let { it.key to it.value }

            var start: Instant? = null
            first { (it.contains("start") && (it.contains("time") || it.contains("date")) && !it.contains("odometer")) || it == "timestamp" }
                ?.let { start = date(it.second) }

            fun km(key: String, v: Double): Double {
                val unit = (f[key.replace(".value", ".unit")].asString() ?: f["distanceunit"].asString() ?: "km").lowercase(Locale.ROOT)
                return if (unit.startsWith("mi")) v * 1.609 else if (unit == "m") v / 1000 else v
            }

            var distanceKm: Double? = null
            val distances = f.entries.filter { (it.key.contains("distance") || it.key.contains("mileage")) && !it.key.contains("unit") }
                .mapNotNull { (k, v) -> number(v)?.let { k to it } }.sortedBy { it.first.length }
            val s = first { it.contains("odometer") && it.contains("start") && !it.contains("unit") }
            val e = first { it.contains("odometer") && it.contains("end") && !it.contains("unit") }
            if (distances.isNotEmpty()) {
                val (k, v) = distances.first()
                distanceKm = km(k, v)
            } else if (s != null && e != null) {
                val a = number(s.second)
                val b = number(e.second)
                // Some replies give only the odometer at each end.
                if (a != null && b != null && b >= a) distanceKm = km(e.first, b - a)
            }

            var minutes: Double? = null
            val d = first { it.contains("duration") && !it.contains("unit") }
            val dv = d?.let { number(it.second) }
            if (dv != null) {
                // Seconds unless it's clearly minutes.
                minutes = if (dv > 600) dv / 60 else dv
            } else {
                val begun = start
                val end = first { it.contains("end") && (it.contains("time") || it.contains("date")) }?.let { date(it.second) }
                if (begun != null && end != null && end > begun) {
                    minutes = (end.toEpochMilli() - begun.toEpochMilli()) / 60_000.0
                }
            }

            val consumption = first { (it.contains("consumption") || it.contains("efficiency")) && !it.contains("unit") }
                ?.let { number(it.second) }
            val score = first { it.contains("score") }?.let { number(it.second) }
            return Trip(index, start, distanceKm, minutes, consumption, score)
        }
    }
}

// MARK: - Klar's schedules as the car's own timers

/**
 * One of the car's timer slots, as Klar writes it. On the 500e a climate timer is a "ready by"
 * time: the car keeps only `endTime` and starts the climate itself in time for it. The slot is
 * changed in place, so fields Klar doesn't know (and the format of each car) survive.
 */
object CarTimerSlot {
    val days: List<Pair<String, Int>> = listOf(
        "sunday" to 1, "monday" to 2, "tuesday" to 3, "wednesday" to 4,
        "thursday" to 5, "friday" to 6, "saturday" to 7,
    )

    fun climate(schedule: PreheatSchedule, like: Map<String, Any?>, zone: ZoneId = ZoneId.systemDefault()): Map<String, Any?> {
        val slot = LinkedHashMap(like)
        slot["scheduleType"] = "CLIMATE"
        slot["startTime"] = clock(schedule.start.first, schedule.start.second)
        slot["endTime"] = clock(schedule.readyHour, schedule.readyMinute)
        slot["enableScheduleType"] = true
        slot["repeatSchedule"] = !schedule.isOnce
        if (like.containsKey("cabinPriority")) slot["cabinPriority"] = true
        if (like.containsKey("chargeToFull")) slot["chargeToFull"] = false
        val weekdays = schedule.carWeekdays(zone)
        slot["scheduledDays"] = days.associate { it.first to (it.second in weekdays) }
        return slot
    }

    /** A slot handed back: off, no days, as the car shows an unused one. */
    fun empty(like: Map<String, Any?>): Map<String, Any?> {
        val slot = LinkedHashMap(like)
        slot["scheduleType"] = "CHARGE"
        slot["startTime"] = "00:00"
        slot["endTime"] = "00:00"
        slot["enableScheduleType"] = false
        slot["repeatSchedule"] = true
        if (like.containsKey("cabinPriority")) slot["cabinPriority"] = false
        slot["scheduledDays"] = days.associate { it.first to false }
        return slot
    }

    /**
     * Whether two slots run the same timer. The start time doesn't count: the 500e keeps its
     * own (00:00) for climate timers.
     */
    fun same(a: Map<String, Any?>, b: Map<String, Any?>): Boolean {
        val keys = listOf("scheduleType", "endTime", "enableScheduleType", "repeatSchedule", "scheduledDays", "cabinPriority")
        return keys.all { key ->
            when {
                !a.containsKey(key) && !b.containsKey(key) -> true
                a.containsKey(key) && b.containsKey(key) -> jsonEquals(a[key], b[key])
                else -> false
            }
        }
    }

    fun clock(hour: Int, minute: Int): String = "%02d:%02d".format(Locale.ROOT, hour, minute)

    /** A switched-on timer, described for the owner. */
    data class Info(val slot: Int, val title: String, val days: String) {
        val id: Int get() = slot
    }

    fun info(slot: Map<String, Any?>, index: Int, locale: Locale = Locale.getDefault()): Info? {
        if (slot["enableScheduleType"].asBool() != true) return null
        val end = slot["endTime"].asString() ?: "--:--"
        val title = when (slot["scheduleType"].asString()) {
            "CLIMATE" -> KlarText.strings.climateReadyBy(end)
            "CHARGE" -> KlarText.strings.chargingFromTo(slot["startTime"].asString() ?: "--:--", end)
            else -> KlarText.strings.timerUntil(end)
        }
        val on = slot["scheduledDays"].asBoolMap() ?: emptyMap()
        val weekdays = days.filter { on[it.first] == true }.map { it.second }.toSet()
        val repeats = slot["repeatSchedule"].asBool() ?: true
        val text = if (weekdays.isEmpty()) KlarText.strings.noDays else Weekdays.text(weekdays, locale)
        return Info(index, title, if (repeats) text else KlarText.strings.once(text))
    }

    data class Plan(
        val slots: List<Map<String, Any?>>,
        val mapping: Map<UUID, Int>,
        val releasing: Set<Int>,
    )

    /**
     * What the car's slots should hold for these switched-on schedules.
     * - `mapping`: which slot each schedule held last time; `owned`: every slot Klar still counts
     *   as its own (including ones handed back that the car may not have cleared yet).
     * - Klar only takes slots that are off or its own, and clears every slot it owns that no
     *   schedule needs any more. `releasing` is those it is clearing that the car still shows on.
     */
    fun plan(
        slots: List<Map<String, Any?>>,
        active: List<PreheatSchedule>,
        mapping: Map<UUID, Int>,
        owned: Set<Int>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Plan {
        val read = slots
        val isOn = { i: Int -> read[i]["enableScheduleType"].asBool() == true }
        val newMapping = LinkedHashMap(mapping.filter { (id, slot) -> active.any { it.id == id } && slot < read.size })
        val free = read.indices.filter { i -> i !in newMapping.values && (i in owned || !isOn(i)) }.toMutableList()
        for (schedule in active) {
            if (newMapping[schedule.id] != null) continue
            if (free.isEmpty()) break
            newMapping[schedule.id] = free.removeAt(0)
        }
        val out = read.toMutableList()
        val releasing = mutableSetOf<Int>()
        for (i in out.indices) {
            if (i !in owned || i in newMapping.values) continue
            if (isOn(i)) releasing.add(i)
            out[i] = empty(out[i])
        }
        for ((id, i) in newMapping) {
            val schedule = active.firstOrNull { it.id == id } ?: continue
            out[i] = climate(schedule, out[i], zone)
        }
        return Plan(out, newMapping, releasing)
    }
}

package dk.koster.klar.core

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

private val copenhagen: ZoneId = ZoneId.of("Europe/Copenhagen")

private fun cph(year: Int, month: Int, day: Int, hour: Int = 0): Instant =
    LocalDateTime.of(year, month, day, hour, 0).atZone(copenhagen).toInstant()

class ScheduleTest {
    @Test
    fun startIsLeadMinutesBeforeReadyTime() {
        val schedule = PreheatSchedule(readyHour = 7, readyMinute = 30, leadMinutes = 20)
        assertEquals(7, schedule.start.first)
        assertEquals(10, schedule.start.second)
    }

    @Test
    fun startCrossingMidnightMovesToPreviousDay() {
        val schedule = PreheatSchedule(readyHour = 0, readyMinute = 10, leadMinutes = 20, weekdays = setOf(2))
        assertEquals(23, schedule.start.first)
        assertEquals(50, schedule.start.second)
        assertEquals(1, schedule.startWeekday(2))
        assertEquals(7, schedule.startWeekday(1))
    }

    @Test
    fun upcomingStartsSkipsUnselectedDays() {
        // Friday 3 Oct 2025, 12:00 Copenhagen.
        val friday = cph(2025, 10, 3, 12)
        val schedule = PreheatSchedule(readyHour = 7, readyMinute = 30, leadMinutes = 20, weekdays = setOf(2, 3, 4, 5, 6))
        val next = schedule.upcomingStarts(friday, copenhagen).first().atZone(copenhagen)
        assertEquals(2, Weekdays.of(next.dayOfWeek))
        assertEquals(7, next.hour)
        assertEquals(10, next.minute)
        assertEquals(LocalDate.of(2025, 10, 6), next.toLocalDate())
    }

    @Test
    fun disabledScheduleHasNoStarts() {
        assertTrue(PreheatSchedule(isEnabled = false).upcomingStarts(Instant.now()).isEmpty())
    }

    @Test
    fun aStartTheClockSkipsHappensWhenTheClockJumps() {
        // Sunday 29 Mar 2026: Copenhagen goes from 02:00 to 03:00. Ready by 02:50 → start 02:30.
        val saturday = cph(2026, 3, 28, 12)
        val schedule = PreheatSchedule(readyHour = 2, readyMinute = 50, leadMinutes = 20, weekdays = setOf(1))
        val next = schedule.upcomingStarts(saturday, copenhagen).first().atZone(copenhagen)
        assertEquals(LocalDateTime.of(2026, 3, 29, 3, 0), next.toLocalDateTime())
    }

    @Test
    fun operationStatusParsing() {
        assertEquals(OperationResult.SUCCEEDED, UconnectClient.parseResult("SUCCESS"))
        assertEquals(OperationResult.FAILED, UconnectClient.parseResult("failure"))
        assertNull(UconnectClient.parseResult("pending"))
        assertNull(UconnectClient.parseResult("IN_PROGRESS"))
        assertEquals(OperationResult.FAILED, UconnectClient.parseResult("FAILURE_LOW_BATTERY"))
        assertEquals(OperationResult.FAILED, UconnectClient.parseResult("NOT_EXECUTED"))
        assertNull(UconnectClient.parseResult(null))
    }

    @Test
    fun weekdayText() {
        assertEquals("Mon – Sat", Weekdays.text(setOf(2, 3, 4, 5, 6, 7), Locale.ENGLISH))
        assertEquals("Mon – Wed, Fri", Weekdays.text(setOf(2, 3, 4, 6), Locale.ENGLISH))
        assertEquals("Mon – Fri", Weekdays.text(setOf(2, 3, 4, 5, 6), Locale.ENGLISH))
        assertEquals("Weekends", Weekdays.text(setOf(1, 7), Locale.ENGLISH))
        assertEquals("Every day", Weekdays.text((1..7).toSet(), Locale.ENGLISH))
        assertEquals("Tue, Thu", Weekdays.text(setOf(3, 5), Locale.ENGLISH))
    }
}

class OneOffAndCarTimerTest {
    /** The 500e's unused slot, as its status reports it. */
    private val emptySlot: Map<String, Any?> = mapOf(
        "cabinPriority" to false, "chargeToFull" to false, "enableScheduleType" to false, "endTime" to "00:00",
        "repeatSchedule" to true, "scheduleType" to "CHARGE", "startTime" to "00:00",
        "scheduledDays" to mapOf(
            "monday" to false, "tuesday" to false, "wednesday" to false, "thursday" to false,
            "friday" to false, "saturday" to false, "sunday" to false,
        ),
    )

    private fun climateSlot(end: String): Map<String, Any?> = emptySlot.toMutableMap().apply {
        put("scheduleType", "CLIMATE"); put("endTime", end); put("enableScheduleType", true)
        put(
            "scheduledDays",
            mapOf(
                "monday" to true, "tuesday" to true, "wednesday" to true, "thursday" to true,
                "friday" to true, "saturday" to true, "sunday" to true,
            ),
        )
    }

    @Test
    fun switchingOffClearsKlarsSlotAndKeepsItUntilTheCarShowsItOff() {
        val schedule = PreheatSchedule(readyHour = 9, readyMinute = 30)
        val read = listOf(climateSlot("09:30"), emptySlot, emptySlot)
        // Switched off: nothing active, but slot 0 is still Klar's and on in the car.
        val plan = CarTimerSlot.plan(read, emptyList(), mapOf(schedule.id to 0), setOf(0), copenhagen)
        assertEquals(false, plan.slots[0]["enableScheduleType"])
        assertTrue(plan.mapping.isEmpty())
        assertEquals("kept as Klar's until the car reports it off", setOf(0), plan.releasing)

        // The car missed the clear: the next pass, with the mapping gone, still clears it.
        val again = CarTimerSlot.plan(read, emptyList(), emptyMap(), setOf(0), copenhagen)
        assertEquals(false, again.slots[0]["enableScheduleType"])
        assertEquals(setOf(0), again.releasing)

        // Once the car shows it off, there's nothing left to hand back.
        val done = CarTimerSlot.plan(listOf(emptySlot, emptySlot, emptySlot), emptyList(), emptyMap(), setOf(0), copenhagen)
        assertTrue(done.releasing.isEmpty())
        assertTrue(done.slots.all { CarTimerSlot.same(it, emptySlot) })
    }

    @Test
    fun turningOffATimerKlarDidntSet() {
        // The 09:30 every-day timer left in the car on 7 Nov, which Klar no longer counted as its own.
        val stray = climateSlot("09:30")
        assertEquals(CarTimerSlot.Info(0, "Climate ready by 09:30", "Every day"), CarTimerSlot.info(stray, 0, Locale.ENGLISH))
        assertNull(CarTimerSlot.info(emptySlot, 1))
        val plan = CarTimerSlot.plan(listOf(stray, emptySlot, emptySlot), emptyList(), emptyMap(), setOf(0), copenhagen)
        assertEquals(false, plan.slots[0]["enableScheduleType"])
        assertEquals(false, plan.slots[0]["cabinPriority"])
    }

    @Test
    fun ownersTimerIsNeverTouched() {
        val schedule = PreheatSchedule(readyHour = 7, readyMinute = 0)
        val owners = climateSlot("06:15")
        val plan = CarTimerSlot.plan(listOf(owners, emptySlot, emptySlot), listOf(schedule), emptyMap(), emptySet(), copenhagen)
        assertTrue(CarTimerSlot.same(plan.slots[0], owners))
        assertEquals(1, plan.mapping[schedule.id])
        assertTrue(plan.releasing.isEmpty())
    }

    @Test
    fun keepsItsSlotAndTakesNoMoreThanThereAre() {
        val a = PreheatSchedule(readyHour = 7, readyMinute = 0)
        val b = PreheatSchedule(readyHour = 8, readyMinute = 0)
        val c = PreheatSchedule(readyHour = 9, readyMinute = 0)
        val read = listOf(emptySlot, climateSlot("06:15"), emptySlot)
        val plan = CarTimerSlot.plan(read, listOf(a, b, c), mapOf(b.id to 2), setOf(2), copenhagen)
        assertEquals(mapOf(b.id to 2, a.id to 0), plan.mapping)
        assertEquals("08:00", plan.slots[2]["endTime"])
        assertEquals("07:00", plan.slots[0]["endTime"])
        assertTrue(CarTimerSlot.same(plan.slots[1], read[1]))
    }

    @Test
    fun oneOffRunsOnceOnItsDay() {
        // Friday 6 Nov 2026, 12:00; ready by 18:00 the same day.
        val noon = cph(2026, 11, 6, 12)
        val schedule = PreheatSchedule(readyHour = 18, readyMinute = 0, leadMinutes = 20, onceOn = cph(2026, 11, 6))
        val starts = schedule.upcomingStarts(noon, copenhagen)
        assertEquals(1, starts.size)
        val s = starts[0].atZone(copenhagen)
        assertEquals(listOf(6, 17, 40), listOf(s.dayOfMonth, s.hour, s.minute))
        assertFalse(schedule.hasPassed(noon, copenhagen))
        assertTrue(schedule.hasPassed(noon.plusSeconds(7 * 3600), copenhagen))
        assertTrue(schedule.upcomingStarts(noon.plusSeconds(7 * 3600), copenhagen).isEmpty())
        assertEquals("Friday", setOf(6), schedule.carWeekdays(copenhagen))
    }

    @Test
    fun oneOffIsWrittenAsNonRepeatingReadyByTimer() {
        val schedule = PreheatSchedule(readyHour = 18, readyMinute = 0, onceOn = cph(2026, 11, 6))
        val slot = CarTimerSlot.climate(schedule, emptySlot, copenhagen)
        assertEquals("CLIMATE", slot["scheduleType"])
        assertEquals("the 500e keeps only the ready-by time", "18:00", slot["endTime"])
        assertEquals(true, slot["enableScheduleType"])
        assertEquals(false, slot["repeatSchedule"])
        assertEquals(true, slot["cabinPriority"])
        val days = slot["scheduledDays"].asBoolMap()!!
        assertEquals(listOf("friday"), days.filterValues { it }.keys.toList())
    }

    @Test
    fun repeatingScheduleKeepsItsDays() {
        val schedule = PreheatSchedule(readyHour = 7, readyMinute = 30, weekdays = setOf(2, 3, 4, 5, 6))
        val slot = CarTimerSlot.climate(schedule, emptySlot)
        assertEquals(true, slot["repeatSchedule"])
        assertEquals(
            setOf("monday", "tuesday", "wednesday", "thursday", "friday"),
            slot["scheduledDays"].asBoolMap()!!.filterValues { it }.keys,
        )
    }

    @Test
    fun sameIgnoresTheStartTimeTheCarRewrites() {
        val schedule = PreheatSchedule(readyHour = 14, readyMinute = 45, weekdays = setOf(6))
        val written = CarTimerSlot.climate(schedule, emptySlot).toMutableMap()
        assertFalse(CarTimerSlot.same(written, emptySlot))
        written["startTime"] = "00:00"
        assertTrue(CarTimerSlot.same(written, CarTimerSlot.climate(schedule, emptySlot)))
        assertTrue("handing a slot back leaves it as the car had it", CarTimerSlot.same(CarTimerSlot.empty(written), emptySlot))
    }

    @Test
    fun sameTreatsANumberOneAsTrueLikeNSNumber() {
        assertTrue(CarTimerSlot.same(emptySlot + ("enableScheduleType" to 0L), emptySlot))
        assertFalse(CarTimerSlot.same(emptySlot - "cabinPriority", emptySlot))
    }

    @Test
    fun scheduleServiceFromServicesOrStatus() {
        assertEquals("v2", ScheduleService.of(listOf("RDL", "CPPLUS"), null)?.version)
        assertEquals("chargeSchedulesV3", ScheduleService.of(listOf("CPPLUSBEV", "CPPLUS"), null)?.field)
        assertEquals("CPPLUS", ScheduleService.of(emptyList(), mapOf("schedules" to listOf(emptySlot)))?.command)
        assertNull(ScheduleService.of(emptyList(), mapOf("chargeSchedules" to emptyList<Any>())))
    }

    @Test
    fun oldSchedulesWithoutOnceStillLoad() {
        val json = """[{"id":"7C5B6A3E-1D6B-4D4B-9B57-2E6C1A0F4A11","readyHour":7,"readyMinute":30,"leadMinutes":20,"weekdays":[2,3],"isEnabled":true,"onlyWhenPluggedIn":true}]"""
        val schedules = Json.decodeFromString(ListSerializer(PreheatSchedule.serializer()), json)
        assertFalse(schedules[0].isOnce)
        assertEquals(setOf(2, 3), schedules[0].weekdays)
    }

    @Test
    fun oneOffDatesUseSwiftsReferenceDate() {
        // 2026-11-06T00:00 Copenhagen (23:00Z the day before) as Swift's JSONEncoder writes it.
        val json = """{"id":"7C5B6A3E-1D6B-4D4B-9B57-2E6C1A0F4A11","onceOn":815612400}"""
        val schedule = Json.decodeFromString(PreheatSchedule.serializer(), json)
        assertEquals(cph(2026, 11, 6), schedule.onceOn)
        assertEquals(schedule, Json.decodeFromString(PreheatSchedule.serializer(), Json.encodeToString(PreheatSchedule.serializer(), schedule)))
    }

    @Test
    fun oneOffDaysText() {
        val schedule = PreheatSchedule(onceOn = cph(2026, 11, 13))
        assertEquals("Today", schedule.daysText(cph(2026, 11, 13, 9), copenhagen, Locale.ENGLISH))
        assertEquals("Tomorrow", schedule.daysText(cph(2026, 11, 12, 9), copenhagen, Locale.ENGLISH))
        assertEquals("Fri 13 Nov", schedule.daysText(cph(2026, 11, 1, 9), copenhagen, Locale.ENGLISH))
    }
}

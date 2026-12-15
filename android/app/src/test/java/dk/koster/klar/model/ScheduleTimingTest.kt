package dk.koster.klar.model

import dk.koster.klar.core.PreheatSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** ScheduleCoordinator's timing: which start a wake-up acts on, and the line under the list. */
class ScheduleTimingTest {
    private val zone = ZoneId.of("Europe/Copenhagen")
    // Tuesday 15 December 2026.
    private fun at(h: Int, m: Int, day: Int = 15) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant()
    private val weekdays = PreheatSchedule(readyHour = 7, readyMinute = 30) // starts 07:10 Mon–Fri

    @Test
    fun aWakeUpNearTheStartIsDue() {
        assertEquals(at(7, 10), ScheduleTiming.due(listOf(weekdays), at(7, 10), zone)?.start)
        assertEquals("up to 10 minutes early", at(7, 10), ScheduleTiming.due(listOf(weekdays), at(7, 1), zone)?.start)
        assertEquals("up to 5 minutes late", at(7, 10), ScheduleTiming.due(listOf(weekdays), at(7, 14), zone)?.start)
        assertNull(ScheduleTiming.due(listOf(weekdays), at(6, 50), zone))
        assertNull(ScheduleTiming.due(listOf(weekdays), at(7, 20), zone))
    }

    @Test
    fun anOffScheduleIsNeverDue() {
        assertNull(ScheduleTiming.due(listOf(weekdays.copy(isEnabled = false)), at(7, 10), zone))
        assertNull(ScheduleTiming.next(listOf(weekdays.copy(isEnabled = false)), at(7, 10), zone))
    }

    @Test
    fun nextIsTheEarliestOfAll() {
        val weekend = PreheatSchedule(readyHour = 9, readyMinute = 0, weekdays = setOf(1, 7))
        assertEquals(at(7, 10, day = 16), ScheduleTiming.next(listOf(weekdays, weekend), at(8, 0), zone)?.start)
        // Friday evening: Saturday's 08:40 comes before Monday's.
        val next = ScheduleTiming.next(listOf(weekdays, weekend), at(20, 0, day = 18), zone)
        assertEquals(at(8, 40, day = 19), next?.start)
        assertEquals(weekend.id, next?.schedule?.id)
    }

    @Test
    fun aStartActedOnOnceIsNotActedOnAgain() {
        assertFalse(ScheduleTiming.alreadyFired(null, at(7, 10)))
        assertTrue(ScheduleTiming.alreadyFired(at(7, 2), at(7, 10)))
        assertTrue(ScheduleTiming.alreadyFired(at(7, 13), at(7, 10)))
        assertFalse("yesterday's", ScheduleTiming.alreadyFired(at(7, 10, day = 14), at(7, 10)))
    }

    @Test
    fun theHomeTileShowsTheReadyTime() {
        val (schedule, ready) = ScheduleTiming.nextReady(listOf(weekdays), at(6, 0), zone)!!
        assertEquals(weekdays.id, schedule.id)
        assertEquals(at(7, 30), ready)
    }

    @Test
    fun aSecondScheduleStartsAsTheWeekend() {
        val first = ScheduleTiming.newSchedule(emptyList())
        assertEquals(setOf(2, 3, 4, 5, 6), first.weekdays)
        val second = ScheduleTiming.newSchedule(listOf(first))
        assertEquals(setOf(1, 7), second.weekdays)
        assertEquals(9, second.readyHour)
    }

    @Test
    fun theLineUnderTheList() {
        val a = PreheatSchedule()
        val b = PreheatSchedule(weekdays = setOf(1))
        val both = listOf(a, b)
        assertNull(SyncNote.of(emptyList(), emptySet(), CarTimerSync.Saved, true))
        assertNull("all off", SyncNote.of(listOf(a.copy(isEnabled = false)), emptySet(), CarTimerSync.Saved, true))
        assertEquals(SyncNote.Saving, SyncNote.of(both, emptySet(), CarTimerSync.Saving, true))
        assertEquals(SyncNote.Failed("x"), SyncNote.of(both, emptySet(), CarTimerSync.Failed("x"), true))
        assertEquals(SyncNote.Unsupported, SyncNote.of(both, emptySet(), CarTimerSync.Unsupported, false))
        assertEquals(SyncNote.AllInCar, SyncNote.of(both, setOf(a.id, b.id), CarTimerSync.Saved, true))
        assertEquals(SyncNote.SomeInCar(1), SyncNote.of(both, setOf(a.id), CarTimerSync.Saved, true))
        assertEquals(SyncNote.Reminders, SyncNote.of(both, setOf(UUID.randomUUID()), CarTimerSync.Idle, false))
        assertNull("not checked yet", SyncNote.of(both, emptySet(), CarTimerSync.Idle, true))
    }
}

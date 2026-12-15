package dk.koster.klar.model

import dk.koster.klar.core.Brand
import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.ScheduleService
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration

private val T0: Instant = Instant.parse("2026-12-15T10:00:00Z")

/** A car with three timer slots in its status, and every write recorded. Never touches a network. */
private class TimerFakeClient : CarClient {
    val sent = mutableListOf<RemoteCommand>()
    var slots: List<Map<String, Any?>> = List(3) { emptySlot }
    var writes = mutableListOf<List<Map<String, Any?>>>()
    var rawFails: Exception? = null
    var writeResult = OperationResult.SUCCEEDED
    var plugged = true

    override val ownerFirstName: String? get() = null
    override fun setAccount(account: UconnectAccount?) {}
    override fun resetSignIn() {}
    override fun freshConnections() {}
    override suspend fun vehicles() = listOf(Vehicle(vin = "VIN1", nickname = "Lille", model = "500e", services = listOf("ROPRECOND", "ROPRECOND_OFF", "RDL", "RDU", "CPPLUS")))
    override suspend fun status(vin: String) = VehicleStatus(stateOfCharge = 80.0, range = 200.0, rangeUnit = "km", isPluggedIn = plugged, updatedAt = T0, isLocked = true)
    override suspend fun location(vin: String) = CarLocation(55.0, 12.0, T0)
    override suspend fun send(command: RemoteCommand, vin: String): String { sent += command; return "c-${command.rawValue}" }
    override suspend fun waitForResult(vin: String, correlationId: String, timeout: Duration) =
        if (correlationId == "timers") writeResult else OperationResult.SUCCEEDED
    override suspend fun rawStatus(vin: String): Map<String, Any?> {
        rawFails?.let { throw it }
        return mapOf("status" to mapOf("evInfo" to mapOf("schedules" to slots)))
    }
    override suspend fun setCarSchedules(vin: String, service: ScheduleService, slots: List<Map<String, Any?>>): String {
        writes += slots
        this.slots = slots
        return "timers"
    }

    companion object {
        val emptySlot: Map<String, Any?> = mapOf(
            "cabinPriority" to false, "chargeToFull" to false, "enableScheduleType" to false, "endTime" to "00:00",
            "repeatSchedule" to true, "scheduleType" to "CHARGE", "startTime" to "00:00",
            "scheduledDays" to mapOf(
                "monday" to false, "tuesday" to false, "wednesday" to false, "thursday" to false,
                "friday" to false, "saturday" to false, "sunday" to false,
            ),
        )
    }
}

/** CarModel's car-timer sync and the scheduled start, through [CarController]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleSyncTest {
    private val client = TimerFakeClient()
    private val accounts = MemoryAccountStore()
    private val settings = MemorySettings()
    private val rescheduled = mutableListOf<List<PreheatSchedule>>()
    private var allowed = true

    private suspend fun TestScope.signedIn(): CarController {
        val c = CarController(
            client = client, accounts = accounts, settings = settings, scope = backgroundScope,
            now = { T0.plusMillis(testScheduler.currentTime) }, countryCode = "DK",
            allows = { cmd, _ -> allowed || cmd == RemoteCommand.PRECONDITION_OFF },
            reminders = { rescheduled += it },
        )
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        runCurrent()
        return c
    }

    @Test
    fun aScheduleIsWrittenIntoAFreeSlot() = runTest {
        val c = signedIn()
        val s = PreheatSchedule(readyHour = 7, readyMinute = 30)
        c.saveSchedule(s).join()
        val written = client.writes.last()
        assertEquals("CLIMATE", written[0]["scheduleType"])
        assertEquals(true, written[0]["enableScheduleType"])
        assertEquals(setOf(s.id), c.state.value.schedulesInCar)
        assertEquals(CarTimerSync.Saved, c.state.value.carTimerSync)
        assertEquals(SyncNote.AllInCar, c.state.value.syncNote)
        assertTrue(c.state.value.carKeepsTimers)
        // Saved; the phone's alarm had it until the car took it, then has nothing left to do.
        assertTrue(rescheduled.any { list -> list.any { it.id == s.id } })
        assertTrue(rescheduled.last().isEmpty())
        assertTrue(settings.getString("schedules")!!.contains(s.id.toString(), ignoreCase = true))
    }

    @Test
    fun nothingChangedWritesNothing() = runTest {
        val c = signedIn()
        c.saveSchedule(PreheatSchedule()).join()
        val count = client.writes.size
        c.syncCarTimers()
        assertEquals(count, client.writes.size)
    }

    @Test
    fun deletingFreesTheSlot() = runTest {
        val c = signedIn()
        val s = PreheatSchedule()
        c.saveSchedule(s).join()
        c.deleteSchedule(s.id).join()
        assertEquals(false, client.slots[0]["enableScheduleType"])
        assertTrue(c.state.value.schedulesInCar.isEmpty())
    }

    @Test
    fun aCarWithoutTimersFallsBackToThePhone() = runTest {
        client.slots = emptyList()
        val c = signedIn()
        c.saveSchedule(PreheatSchedule()).join()
        assertEquals(CarTimerSync.Unsupported, c.state.value.carTimerSync)
        assertEquals(false, c.state.value.carKeepsTimers)
        assertEquals(SyncNote.Unsupported, c.state.value.syncNote)
        // Then the phone starts it: the alarm keeps it.
        assertEquals(1, rescheduled.last().size)
    }

    @Test
    fun aRefusedWriteSaysSo() = runTest {
        client.writeResult = OperationResult.FAILED
        val c = signedIn()
        c.saveSchedule(PreheatSchedule()).join()
        assertEquals(CarTimerSync.Failed(CarController.Texts().carDidntTakeTimers), c.state.value.carTimerSync)
        assertTrue(c.state.value.schedulesInCar.isEmpty())
    }

    @Test
    fun noAnswerKeepsWhatTheCarHad() = runTest {
        val c = signedIn()
        val s = PreheatSchedule()
        c.saveSchedule(s).join()
        client.rawFails = IOException("offline")
        c.syncCarTimers()
        assertTrue(c.state.value.carTimerSync is CarTimerSync.Failed)
        assertEquals(setOf(s.id), c.state.value.schedulesInCar)
    }

    @Test
    fun aScheduledStartHonoursPluggedInAndTheSwitch() = runTest {
        val c = signedIn()
        val s = PreheatSchedule()
        c.setSchedules(listOf(s))
        client.plugged = false
        assertEquals(ScheduledOutcome.NOT_PLUGGED_IN, c.scheduledPreheat(s.id))
        client.plugged = true
        assertEquals(ScheduledOutcome.SENT, c.scheduledPreheat(s.id))
        assertEquals(RemoteCommand.PRECONDITION_ON, client.sent.last())
        c.setSchedules(listOf(s.copy(isEnabled = false)))
        assertEquals(ScheduledOutcome.NOT_FOUND, c.scheduledPreheat(s.id))
        assertEquals(ScheduledOutcome.NOT_FOUND, c.scheduledPreheat(null))
    }

    @Test
    fun theGateStopsPaidCommandsButNotStop() = runTest {
        val c = signedIn()
        allowed = false
        val s = PreheatSchedule(onlyWhenPluggedIn = false)
        c.setSchedules(listOf(s))
        assertEquals(ScheduledOutcome.FAILED, c.scheduledPreheat(s.id))
        assertTrue(client.sent.none { it == RemoteCommand.PRECONDITION_ON })
        c.perform(RemoteCommand.PRECONDITION_OFF)
        runCurrent()
        assertTrue(RemoteCommand.PRECONDITION_OFF in client.sent)
    }
}

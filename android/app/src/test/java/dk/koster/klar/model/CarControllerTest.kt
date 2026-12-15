package dk.koster.klar.model

import dk.koster.klar.core.Brand
import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.core.UconnectException
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration

private val BASE: Instant = Instant.parse("2026-12-15T10:00:00Z")

/** A pretend brand backend: no network, and every call recorded. */
private class FakeClient : CarClient {
    val calls = mutableListOf<String>()
    var current: UconnectAccount? = null
    var vehiclesFor: (UconnectAccount?) -> List<Vehicle> = { listOf(car) }
    var statusReply: suspend () -> VehicleStatus = { VehicleStatus(stateOfCharge = 80.0, range = 200.0, rangeUnit = "km", updatedAt = BASE, isLocked = true) }
    var sendReply: (RemoteCommand) -> String = { "corr-${it.rawValue}" }
    var result: suspend (String, Duration) -> OperationResult = { _, _ -> delay(6_000); OperationResult.SUCCEEDED }
    var locationReply: () -> CarLocation = { CarLocation(55.0, 12.0, BASE) }
    var resets = 0

    override val ownerFirstName: String? get() = "Owner"
    override fun setAccount(account: UconnectAccount?) { current = account }
    override fun resetSignIn() { resets++ }
    override fun freshConnections() { calls += "fresh" }
    override suspend fun vehicles(): List<Vehicle> { calls += "vehicles ${current?.region}"; return vehiclesFor(current) }
    override suspend fun status(vin: String): VehicleStatus { calls += "status $vin"; return statusReply() }
    override suspend fun location(vin: String): CarLocation { calls += "location $vin"; return locationReply() }
    override suspend fun send(command: RemoteCommand, vin: String): String { calls += "send ${command.rawValue}"; return sendReply(command) }
    override suspend fun waitForResult(vin: String, correlationId: String, timeout: Duration): OperationResult = result(correlationId, timeout)

    companion object {
        val car = Vehicle(vin = "VIN1", nickname = "Lille", model = "500e", services = listOf("ROPRECOND", "ROPRECOND_OFF", "RDL", "RDU", "ROLIGHTS", "VF", "ROTRUNKUNLOCK"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerTest {
    private val client = FakeClient()
    private val accounts = MemoryAccountStore()
    private val settings = MemorySettings()

    private fun TestScope.controller(country: String = "DK") = CarController(
        client = client,
        accounts = accounts,
        settings = settings,
        scope = backgroundScope,
        now = { BASE.plusMillis(testScheduler.currentTime) },
        countryCode = country,
    )

    private val badLogin = UconnectException.LoginFailed("login: invalid loginID or password")

    // MARK: Sign-in

    @Test
    fun signInTriesThePhonesRegionFirstThenTheOthers() = runTest {
        client.vehiclesFor = { if (it?.region == Brand.Region.NORTH_AMERICA) listOf(FakeClient.car) else throw badLogin }
        val c = controller(country = "DK")
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)

        assertEquals("vehicles EUROPE", client.calls[0])
        assertEquals("vehicles NORTH_AMERICA", client.calls[1])
        assertEquals(Brand.Region.NORTH_AMERICA, accounts.account?.region)
        val s = c.state.value
        assertTrue(s.hasAccount)
        assertEquals("VIN1", s.selectedVin)
        assertEquals("Lille", s.carName)
        // An account in the Americas gets miles, and the status is read straight away.
        assertTrue(s.useMiles)
        assertEquals(80.0, s.status?.stateOfCharge)
        assertEquals("Owner", settings.getString("ownerName"))
    }

    @Test
    fun aRegionWithoutCarsIsOnlyTheFallback() = runTest {
        client.vehiclesFor = { if (it?.region == Brand.Region.EUROPE) emptyList() else throw badLogin }
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        // Europe answered with no cars; the others were tried, then Europe kept.
        assertEquals(listOf("vehicles EUROPE", "vehicles NORTH_AMERICA", "vehicles ASIA", "vehicles EUROPE"), client.calls.filter { it.startsWith("vehicles") }.take(4))
        assertEquals(Brand.Region.EUROPE, accounts.account?.region)
        assertNull(c.state.value.selectedVin)
    }

    @Test
    fun aWrongPasswordEverywhereThrowsTheFirstFailure() = runTest {
        client.vehiclesFor = { throw badLogin }
        val c = controller()
        c.start()
        try {
            c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
            fail("signed in")
        } catch (e: UconnectException.LoginFailed) {
            assertTrue(e.message!!.contains("Wrong email or password"))
        }
        assertEquals(3, client.calls.size)
        assertNull(accounts.account)
        assertFalse(c.state.value.hasAccount)
    }

    @Test
    fun noNetworkStopsAtTheFirstRegion() = runTest {
        client.vehiclesFor = { throw IOException("offline") }
        val c = controller()
        c.start()
        try {
            c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
            fail("signed in")
        } catch (_: IOException) {
        }
        assertEquals(listOf("vehicles EUROPE"), client.calls)
    }

    @Test
    fun signOutForgetsTheAccountAndTheSavedNumbers() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        assertTrue(settings.keys().any { it.startsWith("status.") })
        c.signOut()
        assertNull(accounts.account)
        assertNull(client.current)
        assertFalse(c.state.value.hasAccount)
        assertFalse(settings.keys().any { it.startsWith("status.") || it == "vehicles" })
    }

    // MARK: Status

    @Test
    fun theLastNumbersShowAtStartUntilFreshOnesArrive() = runTest {
        val first = controller()
        first.start()
        first.signIn("owner@example.com", "pw", "1234", Brand.FIAT)

        val second = controller()
        second.start()
        val s = second.state.value
        assertTrue(s.hasAccount)
        assertEquals("VIN1", s.selectedVin)
        assertEquals(80.0, s.status?.stateOfCharge)
        assertEquals(listOf(FakeClient.car), s.vehicles)
    }

    @Test
    fun anInvalidTokenSignsInAgainOnce() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        var failed = false
        client.statusReply = {
            if (!failed) { failed = true; throw UconnectException.RequestFailed(403, """{"error":"INVALID_TOKEN"}""") }
            VehicleStatus(stateOfCharge = 55.0, updatedAt = BASE)
        }
        c.refreshStatus()
        assertEquals(1, client.resets)
        assertEquals(55.0, c.state.value.status?.stateOfCharge)
        assertNull(c.state.value.statusError)
    }

    @Test
    fun aFailedReadKeepsTheNumbersAndSaysWhy() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.statusReply = { throw IOException("offline") }
        val outcome = c.refresh()
        assertEquals(RefreshOutcome.Failed("offline"), outcome)
        assertEquals(80.0, c.state.value.status?.stateOfCharge)
        assertEquals(0, client.resets)
    }

    @Test
    fun aStuckReadIsCalledOutAfterFortySeconds() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.statusReply = { delay(120_000); VehicleStatus(stateOfCharge = 60.0, updatedAt = BASE) }
        backgroundScope.launch { c.refreshStatus() }
        advanceTimeBy(41_000)
        assertEquals("Fiat didn't answer. Pull down to try again.", c.state.value.statusError)
        advanceTimeBy(1_000_000)
        assertNull(c.state.value.statusError)
        assertEquals(60.0, c.state.value.status?.stateOfCharge)
    }

    @Test
    fun theBestFullRangeIsLearnedAboveThirtyPercent() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        // 200 km at 80 % → 250 km full.
        assertEquals(250.0, c.state.value.bestFullRangeKm!!, 0.001)
        assertEquals(0.8, c.state.value.rangeFraction, 0.001)
        client.statusReply = { VehicleStatus(stateOfCharge = 20.0, range = 70.0, updatedAt = BASE) }
        c.refreshStatus()
        assertEquals(250.0, c.state.value.bestFullRangeKm!!, 0.001)
        // This charge projects to 350 km full, more than the best seen: the arc reads 20 %.
        assertEquals(0.2, c.state.value.rangeFraction, 0.001)
    }

    // MARK: Commands

    @Test
    fun aConfirmedLockOutranksAnOlderReport() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.statusReply = { VehicleStatus(updatedAt = BASE, reportedAt = BASE, isLocked = true, isTrunkLocked = true) }
        c.run(RemoteCommand.UNLOCK)
        val done = c.state.value.commandState as CommandState.Done
        assertEquals(OperationResult.SUCCEEDED, done.result)
        assertEquals(false, c.state.value.status?.isLocked)
        assertTrue(c.state.value.lockKnown(BASE.plusMillis(testScheduler.currentTime)))

        // The car's report from before the unlock doesn't put "locked" back.
        c.refreshStatus()
        assertEquals(false, c.state.value.status?.isLocked)

        // A report from after it does win.
        val later = BASE.plusMillis(testScheduler.currentTime + 60_000)
        client.statusReply = { VehicleStatus(updatedAt = later, reportedAt = later, isLocked = true) }
        c.refreshStatus()
        assertEquals(true, c.state.value.status?.isLocked)
    }

    @Test
    fun lockingTakesTheBootWithIt() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.statusReply = { VehicleStatus(updatedAt = BASE, isLocked = false, isTrunkLocked = false) }
        c.refreshStatus()
        c.run(RemoteCommand.LOCK)
        assertEquals(true, c.state.value.status?.isLocked)
        assertEquals(true, c.state.value.status?.isTrunkLocked)
    }

    @Test
    fun climateRunsForFifteenMinutesOnceAccepted() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        val job = backgroundScope.launch { c.startPreheat() }
        advanceTimeBy(1)
        // Accepted, still waiting for the car: the countdown has already started.
        assertEquals(CommandState.WaitingForCar(RemoteCommand.PRECONDITION_ON), c.state.value.commandState)
        val now = { BASE.plusMillis(testScheduler.currentTime) }
        assertTrue(c.state.value.isPreheating(now()))
        assertEquals(14, c.state.value.preheatMinutesLeft(now().plusSeconds(30)))
        job.join()
        assertFalse(c.state.value.isPreheating(now().plusSeconds(15 * 60)))
        assertEquals(listOf("send ROPRECOND"), client.calls.filter { it.startsWith("send") })
        assertTrue(settings.getString("lastPreheatStart") != null)
    }

    @Test
    fun aRefusedClimateEndsTheCountdown() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.result = { _, _ -> OperationResult.FAILED }
        c.startPreheat()
        assertNull(c.state.value.lastPreheatStart)
        assertEquals(OperationResult.FAILED, (c.state.value.commandState as CommandState.Done).result)
    }

    @Test
    fun aLateRefusalOfTheClimateIsStillHeard() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        // No answer within the first wait; five minutes on, Fiat's feed says it was refused.
        client.result = { _, timeout -> if (timeout.inWholeSeconds >= 300) { delay(120_000); OperationResult.FAILED } else OperationResult.UNKNOWN }
        c.startPreheat()
        assertEquals(OperationResult.UNKNOWN, (c.state.value.commandState as CommandState.Done).result)
        assertTrue(c.state.value.lastPreheatStart != null)
        advanceTimeBy(1_000_000)
        assertNull(c.state.value.lastPreheatStart)
        assertEquals(OperationResult.FAILED, (c.state.value.commandState as CommandState.Done).result)
    }

    @Test
    fun stopOvertakesAStartStillWaiting() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        var first: CommandState? = null
        backgroundScope.launch { first = c.startPreheat() }
        advanceTimeBy(1_000)
        c.stopPreheat()
        advanceTimeBy(1_000_000)
        assertEquals(OperationResult.UNKNOWN, (first as CommandState.Done).result)
        assertEquals(CommandState.Done(RemoteCommand.PRECONDITION_OFF, OperationResult.SUCCEEDED, (c.state.value.commandState as CommandState.Done).at), c.state.value.commandState)
        assertNull(c.state.value.lastPreheatStart)
    }

    @Test
    fun aRejectedCommandSaysWhy() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        client.sendReply = { throw UconnectException.RequestFailed(403, "SERVICE_NOT_SUPPORTED") }
        c.run(RemoteCommand.LIGHTS)
        val failed = c.state.value.commandState as CommandState.Failed
        assertTrue(failed.message.contains("subscription"))
        assertFalse(c.state.value.isBusy)
    }

    @Test
    fun withoutAnAccountNothingIsSent() = runTest {
        val c = controller()
        c.start()
        c.run(RemoteCommand.LOCK)
        assertTrue(c.state.value.commandState is CommandState.Failed)
        assertTrue(client.calls.isEmpty())
    }

    // MARK: What the car offers

    @Test
    fun availabilityFollowsTheServiceList() {
        val car = Vehicle("V", services = listOf("RDL", "HBLF", "ROLIFTGATEUNLOCK"), disabledServices = listOf("ROPRECOND"))
        val s = CarState(vehicles = listOf(car), selectedVin = "V")
        assertEquals(Availability.AVAILABLE, s.availability(RemoteCommand.LOCK))
        assertEquals(Availability.NEEDS_SUBSCRIPTION, s.availability(RemoteCommand.PRECONDITION_ON))
        assertEquals(Availability.UNSUPPORTED, s.availability(RemoteCommand.LIGHTS))
        assertEquals(RemoteCommand.HORN_LIGHTS, s.findCommand)
        assertEquals(RemoteCommand.LIFTGATE_UNLOCK, s.bootUnlockCommand)
        // No liftgate lock listed: locking the car locks it.
        assertEquals(RemoteCommand.LOCK, s.bootLockCommand)
        // A car that lists nothing gets everything.
        val bare = CarState(vehicles = listOf(Vehicle("V")), selectedVin = "V")
        assertEquals(Availability.AVAILABLE, bare.availability(RemoteCommand.CHARGE_NOW))
        assertEquals(RemoteCommand.LIGHTS, bare.findCommand)
        assertEquals(RemoteCommand.TRUNK_UNLOCK, bare.bootUnlockCommand)
    }

    @Test
    fun aReportOverHalfAnHourOldIsStaleAndItsLockUnknown() {
        val s = CarState(status = VehicleStatus(updatedAt = BASE, isLocked = true))
        assertFalse(s.isStale(BASE.plusSeconds(29 * 60)))
        assertTrue(s.isStale(BASE.plusSeconds(31 * 60)))
        assertFalse(s.lockKnown(BASE.plusSeconds(31 * 60)))
        // Unless Klar itself just locked it.
        assertTrue(s.copy(lockSetAt = BASE.plusSeconds(20 * 60)).lockKnown(BASE.plusSeconds(31 * 60)))
        assertTrue(CarState().isStale(BASE))
    }

    // MARK: Charge estimate

    @Test
    fun theChargeIsEstimatedFromFiatsTimeToFull() {
        // 50 % with 150 min to full: 35 % at full speed and 15 % at half speed = 65 units in 9000 s.
        val s = CarState(status = VehicleStatus(stateOfCharge = 50.0, isCharging = true, minutesToFull = 150.0, updatedAt = BASE))
        val rate = 65.0 / 9000
        assertEquals(Math.floor(50 + rate * 1800), s.estimatedCharge(BASE.plusSeconds(1800))!!, 0.0)
        // Nothing new to say a minute in.
        assertNull(s.estimatedCharge(BASE.plusSeconds(60)))
        // Held at 99 until the car says full.
        assertEquals(99.0, s.estimatedCharge(BASE.plusSeconds(20_000))!!, 0.0)
        assertNull(s.copy(status = s.status!!.copy(isCharging = false)).estimatedCharge(BASE.plusSeconds(1800)))
    }

    @Test
    fun theChargeIsEstimatedFromThisChargesOwnReports() = runTest {
        val c = controller()
        c.start()
        c.signIn("owner@example.com", "pw", "1234", Brand.FIAT)
        var report = BASE
        var soc = 40.0
        client.statusReply = { VehicleStatus(stateOfCharge = soc, isCharging = true, updatedAt = report, reportedAt = report) }
        c.refreshStatus()
        report = BASE.plusSeconds(600); soc = 45.0
        c.refreshStatus()
        assertEquals(2, c.state.value.chargeSamples.size)
        // 5 % in 10 minutes: 10 minutes after the last report, about 50 %.
        assertEquals(50.0, c.state.value.estimatedCharge(BASE.plusSeconds(1200))!!, 0.0)
        // A lower reading is a new charge: the samples start again.
        report = BASE.plusSeconds(900); soc = 30.0
        c.refreshStatus()
        assertEquals(1, c.state.value.chargeSamples.size)
    }

    // MARK: The sample car

    @Test
    fun theSampleCarWorksWithoutTouchingTheNetwork() = runTest {
        val c = controller()
        c.start()
        c.startSampleCar()
        var s = c.state.value
        assertTrue(s.hasAccount && s.isDemo && s.isSample)
        assertEquals(100.0, s.status?.stateOfCharge)
        assertEquals("Sample car", s.carName)
        assertEquals(Demo.vehicles, s.vehicles)

        c.run(RemoteCommand.UNLOCK)
        s = c.state.value
        assertEquals(OperationResult.SUCCEEDED, (s.commandState as CommandState.Done).result)
        assertEquals(false, s.status?.isLocked)
        assertEquals(5_000L, testScheduler.currentTime)
        c.refresh()
        c.switchCar(Demo.vehicles[1].vin)
        assertEquals(Demo.vehicles[1].vin, c.state.value.selectedVin)
        assertTrue(client.calls.isEmpty())

        // Remembered across launches until "Leave sample car".
        val again = controller()
        again.start()
        assertTrue(again.state.value.isSample)
        again.signOut()
        assertFalse(again.state.value.hasAccount)
        assertNull(settings.getString("sampleCar"))
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun theScreenshotDemoOpensOnTheRequestedState() = runTest {
        val c = controller()
        c.start(DemoOptions(launched = true, screen = "charging", soc = 24.0, unlocked = true))
        val s = c.state.value
        assertFalse(s.isSample)
        assertEquals("Fiat 500e", s.carName)
        assertEquals(24.0, s.status?.stateOfCharge)
        assertEquals(62.4, s.status?.range!!, 0.001)
        assertEquals(true, s.status?.isCharging)
        assertEquals(false, s.status?.isLocked)
        // Not remembered: the next ordinary launch is the owner's own.
        assertNull(settings.getString("sampleCar"))
    }
}

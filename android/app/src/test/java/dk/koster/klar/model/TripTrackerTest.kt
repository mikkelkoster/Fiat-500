package dk.koster.klar.model

import dk.koster.klar.core.LatLng
import dk.koster.klar.core.Place
import dk.koster.klar.core.StraightLineRouting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

private val T0: Instant = Instant.parse("2026-12-15T10:00:00Z")

// Ported from FiatPreheatTests/CarDataTests.swift: TripLearningTests and ShortTripTests' pooling.
class TripLearningTest {
    @Test
    fun aFirstTripMovesTheCorrectionMostOfTheWay() {
        // Used 12 % where 10 % was worked out: 1.2, taken 60 % of the way at first.
        assertEquals(1.12, TripLearning.updated(1.0, 0, 10.0, 12.0)!!, 0.001)
        // Later trips move it less.
        assertEquals(1.08, TripLearning.updated(1.0, 2, 10.0, 12.0)!!, 0.001)
        assertEquals(1.05, TripLearning.updated(1.0, 9, 10.0, 12.0)!!, 0.001)
    }

    @Test
    fun aShortOrOddTripTeachesNothing() {
        assertNull(TripLearning.updated(1.0, 0, 3.0, 5.0))
        assertNull(TripLearning.updated(1.0, 0, 10.0, 0.0))
        // A wild reading is capped.
        assertEquals(1.0 + (1.5 - 1.0) * 0.6, TripLearning.updated(1.0, 0, 10.0, 40.0)!!, 0.001)
        assertEquals(1.4, TripLearning.updated(1.38, 2, 10.0, 40.0)!!, 0.001)
    }

    @Test
    fun theCarsNextReportTeachesOnce() {
        val learning = TripLearning(MemorySettings())
        learning.pending = TripLearning.Pending(80.0, T0, 10.0, T0.plusSeconds(1800))
        learning.carReported(68.0, false, T0.plusSeconds(1700)) // older than the arrival: not yet
        assertEquals(1.0, learning.correction, 0.0)
        learning.carReported(68.0, false, T0.plusSeconds(2400))
        assertEquals(1.12, learning.correction, 0.001)
        assertEquals(1, learning.learnedTrips)
        learning.carReported(60.0, false, T0.plusSeconds(3000))
        assertEquals(1.12, learning.correction, 0.001)
    }

    @Test
    fun aChargeOrALongWaitTeachesNothing() {
        val learning = TripLearning(MemorySettings())
        learning.pending = TripLearning.Pending(80.0, T0, 10.0, T0.plusSeconds(1800))
        learning.carReported(90.0, true, T0.plusSeconds(2400))
        assertEquals(1.0, learning.correction, 0.0)
        learning.pending = TripLearning.Pending(80.0, T0, 10.0, T0.plusSeconds(1800))
        learning.carReported(60.0, false, T0.plusSeconds(1800 + 4 * 3600))
        assertEquals(1.0, learning.correction, 0.0)
        assertNull(learning.pending)
    }

    @Test
    fun shortTripsAddUpUntilTheyCanTeach() {
        val learning = TripLearning(MemorySettings())
        // Two school runs worked out at 2 % each that each used 3 %: together 4 % against 6 %.
        learning.pending = TripLearning.Pending(90.0, T0, 2.0, T0.plusSeconds(600))
        learning.carReported(87.0, false, T0.plusSeconds(900))
        assertEquals(0, learning.learnedTrips)
        learning.pending = TripLearning.Pending(87.0, T0.plusSeconds(3600), 2.0, T0.plusSeconds(4200))
        learning.carReported(84.0, false, T0.plusSeconds(4500))
        assertEquals(1.3, learning.correction, 0.001)
        assertEquals(1, learning.learnedTrips)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TripTrackerTest {
    private val settings = MemorySettings()
    private val learning = TripLearning(settings)
    private var clock = T0

    private class CountingFollower : PositionFollower {
        var starts = 0
        var stops = 0
        override fun start(): Boolean { starts++; return true }
        override fun stop() { stops++ }
    }

    private val follower = CountingFollower()
    private val roskilde = Place("Roskilde Domkirke", "Domkirkepladsen, Roskilde", 55.6427, 12.0805)

    private suspend fun TestScope.tracker(): Pair<CarController, TripTracker> {
        val controller = CarController(
            client = object : CarClient {
                override val ownerFirstName: String? get() = null
                override fun setAccount(account: dk.koster.klar.core.UconnectAccount?) {}
                override fun resetSignIn() {}
                override fun freshConnections() {}
                override suspend fun vehicles() = emptyList<dk.koster.klar.core.Vehicle>()
                override suspend fun status(vin: String) = error("no network in tests")
                override suspend fun location(vin: String) = error("no network in tests")
                override suspend fun send(command: dk.koster.klar.core.RemoteCommand, vin: String) = error("no network in tests")
                override suspend fun waitForResult(vin: String, correlationId: String, timeout: kotlin.time.Duration) = error("no network in tests")
            },
            accounts = MemoryAccountStore(),
            settings = settings,
            scope = backgroundScope,
            now = { clock },
        )
        controller.start(DemoOptions(launched = true, soc = 60.0, range = 165.0, unplugged = true))
        val tracker = TripTracker(controller, settings, learning, backgroundScope, { StraightLineRouting { _, _ -> emptyList() } }, { follower }, now = { clock })
        return controller to tracker
    }

    private fun fix(lat: Double, lon: Double, kmh: Double?) = Fix(LatLng(lat, lon), 10.0, kmh?.let { it / 3.6 }, clock)

    @Test
    fun aTripStartsWithTheEstimateAndFollows() = runTest {
        val (controller, tracker) = tracker()
        val route = StraightLineRouting.approximateRoute(LatLng(55.6805, 12.5853), roskilde.position)
        assertTrue(tracker.start(roskilde, route))
        val state = tracker.state.value
        assertTrue(state.isActive)
        assertTrue(state.following)
        assertEquals(1, follower.starts)
        val e = assertNotNull(state.estimate).let { state.estimate!! }
        assertTrue("arrives with less than it left with", e.percent < 60)
        assertTrue(e.kmShort == null)
        assertEquals(controller.state.value.status?.stateOfCharge, state.plan?.anchorSoc)
    }

    @Test
    fun drivingPastTheDestinationIsNotArriving() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        // 40 m from the pin at 30 km/h: a road passing by.
        tracker.moved(fix(55.6430, 12.0805, 30.0))
        clock = clock.plusSeconds(30)
        tracker.moved(fix(55.6431, 12.0812, 30.0))
        tracker.tick()
        assertFalse(tracker.state.value.arrived)
    }

    @Test
    fun stoppingAtTheDoorArrivesAndLeavesSomethingToLearn() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        tracker.moved(fix(55.66, 12.20, 60.0))
        clock = clock.plusSeconds(600)
        tracker.moved(fix(55.6429, 12.0806, 2.0))
        clock = clock.plusSeconds(12)
        tracker.tick()
        val state = tracker.state.value
        assertTrue(state.arrived)
        assertFalse(state.isActive)
        assertTrue(follower.stops >= 2) // once on start (nothing to stop), once on arriving
        assertNotNull(learning.pending)
        assertTrue(learning.pending!!.predictedUsed > 0)
    }

    @Test
    fun parkedNearbyForTwoMinutesArrives() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        tracker.moved(fix(55.6440, 12.0820, 0.0)) // about 170 m away, standing
        clock = clock.plusSeconds(60)
        tracker.tick()
        assertFalse(tracker.state.value.arrived) // a red light
        clock = clock.plusSeconds(61)
        tracker.tick()
        assertTrue(tracker.state.value.arrived)
    }

    @Test
    fun drivingCountsTowardsTheEstimate() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        tracker.moved(fix(55.68, 12.58, 50.0))
        val before = tracker.state.value.remainingKm!!
        clock = clock.plusSeconds(300)
        tracker.moved(fix(55.67, 12.40, 70.0))
        val state = tracker.state.value
        assertTrue(state.remainingKm!! < before)
        assertTrue(state.plan!!.drivenKm > 10)
    }

    @Test
    fun anInterruptedTripResumesButAnOldOneIsDropped() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        val (_, again) = tracker()
        again.resume(demo = false)
        assertTrue(again.state.value.isActive)
        assertEquals("Roskilde Domkirke", again.state.value.plan?.name)

        clock = clock.plusSeconds(13 * 3600)
        val (_, later) = tracker()
        later.resume(demo = false)
        assertFalse(later.state.value.isActive)
    }

    @Test
    fun endingStopsFollowing() = runTest {
        val (_, tracker) = tracker()
        tracker.start(roskilde, null)
        tracker.end()
        assertFalse(tracker.state.value.isActive)
        assertTrue(follower.stops >= 1)
    }
}

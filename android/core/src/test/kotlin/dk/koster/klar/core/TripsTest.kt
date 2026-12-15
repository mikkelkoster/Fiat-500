package dk.koster.klar.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

// Ported from FiatPreheatTests/CarDataTests.swift: ArrivalEstimateTests, TripWeightingTests,
// ShortTripTests (the parts without UserDefaults) and RouteLineTests.

private val NOW: Instant = Instant.parse("2026-12-15T10:00:00Z")

private fun plan(name: String, lat: Double, lon: Double, kmPerPercent: Double, averageKmh: Double?, anchorSoc: Double, anchorAgoSeconds: Long) =
    TripPlan(name = name, latitude = lat, longitude = lon, startedAt = NOW, kmPerPercent = kmPerPercent, averageKmh = averageKmh,
        anchorSoc = anchorSoc, anchorAt = NOW.minusSeconds(anchorAgoSeconds))

class ArrivalEstimateTest {
    private val eps = 0.001

    @Test
    fun onePercentGoesAsFarAsTheCarsOwnRangeSays() {
        // 60 % and 165 km: 2.75 km a percent.
        assertEquals(2.75, ArrivalEstimate.kmPerPercent(60.0, 165.0, 280.0)!!, eps)
        // Too low a level for the ratio to hold: the best full charge, worn down a little.
        assertEquals(2.52, ArrivalEstimate.kmPerPercent(3.0, 4.0, 280.0)!!, eps)
        assertNull(ArrivalEstimate.kmPerPercent(null, null, null))
    }

    @Test
    fun motorwaySpeedCostsExtra() {
        assertEquals(1.0, ArrivalEstimate.speedFactor(null), 0.0)
        assertEquals(1.0, ArrivalEstimate.speedFactor(45.0), 0.0)
        assertEquals(1.164, ArrivalEstimate.speedFactor(80.0), eps)
        assertEquals(1.5, ArrivalEstimate.speedFactor(120.0), eps)
        assertEquals(1.605, ArrivalEstimate.speedFactor(130.0), eps)
        assertEquals(1.8, ArrivalEstimate.speedFactor(170.0), eps)
    }

    @Test
    fun aRouteWithMotorwayIsNotReadAsItsAverage() {
        // Silkeborg to Aarhus: 47.2 km in 44 min (64 km/h), mostly motorway.
        val silkeborg = ArrivalEstimate.routeFactor(47.2, 44 * 60.0, true)
        assertEquals(1.37, silkeborg, 0.01)
        // The same average on country roads is just that speed.
        assertEquals(1.07, ArrivalEstimate.routeFactor(47.2, 44 * 60.0, false), 0.01)
        // All motorway, all town.
        assertEquals(1.5, ArrivalEstimate.routeFactor(110.0, 3600.0, true), eps)
        assertEquals(1.0, ArrivalEstimate.routeFactor(10.0, 3600.0, true), eps)
        // From 82 % at 2.87 km a percent on a 2 °C morning: about 55 %, not the 65 % the old sum said.
        val e = ArrivalEstimate.estimate(82.0, 2.87, 47.2, factor = silkeborg, correction = ArrivalEstimate.temperatureFactor(2.0))
        assertEquals(55, e.rounded.arrival)
    }

    @Test
    fun coldCostsCharge() {
        assertEquals(1.0, ArrivalEstimate.temperatureFactor(null), 0.0)
        assertEquals(1.0, ArrivalEstimate.temperatureFactor(22.0), 0.0)
        assertEquals(1.16, ArrivalEstimate.temperatureFactor(5.0), eps)
        assertEquals(1.24, ArrivalEstimate.temperatureFactor(0.0), eps)
        assertEquals(1.45, ArrivalEstimate.temperatureFactor(-20.0), eps)
    }

    @Test
    fun aTownTripLeavesWhatTheRangeSays() {
        // 55 km at town speed from 60 % at 2.75 km a percent: 20 % used, 40 % left.
        val e = ArrivalEstimate.estimate(60.0, 2.75, 55.0, averageKmh = 50.0)
        assertEquals(40.0, e.percent, eps)
        assertEquals(36, e.rounded.low)
        assertEquals(44, e.rounded.high)
        assertNull(e.kmShort)
    }

    @Test
    fun tooFarSaysHowFarShort() {
        // 200 km on 60 % at 2.75 km a percent (165 km), in town: 35 km short.
        val e = ArrivalEstimate.estimate(60.0, 2.75, 200.0, averageKmh = 50.0)
        assertTrue(e.percent < 0)
        assertEquals(35.0, e.kmShort!!, 0.01)
        assertEquals(0, e.rounded.arrival)
    }

    @Test
    fun theBandNeverReachesAboveTheStartingCharge() {
        val e = ArrivalEstimate.estimate(60.0, 2.75, 1.0, averageKmh = null)
        assertTrue(e.high <= 60)
    }

    @Test
    fun aTripCountsFromTheCarsNewerLevel() {
        val plan = plan("Aarhus", 56.15, 10.2, 2.75, 50.0, 60.0, 600)
        plan.drivenKm = 27.5
        // 27.5 km driven (10 %) and 27.5 km to go (10 %): 40 %.
        assertEquals(40.0, plan.estimate(27.5).percent, eps)
        // The car now says 50 % with 130 km: 2.6 km a percent, from 50 % with 27.5 km to go.
        plan.carReported(50.0, 130.0, NOW)
        assertEquals(2.6, plan.kmPerPercent, eps)
        assertEquals(50 - 27.5 / 2.6, plan.estimate(27.5).percent, eps)
        // An older report than the one counted from changes nothing.
        plan.carReported(70.0, 200.0, NOW.minusSeconds(3600))
        assertEquals(50.0, plan.anchorSoc, 0.0)
    }

    @Test
    fun aTripThatUsesMoreThanPlannedCorrectsTheRest() {
        val plan = plan("Flensborg", 54.8, 9.4, 2.75, 50.0, 60.0, 600)
        plan.drivenKm = 27.5 // the plan said 10 %
        plan.carReported(45.0, null, NOW) // but it used 15 %
        assertEquals(19.0 / 14.0, plan.tripCorrection, eps)
        assertTrue(plan.estimate(27.5).percent < 45 - 27.5 / 2.75)
    }

    @Test
    fun aChargeOnTheWayIsNotMistakenForADriveThatUsedLess() {
        val plan = plan("Flensborg", 54.8, 9.4, 2.75, 50.0, 15.0, 3600)
        plan.drivenKm = 20.0
        plan.carReported(80.0, 220.0, NOW) // charged on the way
        assertEquals(1.0, plan.tripCorrection, eps)
        assertEquals(true, plan.charged)
        assertEquals(80.0, plan.anchorSoc, 0.0)
    }

    @Test
    fun aLowLevelFreezesTheMeasureAndWidensTheBand() {
        val plan = plan("Hjem", 55.0, 9.0, 2.75, 50.0, 30.0, 600)
        plan.carReported(12.0, 20.0, NOW) // the car's range turns cautious at a low level
        assertEquals(2.75, plan.kmPerPercent, eps)
        val low = ArrivalEstimate.estimate(12.0, 2.75, weightedKm = 10.0, aheadFactor = 1.0, correction = 1.0)
        val high = ArrivalEstimate.estimate(60.0, 2.75, weightedKm = 10.0, aheadFactor = 1.0, correction = 1.0)
        assertTrue(low.high - low.low > high.high - high.low)
        // And measuring more of the trip narrows it again.
        val measured = ArrivalEstimate.estimate(60.0, 2.75, weightedKm = 100.0, aheadFactor = 1.0, correction = 1.0, evidence = 30.0)
        val unmeasured = ArrivalEstimate.estimate(60.0, 2.75, weightedKm = 100.0, aheadFactor = 1.0, correction = 1.0)
        assertTrue(measured.high - measured.low < unmeasured.high - unmeasured.low)
    }

    @Test
    fun aMiddleLevelUsesTheBestFullChargeRatherThanTheCautiousRange() {
        assertEquals(2.52, ArrivalEstimate.kmPerPercent(12.0, 20.0, 280.0)!!, eps)
        assertEquals(2.5, ArrivalEstimate.kmPerPercent(12.0, 30.0, null)!!, eps)
    }
}

class TripWeightingTest {
    @Test
    fun motorwayStretchesCostMoreThanTownOnes() {
        val plan = plan("Odense", 55.4, 10.4, 2.5, 50.0, 80.0, 0)
        plan.drivenWeightedKm = 0.0
        plan.anchorDrivenWeightedKm = 0.0
        plan.correction = 1.0
        plan.drove(10.0, 40.0) // 10 km in town: 4 %
        plan.drove(10.0, 120.0) // 10 km of motorway: 1.5 × 4 = 6 %
        plan.aheadAverageKmh = 50.0
        assertEquals(80.0 - 4 - 6, plan.estimate(0.0).percent, 0.001)
        assertEquals(20.0, plan.drivenKm, 0.001)
    }

    @Test
    fun theLearnedCorrectionScalesTheEstimate() {
        val plan = plan("Odense", 55.4, 10.4, 2.5, 50.0, 80.0, 0)
        plan.correction = 1.1
        plan.aheadAverageKmh = 50.0
        // 50 km at town speed is 20 %, and this car has used 10 % more than that before.
        assertEquals(80.0 - 22, plan.estimate(50.0).percent, 0.001)
        // And 5 °C outside costs 16 % more again.
        plan.temperatureFactor = 1.16
        assertEquals(80 - 22 * 1.16, plan.estimate(50.0).percent, 0.001)
    }
}

class ShortTripTest {
    @Test
    fun aColdStartCostsSomething() {
        assertEquals(0.0, ArrivalEstimate.startCost(15.0), 0.0)
        assertEquals(1.08, ArrivalEstimate.startCost(1.0), 0.001)
        assertEquals(2.5, ArrivalEstimate.startCost(-20.0), 0.0)
        assertEquals(0.0, ArrivalEstimate.startCost(null), 0.0)
    }

    /** 27 Nov 2026: 4.3 km at 1 °C from 100 %, 2.6 km a percent; the car then said 96. */
    @Test
    fun theSchoolRunAtOneDegree() {
        val e = ArrivalEstimate.estimate(100.0, 2.6, 4.3, factor = 1.0, correction = ArrivalEstimate.temperatureFactor(1.0), startCost = ArrivalEstimate.startCost(1.0))
        assertEquals(97, e.rounded.arrival) // was 98 without the start
    }

    @Test
    fun onceTheCarReportsTheStartIsInItsLevel() {
        val plan = plan("X", 0.0, 0.0, 2.5, 40.0, 90.0, 600)
        plan.startCost = 1.0
        assertEquals(87.0, plan.estimate(5.0).percent, 0.001)
        plan.carReported(89.0, null, NOW.plusSeconds(60))
        assertEquals(87.0, plan.estimate(5.0).percent, 0.001) // 89 − 2, no start on top
    }

    @Test
    fun aPlanSurvivesBeingSavedAndRead() {
        val plan = plan("Odense", 55.4, 10.4, 2.5, 50.0, 80.0, 60)
        plan.drove(3.0, 60.0)
        val json = kotlinx.serialization.json.Json
        val back = json.decodeFromString(TripPlan.serializer(), json.encodeToString(TripPlan.serializer(), plan))
        assertEquals(plan, back)
    }
}

class RouteLineTest {
    /** A straight east-west road in Silkeborg, about 1.2 km long. */
    private val line = listOf(LatLng(56.17, 9.54), LatLng(56.17, 9.56))

    @Test
    fun onTheRoadIsNearTheLine() {
        assertTrue(Geo.distanceToLine(LatLng(56.17, 9.55), line)!! < 1)
    }

    @Test
    fun aStreetAwayIsOffTheLine() {
        // 0.001° of latitude is about 111 m.
        assertEquals(111.0, Geo.distanceToLine(LatLng(56.171, 9.55), line)!!, 3.0)
    }

    @Test
    fun pastTheEndCountsFromTheEnd() {
        assertEquals(223.0, Geo.distanceToLine(LatLng(56.17, 9.5636), line)!!, 5.0) // 0.0036° of longitude at 56° N
    }

    @Test
    fun noLineNoAnswer() {
        assertNull(Geo.distanceToLine(LatLng(56.17, 9.55), emptyList()))
    }

    @Test
    fun theCardShowsTenthsBelowTenKilometres() {
        assertTrue(Geo.distanceShowsDifferently(5.0, 5.2))
        assertFalse(Geo.distanceShowsDifferently(5.0, 5.04))
        assertFalse(Geo.distanceShowsDifferently(42.2, 42.4))
        assertTrue(Geo.distanceShowsDifferently(null, 3.0))
    }
}

class RoutingTest {
    @Test
    fun theStraightLineIsStretchedToARoad() {
        // Kongens Nytorv to Roskilde Domkirke: about 31.6 km as the crow flies.
        val route = StraightLineRouting.approximateRoute(LatLng(55.6805, 12.5853), LatLng(55.6427, 12.0805))
        assertEquals(31.9 * StraightLineRouting.ROAD_FACTOR, route.distanceKm, 1.0)
        assertTrue(route.approximate)
        assertTrue(route.hasHighways)
        // A trip that long reads as part motorway, like Apple's Silkeborg–Aarhus route.
        assertTrue(route.factor > 1.3)
        // In town: town speed, no motorway.
        val short = StraightLineRouting.approximateRoute(LatLng(55.6805, 12.5853), LatLng(55.6737, 12.5681))
        assertEquals(1.0, short.factor, 0.0)
        assertEquals(40.0, short.averageKmh!!, 0.01)
    }

    @Test
    fun googlesRouteIsRead() {
        val reply = JsonValue.parseObject(
            """{"routes":[{"distanceMeters":47200,"duration":"2640s","polyline":{"encodedPolyline":"_p~iF~ps|U_ulLnnqC_mqNvxq`@"},
               "legs":[{"steps":[{"distanceMeters":3000,"staticDuration":"300s"},{"distanceMeters":35000,"staticDuration":"1100s"}]}]}]}""",
        )!!
        val route = GoogleRouting.parseRoute(reply)!!
        assertEquals(47.2, route.distanceKm, 0.001)
        assertEquals(2640.0, route.travelSeconds, 0.0)
        assertTrue(route.hasHighways) // 35 km in 1100 s is 114 km/h
        assertEquals(listOf(LatLng(38.5, -120.2), LatLng(40.7, -120.95), LatLng(43.252, -126.453)), route.line)
        assertEquals(1.37, route.factor, 0.01)
        assertFalse(route.approximate)
    }

    @Test
    fun googlesSuggestionsAndPlaceAreRead() {
        val reply = JsonValue.parseObject(
            """{"suggestions":[{"placePrediction":{"placeId":"abc","text":{"text":"Aarhus, Denmark"},
               "structuredFormat":{"mainText":{"text":"Aarhus"},"secondaryText":{"text":"Denmark"}}}},{"queryPrediction":{}}]}""",
        )!!
        val list = GoogleRouting.parseSuggestions(reply)
        assertEquals(listOf(PlaceSuggestion("abc", "Aarhus", "Denmark")), list)
        val place = GoogleRouting.parsePlace(
            JsonValue.parseObject("""{"displayName":{"text":"Aarhus"},"formattedAddress":"Aarhus, Denmark","location":{"latitude":56.15,"longitude":10.2}}""")!!,
            list[0],
        )
        assertNotNull(place)
        assertEquals(56.15, place!!.latitude, 0.0)
    }

    @Test
    fun theWeatherIsRead() {
        assertEquals(3.4, OpenMeteoWeather.parse("""{"current":{"time":"2026-12-15T10:00","temperature_2m":3.4}}""")!!, 0.0)
        assertNull(OpenMeteoWeather.parse("""{"error":true}"""))
    }
}

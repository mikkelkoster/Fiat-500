package dk.koster.klar.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale

class CarTimersTest {
    private val reply: Map<String, Any?> = mapOf(
        "vin" to "X",
        "schedules" to listOf(
            mapOf(
                "scheduleType" to "CHARGE", "startTime" to "00:30:00", "endTime" to "06:00:00", "enableScheduleType" to true,
                "repeatSchedule" to true, "cabinPriority" to false,
                "scheduledDays" to mapOf(
                    "monday" to true, "tuesday" to true, "wednesday" to true, "thursday" to true, "friday" to true,
                    "saturday" to false, "sunday" to false,
                ),
            ),
            mapOf(
                "scheduleType" to "CLIMATE", "startTime" to "07:10", "enableScheduleType" to false,
                "scheduledDays" to mapOf("saturday" to true, "sunday" to true),
            ),
        ),
    )

    @Test
    fun readsTimers() {
        val timers = CarTimers.from(reply)!!.timers
        assertEquals(2, timers.size)
        assertEquals(CarTimer.Kind.Charge, timers[0].kind)
        assertEquals("00:30 – 06:00", timers[0].timeText)
        assertEquals(setOf(2, 3, 4, 5, 6), timers[0].weekdays)
        assertTrue(timers[0].isOn)
        assertEquals(CarTimer.Kind.Climate, timers[1].kind)
        assertEquals("Weekends", timers[1].daysText(Locale.ENGLISH))
        assertFalse(timers[1].isOn)
    }

    @Test
    fun writesBackOnlyWhatChanged() {
        val timers = CarTimers.from(reply)!!
        timers.update(timers.timers[0].copy(startHour = 1, startMinute = 15, isOn = false, weekdays = setOf(2)))
        val list = timers.body["schedules"].asMapList()!!
        assertEquals("keeps the car's seconds format", "01:15:00", list[0]["startTime"])
        assertEquals("06:00:00", list[0]["endTime"])
        assertEquals(false, list[0]["enableScheduleType"])
        assertEquals("fields the app doesn't know survive", false, list[0]["cabinPriority"])
        assertEquals(true, list[0]["scheduledDays"].asBoolMap()!!["monday"])
        assertEquals(false, list[0]["scheduledDays"].asBoolMap()!!["tuesday"])
        assertEquals("untouched timer keeps its format", "07:10", list[1]["startTime"])
        assertEquals("X", timers.body["vin"])
    }

    @Test
    fun noTimersIsNull() {
        assertNull(CarTimers.from(mapOf("schedules" to emptyList<Any>())))
        assertNull(CarTimers.from(mapOf("something" to "else")))
    }

    @Test
    fun findsTimersUnderAnotherKeyAndKeepsTheirSwitchName() {
        val timers = CarTimers.from(mapOf("chargeSchedulesV3" to listOf(mapOf("startTime" to "22:00", "active" to 1L, "scheduleType" to "x_mode"))))!!
        assertTrue(timers.timers[0].isOn)
        assertEquals(CarTimer.Kind.Other("x_mode"), timers.timers[0].kind)
        assertEquals("X_mode", timers.timers[0].title)
        timers.update(timers.timers[0].copy(isOn = false))
        val item = timers.body["chargeSchedulesV3"].asMapList()!![0]
        assertEquals(false, item["active"])
        assertFalse(item.containsKey("enableScheduleType"))
    }
}

class TripTest {
    @Test
    fun readsNestedTripList() {
        val reply = mapOf(
            "data" to mapOf(
                "trips" to listOf(
                    mapOf("startTime" to 1_760_000_000_000L, "distance" to mapOf("value" to 12.5, "unit" to "km"), "duration" to 1500L, "consumption" to 14.2, "ecoScore" to 81L),
                    mapOf("startTime" to 1_760_100_000_000L, "distance" to mapOf("value" to 3L, "unit" to "mi"), "duration" to 10L),
                ),
            ),
        )
        val trips = Trip.list(reply)
        assertEquals(2, trips.size)
        // Newest first.
        assertEquals(4.827, trips[0].distanceKm!!, 0.01)
        assertEquals(10.0, trips[0].minutes!!, 0.0)
        assertEquals(12.5, trips[1].distanceKm!!, 0.0)
        assertEquals("seconds read as minutes", 25.0, trips[1].minutes!!, 0.0)
        assertEquals(14.2, trips[1].consumption!!, 0.0)
        assertEquals(81.0, trips[1].score!!, 0.0)
        assertEquals(Instant.ofEpochSecond(1_760_000_000), trips[1].start)
    }

    @Test
    fun deepNestingAndOdometer() {
        val reply = mapOf(
            "data" to mapOf(
                "trips" to listOf(
                    mapOf(
                        "tripInfo" to mapOf(
                            "startDateTime" to "2026-10-19T13:55:00Z", "endDateTime" to "2026-10-19T14:20:00Z",
                            "odometer" to mapOf("start" to 10_000L, "end" to 10_012.5),
                        ),
                        "efficiency" to mapOf("consumption" to 13.1),
                    ),
                ),
            ),
        )
        val trips = Trip.list(reply)
        assertEquals(1, trips.size)
        assertEquals(12.5, trips[0].distanceKm!!, 0.01)
        assertEquals("from start and end time", 25.0, trips[0].minutes!!, 0.01)
        assertEquals(13.1, trips[0].consumption!!, 0.0)
    }

    @Test
    fun singleLastTrip() {
        val trips = Trip.list(mapOf("trip" to mapOf("startTime" to 1_760_000_000_000L, "distance" to 7.5, "duration" to 900L)))
        assertEquals(1, trips.size)
        assertEquals(7.5, trips[0].distanceKm!!, 0.0)
        assertEquals(15.0, trips[0].minutes!!, 0.0)
    }

    @Test
    fun nothingUnderstood() {
        assertTrue(Trip.list(mapOf("trips" to listOf(mapOf("foo" to 1L)))).isEmpty())
    }

    @Test
    fun readsAParsedReply() {
        val reply = JsonValue.parseObject("""{"trips":[{"startTime":"2026-10-19T13:55:00.250+02:00","distance":{"value":"1500","unit":"m"}}]}""")!!
        val trip = Trip.list(reply).single()
        assertEquals(1.5, trip.distanceKm!!, 0.0001)
        assertEquals(Instant.parse("2026-10-19T11:55:00.250Z"), trip.start)
    }
}

class ChargingWordsTest {
    @Test
    fun readsTheMeaning() {
        assertEquals(true, UconnectClient.charging("CHARGING"))
        assertEquals(true, UconnectClient.charging("CHARGING_AC"))
        assertEquals(true, UconnectClient.charging("Charging in progress"))
        assertEquals(false, UconnectClient.charging("NOT_CHARGING"))
        assertEquals(false, UconnectClient.charging("CHARGE_COMPLETE"))
        assertEquals(false, UconnectClient.charging("CHARGING_COMPLETE"))
        assertNull(UconnectClient.charging(null))
        assertEquals(true, UconnectClient.charging(true))
    }
}

class TemperatureTest {
    @Test
    fun findsTemperaturesAnywhere() {
        val reply = mapOf(
            "vehicleInfo" to mapOf("cabinTemperature" to mapOf("value" to 41L, "unit" to "F"), "outsideTemp" to 3.5),
            "climate" to mapOf("targetTemperature" to 21L),
        )
        val temps = UconnectClient.temperatures(reply).groupBy({ it.first }, { it.second }).mapValues { it.value.first() }
        assertEquals("°F to °C", 5.0, temps["vehicleinfo.cabintemperature.value"]!!, 0.01)
        assertEquals(3.5, temps["vehicleinfo.outsidetemp"]!!, 0.0)
        assertEquals(21.0, temps["climate.targettemperature"]!!, 0.0)
    }
}

class RegionTest {
    @Test
    fun triesThePhonesRegionFirst() {
        val (eu, na, asia) = Triple(Brand.Region.EUROPE, Brand.Region.NORTH_AMERICA, Brand.Region.ASIA)
        assertEquals(listOf(eu, na, asia), Brand.FIAT.regionsToTry("DK"))
        assertEquals(listOf(na, eu, asia), Brand.JEEP.regionsToTry("US"))
        assertEquals(listOf(asia, eu, na), Brand.ALFA_ROMEO.regionsToTry("AU"))
        assertEquals("Ram is only sold in North America", listOf(na), Brand.RAM.regionsToTry("DK"))
        assertEquals(eu, Brand.FIAT.regionsToTry(null).first())
        assertEquals("Lancia is only sold in Europe", listOf(eu), Brand.LANCIA.regionsToTry("US"))
        assertEquals("Abarth signs in through Fiat", Brand.FIAT.config(eu).gigyaURL, Brand.ABARTH.config(eu).gigyaURL)
        assertEquals("Lancia signs in through Jeep", Brand.JEEP.config(eu).gigyaURL, Brand.LANCIA.config(eu).gigyaURL)
    }

    @Test
    fun configsMatchTheSpec() {
        val eu = Brand.FIAT.config(Brand.Region.EUROPE)
        assertEquals("eu-west-1", eu.region)
        assertEquals("https://cognito-identity.eu-west-1.amazonaws.com/", eu.cognitoURL)
        assertEquals("FIAT", eu.brandCode)
        assertEquals("de_de", eu.locale)
        val na = Brand.JEEP.config(Brand.Region.NORTH_AMERICA)
        assertEquals("us-east-1", na.region)
        assertEquals("https://channels.sdpr-02.fcagcv.com", na.apiURL)
        assertEquals("ALL", na.brandCode)
        assertEquals("REST", Brand.LANCIA.config(Brand.Region.EUROPE).brandCode)
        assertEquals("https://accounts.au1.gigya.com", Brand.MASERATI.config(Brand.Region.ASIA).gigyaURL)
    }
}

class GlitchedChargeTest {
    private fun status(soc: Double?, range: Double?) =
        VehicleStatus(stateOfCharge = soc, range = range, rangeUnit = "km", isCharging = false, isPluggedIn = false, updatedAt = Instant.now())

    @Test
    fun zeroBesideARangeKeepsTheLastLevel() {
        val fixed = status(0.0, 165.0).withoutGlitchedCharge(status(72.0, 170.0))
        assertEquals(72.0, fixed.stateOfCharge!!, 0.0)
        assertEquals(165.0, fixed.range!!, 0.0)
    }

    @Test
    fun zeroBesideARangeWithNothingBeforeShowsNoLevel() {
        assertNull(status(0.0, 165.0).withoutGlitchedCharge(null).stateOfCharge)
        assertNull(status(0.0, 165.0).withoutGlitchedCharge(status(0.0, 160.0)).stateOfCharge)
    }

    @Test
    fun aRealEmptyBatteryStays() {
        assertEquals(0.0, status(0.0, 0.0).withoutGlitchedCharge(status(4.0, 10.0)).stateOfCharge!!, 0.0)
        assertEquals(3.0, status(3.0, 8.0).withoutGlitchedCharge(status(72.0, 170.0)).stateOfCharge!!, 0.0)
    }
}

class RemoteTest {
    private fun ep(c: String, v: String, p: String) = RemoteCommand.Endpoint(c, v, p)

    @Test
    fun commandsGoWherePyUconnectSendsThem() {
        assertEquals(ep("RDL", "v1", "remote"), RemoteCommand.LOCK.endpoint)
        assertEquals(ep("ROTRUNKUNLOCK", "v2", "remote"), RemoteCommand.TRUNK_UNLOCK.endpoint)
        assertEquals(ep("ROTRUNKLOCK", "v2", "remote"), RemoteCommand.TRUNK_LOCK.endpoint)
        assertEquals(ep("ROLIFTGATEUNLOCK", "v2", "remote"), RemoteCommand.LIFTGATE_UNLOCK.endpoint)
        assertEquals(ep("ROLIFTGATEUNLOCK", "v1", "remote"), RemoteCommand.LIFTGATE_UNLOCK.fallback)
        assertEquals(ep("HBLF", "v1", "remote"), RemoteCommand.HORN_LIGHTS.endpoint)
        assertEquals(ep("CNOW", "v1", "ev/chargenow"), RemoteCommand.CHARGE_NOW.endpoint)
        assertEquals(ep("START_CHARGE", "v4", "ev/chargenow"), RemoteCommand.CHARGE_NOW.fallback)
        // Not py-uconnect's DEEPREFRESH2: the v2 endpoint answered 400 "must be DEEPREFRESH".
        assertEquals(ep("DEEPREFRESH", "v2", "ev"), RemoteCommand.DEEP_REFRESH.fallback)
        assertEquals(ep("VF", "v1", "location/"), RemoteCommand.LOCATE.endpoint)
        assertNull(RemoteCommand.PRECONDITION_ON.fallback)
    }

    @Test
    fun locationParsesStringsAndMilliseconds() {
        val location = CarLocation.fromJson(
            mapOf("latitude" to "55.6805", "longitude" to 12.5853, "timeStamp" to 1_760_000_000_000L, "isLocationApprox" to true),
        )!!
        assertEquals(55.6805, location.latitude, 0.0001)
        assertEquals(12.5853, location.longitude, 0.0001)
        assertEquals(Instant.ofEpochSecond(1_760_000_000), location.updatedAt)
        assertTrue(location.isApproximate)
        assertNull(CarLocation.fromJson(mapOf("latitude" to 0L, "longitude" to 0L)))
    }

    @Test
    fun doorsAreLockedOnlyWhenEveryDoorIs() {
        var status = VehicleStatus(updatedAt = Instant.now())
        status = status.applyingRemoteStatus(
            mapOf(
                "doors" to mapOf("driver" to mapOf("status" to "LOCKED"), "passenger" to mapOf("status" to "LOCKED")),
                "trunk" to mapOf("status" to "UNLOCKED"),
            ),
        )
        assertEquals(true, status.isLocked)
        assertEquals(false, status.isTrunkLocked)
        status = status.applyingRemoteStatus(mapOf("doors" to mapOf("driver" to mapOf("status" to "LOCKED"), "passenger" to mapOf("status" to "UNLOCKED"))))
        assertEquals(false, status.isLocked)
        assertEquals("no trunk in the reply leaves it as it was", false, status.isTrunkLocked)
    }

    @Test
    fun missingSubscriptionSaysSo() {
        val error = UconnectException.RequestFailed(400, """{"name":"SERVICE_NOT_SUPPORTED"}""")
        assertTrue(error.message!!.contains("My Remote"))
    }

    @Test
    fun wrongPasswordSaysSo() {
        assertEquals(EnglishStrings.wrongEmailOrPassword, UconnectException.LoginFailed("login: Invalid LoginID").message)
        assertEquals("Login failed: JWT: boom", UconnectException.LoginFailed("JWT: boom").message)
    }
}

class StatusParsingTest {
    /** Shaped like a 2022 500e's status reply (seen 2026-10-20), with strings where Fiat sometimes sends them. */
    private val reply = JsonValue.parseObject(
        """
        {"timestamp": 1765790000000,
         "evInfo": {"battery": {"stateOfCharge": "72", "distanceToEmpty": {"value": 165, "unit": "km"},
                                "chargingStatus": "CHARGING_AC", "plugInStatus": "PLUGGED_IN",
                                "timeToFullyChargeL2": -1, "timeToFullyChargeL3": 0, "timeToFullyChargeL1": 95}},
         "vehicleInfo": {"odometer": {"odometer": {"value": "1000", "unit": "mi"}},
                         "daysToService": 120,
                         "distanceToService": {"distanceToService": {"value": 5000, "unit": "km"}},
                         "batteryInfo": {"batteryVoltage": {"value": 12.4}},
                         "tripsInfo": {"trips": [{"name": "TripA", "totalDistance": {"value": 12.5, "unit": "km"}},
                                                 {"name": "TripB", "totalDistance": {"value": 3, "unit": "mi"}}]},
                         "outsideTemperature": {"value": 41, "unit": "F"}}}
        """.trimIndent(),
    )!!

    @Test
    fun readsTheReply() {
        val now = Instant.parse("2026-12-15T10:00:00Z")
        val s = UconnectClient.parseStatus(reply, now)
        assertEquals(72.0, s.stateOfCharge!!, 0.0)
        assertEquals(165.0, s.range!!, 0.0)
        assertEquals("km", s.rangeUnit)
        assertEquals(true, s.isCharging)
        assertEquals(true, s.isPluggedIn)
        assertEquals(Instant.ofEpochMilli(1765790000000), s.reportedAt)
        assertEquals("-1 and 0 skipped", 95.0, s.minutesToFull!!, 0.0)
        assertEquals(1609.0, s.odometerKm!!, 0.001)
        assertEquals(120.0, s.serviceDays!!, 0.0)
        assertEquals(5000.0, s.serviceKm!!, 0.0)
        assertEquals(12.4, s.auxBatteryVolts!!, 0.0)
        assertEquals(listOf(TripMeter("A", 12.5), TripMeter("B", 3 * 1.609)), s.tripMeters)
        assertEquals(5.0, s.outsideTemperature!!, 0.01)
        assertNull(s.cabinTemperature)
        assertNull(s.fuelLevel)
        assertEquals(now, s.updatedAt)
        assertNull(s.isLocked)
    }

    @Test
    fun readsFuelAndBoolPlug() {
        val s = UconnectClient.parseStatus(
            mapOf(
                "evInfo" to mapOf("battery" to mapOf("plugInStatus" to false)),
                "fuel" to mapOf("fuelLevel" to 40L, "distanceToEmpty" to mapOf("value" to 300L, "unit" to "km")),
            ),
            Instant.now(),
        )
        assertEquals(false, s.isPluggedIn)
        assertEquals(40.0, s.fuelLevel!!, 0.0)
        assertEquals(300.0, s.fuelRange!!, 0.0)
        assertNull(s.tripMeters)
        assertNotNull(s.updatedAt)
    }
}

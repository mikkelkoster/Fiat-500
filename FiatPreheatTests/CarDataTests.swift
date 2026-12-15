import XCTest
@testable import FiatPreheat

final class CarTimersTests: XCTestCase {
    private let reply: [String: Any] = ["vin": "X", "schedules": [
        ["scheduleType": "CHARGE", "startTime": "00:30:00", "endTime": "06:00:00", "enableScheduleType": true,
         "repeatSchedule": true, "cabinPriority": false,
         "scheduledDays": ["monday": true, "tuesday": true, "wednesday": true, "thursday": true, "friday": true, "saturday": false, "sunday": false]],
        ["scheduleType": "CLIMATE", "startTime": "07:10", "enableScheduleType": false,
         "scheduledDays": ["saturday": true, "sunday": true]],
    ]]

    func testReadsTimers() throws {
        let timers = try XCTUnwrap(CarTimers(reply: reply)).timers
        XCTAssertEqual(timers.count, 2)
        XCTAssertEqual(timers[0].kind, .charge)
        XCTAssertEqual(timers[0].timeText, "00:30 – 06:00")
        XCTAssertEqual(timers[0].weekdays, [2, 3, 4, 5, 6])
        XCTAssertTrue(timers[0].isOn)
        XCTAssertEqual(timers[1].kind, .climate)
        XCTAssertEqual(timers[1].daysText, "Weekends")
        XCTAssertFalse(timers[1].isOn)
    }

    func testWritesBackOnlyWhatChanged() throws {
        var timers = try XCTUnwrap(CarTimers(reply: reply))
        var first = timers.timers[0]
        first.startHour = 1; first.startMinute = 15; first.isOn = false; first.weekdays = [2]
        timers.update(first)
        let list = try XCTUnwrap(timers.body["schedules"] as? [[String: Any]])
        XCTAssertEqual(list[0]["startTime"] as? String, "01:15:00", "keeps the car's seconds format")
        XCTAssertEqual(list[0]["endTime"] as? String, "06:00:00")
        XCTAssertEqual(list[0]["enableScheduleType"] as? Bool, false)
        XCTAssertEqual(list[0]["cabinPriority"] as? Bool, false, "fields the app doesn't know survive")
        XCTAssertEqual((list[0]["scheduledDays"] as? [String: Bool])?["monday"], true)
        XCTAssertEqual((list[0]["scheduledDays"] as? [String: Bool])?["tuesday"], false)
        XCTAssertEqual(list[1]["startTime"] as? String, "07:10", "untouched timer keeps its format")
        XCTAssertEqual(timers.body["vin"] as? String, "X")
    }

    func testNoTimersIsNil() {
        XCTAssertNil(CarTimers(reply: ["schedules": []]))
        XCTAssertNil(CarTimers(reply: ["something": "else"]))
    }
}

final class TripTests: XCTestCase {
    func testReadsNestedTripList() {
        let reply: [String: Any] = ["data": ["trips": [
            ["startTime": 1_760_000_000_000, "distance": ["value": 12.5, "unit": "km"], "duration": 1500, "consumption": 14.2, "ecoScore": 81],
            ["startTime": 1_760_100_000_000, "distance": ["value": 3, "unit": "mi"], "duration": 10],
        ]]]
        let trips = Trip.list(from: reply)
        XCTAssertEqual(trips.count, 2)
        // Newest first.
        XCTAssertEqual(trips[0].distanceKm ?? 0, 4.827, accuracy: 0.01)
        XCTAssertEqual(trips[0].minutes, 10)
        XCTAssertEqual(trips[1].distanceKm, 12.5)
        XCTAssertEqual(trips[1].minutes, 25, "seconds read as minutes")
        XCTAssertEqual(trips[1].consumption, 14.2)
        XCTAssertEqual(trips[1].score, 81)
        XCTAssertEqual(trips[1].start, Date(timeIntervalSince1970: 1_760_000_000))
    }

    func testDeepNestingAndOdometer() {
        let reply: [String: Any] = ["data": ["trips": [
            ["tripInfo": ["startDateTime": "2026-10-19T13:55:00Z", "endDateTime": "2026-10-19T14:20:00Z",
                          "odometer": ["start": 10_000, "end": 10_012.5]], "efficiency": ["consumption": 13.1]],
        ]]]
        let trips = Trip.list(from: reply)
        XCTAssertEqual(trips.count, 1)
        XCTAssertEqual(trips[0].distanceKm ?? 0, 12.5, accuracy: 0.01)
        XCTAssertEqual(trips[0].minutes ?? 0, 25, accuracy: 0.01, "from start and end time")
        XCTAssertEqual(trips[0].consumption, 13.1)
    }

    func testSingleLastTrip() {
        let trips = Trip.list(from: ["trip": ["startTime": 1_760_000_000_000, "distance": 7.5, "duration": 900]])
        XCTAssertEqual(trips.count, 1)
        XCTAssertEqual(trips[0].distanceKm, 7.5)
        XCTAssertEqual(trips[0].minutes, 15)
    }

    func testNothingUnderstood() {
        XCTAssertTrue(Trip.list(from: ["trips": [["foo": 1]]]).isEmpty)
    }
}

@MainActor
final class CarAlertsTests: XCTestCase {
    override func setUp() {
        for key in UserDefaults.standard.dictionaryRepresentation().keys where key.hasPrefix("alert") {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    private func status(soc: Double, charging: Bool, locked: Bool?) -> VehicleStatus {
        VehicleStatus(stateOfCharge: soc, range: soc * 2.6, rangeUnit: "km", isCharging: charging, isPluggedIn: true, updatedAt: Date(), isLocked: locked)
    }

    func testUnlockedWarnsOnlyAfterTheGraceTime() {
        let start = Date()
        CarAlerts.evaluate(status(soc: 80, charging: false, locked: false), carName: "500e", rangeText: "208 km", now: start)
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.unlockedSent"))
        CarAlerts.evaluate(status(soc: 80, charging: false, locked: false), carName: "500e", rangeText: "208 km", now: start.addingTimeInterval(11 * 60))
        XCTAssertTrue(UserDefaults.standard.bool(forKey: "alertState.unlockedSent"))
        CarAlerts.evaluate(status(soc: 80, charging: false, locked: true), carName: "500e", rangeText: "208 km", now: start.addingTimeInterval(12 * 60))
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.unlockedSent"), "locking resets it")
    }

    func testChargedEvenWhenTheWholeChargeHappenedBetweenTwoLooks() {
        func s(_ soc: Double, charging: Bool, plugged: Bool = true) -> VehicleStatus {
            VehicleStatus(stateOfCharge: soc, range: soc * 2.6, rangeUnit: "km", isCharging: charging, isPluggedIn: plugged, updatedAt: Date())
        }
        XCTAssertTrue(CarAlerts.chargeFinished(wasCharging: true, lastSoc: 70, status: s(100, charging: false)))
        XCTAssertTrue(CarAlerts.chargeFinished(wasCharging: false, lastSoc: 40, status: s(100, charging: false)), "missed the whole charge")
        XCTAssertFalse(CarAlerts.chargeFinished(wasCharging: false, lastSoc: 98, status: s(100, charging: false)), "a point or two is noise")
        XCTAssertFalse(CarAlerts.chargeFinished(wasCharging: false, lastSoc: 40, status: s(100, charging: false, plugged: false)), "already unplugged")
        XCTAssertFalse(CarAlerts.chargeFinished(wasCharging: false, lastSoc: 40, status: s(80, charging: true)), "still charging")
        XCTAssertFalse(CarAlerts.chargeFinished(wasCharging: false, lastSoc: nil, status: s(100, charging: false)), "first look")
    }

    func testLowWarnsOncePerDip() {
        CarAlerts.evaluate(status(soc: 30, charging: false, locked: true), carName: "500e", rangeText: "", now: Date())
        CarAlerts.evaluate(status(soc: 18, charging: false, locked: true), carName: "500e", rangeText: "", now: Date())
        XCTAssertTrue(UserDefaults.standard.bool(forKey: "alertState.lowSent"))
        CarAlerts.evaluate(status(soc: 22, charging: false, locked: true), carName: "500e", rangeText: "", now: Date())
        XCTAssertTrue(UserDefaults.standard.bool(forKey: "alertState.lowSent"), "22 % isn't back over the reset line")
        CarAlerts.evaluate(status(soc: 40, charging: false, locked: true), carName: "500e", rangeText: "", now: Date())
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.lowSent"))
    }

    func testServiceWarnsOnceAsItComesDue() {
        var s = status(soc: 80, charging: false, locked: true)
        s.serviceDays = 120; s.serviceKm = 5000
        CarAlerts.evaluate(s, carName: "500e", rangeText: "", now: Date())
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.serviceSent"))
        s.serviceDays = 25
        CarAlerts.evaluate(s, carName: "500e", rangeText: "", now: Date())
        XCTAssertTrue(UserDefaults.standard.bool(forKey: "alertState.serviceSent"))
        s.serviceDays = 365; s.serviceKm = 15000
        CarAlerts.evaluate(s, carName: "500e", rangeText: "", now: Date())
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.serviceSent"), "a service resets it")
    }

    func testLowTwelveVolt() {
        var s = status(soc: 80, charging: false, locked: true)
        s.auxBatteryVolts = 11.7
        CarAlerts.evaluate(s, carName: "500e", rangeText: "", now: Date())
        XCTAssertTrue(UserDefaults.standard.bool(forKey: "alertState.lowVoltageSent"))
        s.auxBatteryVolts = 14.7
        CarAlerts.evaluate(s, carName: "500e", rangeText: "", now: Date())
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.lowVoltageSent"))
    }

    func testWeekdayText() {
        XCTAssertEqual(Weekdays.text([2, 3, 4, 5, 6, 7]), "Mon – Sat")
        XCTAssertEqual(Weekdays.text([2, 3, 4, 6]), "Mon – Wed, Fri")
    }
}

final class ChargingWordsTests: XCTestCase {
    func testReadsTheMeaning() {
        XCTAssertEqual(UconnectClient.charging("CHARGING"), true)
        XCTAssertEqual(UconnectClient.charging("CHARGING_AC"), true)
        XCTAssertEqual(UconnectClient.charging("Charging in progress"), true)
        XCTAssertEqual(UconnectClient.charging("NOT_CHARGING"), false)
        XCTAssertEqual(UconnectClient.charging("CHARGE_COMPLETE"), false)
        XCTAssertEqual(UconnectClient.charging("CHARGING_COMPLETE"), false)
        XCTAssertNil(UconnectClient.charging(nil))
    }
}

final class TemperatureTests: XCTestCase {
    func testFindsTemperaturesAnywhere() {
        let reply: [String: Any] = ["vehicleInfo": ["cabinTemperature": ["value": 41, "unit": "F"],
                                                    "outsideTemp": 3.5],
                                    "climate": ["targetTemperature": 21]]
        let temps = Dictionary(UconnectClient.temperatures(in: reply), uniquingKeysWith: { a, _ in a })
        XCTAssertEqual(temps["vehicleinfo.cabintemperature.value"] ?? 0, 5, accuracy: 0.01, "°F to °C")
        XCTAssertEqual(temps["vehicleinfo.outsidetemp"], 3.5)
        XCTAssertEqual(temps["climate.targettemperature"], 21)
    }
}

final class RegionTests: XCTestCase {
    func testTriesThePhonesRegionFirst() {
        XCTAssertEqual(Brand.fiat.regionsToTry(countryCode: "DK"), [.europe, .northAmerica, .asia])
        XCTAssertEqual(Brand.jeep.regionsToTry(countryCode: "US"), [.northAmerica, .europe, .asia])
        XCTAssertEqual(Brand.alfaRomeo.regionsToTry(countryCode: "AU"), [.asia, .europe, .northAmerica])
        XCTAssertEqual(Brand.ram.regionsToTry(countryCode: "DK"), [.northAmerica], "Ram is only sold in North America")
        XCTAssertEqual(Brand.fiat.regionsToTry(countryCode: nil).first, .europe)
        XCTAssertEqual(Brand.lancia.regionsToTry(countryCode: "US"), [.europe], "Lancia is only sold in Europe")
        XCTAssertEqual(Brand.abarth.config(in: .europe).gigyaURL, Brand.fiat.config(in: .europe).gigyaURL, "Abarth signs in through Fiat")
        XCTAssertEqual(Brand.lancia.config(in: .europe).gigyaURL, Brand.jeep.config(in: .europe).gigyaURL, "Lancia signs in through Jeep")
    }
}

final class GlitchedChargeTests: XCTestCase {
    private func status(soc: Double?, range: Double?) -> VehicleStatus {
        VehicleStatus(stateOfCharge: soc, range: range, rangeUnit: "km", isCharging: false, isPluggedIn: false, updatedAt: Date())
    }

    func testZeroBesideARangeKeepsTheLastLevel() {
        let fixed = status(soc: 0, range: 165).withoutGlitchedCharge(previous: status(soc: 72, range: 170))
        XCTAssertEqual(fixed.stateOfCharge, 72)
        XCTAssertEqual(fixed.range, 165)
    }

    func testZeroBesideARangeWithNothingBeforeShowsNoLevel() {
        XCTAssertNil(status(soc: 0, range: 165).withoutGlitchedCharge(previous: nil).stateOfCharge)
        XCTAssertNil(status(soc: 0, range: 165).withoutGlitchedCharge(previous: status(soc: 0, range: 160)).stateOfCharge)
    }

    func testARealEmptyBatteryStays() {
        XCTAssertEqual(status(soc: 0, range: 0).withoutGlitchedCharge(previous: status(soc: 4, range: 10)).stateOfCharge, 0)
        XCTAssertEqual(status(soc: 3, range: 8).withoutGlitchedCharge(previous: status(soc: 72, range: 170)).stateOfCharge, 3)
    }

    @MainActor func testAGlitchDoesNotSetOffTheLowAlert() {
        UserDefaults.standard.removeObject(forKey: "alertState.lowSent")
        let fixed = status(soc: 0, range: 165).withoutGlitchedCharge(previous: status(soc: 72, range: 170))
        CarAlerts.evaluate(fixed, carName: "500e", rangeText: "165 km")
        XCTAssertFalse(UserDefaults.standard.bool(forKey: "alertState.lowSent"))
    }
}

/// The charge at arrival: how far a percent goes, the motorway allowance, the band, and a trip
/// that picks up the car's newer numbers on the way.
final class ArrivalEstimateTests: XCTestCase {
    func testOnePercentGoesAsFarAsTheCarsOwnRangeSays() {
        // 60 % and 165 km: 2.75 km a percent.
        XCTAssertEqual(ArrivalEstimate.kmPerPercent(stateOfCharge: 60, rangeKm: 165, bestFullRangeKm: 280)!, 2.75, accuracy: 0.001)
        // Too low a level for the ratio to hold: the best full charge, worn down a little.
        XCTAssertEqual(ArrivalEstimate.kmPerPercent(stateOfCharge: 3, rangeKm: 4, bestFullRangeKm: 280)!, 2.52, accuracy: 0.001)
        XCTAssertNil(ArrivalEstimate.kmPerPercent(stateOfCharge: nil, rangeKm: nil, bestFullRangeKm: nil))
    }

    func testMotorwaySpeedCostsExtra() {
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: nil), 1)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 45), 1)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 80), 1.164, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 120), 1.5, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 130), 1.605, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 170), 1.8, accuracy: 0.001)
    }

    func testARouteWithMotorwayIsNotReadAsItsAverage() {
        // Silkeborg to Aarhus, Pernille's drive: 47.2 km in 44 min (64 km/h), mostly motorway.
        let silkeborg = ArrivalEstimate.routeFactor(distanceKm: 47.2, travelTime: 44 * 60, hasHighways: true)
        XCTAssertEqual(silkeborg, 1.37, accuracy: 0.01)
        // The same average on country roads is just that speed.
        XCTAssertEqual(ArrivalEstimate.routeFactor(distanceKm: 47.2, travelTime: 44 * 60, hasHighways: false), 1.07, accuracy: 0.01)
        // All motorway, all town.
        XCTAssertEqual(ArrivalEstimate.routeFactor(distanceKm: 110, travelTime: 3600, hasHighways: true), 1.5, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.routeFactor(distanceKm: 10, travelTime: 3600, hasHighways: true), 1, accuracy: 0.001)
        // From 82 % at 2.87 km a percent on a 2 °C morning: about 55 %, not the 65 % the old sum said.
        let e = ArrivalEstimate.estimate(stateOfCharge: 82, kmPerPercent: 2.87, distanceKm: 47.2, factor: silkeborg,
                                         correction: ArrivalEstimate.temperatureFactor(celsius: 2))
        XCTAssertEqual(e.rounded.arrival, 55)
    }

    func testColdCostsCharge() {
        XCTAssertEqual(ArrivalEstimate.temperatureFactor(celsius: nil), 1)
        XCTAssertEqual(ArrivalEstimate.temperatureFactor(celsius: 22), 1)
        XCTAssertEqual(ArrivalEstimate.temperatureFactor(celsius: 5), 1.16, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.temperatureFactor(celsius: 0), 1.24, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.temperatureFactor(celsius: -20), 1.45, accuracy: 0.001)
    }

    func testATownTripLeavesWhatTheRangeSays() {
        // 55 km at town speed from 60 % at 2.75 km a percent: 20 % used, 40 % left.
        let e = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, distanceKm: 55, averageKmh: 50)
        XCTAssertEqual(e.percent, 40, accuracy: 0.001)
        XCTAssertEqual(e.rounded.low, 36)
        XCTAssertEqual(e.rounded.high, 44)
        XCTAssertNil(e.kmShort)
    }

    func testTooFarSaysHowFarShort() {
        // 200 km on 60 % at 2.75 km a percent (165 km), in town: 35 km short.
        let e = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, distanceKm: 200, averageKmh: 50)
        XCTAssertLessThan(e.percent, 0)
        XCTAssertEqual(e.kmShort!, 35, accuracy: 0.01)
        XCTAssertEqual(e.rounded.arrival, 0)
    }

    func testTheBandNeverReachesAboveTheStartingCharge() {
        let e = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, distanceKm: 1, averageKmh: nil)
        XCTAssertLessThanOrEqual(e.high, 60)
    }

    func testATripCountsFromTheCarsNewerLevel() {
        var plan = TripPlan(name: "Aarhus", latitude: 56.15, longitude: 10.2, startedAt: Date(), kmPerPercent: 2.75, averageKmh: 50,
                            anchorSoc: 60, anchorAt: Date(timeIntervalSinceNow: -600))
        plan.drivenKm = 27.5
        // 27.5 km driven (10 %) and 27.5 km to go (10 %): 40 %.
        XCTAssertEqual(plan.estimate(remainingKm: 27.5).percent, 40, accuracy: 0.001)
        // The car now says 50 % with 130 km, as the plan said: 2.6 km a percent, from 50 % with 27.5 km to go.
        plan.carReported(stateOfCharge: 50, rangeKm: 130, at: Date())
        XCTAssertEqual(plan.kmPerPercent, 2.6, accuracy: 0.001)
        XCTAssertEqual(plan.estimate(remainingKm: 27.5).percent, 50 - 27.5 / 2.6, accuracy: 0.001)
        // An older report than the one counted from changes nothing.
        plan.carReported(stateOfCharge: 70, rangeKm: 200, at: Date(timeIntervalSinceNow: -3600))
        XCTAssertEqual(plan.anchorSoc, 50)
    }

    func testATripThatUsesMoreThanPlannedCorrectsTheRest() {
        var plan = TripPlan(name: "Flensborg", latitude: 54.8, longitude: 9.4, startedAt: Date(), kmPerPercent: 2.75, averageKmh: 50,
                            anchorSoc: 60, anchorAt: Date(timeIntervalSinceNow: -600))
        plan.drivenKm = 27.5   // the plan said 10 %
        plan.carReported(stateOfCharge: 45, rangeKm: nil, at: Date())  // but it used 15 %
        XCTAssertEqual(plan.tripCorrection, 19.0 / 14.0, accuracy: 0.001)
        // From 45 % with 27.5 km to go, the rest now costs more than the 10 % the plan alone says.
        XCTAssertLessThan(plan.estimate(remainingKm: 27.5).percent, 45 - 27.5 / 2.75)
    }

    func testAChargeOnTheWayIsNotMistakenForADriveThatUsedLess() {
        var plan = TripPlan(name: "Flensborg", latitude: 54.8, longitude: 9.4, startedAt: Date(), kmPerPercent: 2.75, averageKmh: 50,
                            anchorSoc: 15, anchorAt: Date(timeIntervalSinceNow: -3600))
        plan.drivenKm = 20
        plan.carReported(stateOfCharge: 80, rangeKm: 220, at: Date())  // charged on the way
        XCTAssertEqual(plan.tripCorrection, 1, accuracy: 0.001)
        XCTAssertEqual(plan.charged, true)
        XCTAssertEqual(plan.anchorSoc, 80)
    }

    func testALowLevelFreezesTheMeasureAndWidensTheBand() {
        var plan = TripPlan(name: "Hjem", latitude: 55, longitude: 9, startedAt: Date(), kmPerPercent: 2.75, averageKmh: 50,
                            anchorSoc: 30, anchorAt: Date(timeIntervalSinceNow: -600))
        plan.carReported(stateOfCharge: 12, rangeKm: 20, at: Date())  // the car's range turns cautious at a low level
        XCTAssertEqual(plan.kmPerPercent, 2.75, accuracy: 0.001)
        let low = ArrivalEstimate.estimate(stateOfCharge: 12, kmPerPercent: 2.75, weightedKm: 10, aheadFactor: 1, correction: 1)
        let high = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, weightedKm: 10, aheadFactor: 1, correction: 1)
        XCTAssertGreaterThan(low.high - low.low, high.high - high.low)
        // And measuring more of the trip narrows it again.
        let measured = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, weightedKm: 100, aheadFactor: 1, correction: 1, evidence: 30)
        let unmeasured = ArrivalEstimate.estimate(stateOfCharge: 60, kmPerPercent: 2.75, weightedKm: 100, aheadFactor: 1, correction: 1)
        XCTAssertLessThan(measured.high - measured.low, unmeasured.high - unmeasured.low)
    }

    func testAMiddleLevelUsesTheBestFullChargeRatherThanTheCautiousRange() {
        XCTAssertEqual(ArrivalEstimate.kmPerPercent(stateOfCharge: 12, rangeKm: 20, bestFullRangeKm: 280)!, 2.52, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.kmPerPercent(stateOfCharge: 12, rangeKm: 30, bestFullRangeKm: nil)!, 2.5, accuracy: 0.001)
    }
}


@MainActor
final class UnlockTests: XCTestCase {
    /// 1.0 and 1.1 (builds 1–4) were sold as paid apps; 1.2 starts at build 10. The sandbox says "1.0".
    func testPaidAppBuildsKeepEverything() {
        XCTAssertTrue(Unlock.boughtAsPaidApp(originalAppVersion: "1"))
        XCTAssertTrue(Unlock.boughtAsPaidApp(originalAppVersion: "4"))
        XCTAssertTrue(Unlock.boughtAsPaidApp(originalAppVersion: "9"))
        XCTAssertFalse(Unlock.boughtAsPaidApp(originalAppVersion: "10"))
        XCTAssertFalse(Unlock.boughtAsPaidApp(originalAppVersion: "1.0"))
        XCTAssertFalse(Unlock.boughtAsPaidApp(originalAppVersion: ""))
    }

    func testOnlyTheTwoSubscriptionsCountAsSubscriptions() {
        XCTAssertTrue(Unlock.isSubscription(productID: Unlock.monthlyID))
        XCTAssertTrue(Unlock.isSubscription(productID: Unlock.yearlyID))
        XCTAssertFalse(Unlock.isSubscription(productID: Unlock.productID), "the lifetime unlock is not a subscription")
        XCTAssertFalse(Unlock.isSubscription(productID: "dk.koster.varme.other"))
    }

    func testTheFreeDaysLastFourteenDays() {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        func left(afterDays days: Double) -> Int { Unlock.trialDaysLeft(start: start, now: start.addingTimeInterval(days * 86_400)) }
        XCTAssertEqual(Unlock.trialDays, 14)
        XCTAssertEqual(left(afterDays: 0), 14)
        XCTAssertEqual(left(afterDays: 1), 13)
        XCTAssertEqual(left(afterDays: 13.5), 1)
        XCTAssertEqual(left(afterDays: 14), 0, "the fifteenth day is paid")
        XCTAssertEqual(left(afterDays: 40), 0)
        XCTAssertEqual(left(afterDays: -1), 14, "a clock set back gives no more than 14 days")
    }

    func testTheReminderComesTwoDaysBeforeTheEnd() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Copenhagen")!
        let start = calendar.date(from: DateComponents(year: 2026, month: 12, day: 14, hour: 10))!
        let reminder = Unlock.trialReminderDate(start: start, calendar: calendar)!
        let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: reminder)
        XCTAssertEqual([parts.year, parts.month, parts.day, parts.hour, parts.minute], [2026, 12, 26, 18, 0])
        XCTAssertEqual(Unlock.trialDaysLeft(start: start, now: reminder), 2, "two days are left when it arrives")
    }

    func testYearlySaving() {
        XCTAssertEqual(Unlock.yearlySavingPercent(monthly: 19, yearly: 149), 35)
        XCTAssertNil(Unlock.yearlySavingPercent(monthly: 19, yearly: 228), "twelve months at the monthly price is no saving")
        XCTAssertNil(Unlock.yearlySavingPercent(monthly: 19, yearly: 300))
        XCTAssertNil(Unlock.yearlySavingPercent(monthly: 0, yearly: 149))
    }

    func testStoppingAndReadingStayFree() {
        XCTAssertEqual(Unlock.freeCommands, [.preconditionOff, .deepRefresh, .locate])
        XCTAssertFalse(Unlock.freeCommands.contains(.preconditionOn))
        XCTAssertFalse(Unlock.freeCommands.contains(.unlock))
    }
}

final class TripLearningTests: XCTestCase {
    func testAFirstTripMovesMostOfTheWay() {
        // Klar worked out 20 %, the car used 23 %: the correction moves 60 % of the way to 1.15.
        XCTAssertEqual(TripLearning.updated(correction: 1, trips: 0, predictedUsed: 20, actualUsed: 23)!, 1.09, accuracy: 0.001)
    }

    func testLaterTripsMoveLess() {
        XCTAssertEqual(TripLearning.updated(correction: 1.1, trips: 6, predictedUsed: 20, actualUsed: 20)!, 1.075, accuracy: 0.001)
    }

    func testShortTripsAndOddReadingsTeachNothingWild() {
        XCTAssertNil(TripLearning.updated(correction: 1, trips: 0, predictedUsed: 3, actualUsed: 5))
        XCTAssertNil(TripLearning.updated(correction: 1, trips: 0, predictedUsed: 10, actualUsed: -2))
        // Ten times what was expected is capped, and so is the correction.
        XCTAssertEqual(TripLearning.updated(correction: 1.35, trips: 0, predictedUsed: 10, actualUsed: 100)!, 1.4, accuracy: 0.001)
    }
}

final class TripWeightingTests: XCTestCase {
    func testMotorwayStretchesCostMoreThanTownOnes() {
        var plan = TripPlan(name: "Odense", latitude: 55.4, longitude: 10.4, startedAt: Date(), kmPerPercent: 2.5, averageKmh: 50,
                            anchorSoc: 80, anchorAt: Date())
        plan.drivenWeightedKm = 0
        plan.anchorDrivenWeightedKm = 0
        plan.correction = 1
        plan.drove(km: 10, kmh: 40)    // 10 km in town: 4 %
        plan.drove(km: 10, kmh: 120)   // 10 km of motorway: 1.5 × 4 = 6 %
        plan.aheadAverageKmh = 50
        XCTAssertEqual(plan.estimate(remainingKm: 0).percent, 80 - 4 - 6, accuracy: 0.001)
        XCTAssertEqual(plan.drivenKm, 20, accuracy: 0.001)
    }

    func testTheLearnedCorrectionScalesTheEstimate() {
        var plan = TripPlan(name: "Odense", latitude: 55.4, longitude: 10.4, startedAt: Date(), kmPerPercent: 2.5, averageKmh: 50,
                            anchorSoc: 80, anchorAt: Date())
        plan.correction = 1.1
        plan.aheadAverageKmh = 50
        // 50 km at town speed is 20 %, and this car has used 10 % more than that before.
        XCTAssertEqual(plan.estimate(remainingKm: 50).percent, 80 - 22, accuracy: 0.001)
        // And 5 °C outside costs 16 % more again.
        plan.temperatureFactor = 1.16
        XCTAssertEqual(plan.estimate(remainingKm: 50).percent, 80 - 22 * 1.16, accuracy: 0.001)
    }
}

import MapKit

final class RouteLineTests: XCTestCase {
    /// A straight east-west road in Silkeborg, about 1.2 km long.
    private let line = [CLLocationCoordinate2D(latitude: 56.17, longitude: 9.54),
                        CLLocationCoordinate2D(latitude: 56.17, longitude: 9.56)].map(MKMapPoint.init)

    @MainActor func testOnTheRoadIsNearTheLine() throws {
        let off = try XCTUnwrap(TripTracker.distance(from: .init(latitude: 56.17, longitude: 9.55), toLine: line))
        XCTAssertLessThan(off, 1)
    }

    @MainActor func testAStreetAwayIsOffTheLine() throws {
        // 0.001° of latitude is about 111 m.
        let off = try XCTUnwrap(TripTracker.distance(from: .init(latitude: 56.171, longitude: 9.55), toLine: line))
        XCTAssertEqual(off, 111, accuracy: 3)
    }

    @MainActor func testPastTheEndCountsFromTheEnd() throws {
        let off = try XCTUnwrap(TripTracker.distance(from: .init(latitude: 56.17, longitude: 9.5636), toLine: line))
        XCTAssertEqual(off, 223, accuracy: 5)  // 0.0036° of longitude at 56° N
    }

    @MainActor func testNoLineNoAnswer() {
        XCTAssertNil(TripTracker.distance(from: .init(latitude: 56.17, longitude: 9.55), toLine: []))
    }
}

final class ShortTripTests: XCTestCase {
    func testAColdStartCostsSomething() {
        XCTAssertEqual(ArrivalEstimate.startCost(celsius: 15), 0)
        XCTAssertEqual(ArrivalEstimate.startCost(celsius: 1), 1.08, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.startCost(celsius: -20), 2.5)
        XCTAssertEqual(ArrivalEstimate.startCost(celsius: nil), 0)
    }

    /// 27 Nov 2026: 4.3 km at 1 °C from 100 %, 2.6 km a percent; the car then said 96.
    func testTheSchoolRunAtOneDegree() {
        let e = ArrivalEstimate.estimate(stateOfCharge: 100, kmPerPercent: 2.6, distanceKm: 4.3, factor: 1,
                                         correction: ArrivalEstimate.temperatureFactor(celsius: 1),
                                         startCost: ArrivalEstimate.startCost(celsius: 1))
        XCTAssertEqual(e.rounded.arrival, 97)  // was 98 without the start
    }

    func testOnceTheCarReportsTheStartIsInItsLevel() {
        var plan = TripPlan(name: "X", latitude: 0, longitude: 0, startedAt: Date(), kmPerPercent: 2.5, averageKmh: 40,
                            anchorSoc: 90, anchorAt: Date().addingTimeInterval(-600))
        plan.startCost = 1
        XCTAssertEqual(plan.estimate(remainingKm: 5).percent, 87, accuracy: 0.001)
        plan.carReported(stateOfCharge: 89, rangeKm: nil, at: Date().addingTimeInterval(60))
        XCTAssertEqual(plan.estimate(remainingKm: 5).percent, 87, accuracy: 0.001)  // 89 − 2, no start on top
    }

    func testShortTripsAddUpBeforeTheyTeach() {
        let keys = ["trip.correction", "trip.learnedTrips", "trip.pendingLearning", "trip.poolPredicted", "trip.poolActual"]
        let saved = keys.map { UserDefaults.standard.object(forKey: $0) }
        defer { for (k, v) in zip(keys, saved) { UserDefaults.standard.set(v, forKey: k) } }
        keys.forEach { UserDefaults.standard.removeObject(forKey: $0) }

        let arrived = Date()
        // Two trips each predicted 2 %, each used 3 % (after the start's 0.5).
        TripLearning.pending = .init(startSoc: 90, startedAt: arrived, predictedUsed: 2, arrivedAt: arrived, startCost: 0.5)
        TripLearning.carReported(stateOfCharge: 86.5, isCharging: false, at: arrived.addingTimeInterval(60))
        XCTAssertEqual(TripLearning.correction, 1)  // not yet: 2 % is mostly rounding
        TripLearning.pending = .init(startSoc: 86.5, startedAt: arrived, predictedUsed: 2, arrivedAt: arrived, startCost: 0.5)
        TripLearning.carReported(stateOfCharge: 83, isCharging: false, at: arrived.addingTimeInterval(120))
        XCTAssertEqual(TripLearning.correction, 1.3, accuracy: 0.001)  // 1 + (6/4 − 1) × 0.6
        XCTAssertEqual(TripLearning.learnedTrips, 1)
    }
}

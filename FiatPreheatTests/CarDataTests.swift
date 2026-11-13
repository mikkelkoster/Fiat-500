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
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 80), 1.175, accuracy: 0.001)
        XCTAssertEqual(ArrivalEstimate.speedFactor(averageKmh: 130), 1.35, accuracy: 0.001)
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
        // The car now says 45 % with 117 km: 2.6 km a percent, from 45 % with 27.5 km to go.
        plan.carReported(stateOfCharge: 45, rangeKm: 117, at: Date())
        XCTAssertEqual(plan.kmPerPercent, 2.6, accuracy: 0.001)
        XCTAssertEqual(plan.estimate(remainingKm: 27.5).percent, 45 - 27.5 / 2.6, accuracy: 0.001)
        // An older report than the one counted from changes nothing.
        plan.carReported(stateOfCharge: 70, rangeKm: 200, at: Date(timeIntervalSinceNow: -3600))
        XCTAssertEqual(plan.anchorSoc, 45)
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

    func testStoppingAndReadingStayFree() {
        XCTAssertEqual(Unlock.freeCommands, [.preconditionOff, .deepRefresh, .locate])
        XCTAssertFalse(Unlock.freeCommands.contains(.preconditionOn))
        XCTAssertFalse(Unlock.freeCommands.contains(.unlock))
    }
}

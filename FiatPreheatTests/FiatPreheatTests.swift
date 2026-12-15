import XCTest
@testable import FiatPreheat

final class SigV4Tests: XCTestCase {
    /// AWS SigV4 test suite, "get-vanilla".
    func testMatchesAWSReferenceVector() {
        let header = SigV4.authorizationHeader(
            method: "GET",
            path: "/",
            query: "",
            headers: ["host": "example.amazonaws.com", "x-amz-date": "20150830T123600Z"],
            payloadHash: SigV4.sha256Hex(Data()),
            accessKeyId: "AKIDEXAMPLE",
            secretKey: "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            region: "us-east-1",
            service: "service",
            amzDate: "20150830T123600Z",
            dateStamp: "20150830"
        )
        XCTAssertEqual(
            header,
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
                + "SignedHeaders=host;x-amz-date, "
                + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31"
        )
    }

    func testSignKeepsTrailingSlashAndSignsSecurityToken() {
        var request = URLRequest(url: URL(string: "https://channels.sdpr-01.fcagcv.com/v3/accounts/abc/vehicles/VIN/status/")!)
        let credentials = AWSCredentials(accessKeyId: "AK", secretKey: "SK", sessionToken: "TOKEN", expiration: .distantFuture)
        SigV4.sign(&request, credentials: credentials, region: "eu-west-1")

        XCTAssertEqual(request.value(forHTTPHeaderField: "x-amz-security-token"), "TOKEN")
        let auth = try! XCTUnwrap(request.value(forHTTPHeaderField: "Authorization"))
        XCTAssertTrue(auth.contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"))
        XCTAssertTrue(auth.contains("/eu-west-1/execute-api/aws4_request"))
    }
}

final class ScheduleTests: XCTestCase {
    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Copenhagen")!
        return calendar
    }()

    func testStartIsLeadMinutesBeforeReadyTime() {
        let schedule = PreheatSchedule(readyHour: 7, readyMinute: 30, leadMinutes: 20)
        XCTAssertEqual(schedule.start.hour, 7)
        XCTAssertEqual(schedule.start.minute, 10)
    }

    func testStartCrossingMidnightMovesToPreviousDay() {
        let schedule = PreheatSchedule(readyHour: 0, readyMinute: 10, leadMinutes: 20, weekdays: [2])
        XCTAssertEqual(schedule.start.hour, 23)
        XCTAssertEqual(schedule.start.minute, 50)
        XCTAssertEqual(schedule.startWeekday(forReadyWeekday: 2), 1)
        XCTAssertEqual(schedule.startWeekday(forReadyWeekday: 1), 7)
    }

    func testUpcomingStartsSkipsUnselectedDays() {
        // Friday 3 Oct 2025, 12:00 Copenhagen.
        let friday = calendar.date(from: DateComponents(year: 2025, month: 10, day: 3, hour: 12))!
        let schedule = PreheatSchedule(readyHour: 7, readyMinute: 30, leadMinutes: 20, weekdays: [2, 3, 4, 5, 6])
        let next = schedule.upcomingStarts(after: friday, calendar: calendar).first!
        XCTAssertEqual(calendar.dateComponents([.weekday, .hour, .minute], from: next),
                       DateComponents(hour: 7, minute: 10, weekday: 2))
    }

    func testDisabledScheduleHasNoStarts() {
        let schedule = PreheatSchedule(isEnabled: false)
        XCTAssertTrue(schedule.upcomingStarts(after: .now).isEmpty)
    }

    func testOperationStatusParsing() {
        XCTAssertEqual(UconnectClient.parseResult("SUCCESS"), .succeeded)
        XCTAssertEqual(UconnectClient.parseResult("failure"), .failed)
        XCTAssertNil(UconnectClient.parseResult("pending"))
        XCTAssertNil(UconnectClient.parseResult("IN_PROGRESS"))
        XCTAssertEqual(UconnectClient.parseResult("FAILURE_LOW_BATTERY"), .failed)
        XCTAssertEqual(UconnectClient.parseResult("NOT_EXECUTED"), .failed)
    }
}

final class RemoteTests: XCTestCase {
    func testCommandsGoWherePyUconnectSendsThem() {
        XCTAssertEqual(RemoteCommand.lock.endpoint, .init(command: "RDL", version: "v1", path: "remote"))
        XCTAssertEqual(RemoteCommand.trunkUnlock.endpoint, .init(command: "ROTRUNKUNLOCK", version: "v2", path: "remote"))
        XCTAssertEqual(RemoteCommand.trunkLock.endpoint, .init(command: "ROTRUNKLOCK", version: "v2", path: "remote"))
        XCTAssertEqual(RemoteCommand.liftgateUnlock.endpoint, .init(command: "ROLIFTGATEUNLOCK", version: "v2", path: "remote"))
        XCTAssertEqual(RemoteCommand.liftgateUnlock.fallback, .init(command: "ROLIFTGATEUNLOCK", version: "v1", path: "remote"))
        XCTAssertEqual(RemoteCommand.hornLights.endpoint, .init(command: "HBLF", version: "v1", path: "remote"))
        XCTAssertEqual(RemoteCommand.chargeNow.endpoint, .init(command: "CNOW", version: "v1", path: "ev/chargenow"))
        XCTAssertEqual(RemoteCommand.chargeNow.fallback, .init(command: "START_CHARGE", version: "v4", path: "ev/chargenow"))
        // Not py-uconnect's DEEPREFRESH2: the v2 endpoint answered 400 "must be DEEPREFRESH".
        XCTAssertEqual(RemoteCommand.deepRefresh.fallback, .init(command: "DEEPREFRESH", version: "v2", path: "ev"))
        XCTAssertEqual(RemoteCommand.locate.endpoint, .init(command: "VF", version: "v1", path: "location/"))
        XCTAssertNil(RemoteCommand.preconditionOn.fallback)
    }

    func testLocationParsesStringsAndMilliseconds() throws {
        let location = try XCTUnwrap(CarLocation(json: [
            "latitude": "55.6805", "longitude": 12.5853, "timeStamp": 1_760_000_000_000, "isLocationApprox": true,
        ]))
        XCTAssertEqual(location.latitude, 55.6805, accuracy: 0.0001)
        XCTAssertEqual(location.longitude, 12.5853, accuracy: 0.0001)
        XCTAssertEqual(location.updatedAt, Date(timeIntervalSince1970: 1_760_000_000))
        XCTAssertTrue(location.isApproximate)
        XCTAssertNil(CarLocation(json: ["latitude": 0, "longitude": 0]))
    }

    func testDoorsAreLockedOnlyWhenEveryDoorIs() {
        var status = VehicleStatus(updatedAt: .now)
        status.applyRemoteStatus(["doors": ["driver": ["status": "LOCKED"], "passenger": ["status": "LOCKED"]],
                                  "trunk": ["status": "UNLOCKED"]])
        XCTAssertEqual(status.isLocked, true)
        XCTAssertEqual(status.isTrunkLocked, false)
        status.applyRemoteStatus(["doors": ["driver": ["status": "LOCKED"], "passenger": ["status": "UNLOCKED"]]])
        XCTAssertEqual(status.isLocked, false)
    }

    func testMissingSubscriptionSaysSo() {
        let error = UconnectError.requestFailed(400, #"{"name":"SERVICE_NOT_SUPPORTED"}"#)
        XCTAssertTrue(error.localizedDescription.contains("My Remote"))
    }
}

final class OneOffAndCarTimerTests: XCTestCase {
    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Copenhagen")!
        return calendar
    }()

    /// The 500e's unused slot, as its status reports it.
    private let emptySlot: [String: Any] = [
        "cabinPriority": false, "chargeToFull": false, "enableScheduleType": false, "endTime": "00:00",
        "repeatSchedule": true, "scheduleType": "CHARGE", "startTime": "00:00",
        "scheduledDays": ["monday": false, "tuesday": false, "wednesday": false, "thursday": false,
                          "friday": false, "saturday": false, "sunday": false],
    ]

    private func climateSlot(_ end: String) -> [String: Any] {
        var slot = emptySlot
        slot["scheduleType"] = "CLIMATE"; slot["endTime"] = end; slot["enableScheduleType"] = true
        slot["scheduledDays"] = ["monday": true, "tuesday": true, "wednesday": true, "thursday": true,
                                 "friday": true, "saturday": true, "sunday": true]
        return slot
    }

    func testSwitchingOffClearsKlarsSlotAndKeepsItUntilTheCarShowsItOff() {
        let schedule = PreheatSchedule(readyHour: 9, readyMinute: 30)
        let read = [climateSlot("09:30"), emptySlot, emptySlot]
        // Switched off: nothing active, but slot 0 is still Klar's and on in the car.
        let plan = CarTimerSlot.plan(slots: read, active: [], mapping: [schedule.id: 0], owned: [0], calendar: calendar)
        XCTAssertEqual(plan.slots[0]["enableScheduleType"] as? Bool, false)
        XCTAssertTrue(plan.mapping.isEmpty)
        XCTAssertEqual(plan.releasing, [0], "kept as Klar's until the car reports it off")

        // The car missed the clear: the next pass, with the mapping gone, still clears it.
        let again = CarTimerSlot.plan(slots: read, active: [], mapping: [:], owned: [0], calendar: calendar)
        XCTAssertEqual(again.slots[0]["enableScheduleType"] as? Bool, false)
        XCTAssertEqual(again.releasing, [0])

        // Once the car shows it off, there's nothing left to hand back.
        let done = CarTimerSlot.plan(slots: [emptySlot, emptySlot, emptySlot], active: [], mapping: [:], owned: [0], calendar: calendar)
        XCTAssertTrue(done.releasing.isEmpty)
        XCTAssertTrue(zip(done.slots, [emptySlot, emptySlot, emptySlot]).allSatisfy { CarTimerSlot.same($0, $1) })
    }

    func testTurningOffATimerKlarDidntSet() {
        // The 09:30 every-day timer left in the car on 7 Nov, which Klar no longer counted as its own.
        let stray = climateSlot("09:30")
        XCTAssertEqual(CarTimerSlot.info(stray, slot: 0), CarTimerSlot.Info(slot: 0, title: "Climate ready by 09:30", days: "Every day"))
        XCTAssertNil(CarTimerSlot.info(emptySlot, slot: 1))
        let plan = CarTimerSlot.plan(slots: [stray, emptySlot, emptySlot], active: [], mapping: [:], owned: [0], calendar: calendar)
        XCTAssertEqual(plan.slots[0]["enableScheduleType"] as? Bool, false)
        XCTAssertEqual(plan.slots[0]["cabinPriority"] as? Bool, false)
    }

    func testOwnersTimerIsNeverTouched() {
        let schedule = PreheatSchedule(readyHour: 7, readyMinute: 0)
        let owners = climateSlot("06:15")
        let plan = CarTimerSlot.plan(slots: [owners, emptySlot, emptySlot], active: [schedule], mapping: [:], owned: [], calendar: calendar)
        XCTAssertTrue(CarTimerSlot.same(plan.slots[0], owners))
        XCTAssertEqual(plan.mapping[schedule.id], 1)
        XCTAssertTrue(plan.releasing.isEmpty)
    }

    func testOneOffRunsOnceOnItsDay() {
        // Friday 6 Nov 2026, 12:00; ready by 18:00 the same day.
        let noon = calendar.date(from: DateComponents(year: 2026, month: 11, day: 6, hour: 12))!
        let schedule = PreheatSchedule(readyHour: 18, readyMinute: 0, leadMinutes: 20, onceOn: calendar.startOfDay(for: noon))
        let starts = schedule.upcomingStarts(after: noon, calendar: calendar)
        XCTAssertEqual(starts.count, 1)
        XCTAssertEqual(calendar.dateComponents([.day, .hour, .minute], from: starts[0]), DateComponents(day: 6, hour: 17, minute: 40))
        XCTAssertFalse(schedule.hasPassed(noon, calendar: calendar))
        XCTAssertTrue(schedule.hasPassed(noon.addingTimeInterval(7 * 3600), calendar: calendar))
        XCTAssertTrue(schedule.upcomingStarts(after: noon.addingTimeInterval(7 * 3600), calendar: calendar).isEmpty)
        XCTAssertEqual(schedule.carWeekdays(calendar: calendar), [6], "Friday")
    }

    func testOneOffIsWrittenAsNonRepeatingReadyByTimer() {
        let friday = calendar.date(from: DateComponents(year: 2026, month: 11, day: 6))!
        let schedule = PreheatSchedule(readyHour: 18, readyMinute: 0, onceOn: friday)
        let slot = CarTimerSlot.climate(for: schedule, like: emptySlot, calendar: calendar)
        XCTAssertEqual(slot["scheduleType"] as? String, "CLIMATE")
        XCTAssertEqual(slot["endTime"] as? String, "18:00", "the 500e keeps only the ready-by time")
        XCTAssertEqual(slot["enableScheduleType"] as? Bool, true)
        XCTAssertEqual(slot["repeatSchedule"] as? Bool, false)
        XCTAssertEqual(slot["cabinPriority"] as? Bool, true)
        let days = slot["scheduledDays"] as? [String: Bool]
        XCTAssertEqual(days?.filter(\.value).map(\.key), ["friday"])
    }

    func testRepeatingScheduleKeepsItsDays() {
        let schedule = PreheatSchedule(readyHour: 7, readyMinute: 30, weekdays: [2, 3, 4, 5, 6])
        let slot = CarTimerSlot.climate(for: schedule, like: emptySlot)
        XCTAssertEqual(slot["repeatSchedule"] as? Bool, true)
        XCTAssertEqual(Set((slot["scheduledDays"] as? [String: Bool])?.filter(\.value).map(\.key) ?? []),
                       ["monday", "tuesday", "wednesday", "thursday", "friday"])
    }

    func testSameIgnoresTheStartTimeTheCarRewrites() {
        let schedule = PreheatSchedule(readyHour: 14, readyMinute: 45, weekdays: [6])
        var written = CarTimerSlot.climate(for: schedule, like: emptySlot)
        XCTAssertFalse(CarTimerSlot.same(written, emptySlot))
        written["startTime"] = "00:00"
        XCTAssertTrue(CarTimerSlot.same(written, CarTimerSlot.climate(for: schedule, like: emptySlot)))
        XCTAssertTrue(CarTimerSlot.same(CarTimerSlot.empty(like: written), emptySlot), "handing a slot back leaves it as the car had it")
    }

    func testScheduleServiceFromServicesOrStatus() {
        XCTAssertEqual(ScheduleService.of(services: ["RDL", "CPPLUS"], evInfo: nil)?.version, "v2")
        XCTAssertEqual(ScheduleService.of(services: ["CPPLUSBEV", "CPPLUS"], evInfo: nil)?.field, "chargeSchedulesV3")
        XCTAssertEqual(ScheduleService.of(services: [], evInfo: ["schedules": [emptySlot]])?.command, "CPPLUS")
        XCTAssertNil(ScheduleService.of(services: [], evInfo: ["chargeSchedules": []]))
    }

    func testOldSchedulesWithoutOnceStillLoad() throws {
        let json = #"[{"id":"7C5B6A3E-1D6B-4D4B-9B57-2E6C1A0F4A11","readyHour":7,"readyMinute":30,"leadMinutes":20,"weekdays":[2,3],"isEnabled":true,"onlyWhenPluggedIn":true}]"#
        let schedules = try JSONDecoder().decode([PreheatSchedule].self, from: Data(json.utf8))
        XCTAssertFalse(schedules[0].isOnce)
    }
}

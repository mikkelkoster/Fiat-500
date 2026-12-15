import ActivityKit
import Foundation
import CoreLocation
import WeatherKit
import Observation
import SwiftUI
import WidgetKit

/// App state shared by the UI, App Intents (Siri/Shortcuts), notification actions and
/// background refresh — one instance so they all see the same car and command state.
@MainActor
@Observable
final class CarModel {
    static let shared = CarModel()

    enum CommandState: Equatable {
        case idle
        case sending(RemoteCommand)
        case waitingForCar(RemoteCommand)
        case done(RemoteCommand, OperationResult, Date)
        case failed(String)
    }

    /// Whether the car offers a command and whether the account has it switched on.
    enum Availability { case available, needsSubscription, unsupported }

    /// What a car is called until it is named.
    static let defaultCarName = String(localized: "My car")

    private(set) var hasAccount = false
    private(set) var vehicles: [Vehicle] = []
    private(set) var status: VehicleStatus?
    private(set) var commandState: CommandState = .idle
    /// Bumped per command, so a wait that was overtaken by a newer command (Stop while starting) stays quiet.
    private var commandID = 0
    private var pendingWait: Task<OperationResult, Never>?
    private(set) var lastPreheatStart: Date?
    private(set) var statusError: String?
    private(set) var location: CarLocation?
    private(set) var locationError: String?

    var selectedVIN: String? {
        didSet {
            defaults.set(selectedVIN, forKey: Keys.vin)
            if oldValue != selectedVIN { loadCarSettings() }
        }
    }
    // Name, plate and colour belong to the car, so each car on the account keeps its own.
    var plate: String {
        didSet { defaults.set(plate, forKey: carKey(Keys.plate)) }
    }
    var carName: String {
        didSet { defaults.set(carName, forKey: carKey(Keys.carName)) }
    }
    /// The longest range a full charge has given this car, learned from status reads, so the range
    /// gauge can show this charge against the car's best (cold weather shortens the arc).
    var bestFullRangeKm: Double? {
        get { selectedVIN.flatMap { defaults.object(forKey: "bestFullRange.\($0)") as? Double } }
        set { if let vin = selectedVIN { defaults.set(newValue, forKey: "bestFullRange.\(vin)") } }
    }

    /// Range left in km, from the status in whatever unit Fiat sent.
    var rangeKm: Double? {
        // The battery's range where there is one; otherwise the tank's.
        if var km = status?.range {
            if status?.rangeUnit?.lowercased().hasPrefix("mi") == true { km *= 1.609 }
            return km
        }
        guard var km = status?.fuelRange else { return nil }
        if status?.fuelRangeUnit?.lowercased().hasPrefix("mi") == true { km *= 1.609 }
        return km
    }

    /// Range as a share of the best full-charge range seen; falls back to the battery level.
    var rangeFraction: Double {
        guard let km = rangeKm, let soc = status?.stateOfCharge, soc > 0 else {
            return (status?.stateOfCharge ?? status?.fuelLevel ?? 0) / 100
        }
        let full = max(bestFullRangeKm ?? 0, km * 100 / soc)
        return full > 0 ? min(1, km / full) : soc / 100
    }
    var ownerName: String? {
        didSet { defaults.set(ownerName, forKey: Keys.ownerName) }
    }
    var useMiles: Bool {
        didSet { defaults.set(useMiles, forKey: Keys.useMiles) }
    }
    private(set) var onboarded: Bool {
        didSet { defaults.set(onboarded, forKey: Keys.onboarded) }
    }
    var schedules: [PreheatSchedule] {
        didSet {
            // The sample car's schedules are pretend: nothing saved, nothing scheduled.
            guard !Demo.isActive else { return }
            defaults.set(try? JSONEncoder().encode(schedules), forKey: Keys.schedules)
            rescheduleReminders()
        }
    }

    /// Schedules the car keeps in its own timers; the rest fall back to a reminder to tap.
    private(set) var schedulesInCar: Set<PreheatSchedule.ID> = [] {
        didSet { if schedulesInCar != oldValue { rescheduleReminders() } }
    }

    enum CarTimerSync: Equatable {
        case idle, saving, saved
        /// The car has no timers Klar can use.
        case unsupported
        case failed(String)
    }
    private(set) var carTimerSync: CarTimerSync = .idle

    /// Whether this car keeps Klar's schedules itself, as of the last time Klar looked.
    var carKeepsTimers: Bool {
        Demo.isActive || (selectedVIN.map { defaults.bool(forKey: "carKeepsTimers.\($0)") } ?? false)
    }

    private func rescheduleReminders() {
        guard !Demo.isActive else { return }
        ScheduleCoordinator.shared.reschedule(schedules.filter { !schedulesInCar.contains($0.id) })
    }

    /// The 500e stops preconditioning on its own; treat it as running for this long.
    static let assumedPreheatDuration: TimeInterval = CarSnapshot.climateDuration

    var isPreheating: Bool {
        guard let lastPreheatStart else { return false }
        return Date().timeIntervalSince(lastPreheatStart) < Self.assumedPreheatDuration
    }

    var preheatMinutesLeft: Int {
        guard let lastPreheatStart else { return 0 }
        return max(0, Int((Self.assumedPreheatDuration - Date().timeIntervalSince(lastPreheatStart)) / 60))
    }


    var isBusy: Bool {
        switch commandState {
        case .sending, .waitingForCar: true
        default: false
        }
    }

    var vehicle: Vehicle? { vehicles.first { $0.vin == selectedVIN } }

    /// The schedule that runs next and when the car will be warm, for the home screen and widgets.
    var nextSchedule: (schedule: PreheatSchedule, ready: Date)? {
        schedules.compactMap { s in
            s.upcomingStarts(after: Date()).first.map { (s, $0.addingTimeInterval(TimeInterval(s.leadMinutes * 60))) }
        }
        .min { $0.1 < $1.1 }
    }

    /// From the car's service list. A car that lists nothing gets every command, so an older or
    /// different account isn't locked out by a list it doesn't send.
    private func lists(_ command: RemoteCommand) -> Bool { vehicle?.services.contains(command.rawValue) == true }

    /// Boot or liftgate, whichever the car lists (boot when it lists neither, or nothing at all).
    var bootUnlockCommand: RemoteCommand {
        !lists(.trunkUnlock) && lists(.liftgateUnlock) ? .liftgateUnlock : .trunkUnlock
    }

    /// What locks the boot again: its own command where the car lists it, else locking the car.
    var bootLockCommand: RemoteCommand {
        if bootUnlockCommand == .liftgateUnlock { return lists(.liftgateLock) ? .liftgateLock : .lock }
        return lists(.trunkLock) ? .trunkLock : .lock
    }

    /// Lights alone where the car offers it; horn and lights where that's all it offers.
    var findCommand: RemoteCommand {
        !lists(.lights) && lists(.hornLights) ? .hornLights : .lights
    }

    func availability(of command: RemoteCommand) -> Availability {
        guard let vehicle, !vehicle.services.isEmpty || !vehicle.disabledServices.isEmpty else { return .available }
        if vehicle.services.contains(command.rawValue) { return .available }
        if vehicle.disabledServices.contains(command.rawValue) { return .needsSubscription }
        return .unsupported
    }

    private let client = UconnectClient()
    private let defaults = UserDefaults.standard

    private enum Keys {
        static let vin = "selectedVIN"
        static let vehicles = "vehicles"
        static let plate = "plate"
        static let carName = "carName"
        static let carColor = "carColor"
        static let ownerName = "ownerName"
        static let useMiles = "useMiles"
        static let onboarded = "onboarded"
        static let schedules = "schedules"
        static let lastPreheat = "lastPreheatStart"
    }

    private func carKey(_ base: String) -> String {
        selectedVIN.map { "\(base).\($0)" } ?? base
    }

    /// The selected car's name, plate and colour; a car seen for the first time takes its
    /// nickname or model.
    private func loadCarSettings() {
        plate = defaults.string(forKey: carKey(Keys.plate)) ?? ""
        carName = defaults.string(forKey: carKey(Keys.carName)) ?? vehicle.map { $0.nickname ?? $0.model ?? Self.defaultCarName } ?? Self.defaultCarName
        location = nil
        status = Self.savedStatus(selectedVIN, defaults)
    }

    /// The last numbers read for a car, shown (with their time) until fresh ones arrive.
    private static func savedStatus(_ vin: String?, _ defaults: UserDefaults) -> VehicleStatus? {
        guard let vin, let data = defaults.data(forKey: "status.\(vin)") else { return nil }
        return try? JSONDecoder().decode(VehicleStatus.self, from: data)
    }

    private init() {
        let savedVIN = defaults.string(forKey: Keys.vin)
        // Last launch's car list: what the car can do is known before Fiat answers.
        vehicles = defaults.data(forKey: Keys.vehicles).flatMap { try? JSONDecoder().decode([Vehicle].self, from: $0) } ?? []
        selectedVIN = savedVIN
        // Settings saved before they were kept per car move to the selected car.
        if let vin = savedVIN {
            for key in [Keys.plate, Keys.carName, Keys.carColor] where defaults.object(forKey: "\(key).\(vin)") == nil {
                if let old = defaults.string(forKey: key) { defaults.set(old, forKey: "\(key).\(vin)") }
            }
        }
        plate = ""
        carName = Self.defaultCarName
        ownerName = defaults.string(forKey: Keys.ownerName)
        useMiles = defaults.bool(forKey: Keys.useMiles)
        onboarded = defaults.bool(forKey: Keys.onboarded)
        schedules = defaults.data(forKey: Keys.schedules)
            .flatMap { try? JSONDecoder().decode([PreheatSchedule].self, from: $0) } ?? []
        lastPreheatStart = defaults.object(forKey: Keys.lastPreheat) as? Date
        schedulesInCar = Set(slotMapping.keys)

        hasAccount = AccountStore.load() != nil
        plate = defaults.string(forKey: carKey(Keys.plate)) ?? ""
        carName = defaults.string(forKey: carKey(Keys.carName)) ?? Self.defaultCarName
        status = Self.savedStatus(selectedVIN, defaults)

        if Demo.isActive { loadSample() }
    }

    /// The made-up 500e, with its numbers, schedules and position.
    private func loadSample() {
        hasAccount = true
        onboarded = Demo.screen != "onboarding"
        vehicles = Demo.vehicles
        selectedVIN = Demo.vehicle.vin
        // The sample is no particular car; the screenshot demo keeps its 500e.
        plate = Demo.isSample ? "VARME" : "ED 35079"
        carName = UserDefaults.standard.string(forKey: "demoName") ?? (Demo.isSample ? String(localized: "Sample car") : "Fiat 500e")
        status = UserDefaults.standard.bool(forKey: "demoLoading") ? nil : Demo.status
        defaults.set(300.0, forKey: "bestFullRange.\(Demo.vehicle.vin)")
        schedules = Demo.schedules
        location = Demo.location
        lastPreheatStart = Demo.screen == "preheating" ? Date().addingTimeInterval(-6 * 60) : nil
    }

    /// "Try with a sample car": the whole app on pretend data, nothing sent anywhere.
    func startSampleCar() {
        defaults.set(true, forKey: Demo.sampleKey)
        loadSample()
        onboarded = true
    }

    // MARK: Account

    var account: UconnectAccount? { Demo.isActive ? Demo.account : AccountStore.load() }

    /// Signs in without asking where the car was sold: each brand keeps a separate account system
    /// for Europe, North America and Asia, so this tries the phone's likely region first and the
    /// others only if the account isn't there (a failed login). A region where the account exists
    /// but has no cars is kept as a fallback in case none has any. Other failures (no network)
    /// stop at once rather than being repeated in every region.
    func signIn(email: String, password: String, pin: String, brand: Brand) async throws {
        var firstFailure: Error?
        var emptyAccount: UconnectAccount?
        let regions = brand.regionsToTry()
        for region in regions {
            let account = UconnectAccount(email: email, password: password, pin: pin, brand: brand, region: region)
            await client.setAccount(account)
            do {
                let found = try await client.vehicles()
                if found.isEmpty, region != regions.last { emptyAccount = emptyAccount ?? account; continue }
                try await signIn(account, found: found)
                return
            } catch let error as UconnectError {
                guard case .loginFailed = error else { throw error }
                firstFailure = firstFailure ?? error
            }
        }
        if let emptyAccount {
            await client.setAccount(emptyAccount)
            try await signIn(emptyAccount, found: try await client.vehicles())
            return
        }
        throw firstFailure ?? UconnectError.loginFailed("no account")
    }

    /// Saves the account with the cars it found.
    private func signIn(_ account: UconnectAccount, found: [Vehicle]) async throws {
        AccountStore.save(account)
        hasAccount = true
        vehicles = found
        defaults.set(try? JSONEncoder().encode(found), forKey: Keys.vehicles)
        if selectedVIN == nil || !found.contains(where: { $0.vin == selectedVIN }) {
            selectedVIN = found.first?.vin
        }
        if ownerName == nil, let first = await client.ownerFirstName { ownerName = first }
        if carName == Self.defaultCarName || carName == "My car", let v = vehicle { carName = v.nickname ?? v.model ?? carName }
        if defaults.object(forKey: Keys.useMiles) == nil, account.region == .northAmerica { useMiles = true }
        await refreshStatus()
    }

    func finishOnboarding() {
        onboarded = true
    }

    func signOut() async {
        if Demo.isSample {
            // Back to the welcome screen with the owner's own things as they were.
            defaults.removeObject(forKey: Demo.sampleKey)
            hasAccount = false
            onboarded = false
            vehicles = []
            status = nil
            location = nil
            lastPreheatStart = nil
            selectedVIN = nil
            schedules = defaults.data(forKey: Keys.schedules).flatMap { try? JSONDecoder().decode([PreheatSchedule].self, from: $0) } ?? []
            return
        }
        AccountStore.delete()
        await client.setAccount(nil)
        hasAccount = false
        onboarded = false
        vehicles = []
        defaults.removeObject(forKey: Keys.vehicles)
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("status.") { defaults.removeObject(forKey: key) }
        status = nil
        location = nil
        selectedVIN = nil
    }

    // MARK: Status

    func refreshStatus() async {
        // Its own task: leaving the screen (or locking the phone) mid-read must not cancel it,
        // or the numbers stay old (seen as "cancelled" in the log at the start of trips).
        await Task { await self.readStatusNow() }.value
    }

    private func readStatusNow() async {
        guard hasAccount else { return }
        if Demo.isActive {
            status = Demo.status
            return
        }
        await client.setAccount(account)
        // Fiat can be slow, but not this slow: past 40 s it's stuck, and saying so beats waiting.
        let watchdog = Task { [weak self] in
            try await Task.sleep(for: .seconds(40))
            self?.statusError = String(localized: "Fiat didn't answer. Pull down to try again.")
        }
        defer { watchdog.cancel() }
        do {
            do {
                try await readStatus()
            } catch UconnectError.requestFailed(403, let body) where body.contains("INVALID_TOKEN") {
                // Fiat sometimes stops accepting a sign-in before it expires; start over once.
                Self.statusLog("status 403 INVALID_TOKEN, signing in again")
                await client.resetSignIn()
                try await readStatus()
            }
            statusError = nil
        } catch {
            statusError = error.localizedDescription
            Self.statusLog("status failed: \(error.localizedDescription.prefix(300))")
        }
        publishSnapshot()
    }

    private func readStatus() async throws {
        do {
            // Fetched every time: the service list changes when a brand subscription starts or ends.
            vehicles = try await client.vehicles()
            defaults.set(try? JSONEncoder().encode(vehicles), forKey: Keys.vehicles)
            if selectedVIN == nil || vehicle == nil { selectedVIN = vehicles.first?.vin }
            guard let vin = selectedVIN else { return }
            let fresh = applyingLockOverride(try await client.status(vin: vin).withoutGlitchedCharge(previous: status))
            status = fresh
            noteChargeReport(fresh)
            defaults.set(try? JSONEncoder().encode(fresh), forKey: "status.\(vin)")
            TripLearning.carReported(stateOfCharge: fresh.stateOfCharge, isCharging: fresh.isCharging,
                                     at: fresh.reportedAt ?? fresh.updatedAt)
            learnFullRange()
            CarAlerts.evaluate(fresh, carName: carName, rangeText: rangeText(fresh))
        }
    }

    /// Why reading the car failed, kept on the phone (last 100 lines) so it can be read later.
    static func statusLog(_ line: String) { KlarLog.add(line) }

    /// Above 30 % the projection to a full charge is steady enough to learn from.
    private func learnFullRange() {
        guard let km = rangeKm, let soc = status?.stateOfCharge, soc >= 30 else { return }
        let full = km * 100 / soc
        if full > (bestFullRangeKm ?? 0) { bestFullRangeKm = full }
    }

    /// While charging, the car reports to Fiat only now and then, so its last % stands still for
    /// a long time. Between reports, Klar works out where it is by now:
    /// - from this charge's own reports (two or more, a few minutes apart): the speed this car is
    ///   actually charging at, on this charger, today. The most exact there is without the car.
    /// - else from Fiat's time-to-full in the last report, assuming full speed to 85 % and half
    ///   speed after, as a battery slows near full.
    /// Above 85 % the speed halves in both cases. Held at 99 until the car itself says full;
    /// nil when there's nothing to go on (Klar doesn't guess the charger) or it says the same
    /// as the report.
    func estimatedCharge(at now: Date = Date()) -> Double? {
        guard let s = status, s.isCharging == true, let soc = s.stateOfCharge, soc < 99 else { return nil }
        let reported = s.reportedAt ?? s.updatedAt
        let knee = 85.0
        // Percent per second, at full speed (below the knee).
        var rate: Double?
        if let first = chargeSamples.first, let last = chargeSamples.last,
           last.date.timeIntervalSince(first.date) >= 5 * 60, last.soc - first.soc >= 1 {
            let measured = (last.soc - first.soc) / last.date.timeIntervalSince(first.date)
            // Measured above the knee is already the slow speed.
            rate = first.soc >= knee ? measured * 2 : measured
        } else if let minutes = s.minutesToFull, minutes > 0 {
            let fastPart = max(0, knee - soc), slowPart = 100 - max(soc, knee)
            rate = (fastPart + 2 * slowPart) / (minutes * 60)
        }
        guard let rate, rate > 0 else { return nil }
        var elapsed = max(0, now.timeIntervalSince(reported))
        var estimate = soc
        if estimate < knee {
            let toKnee = (knee - estimate) / rate
            let step = min(elapsed, toKnee)
            estimate += rate * step
            elapsed -= step
        }
        estimate += rate / 2 * elapsed
        estimate = min(99, estimate)
        return estimate.rounded(.down) > soc.rounded(.down) ? estimate.rounded(.down) : nil
    }

    /// This charge's reports from the car: when, and what it said. Cleared when charging stops.
    private(set) var chargeSamples: [(date: Date, soc: Double)] = []

    private func noteChargeReport(_ report: VehicleStatus) {
        guard report.isCharging == true, let soc = report.stateOfCharge else { chargeSamples = []; return }
        let at = report.reportedAt ?? report.updatedAt
        if let last = chargeSamples.last {
            guard at > last.date else { return }
            // Lower than before means a new charge, or a correction: start again from here.
            if soc < last.soc { chargeSamples = [] }
        }
        chargeSamples.append((at, soc))
        chargeSamples = Array(chargeSamples.suffix(12))
    }

    /// When Klar itself last locked or unlocked the car and the car confirmed it.
    private(set) var lockSetAt: Date?

    /// What Klar's own confirmed lock commands set, and when. A report from before that is
    /// older news: without this, the minute's read put back the car's earlier "boot unlocked"
    /// right after a confirmed lock (seen 2026-12-03, the boot tile went red again).
    private var lockOverride: (at: Date, doors: Bool?, boot: Bool?)?

    private func setLocks(doors: Bool? = nil, boot: Bool? = nil) {
        let keep = lockOverride
        lockOverride = (Date(), doors ?? keep?.doors, boot ?? keep?.boot)
    }

    /// Keeps what Klar's own commands set over a report that's older than them.
    private func applyingLockOverride(_ report: VehicleStatus) -> VehicleStatus {
        guard let o = lockOverride else { return report }
        guard (report.reportedAt ?? report.updatedAt) < o.at else { lockOverride = nil; return report }
        var kept = report
        if let doors = o.doors { kept.isLocked = doors }
        if let boot = o.boot { kept.isTrunkLocked = boot }
        return kept
    }

    /// Whether the lock shown is how the car is now. A report over half an hour old isn't:
    /// a key fob or door handle changes the doors without the car telling Fiat.
    var lockKnown: Bool {
        if let set = lockSetAt, Date().timeIntervalSince(set) < 30 * 60 { return true }
        return !isStale
    }

    // No waking the car on its own when Klar opens: every "where is it" Klar sends makes the
    // Fiat app post "Vehicle location has been updated", which, unasked, reads like someone
    // tracking the car (tried and dropped 2026-12-03). The car is asked only on a pull.

    /// The car's own report is older than this, so a refresh should wake it.
    var isStale: Bool {
        guard let reported = status?.reportedAt ?? status?.updatedAt else { return true }
        return Date().timeIntervalSince(reported) > 30 * 60
    }

    private func rangeText(_ status: VehicleStatus) -> String {
        guard var km = status.range else { return "–" }
        if status.rangeUnit?.lowercased().hasPrefix("mi") == true { km *= 1.609 }
        return useMiles ? "\(Int(km / 1.609)) mi" : "\(Int(km)) km"
    }

    /// Asks the car itself for fresh numbers, in the background: no message, no busy buttons,
    /// and if the car doesn't answer, the numbers already shown stay.
    func wakeQuietly() async {
        guard hasAccount, !Demo.isActive, let vin = selectedVIN, wakeState != .waking else { return }
        // DEEPREFRESH is the command made for this: the car sends fresh battery numbers. Fiat
        // allows it only while the car is plugged in (403 "Deep refresh not allowed if the
        // vehicle is not plugged-in", 2022 500e, 2026-12-03). Otherwise ask where the car is:
        // that wakes it and changes nothing, though on a 500e the battery report it sends can
        // stay the old one (seen: report 15.16 → 15.16).
        var commands: [RemoteCommand] = []
        if availability(of: .deepRefresh) == .available, status?.isPluggedIn != false, !wakeRefused(vin) {
            commands.append(.deepRefresh)
        }
        if availability(of: .locate) == .available { commands.append(.locate) }
        guard !commands.isEmpty else { return }
        wakeState = .waking
        await client.setAccount(account)
        let before = status?.reportedAt
        var why = String(localized: "The car didn't answer")
        for command in commands {
            do {
                let id = try await client.send(command, vin: vin)
                if await client.waitForResult(vin: vin, correlationId: id) == .succeeded {
                    await refreshStatus()
                    // The car's answer can reach Fiat a little after the command reports done.
                    if status?.reportedAt == before {
                        try? await Task.sleep(for: .seconds(20))
                        await refreshStatus()
                    }
                    if command == .locate { await loadLocation() }
                    let after = status?.reportedAt
                    Self.statusLog("woke with \(command.rawValue): report \(before?.formatted(date: .omitted, time: .shortened) ?? "–") → \(after?.formatted(date: .omitted, time: .shortened) ?? "–")")
                    wakeState = .idle
                    return
                }
                Self.statusLog("wake \(command.rawValue): no answer from the car")
                why = String(localized: "The car didn't answer")
            } catch UconnectError.requestFailed(403, let body) where command == .deepRefresh {
                Self.statusLog("wake refused 403: \(body.prefix(300))")
                // Unplugged is for now, not for good: just go on to the next way. Any other
                // refusal: don't ask with this one on every pull; try it again after a week.
                if !body.lowercased().contains("plugged") {
                    defaults.set(Date(), forKey: "wakeRefused.v2.\(vin)")
                    why = String(localized: "Can't wake this car remotely")
                }
            } catch {
                Self.statusLog("wake \(command.rawValue) failed: \(error.localizedDescription.prefix(300))")
                why = Self.shortReason(error)
            }
        }
        wakeState = .failed(why)
        // The note stays a while, then the line goes back to the car's last report.
        try? await Task.sleep(for: .seconds(8))
        if case .failed = wakeState { wakeState = .idle }
    }

    private func wakeRefused(_ vin: String) -> Bool {
        // v2: refusals stored before 2026-12-03 were mostly "not plugged in", which isn't for good.
        guard let when = defaults.object(forKey: "wakeRefused.v2.\(vin)") as? Date else { return false }
        return Date().timeIntervalSince(when) < 7 * 86_400
    }

    enum WakeState: Equatable { case idle, waking, failed(String) }
    /// Asking the car for fresh numbers: the header says so, and says if it came to nothing.
    private(set) var wakeState: WakeState = .idle

    private static func shortReason(_ error: Error) -> String {
        if case UconnectError.requestFailed(let code, _) = error { return String(localized: "Fiat refused (\(code))") }
        return String(localized: "Couldn't reach Fiat")
    }

    // MARK: Cars

    /// The name given to another car on the account, for the switcher.
    func savedName(for vehicle: Vehicle) -> String? {
        defaults.string(forKey: "\(Keys.carName).\(vehicle.vin)")
    }

    /// Shows another car on the account.
    func switchCar(to vin: String) async {
        guard vin != selectedVIN else { return }
        selectedVIN = vin
        lockOverride = nil; lockSetAt = nil; chargeSamples = []
        if Demo.isActive { status = Demo.status; return }
        await refreshStatus()
        await loadLocation()
    }

    // MARK: Trips

    func loadTrips() async throws -> [Trip] {
        guard hasAccount, let vin = selectedVIN else { return [] }
        if Demo.isActive { return Demo.trips }
        await client.setAccount(account)
        let reply = try await client.trips(vin: vin)
        lastTripsReply = (try? JSONSerialization.data(withJSONObject: reply, options: [.prettyPrinted, .sortedKeys]))
            .map { String(decoding: $0, as: UTF8.self) }
        return Trip.list(from: reply)
    }

    // MARK: Temperature

    /// Outside at the car from Apple Weather, for cars that don't report it themselves.
    private(set) var weatherTemperature: Double?
    private var weatherFetchedAt: Date?
    /// Apple's mark and legal link, shown under the temperature whenever Apple Weather supplied it.
    private(set) var weatherAttribution: WeatherAttribution?

    /// Outside the car in °C: the car's own reading, else Apple Weather at its last position.
    var outsideTemperature: Double? { status?.outsideTemperature ?? weatherTemperature }

    /// The home screen's temperature is Apple Weather's, so its mark and legal link must show.
    var showsAppleWeather: Bool {
        status?.cabinTemperature == nil && status?.outsideTemperature == nil && weatherTemperature != nil
    }

    /// Apple's legal attribution page; the fixed address until the service has sent its own.
    var weatherLegalURL: URL {
        weatherAttribution?.legalPageURL ?? URL(string: "https://weatherkit.apple.com/legal-attribution.html")!
    }

    /// Looks up the weather where the car is parked, at most every 15 minutes.
    func loadWeather() async {
        if Demo.isActive {
            weatherTemperature = UserDefaults.standard.string(forKey: "demoOutside").flatMap(Double.init) ?? 3
            if weatherAttribution == nil { weatherAttribution = try? await WeatherService.shared.attribution }
            return
        }
        guard status?.outsideTemperature == nil, let location,
              Date().timeIntervalSince(weatherFetchedAt ?? .distantPast) > 15 * 60 else { return }
        do {
            let current = try await WeatherService.shared.weather(
                for: CLLocation(latitude: location.latitude, longitude: location.longitude), including: .current)
            weatherTemperature = current.temperature.converted(to: .celsius).value
            weatherFetchedAt = Date()
            if weatherAttribution == nil { weatherAttribution = try? await WeatherService.shared.attribution }
        } catch {
            // No weather (offline, or the service not switched on): the hint just doesn't show.
        }
    }

    // MARK: The car's own timers

    /// The car's timer slots as its status reports them, and how to change them.
    func carTimerSlots() async throws -> (service: ScheduleService?, slots: [[String: Any]], services: [String]) {
        guard hasAccount, !Demo.isActive, let vin = selectedVIN else { throw UconnectError.missingAccount }
        await client.setAccount(account)
        let raw = try await client.rawStatus(vin: vin)
        let evInfo = (raw["status"] as? [String: Any])?["evInfo"] as? [String: Any]
        let services = vehicle?.services ?? []
        let service = ScheduleService.of(services: services, evInfo: evInfo)
        let slots = service.flatMap { evInfo?[$0.field] as? [[String: Any]] } ?? []
        return (service, slots, services)
    }

    /// Writes all of the car's timer slots and waits for the car to confirm.
    func writeCarTimerSlots(_ slots: [[String: Any]], service: ScheduleService) async throws -> OperationResult {
        guard hasAccount, !Demo.isActive, let vin = selectedVIN else { throw UconnectError.missingAccount }
        await client.setAccount(account)
        let id = try await client.setCarSchedules(vin: vin, service: service, schedules: slots)
        return await client.waitForResult(vin: vin, correlationId: id)
    }

    /// Everything Fiat says about the car, for the owner to copy and share when something's missing.
    func carReport() async -> String? {
        guard hasAccount, !Demo.isActive, let vin = selectedVIN else { return nil }
        await client.setAccount(account)
        guard let raw = try? await client.rawStatus(vin: vin) else { return nil }
        guard let data = try? JSONSerialization.data(withJSONObject: raw, options: [.prettyPrinted, .sortedKeys]) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    /// Fiat's trips reply as it came, for the owner to copy when the app can't read part of it.
    private(set) var lastTripsReply: String?

    // MARK: Location

    /// Reads where the car last reported itself, without waking it.
    /// Called when the app comes back to the front: after more than a few minutes away, Fiat is
    /// asked over new connections, as if Klar had just been opened.
    func cameToFront(after away: TimeInterval) async {
        guard away > 5 * 60, !Demo.isActive else { return }
        await client.freshConnections()
    }

    func loadLocation() async {
        guard hasAccount, !Demo.isActive, let vin = selectedVIN else { return }
        await client.setAccount(account)
        do {
            location = try await client.location(vin: vin)
            locationError = nil
        } catch {
            locationError = error.localizedDescription
        }
    }

    // MARK: Schedules

    func saveSchedule(_ schedule: PreheatSchedule) {
        if let index = schedules.firstIndex(where: { $0.id == schedule.id }) {
            schedules[index] = schedule
        } else {
            schedules.append(schedule)
        }
        publishSnapshot()
        Task { await syncCarTimers() }
    }

    func deleteSchedule(_ id: PreheatSchedule.ID) {
        schedules.removeAll { $0.id == id }
        publishSnapshot()
        Task { await syncCarTimers() }
    }

    /// One-offs that have run are done; they leave the list (and the car, at the next sync).
    @discardableResult
    func dropPassedOneOffs() -> Bool {
        let before = schedules.count
        schedules.removeAll { $0.hasPassed() }
        return schedules.count != before
    }

    private var carTimersCheckedAt: Date?

    /// On opening the app: clears one-offs that have run and checks the car's timers now and
    /// then, so a slot changed in the car (or a one-off the car has used) is put right. A slot
    /// Klar has handed back but the car still shows on is checked every time.
    func syncCarTimersIfDue() async {
        let dropped = dropPassedOneOffs()
        let releasing = !ownedSlots.subtracting(slotMapping.values).isEmpty
        guard dropped || releasing || Date().timeIntervalSince(carTimersCheckedAt ?? .distantPast) > 3600 else { return }
        await syncCarTimers()
    }

    private var slotMappingKey: String? { selectedVIN.map { "carTimerSlots.\($0)" } }
    private var ownedSlotsKey: String? { selectedVIN.map { "carTimerOwned.\($0)" } }

    /// Every slot Klar has written to and not yet seen off again: the slots holding its schedules,
    /// plus any it has handed back that the car still reports on. Klar keeps clearing those until
    /// the car shows them off, so a clear the car missed can't leave a timer running.
    private var ownedSlots: Set<Int> {
        get {
            guard let key = ownedSlotsKey, let stored = defaults.array(forKey: key) as? [Int] else {
                return Set(slotMapping.values)
            }
            return Set(stored)
        }
        set {
            guard let key = ownedSlotsKey else { return }
            defaults.set(newValue.sorted(), forKey: key)
        }
    }

    /// Which of the car's slots hold which of Klar's schedules.
    private var slotMapping: [PreheatSchedule.ID: Int] {
        get {
            let stored = slotMappingKey.flatMap { defaults.dictionary(forKey: $0) as? [String: Int] } ?? [:]
            return Dictionary(uniqueKeysWithValues: stored.compactMap { key, slot in UUID(uuidString: key).map { ($0, slot) } })
        }
        set {
            guard let key = slotMappingKey else { return }
            defaults.set(Dictionary(uniqueKeysWithValues: newValue.map { ($0.key.uuidString, $0.value) }), forKey: key)
        }
    }

    /// Writes the switched-on schedules into the car's own timers, which run on the car's clock
    /// with the phone off. Klar uses slots that are off or already its own, never a timer the
    /// owner set in the car; schedules that don't fit, or a car without timers, get reminders.
    ///
    /// One sync runs at a time. Changes made while one runs (a switch flipped twice, say) are
    /// written by one more pass afterwards, so the car always ends up with the latest list
    /// rather than whichever write happened to land last.
    func syncCarTimers() async {
        if let running = carTimerSyncTask {
            carTimerSyncAgain = true
            await running.value
            return
        }
        let task = Task { @MainActor in
            repeat {
                carTimerSyncAgain = false
                await syncCarTimersOnce()
            } while carTimerSyncAgain
        }
        carTimerSyncTask = task
        await task.value
        carTimerSyncTask = nil
    }

    private var carTimerSyncTask: Task<Void, Never>?
    private var carTimerSyncAgain = false

    /// Timers switched on in the car that aren't Klar's schedules, as of the last look. The Fiat
    /// app doesn't show these, so Klar lists them and lets the owner turn them off.
    private(set) var otherCarTimers: [CarTimerSlot.Info] = []
    private var slotsToTurnOff: Set<Int> = []

    /// Switches off one of the car's timers that isn't one of Klar's schedules.
    func turnOffCarTimer(slot: Int) async {
        slotsToTurnOff.insert(slot)
        otherCarTimers.removeAll { $0.slot == slot }
        await syncCarTimers()
    }

    private func syncCarTimersOnce() async {
        if Demo.isActive {
            schedulesInCar = Set(schedules.filter(\.isEnabled).map(\.id))
            if ProcessInfo.processInfo.arguments.contains("-demoOtherTimer") {
                otherCarTimers = [CarTimerSlot.Info(slot: 2, title: "Climate ready by 09:30", days: "Every day")]
                    .filter { !slotsToTurnOff.contains($0.slot) }
            }
            carTimerSync = .saved
            return
        }
        guard hasAccount, let vin = selectedVIN else { return }
        dropPassedOneOffs()
        carTimersCheckedAt = Date()
        carTimerSync = .saving
        let read: (service: ScheduleService?, slots: [[String: Any]], services: [String])
        do {
            read = try await carTimerSlots()
        } catch {
            // The car's timers are as Klar last left them; only the save is in doubt.
            schedulesInCar = Set(slotMapping.keys)
            carTimerSync = .failed(error.localizedDescription)
            return
        }
        guard let service = read.service, service.version != "v1", !read.slots.isEmpty else {
            defaults.set(false, forKey: "carKeepsTimers.\(vin)")
            schedulesInCar = []
            carTimerSync = .unsupported
            return
        }
        defaults.set(true, forKey: "carKeepsTimers.\(vin)")

        let turningOff = slotsToTurnOff
        let plan = CarTimerSlot.plan(slots: read.slots, active: schedules.filter(\.isEnabled),
                                     mapping: slotMapping, owned: ownedSlots.union(turningOff))
        let mapping = plan.mapping
        let others = { (owned: Set<Int>) in
            plan.slots.indices.filter { !owned.contains($0) }.compactMap { CarTimerSlot.info(plan.slots[$0], slot: $0) }
        }

        if zip(plan.slots, read.slots).allSatisfy({ CarTimerSlot.same($0, $1) }) {
            slotMapping = mapping
            ownedSlots = Set(mapping.values)
            slotsToTurnOff.subtract(turningOff)
            otherCarTimers = others(ownedSlots)
            schedulesInCar = Set(mapping.keys)
            carTimerSync = .saved
            return
        }
        do {
            let result = try await writeCarTimerSlots(plan.slots, service: service)
            if result == .failed {
                schedulesInCar = []
                carTimerSync = .failed(String(localized: "The car didn't take the timers."))
            } else {
                // No answer yet is usually a sleeping car that takes it later. Slots handed back
                // stay Klar's until the car reports them off, so a missed clear is sent again.
                slotMapping = mapping
                ownedSlots = Set(mapping.values).union(plan.releasing)
                slotsToTurnOff.subtract(turningOff)
                otherCarTimers = others(ownedSlots)
                schedulesInCar = Set(mapping.keys)
                carTimerSync = .saved
            }
        } catch {
            schedulesInCar = []
            carTimerSync = .failed(error.localizedDescription)
        }
    }

    /// Fired by a notification or background refresh for one schedule: honours its "only when plugged in".
    func scheduledPreheat(scheduleID: PreheatSchedule.ID?) async {
        // Only for a schedule that still exists and is on: a reminder or wake-up left over from one
        // deleted or switched off must not start the car (it used to, as if it were a default).
        guard let schedule = schedules.first(where: { $0.id == scheduleID }), schedule.isEnabled else { return }
        if schedule.onlyWhenPluggedIn {
            await refreshStatus()
            if status?.isPluggedIn == false { return }
        }
        await startPreheat(waitForCar: false)
    }

    // MARK: Commands

    @discardableResult
    func startPreheat(waitForCar: Bool = true) async -> CommandState {
        await run(.preconditionOn, waitForCar: waitForCar)
    }

    @discardableResult
    func stopPreheat(waitForCar: Bool = true) async -> CommandState {
        await run(.preconditionOff, waitForCar: waitForCar)
    }

    /// Sends any remote command and, unless told not to, waits for the car to confirm it.
    @discardableResult
    func perform(_ command: RemoteCommand, waitForCar: Bool = true) async -> CommandState {
        await run(command, waitForCar: waitForCar)
    }

    private func run(_ command: RemoteCommand, waitForCar: Bool) async -> CommandState {
        guard hasAccount, let vin = selectedVIN else {
            commandState = .failed(UconnectError.missingAccount.localizedDescription)
            return commandState
        }
        // The screens ask for the unlock before they get here; Siri, the Watch, widgets and schedules land here.
        guard Unlock.shared.allows(command) else {
            commandState = .failed(Unlock.lockedMessage)
            return commandState
        }
        pendingWait?.cancel()
        commandID += 1
        let id = commandID
        commandState = .sending(command)
        if Demo.isActive {
            try? await Task.sleep(for: .seconds(1))
            recordAccepted(command)
            if waitForCar {
                commandState = .waitingForCar(command)
                let wait = Task { () -> OperationResult in
                    try? await Task.sleep(for: .seconds(4))
                    return Task.isCancelled ? .unknown : .succeeded
                }
                pendingWait = wait
                _ = await wait.value
                guard id == commandID else { return .done(command, .unknown, Date()) }
            }
            await followUp(command)
            commandState = .done(command, .succeeded, Date())
            return commandState
        }
        await client.setAccount(account)
        do {
            let correlationId = try await client.send(command, vin: vin)
            recordAccepted(command)
            guard waitForCar else {
                commandState = .done(command, .unknown, Date())
                return commandState
            }
            commandState = .waitingForCar(command)
            let wait = Task { [client] in await client.waitForResult(vin: vin, correlationId: correlationId) }
            pendingWait = wait
            let result = await wait.value
            Self.statusLog("\(command.rawValue) → \(result)")
            if result == .unknown, command == .preconditionOn { checkPreheatLater(vin: vin, correlationId: correlationId) }
            guard id == commandID else { return .done(command, result, Date()) }
            if result == .failed, command == .preconditionOn { setLastPreheat(nil) }
            if result == .succeeded { await followUp(command) }
            commandState = .done(command, result, Date())
        } catch {
            if id == commandID { commandState = .failed(error.localizedDescription) }
        }
        return commandState
    }

    /// The car didn't answer a climate start within the first wait. Fiat often answers a few
    /// minutes later (seen 2026-12-05: refused on a low battery, and Fiat's own app got the
    /// answer), so keep asking for a while; a refusal ends "Climate on" instead of leaving it
    /// counting down for a climate that never started.
    private func checkPreheatLater(vin: String, correlationId: String) {
        let started = lastPreheatStart
        Task { [client] in
            let result = await client.waitForResult(vin: vin, correlationId: correlationId, timeout: .seconds(300))
            Self.statusLog("ROPRECOND late → \(result)")
            guard result == .failed, self.lastPreheatStart == started, started != nil else { return }
            self.setLastPreheat(nil)
            if case .done(.preconditionOn, .unknown, _) = self.commandState {
                self.commandState = .done(.preconditionOn, .failed, Date())
            }
        }
    }

    private func recordAccepted(_ command: RemoteCommand) {
        switch command {
        case .preconditionOn: setLastPreheat(Date())
        case .preconditionOff: setLastPreheat(nil)
        default: break
        }
    }

    /// Reads back what a confirmed command changed, so the screen shows the car's new state.
    private func followUp(_ command: RemoteCommand) async {
        switch command {
        // Central locking takes the boot with it.
        case .lock: status?.isLocked = true; status?.isTrunkLocked = true; lockSetAt = Date(); setLocks(doors: true, boot: true); publishSnapshot()
        case .trunkLock, .liftgateLock: status?.isTrunkLocked = true; setLocks(boot: true)
        case .liftgateUnlock: status?.isTrunkLocked = false; setLocks(boot: false)
        case .unlock: status?.isLocked = false; lockSetAt = Date(); setLocks(doors: false); publishSnapshot()
        case .trunkUnlock: status?.isTrunkLocked = false; setLocks(boot: false)
        case .locate: await loadLocation()
        case .deepRefresh, .chargeNow: await refreshStatus()
        default: break
        }
    }

    /// Driving now (a trip started, or the phone on CarPlay): the car ends remote climate once
    /// it's switched on, so the countdown and its Live Activity go, without a command that a
    /// running car may refuse (that left "Climate on" next to the arrival card).
    func preheatEndedByDriving() {
        guard isPreheating else { return }
        Self.statusLog("climate cleared: driving")
        if case .waitingForCar(.preconditionOn) = commandState { pendingWait?.cancel() }
        setLastPreheat(nil)
        if case .done(.preconditionOn, _, _) = commandState { commandState = .idle }
    }

    private func setLastPreheat(_ date: Date?) {
        lastPreheatStart = date
        guard !Demo.isActive else { return }
        defaults.set(date, forKey: Keys.lastPreheat)
        if let date { PreheatActivity.start(model: self, startedAt: date) } else { PreheatActivity.end() }
        publishSnapshot()
    }

    // MARK: Widgets

    /// What the widgets show. Written after every refresh and command.
    func publishSnapshot() {
        guard !Demo.isActive else { return }
        var rangeKm = status?.range
        if let r = rangeKm, status?.rangeUnit?.lowercased().hasPrefix("mi") == true { rangeKm = r * 1.609 }
        let next = nextSchedule?.ready.formatted(.dateTime.weekday(.abbreviated).hour().minute())
        CarSnapshot(carName: carName, plate: plate, stateOfCharge: status?.stateOfCharge, rangeKm: rangeKm, useMiles: useMiles,
                    isCharging: status?.isCharging == true, isPluggedIn: status?.isPluggedIn == true, isLocked: status?.isLocked,
                    preheatStartedAt: isPreheating ? lastPreheatStart : nil, nextSchedule: next, hasCarImage: false,
                    updatedAt: Date()).save()
        if let snapshot = CarSnapshot.load() { WatchLink.shared.publish(snapshot) }
        WidgetCenter.shared.reloadAllTimelines()
        if #available(iOS 18.0, *) { ControlCenter.shared.reloadAllControls() }
    }

    /// A widget or the Live Activity opened the app with a command.
    func handle(_ url: URL) {
        guard url.scheme == "varme", hasAccount else { return }
        if ["preheat", "lock", "unlock"].contains(url.host), !Unlock.shared.isUnlocked {
            pendingSheet = "unlock"
            return
        }
        switch url.host {
        case "preheat": Task { await startPreheat() }
        case "stop": Task { await stopPreheat() }
        case "lock": Task { await perform(.lock) }
        case "unlock": Task { await perform(.unlock) }
        case "find": pendingSheet = "find"
        case "trip": pendingSheet = "trip"
        default: break
        }
    }

    /// A sheet the home screen should open next (from a deep link).
    var pendingSheet: String?
}

/// The preheat Live Activity: starts when the car accepts the command, ends when it stops.
@MainActor
enum PreheatActivity {
    static func start(model: CarModel, startedAt: Date) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        end()
        let end = startedAt.addingTimeInterval(CarModel.assumedPreheatDuration)
        let state = PreheatActivityAttributes.ContentState(
            endDate: end,
            warmBy: end.formatted(date: .omitted, time: .shortened),
            stateOfCharge: model.status?.stateOfCharge.map { Int($0) },
            rangeText: model.status?.range.map { "\(Int($0)) \(model.status?.rangeUnit?.lowercased() ?? "km")" }
        )
        let attributes = PreheatActivityAttributes(carName: model.carName, plate: model.plate)
        _ = try? Activity.request(attributes: attributes, content: .init(state: state, staleDate: end), pushType: nil)
    }

    static func end() {
        for activity in Activity<PreheatActivityAttributes>.activities {
            Task { await activity.end(nil, dismissalPolicy: .immediate) }
        }
    }
}

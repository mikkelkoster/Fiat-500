import ActivityKit
import CoreLocation
import Foundation
import MapKit
import Observation
import UIKit

// MARK: - Live Activities on or off

/// Whether iOS lets Klar show Live Activities (the climate countdown, the arrival charge), and the
/// way to its switch: Klar's own page in Settings, where Live Activities is one of the switches.
enum LiveActivities {
    static var areOn: Bool { ActivityAuthorizationInfo().areActivitiesEnabled }

    @MainActor static func openSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
}

// MARK: - The arithmetic

/// The charge the car should arrive with: a best guess and a band around it, in percent.
///
/// It leans on the car's own range: range ÷ charge is how far one percent goes, as the car itself
/// sees it after its recent driving and in today's weather. Fast roads use more than the mix that
/// figure comes from, so a route with a high average speed costs a little extra. Nothing knows
/// the wind, the hills or the heater, so the band widens with the share of the battery the trip
/// uses.
struct ArrivalEstimate: Equatable {
    /// May be below zero: then the car doesn't get there.
    var percent: Double
    var low: Double
    var high: Double
    /// How much of the battery the trip uses.
    var usedPercent: Double
    /// When the charge runs out first, about how far short of the destination.
    var kmShort: Double?

    /// How far one percent goes. The car's range and level when the level is high enough for
    /// their ratio to be steady; below that, the best full charge seen, a little worn down.
    static func kmPerPercent(stateOfCharge soc: Double?, rangeKm: Double?, bestFullRangeKm: Double?) -> Double? {
        if let soc, soc >= 5, let km = rangeKm, km > 0 { return km / soc }
        if let full = bestFullRangeKm, full > 0 { return full / 100 * 0.9 }
        if let soc, soc > 0, let km = rangeKm, km > 0 { return km / soc }
        return nil
    }

    /// 1 up to 60 km/h on average, rising to 1.35 at 100 km/h and above (a motorway route).
    static func speedFactor(averageKmh: Double?) -> Double {
        guard let v = averageKmh, v.isFinite else { return 1 }
        return 1 + 0.35 * min(1, max(0, (v - 60) / 40))
    }

    static func estimate(stateOfCharge soc: Double, kmPerPercent: Double, distanceKm: Double, averageKmh: Double?) -> ArrivalEstimate {
        let factor = speedFactor(averageKmh: averageKmh)
        let used = max(0, distanceKm) / kmPerPercent * factor
        let spread = used * 0.15 + 1
        let arrival = soc - used
        return ArrivalEstimate(percent: arrival, low: arrival - spread, high: min(soc, arrival + spread), usedPercent: used,
                               kmShort: arrival < 0 ? -arrival * kmPerPercent / factor : nil)
    }

    /// Whole percents for the screen, never below zero: "38–45".
    var rounded: (arrival: Int, low: Int, high: Int) {
        (max(0, Int(percent.rounded())), max(0, Int(low.rounded())), max(0, Int(high.rounded())))
    }
}

/// A trip under way: where to, and what's known about the charge. Kept on disk, so a trip carries
/// on when iOS restarts the app.
struct TripPlan: Codable, Equatable {
    var name: String
    var latitude: Double
    var longitude: Double
    var startedAt: Date
    var kmPerPercent: Double
    /// The route's average speed, for the motorway allowance.
    var averageKmh: Double?
    /// The last charge level known, when, and how far the car had come by then.
    var anchorSoc: Double
    var anchorAt: Date
    var anchorDrivenKm: Double = 0
    /// Driven since the start, from the phone's position.
    var drivenKm: Double = 0
    /// What was left at the last count, so a trip iOS interrupted shows its number straight away.
    var remainingKm: Double?

    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: latitude, longitude: longitude) }

    /// From the last known level, over what's been driven since and what's left.
    func estimate(remainingKm: Double) -> ArrivalEstimate {
        ArrivalEstimate.estimate(stateOfCharge: anchorSoc, kmPerPercent: kmPerPercent,
                                 distanceKm: max(0, drivenKm - anchorDrivenKm) + remainingKm, averageKmh: averageKmh)
    }

    /// The car sent a newer level: start counting from it, and take its range as the new measure.
    mutating func carReported(stateOfCharge soc: Double, rangeKm: Double?, at date: Date) {
        guard date > anchorAt, soc >= 1 else { return }
        anchorSoc = soc
        anchorAt = date
        anchorDrivenKm = drivenKm
        if let km = rangeKm, km > 0, soc >= 5 { kmPerPercent = km / soc }
    }
}

// MARK: - Following the drive

/// Follows a trip from start to arrival: the phone's position for the distance left (asking Apple
/// for the route again now and then), Fiat's numbers when the car sends new ones, and the Live
/// Activity that shows the arrival charge on the Lock Screen and, from iOS 26, in CarPlay.
@MainActor
@Observable
final class TripTracker: NSObject {
    static let shared = TripTracker()

    private(set) var plan: TripPlan? {
        didSet { UserDefaults.standard.set(try? JSONEncoder().encode(plan), forKey: Self.planKey) }
    }
    private(set) var estimate: ArrivalEstimate?
    private(set) var remainingKm: Double?
    private(set) var arrived = false

    private static let planKey = "tripPlan"
    /// Within this of the destination counts as there.
    private static let arrivalRadius: CLLocationDistance = 250

    private let manager = CLLocationManager()
    private var lastLocation: CLLocation?
    /// The route's length the last time Apple was asked, where from, and how far the car had come.
    private var routeKm: Double?
    private var routeAskedAt: Date?
    private var drivenAtRoute: Double = 0
    private var routeTask: Task<Void, Never>?
    private var lastCarRead: Date?
    private var lastPushed: (state: ArrivalActivityAttributes.ContentState, at: Date)?

    override private init() {
        super.init()
        manager.delegate = self
        manager.activityType = .automotiveNavigation
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        manager.distanceFilter = 50
        manager.pausesLocationUpdatesAutomatically = false
    }

    var isActive: Bool { plan != nil && !arrived }

    // MARK: Start and end

    /// Starts following a trip the owner planned: the Live Activity first, then the position.
    func start(to destination: MKMapItem, route: MKRoute?, model: CarModel) {
        guard let soc = model.status?.stateOfCharge,
              let perPercent = ArrivalEstimate.kmPerPercent(stateOfCharge: soc, rangeKm: model.rangeKm, bestFullRangeKm: model.bestFullRangeKm)
        else { return }
        end()
        let coordinate = destination.placemark.coordinate
        let routeKm = route.map { $0.distance / 1000 }
        let average = route.flatMap { $0.expectedTravelTime > 0 ? $0.distance / $0.expectedTravelTime * 3.6 : nil }
        plan = TripPlan(name: destination.name ?? "Destination", latitude: coordinate.latitude, longitude: coordinate.longitude,
                        startedAt: Date(), kmPerPercent: perPercent, averageKmh: average,
                        anchorSoc: soc, anchorAt: model.status?.reportedAt ?? model.status?.updatedAt ?? Date())
        arrived = false
        self.routeKm = routeKm
        routeAskedAt = Date()
        drivenAtRoute = 0
        lastLocation = nil
        lastCarRead = Date()
        remainingKm = routeKm
        recompute()
        startActivity(model: model)
        follow()
    }

    /// The owner ended the trip, or it ran its course.
    func end() {
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        routeTask?.cancel()
        plan = nil
        estimate = nil
        remainingKm = nil
        arrived = false
        lastPushed = nil
        for activity in Activity<ArrivalActivityAttributes>.activities {
            Task { await activity.end(nil, dismissalPolicy: .immediate) }
        }
    }

    /// At launch: carry on with a trip iOS interrupted, or drop one that's long over.
    func resume() {
        guard plan == nil, let data = UserDefaults.standard.data(forKey: Self.planKey),
              let saved = try? JSONDecoder().decode(TripPlan.self, from: data) else { return }
        guard Date().timeIntervalSince(saved.startedAt) < 12 * 3600 else { end(); return }
        plan = saved
        lastCarRead = Date()
        remainingKm = saved.remainingKm
        recompute()
        follow()
    }

    private func follow() {
        guard !Demo.isActive else { return }
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways: startUpdates()
        default: break  // No position: the Live Activity keeps the estimate from the start.
        }
    }

    private func startUpdates() {
        guard plan != nil else { return }
        // Started while the app is open, this carries on with the app in the background (the blue
        // pill shows it) without needing "Always".
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.startUpdatingLocation()
    }

    // MARK: Updates

    private func moved(to location: CLLocation) {
        guard var plan, !arrived, location.horizontalAccuracy >= 0, location.horizontalAccuracy < 100 else { return }
        if let last = lastLocation {
            let step = location.distance(from: last)
            // GPS jitter at a standstill isn't driving.
            guard step > 20 else { return }
            plan.drivenKm += step / 1000
        }
        lastLocation = location
        let straight = location.distance(from: CLLocation(latitude: plan.latitude, longitude: plan.longitude))
        if straight < Self.arrivalRadius {
            self.plan = plan
            arrive()
            return
        }
        self.plan = plan
        // Between route checks: the last route's length less what's been driven since, never
        // shorter than the straight line.
        if let routeKm {
            remainingKm = max(straight / 1000, routeKm - (plan.drivenKm - drivenAtRoute))
        } else {
            remainingKm = straight / 1000 * 1.3
        }
        recompute()
        askRouteIfDue(from: location)
        readCarIfDue()
    }

    /// Every 3 km or 5 minutes, Apple's route from here: it follows detours and missed turns.
    private func askRouteIfDue(from location: CLLocation) {
        guard let plan, routeTask == nil else { return }
        let due = (plan.drivenKm - drivenAtRoute) > 3 || Date().timeIntervalSince(routeAskedAt ?? .distantPast) > 300
        guard due else { return }
        routeAskedAt = Date()
        let driven = plan.drivenKm
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: location.coordinate))
        request.destination = MKMapItem(placemark: MKPlacemark(coordinate: plan.coordinate))
        request.transportType = .automobile
        routeTask = Task { [weak self] in
            let route = try? await MKDirections(request: request).calculate().routes.first
            guard let self else { return }
            self.routeTask = nil
            guard let route, self.plan != nil else { return }
            self.routeKm = route.distance / 1000
            self.drivenAtRoute = driven
            self.remainingKm = route.distance / 1000
            self.recompute()
        }
    }

    /// Every 5 minutes, Fiat's numbers: when the car has sent a newer level, count from that.
    private func readCarIfDue() {
        guard Date().timeIntervalSince(lastCarRead ?? .distantPast) > 300 else { return }
        lastCarRead = Date()
        Task {
            let model = CarModel.shared
            await model.refreshStatus()
            guard var plan, let status = model.status, let soc = status.stateOfCharge else { return }
            plan.carReported(stateOfCharge: soc, rangeKm: model.rangeKm, at: status.reportedAt ?? status.updatedAt)
            self.plan = plan
            recompute()
        }
    }

    private func recompute() {
        guard var plan else { return }
        if plan.remainingKm != remainingKm, let remainingKm {
            plan.remainingKm = remainingKm
            self.plan = plan
        }
        estimate = plan.estimate(remainingKm: remainingKm ?? 0)
        pushActivity()
    }

    private func arrive() {
        arrived = true
        remainingKm = 0
        recompute()
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        routeTask?.cancel()
        // Left up for a while on arrival, then gone; the next trip starts afresh.
        let state = contentState()
        for activity in Activity<ArrivalActivityAttributes>.activities {
            Task { await activity.end(state.map { .init(state: $0, staleDate: nil) }, dismissalPolicy: .after(Date().addingTimeInterval(15 * 60))) }
        }
        plan = nil
    }

    // MARK: Live Activity

    private func contentState() -> ArrivalActivityAttributes.ContentState? {
        guard let estimate else { return nil }
        let r = estimate.rounded
        return .init(arrival: r.arrival, low: r.low, high: r.high, remainingKm: remainingKm, short: estimate.kmShort != nil, arrived: arrived)
    }

    private func startActivity(model: CarModel) {
        guard let plan, let state = contentState() else { return }
        // The widget offers the trip's activity from iOS 18 (with CarPlay's small size).
        guard #available(iOS 18.0, *) else { return note("Needs iOS 18 or later") }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            return note("Live Activities are off for Klar. Turn them on in Settings › Apps › Klar.")
        }
        let attributes = ArrivalActivityAttributes(destination: plan.name, carName: model.carName, useMiles: model.useMiles)
        do {
            let activity = try Activity.request(attributes: attributes, content: .init(state: state, staleDate: nil), pushType: nil)
            activityProblem = nil
            log("started \(activity.id) state \(activity.activityState) of \(Activity<ArrivalActivityAttributes>.activities.count)")
        } catch {
            note("Couldn't show it on the Lock Screen: \(error.localizedDescription)")
            log("request failed: \(error)")
        }
        lastPushed = (state, Date())
    }

    /// Why the Live Activity didn't start, said on the trip sheet rather than kept quiet.
    private(set) var activityProblem: String?

    private func note(_ problem: String) {
        activityProblem = problem
        log(problem)
    }

    /// The last few things that happened to the trip's Live Activity, for working out a problem.
    private func log(_ line: String) {
        let stamp = Date().formatted(date: .omitted, time: .standard)
        var lines = UserDefaults.standard.stringArray(forKey: "tripActivityLog") ?? []
        lines.append("\(stamp) \(line)")
        UserDefaults.standard.set(Array(lines.suffix(30)), forKey: "tripActivityLog")
    }


    /// When the percent changes, or the distance has moved on for a minute.
    private func pushActivity() {
        guard let state = contentState() else { return }
        if let last = lastPushed, last.state.arrival == state.arrival, last.state.low == state.low, last.state.high == state.high,
           last.state.arrived == state.arrived, Date().timeIntervalSince(last.at) < 60 { return }
        lastPushed = (state, Date())
        let running = Activity<ArrivalActivityAttributes>.activities
        if running.isEmpty { log("update with no activity running: \(state.arrival) %") }
        for activity in running {
            Task { await activity.update(.init(state: state, staleDate: nil)) }
        }
    }
}

extension TripTracker: CLLocationManagerDelegate {
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            if status == .authorizedWhenInUse || status == .authorizedAlways { self.startUpdates() }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in
            for location in locations { self.moved(to: location) }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}

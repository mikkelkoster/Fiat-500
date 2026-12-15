import ActivityKit
import AVFoundation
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

    /// Below this level the car's range figure turns cautious and jumpy, so range ÷ charge no
    /// longer says how far a percent really goes.
    static let steadyLevel: Double = 20

    /// How far one percent goes. The car's range and level when the level is high enough for
    /// their ratio to be steady; below that, the best full charge seen, a little worn down.
    static func kmPerPercent(stateOfCharge soc: Double?, rangeKm: Double?, bestFullRangeKm: Double?) -> Double? {
        if let soc, soc >= steadyLevel, let km = rangeKm, km > 0 { return km / soc }
        if let full = bestFullRangeKm, full > 0 { return full / 100 * 0.9 }
        if let soc, soc >= 5, let km = rangeKm, km > 0 { return km / soc }
        if let soc, soc > 0, let km = rangeKm, km > 0 { return km / soc }
        return nil
    }

    /// What a kilometre costs at this speed, against town driving. Air resistance grows with the
    /// square of the speed: 1 up to 50 km/h, about 1.16 at 80, 1.5 at 120, never above 1.8.
    static func speedFactor(averageKmh: Double?) -> Double {
        guard let v = averageKmh, v.isFinite, v > 50 else { return 1 }
        return min(1.8, 1 + 0.5 * (v * v - 2500) / (14400 - 2500))
    }

    /// The speed cost of a whole route. A route's average hides its motorway: Silkeborg to Aarhus
    /// averages 64 km/h, but three quarters of it is driven at 110–130. So a route with motorway is
    /// read as town at 30 km/h plus motorway at 110 (Apple's timing), the share that fits its
    /// average, and the motorway part costs what 120 does. Without motorway the average is the speed.
    static func routeFactor(distanceKm: Double, travelTime: TimeInterval, hasHighways: Bool) -> Double {
        guard distanceKm > 0, travelTime > 0 else { return 1 }
        let average = distanceKm / (travelTime / 3600)
        guard hasHighways else { return speedFactor(averageKmh: average) }
        let motorway = min(1, max(0, (1 / 30 - 1 / average) / (1 / 30 - 1 / 110)))
        return (1 - motorway) + motorway * speedFactor(averageKmh: 120)
    }

    static func estimate(stateOfCharge soc: Double, kmPerPercent: Double, distanceKm: Double, averageKmh: Double?,
                         correction: Double = 1) -> ArrivalEstimate {
        estimate(stateOfCharge: soc, kmPerPercent: kmPerPercent, distanceKm: distanceKm,
                 factor: speedFactor(averageKmh: averageKmh), correction: correction)
    }

    static func estimate(stateOfCharge soc: Double, kmPerPercent: Double, distanceKm: Double, factor: Double,
                         correction: Double = 1, startCost: Double = 0) -> ArrivalEstimate {
        estimate(stateOfCharge: soc, kmPerPercent: kmPerPercent, weightedKm: max(0, distanceKm) * factor,
                 aheadFactor: factor, correction: correction, startCost: startCost)
    }

    /// `weightedKm` is the distance with each stretch weighted for its speed; `correction` is what
    /// finished trips have taught (above 1: this car uses more than its range figure says).
    /// `evidence` is how many percent of this very trip have been measured against the plan: the
    /// more, the less guessing is left and the narrower the band. A low level widens it instead,
    /// because the car's own figures are least steady there.
    static func estimate(stateOfCharge soc: Double, kmPerPercent: Double, weightedKm: Double, aheadFactor: Double,
                         correction: Double, startCost: Double = 0, evidence: Double = 0) -> ArrivalEstimate {
        let used = max(0, weightedKm) / kmPerPercent * correction + max(0, startCost)
        let lowLevel = soc < steadyLevel ? 1 + (steadyLevel - max(0, soc)) / steadyLevel : 1
        let confidence = max(0.6, 1 - max(0, evidence) / 60)
        let spread = (used * 0.15 * confidence + 1) * lowLevel
        let arrival = soc - used
        return ArrivalEstimate(percent: arrival, low: arrival - spread, high: min(soc, arrival + spread), usedPercent: used,
                               kmShort: arrival < 0 ? -arrival * kmPerPercent / (aheadFactor * correction) : nil)
    }

    /// What the cold costs. A cold battery and the heater take more of each percent: 1 from
    /// 15 °C up, about 1.16 at 5 °C, 1.24 at 0 °C, at most 1.45. Unknown temperature: 1.
    static func temperatureFactor(celsius: Double?) -> Double {
        guard let t = celsius, t.isFinite else { return 1 }
        return min(1.45, max(1, 1 + 0.016 * (15 - t)))
    }

    /// What a cold start costs on top of the distance, in percent: the heater bringing a cold cabin
    /// (and battery) up to temperature in the first minutes. Nothing from 10 °C up, about 1.2 at
    /// 0 °C, at most 2.5. Short winter trips used 3–4 % for 4–5 km where the distance alone said 2.
    static func startCost(celsius: Double?) -> Double {
        guard let t = celsius, t.isFinite else { return 0 }
        return min(2.5, max(0, (10 - t) * 0.12))
    }

    /// `routeFactor` for a route from Apple.
    static func routeFactor(_ route: MKRoute) -> Double {
        routeFactor(distanceKm: route.distance / 1000, travelTime: route.expectedTravelTime, hasHighways: route.hasHighways)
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
    /// The same, each stretch weighted for the speed it was driven at (motorway costs more).
    var drivenWeightedKm: Double?
    var anchorDrivenWeightedKm: Double?
    /// The average speed of the route still ahead, from the latest route.
    var aheadAverageKmh: Double?
    /// The speed cost of the route still ahead (see `ArrivalEstimate.routeFactor`).
    var aheadFactor: Double?
    /// What finished trips have taught about this car, when the trip started.
    var correction: Double?
    /// What the cold costs today (see `ArrivalEstimate.temperatureFactor`).
    var temperatureFactor: Double?
    /// What was left at the last count, so a trip iOS interrupted shows its number straight away.
    var remainingKm: Double?
    /// What warming up costs (see `ArrivalEstimate.startCost`). Once the car reports during the
    /// trip, its level already has it in.
    var startCost: Double?
    var startCostAhead: Double { anchorAt <= startedAt ? (startCost ?? 0) : 0 }
    /// What this trip has used against what the plan said for the same stretches, in percent,
    /// summed over the car's reports (a charge in between is left out).
    var measuredPredicted: Double?
    var measuredActual: Double?
    /// The car has been charged during the trip.
    var charged: Bool?

    /// What the trip itself has shown: above 1, it uses more than the plan said. Pulled towards 1
    /// until a few percent have been measured, so a short stretch or whole-percent rounding can't
    /// swing it.
    var tripCorrection: Double {
        let prior = 4.0
        let ratio = ((measuredActual ?? 0) + prior) / ((measuredPredicted ?? 0) + prior)
        return min(1.5, max(0.7, ratio))
    }

    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: latitude, longitude: longitude) }

    /// From the last known level, over what's been driven since and what's left.
    func estimate(remainingKm: Double) -> ArrivalEstimate {
        let ahead = aheadFactor ?? ArrivalEstimate.speedFactor(averageKmh: aheadAverageKmh ?? averageKmh)
        return ArrivalEstimate.estimate(stateOfCharge: anchorSoc, kmPerPercent: kmPerPercent,
                                        weightedKm: drivenWeightedSinceAnchor + max(0, remainingKm) * ahead,
                                        aheadFactor: ahead, correction: (correction ?? 1) * (temperatureFactor ?? 1) * tripCorrection,
                                        startCost: startCostAhead, evidence: measuredPredicted ?? 0)
    }

    /// Driven since the last known level, weighted for speed. Plans from before the weighting
    /// count the plain distance at the route's average speed.
    var drivenWeightedSinceAnchor: Double {
        if let weighted = drivenWeightedKm { return max(0, weighted - (anchorDrivenWeightedKm ?? 0)) }
        return max(0, drivenKm - anchorDrivenKm) * ArrivalEstimate.speedFactor(averageKmh: averageKmh)
    }

    /// The phone moved `km` at about `kmh`.
    mutating func drove(km: Double, kmh: Double?) {
        drivenKm += km
        drivenWeightedKm = (drivenWeightedKm ?? 0) + km * ArrivalEstimate.speedFactor(averageKmh: kmh)
    }

    /// The car sent a newer level: start counting from it, and take its range as the new measure.
    mutating func carReported(stateOfCharge soc: Double, rangeKm: Double?, at date: Date) {
        guard date > anchorAt, soc >= 1 else { return }
        if soc > anchorSoc + 0.5 {
            // Higher than before: the car has been charged, and the drop says nothing about the drive.
            charged = true
        } else {
            // What the plan said this stretch would use, against what the car says it used. The
            // warm-up is counted on its own, so it doesn't pass for the road.
            let predicted = drivenWeightedSinceAnchor / kmPerPercent * (correction ?? 1) * (temperatureFactor ?? 1)
            let actual = anchorSoc - soc - startCostAhead
            if predicted > 0 {
                measuredPredicted = (measuredPredicted ?? 0) + predicted
                measuredActual = (measuredActual ?? 0) + max(0, actual)
            }
        }
        anchorSoc = soc
        anchorAt = date
        anchorDrivenKm = drivenKm
        anchorDrivenWeightedKm = drivenWeightedKm
        // Only when the level is high enough for the car's range to be a steady measure.
        if let km = rangeKm, km > 0, soc >= ArrivalEstimate.steadyLevel { kmPerPercent = km / soc }
    }
}

// MARK: - Learning from finished trips

/// After a trip, the car's next report says what the drive really used. Klar compares that with
/// what it worked out for the same distance, and keeps a running correction for the next trips.
enum TripLearning {
    /// A finished trip waiting for the car's next report.
    struct Pending: Codable, Equatable {
        var startSoc: Double
        var startedAt: Date
        /// What Klar worked out for the distance actually driven, before any correction.
        var predictedUsed: Double
        var arrivedAt: Date
        /// The warm-up's share of the trip, which the correction leaves alone.
        var startCost: Double? = nil
    }

    private static let correctionKey = "trip.correction"
    private static let tripsKey = "trip.learnedTrips"
    private static let pendingKey = "trip.pendingLearning"
    /// Short trips added up until together they're long enough to learn from: one 5 km trip is
    /// 2 %, and whole percents make that mostly rounding.
    private static let poolPredictedKey = "trip.poolPredicted"
    private static let poolActualKey = "trip.poolActual"

    static var correction: Double {
        let value = UserDefaults.standard.double(forKey: correctionKey)
        return value > 0 ? value : 1
    }
    static var learnedTrips: Int { UserDefaults.standard.integer(forKey: tripsKey) }

    static var pending: Pending? {
        get { UserDefaults.standard.data(forKey: pendingKey).flatMap { try? JSONDecoder().decode(Pending.self, from: $0) } }
        set { UserDefaults.standard.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: pendingKey) }
    }

    /// The car's report after a finished trip: learn from it, once.
    static func carReported(stateOfCharge soc: Double?, isCharging: Bool?, at date: Date) {
        guard let trip = pending, date > trip.arrivedAt else { return }
        pending = nil
        // Hours later, or after a charge, the drop says nothing about the drive.
        guard let soc, isCharging != true, date.timeIntervalSince(trip.arrivedAt) < 3 * 3600 else { return }
        let defaults = UserDefaults.standard
        let predicted = defaults.double(forKey: poolPredictedKey) + trip.predictedUsed
        let actual = defaults.double(forKey: poolActualKey) + max(-1, trip.startSoc - soc - (trip.startCost ?? 0))
        guard let next = updated(correction: correction, trips: learnedTrips, predictedUsed: predicted, actualUsed: actual) else {
            // Too little yet: keep it for the next trips, unless it's gone strange.
            let keep = predicted < 4 && actual > -2
            defaults.set(keep ? predicted : 0, forKey: poolPredictedKey)
            defaults.set(keep ? actual : 0, forKey: poolActualKey)
            return
        }
        defaults.set(0, forKey: poolPredictedKey)
        defaults.set(0, forKey: poolActualKey)
        defaults.set(next, forKey: correctionKey)
        defaults.set(learnedTrips + 1, forKey: tripsKey)
    }

    /// The new correction: drifts towards what this trip showed, more at first, never wildly.
    /// Nil when the trip was too short to say anything (a few percent is mostly rounding).
    nonisolated static func updated(correction: Double, trips: Int, predictedUsed: Double, actualUsed: Double) -> Double? {
        guard predictedUsed >= 4, actualUsed > 0 else { return nil }
        let ratio = min(1.5, max(0.67, actualUsed / predictedUsed))
        let weight = trips == 0 ? 0.6 : trips < 4 ? 0.4 : 0.25
        return min(1.4, max(0.7, correction + (ratio - correction) * weight))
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
    /// Closer than this is there, moving or not.
    private static let doorRadius: CLLocationDistance = 50
    /// Within `arrivalRadius`, standing still or crawling since then: parked near the destination.
    private var slowNearSince: Date?
    /// Standing still near the destination for this long is parked, not waiting at a light or in a queue.
    private static let parkedAfter: TimeInterval = 120
    /// CarPlay going away near the destination is the car switched off: there.
    private static let carPlayArrivalRadius: CLLocationDistance = 600
    /// Whether CarPlay has been connected during this trip, and is now.
    private var sawCarPlay = false
    private var inCarPlay = false
    private var carPlayTimer: Timer?
    /// The route's line, to see the car leave it (a detour, a missed turn) at once.
    private var routeLine: [MKMapPoint] = []
    private var offRouteFixes = 0
    private var carReads = 0
    private var lastPushLogged: Date?

    private let manager = CLLocationManager()
    private var lastLocation: CLLocation?
    /// The route's length the last time Apple was asked, where from, and how far the car had come.
    private var routeKm: Double?
    private var routeAskedAt: Date?
    private var drivenAtRoute: Double = 0
    private var routeTask: Task<Void, Never>?
    private var lastCarRead: Date?
    private let carReadInterval: TimeInterval = 180
    /// The car said it was charging at the last read: look again sooner, so the new level counts at once.
    private var carCharging = false
    /// The nearest the car has been to the destination (straight line) since the last route:
    /// moving well away from it means a wrong turn, and a new route is due now.
    private var closestSinceRoute: CLLocationDistance?
    private var fixes = 0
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
        // A trip still waiting for the car's report: what the car says now is the last word on it,
        // and from here on its reports belong to this trip.
        if let status = model.status {
            TripLearning.carReported(stateOfCharge: status.stateOfCharge, isCharging: status.isCharging,
                                     at: status.reportedAt ?? status.updatedAt)
        }
        TripLearning.pending = nil
        let coordinate = destination.placemark.coordinate
        let routeKm = route.map { $0.distance / 1000 }
        let average = route.flatMap { $0.expectedTravelTime > 0 ? $0.distance / $0.expectedTravelTime * 3.6 : nil }
        plan = TripPlan(name: destination.name ?? String(localized: "Destination"), latitude: coordinate.latitude, longitude: coordinate.longitude,
                        startedAt: Date(), kmPerPercent: perPercent, averageKmh: average,
                        anchorSoc: soc, anchorAt: model.status?.reportedAt ?? model.status?.updatedAt ?? Date())
        plan?.drivenWeightedKm = 0
        plan?.anchorDrivenWeightedKm = 0
        plan?.aheadAverageKmh = average
        plan?.aheadFactor = route.map(ArrivalEstimate.routeFactor)
        plan?.correction = TripLearning.correction
        plan?.temperatureFactor = ArrivalEstimate.temperatureFactor(celsius: model.outsideTemperature)
        plan?.startCost = ArrivalEstimate.startCost(celsius: model.outsideTemperature)
        arrived = false
        self.routeKm = routeKm
        routeAskedAt = Date()
        drivenAtRoute = 0
        closestSinceRoute = nil
        lastLocation = nil
        slowNearSince = nil
        manager.distanceFilter = 50
        // The level Klar knows may be older than the car's: read Fiat at once, again a minute in
        // (the car often reports when it's switched on), then every few minutes.
        lastCarRead = nil
        remainingKm = routeKm
        fixes = 0
        routeLine = route.map(Self.points) ?? []
        offRouteFixes = 0
        carReads = 0
        carCharging = false
        sawCarPlay = false
        inCarPlay = false
        // Driving now: the climate countdown has had its turn, and CarPlay shows one card.
        PreheatActivity.end()
        // Driving: the car has ended the climate itself; drop the countdown so it can't come back.
        CarModel.shared.preheatEndedByDriving()
        log("trip to \(plan?.name ?? "?"): \(Int(soc)) %, \(String(format: "%.2f", perPercent)) km a percent, correction \(String(format: "%.2f", TripLearning.correction)), \(model.outsideTemperature.map { "\(Int($0.rounded())) °C" } ?? "no temperature")")
        recompute()
        startActivity(model: model)
        follow()
    }

    /// The owner ended the trip, or it ran its course.
    func end() {
        carPlayTimer?.invalidate()
        carPlayTimer = nil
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
        fixes += 1
        if fixes == 1 || fixes % 50 == 0 { log("position \(fixes) in \(UIApplication.shared.applicationState == .active ? "front" : "background")") }
        let straight = location.distance(from: CLLocation(latitude: plan.latitude, longitude: plan.longitude))
        // Near isn't there: the last few hundred metres still show on the card. Arrived at the door,
        // or parked close by (slow for half a minute), not when a road merely passes nearby. Checked
        // before the jitter filter below, because a parked car's fixes barely move.
        let slow = location.speed >= 0 && location.speed * 3.6 < 8
        if straight < Self.arrivalRadius && slow {
            slowNearSince = slowNearSince ?? location.timestamp
        } else {
            slowNearSince = nil
        }
        // Every fix near the end (a parked car doesn't move 50 m), every 50 m before that.
        let filter = straight < Self.arrivalRadius + 200 ? kCLDistanceFilterNone : 50
        if manager.distanceFilter != filter { manager.distanceFilter = filter }
        checkCarPlay()
        // With CarPlay on, the car is running: wait for it to go off, or the door. Without it,
        // two minutes standing still near the destination (longer than a red light).
        if straight < Self.carPlayArrivalRadius, carPlayTimer == nil { watchCarPlay() }
        let reason = arrivalReason(straight: straight, now: location.timestamp)
        if let last = lastLocation {
            let step = location.distance(from: last)
            if step > 20 {
                let seconds = location.timestamp.timeIntervalSince(last.timestamp)
                let kmh = location.speed >= 0 ? location.speed * 3.6 : seconds > 0 ? step / seconds * 3.6 : nil
                plan.drove(km: step / 1000, kmh: kmh)
            }
        }
        if let reason {
            self.plan = plan
            log("arrived \(Int(straight)) m from \(plan.name), \(reason)")
            arrive()
            return
        }
        // GPS jitter at a standstill isn't driving.
        if let last = lastLocation, location.distance(from: last) <= 20 {
            self.plan = plan
            return
        }
        lastLocation = location
        self.plan = plan
        // Between route checks: the last route's length less what's been driven since, never
        // shorter than the straight line.
        if let routeKm {
            remainingKm = max(straight / 1000, routeKm - (plan.drivenKm - drivenAtRoute))
        } else {
            remainingKm = straight / 1000 * 1.3
        }
        recompute()
        // Off Apple's line by more than a street's width twice running, or heading away: a detour.
        if let off = Self.distance(from: location.coordinate, toLine: routeLine), off > 80 {
            offRouteFixes += 1
        } else {
            offRouteFixes = 0
        }
        let wrongWay = offRouteFixes >= 2 || (closestSinceRoute.map { straight > $0 + 300 } ?? false)
        closestSinceRoute = min(closestSinceRoute ?? straight, straight)
        askRouteIfDue(from: location, now: wrongWay)
        readCarIfDue()
    }

    /// Every 2 km or 3 minutes, and at once after a wrong turn, Apple's route from here: it follows
    /// detours and missed turns.
    private func askRouteIfDue(from location: CLLocation, now: Bool) {
        guard let plan, routeTask == nil else { return }
        let since = Date().timeIntervalSince(routeAskedAt ?? .distantPast)
        let due = (plan.drivenKm - drivenAtRoute) > 1 || since > 120 || (now && since > 15)
        guard due else { return }
        if now { log("off the route: asking for a new one") }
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
            self.routeLine = Self.points(route)
            self.offRouteFixes = 0
            self.log("new route: \(String(format: "%.1f", route.distance / 1000)) km")
            self.drivenAtRoute = driven
            self.closestSinceRoute = nil
            self.remainingKm = route.distance / 1000
            if route.expectedTravelTime > 0 {
                self.plan?.aheadAverageKmh = route.distance / route.expectedTravelTime * 3.6
            }
            self.plan?.aheadFactor = ArrivalEstimate.routeFactor(route)
            self.recompute()
        }
    }

    /// Every 3 minutes, the brand's numbers: when the car has sent a newer level, count from that.
    private func readCarIfDue() {
        let interval: TimeInterval = carReads == 0 ? 0 : (carReads == 1 || carCharging) ? 60 : carReadInterval
        guard Date().timeIntervalSince(lastCarRead ?? .distantPast) > interval else { return }
        lastCarRead = Date()
        carReads += 1
        Task {
            let model = CarModel.shared
            await model.refreshStatus()
            guard var plan, let status = model.status, let soc = status.stateOfCharge else { return }
            let before = plan.anchorAt
            plan.carReported(stateOfCharge: soc, rangeKm: model.rangeKm, at: status.reportedAt ?? status.updatedAt)
            if plan.anchorAt != before { log("car reported \(Int(soc)) % during the trip, counting from that, trip factor \(String(format: "%.2f", plan.tripCorrection))") }
            let charging = status.isCharging == true
            if charging != self.carCharging { log(charging ? "car is charging during the trip" : "car stopped charging") }
            self.carCharging = charging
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
        carPlayTimer?.invalidate()
        carPlayTimer = nil
        if let plan {
            // With the cold counted in, so the learning only takes up what speed and weather don't explain.
            let used = (plan.drivenWeightedSinceAnchor + Self.arrivalRadius / 1000) / plan.kmPerPercent * (plan.temperatureFactor ?? 1)
            TripLearning.pending = .init(startSoc: plan.anchorSoc, startedAt: plan.anchorAt, predictedUsed: used, arrivedAt: Date(),
                                         startCost: plan.startCostAhead)
            log("arrived after \(String(format: "%.1f", plan.drivenKm)) km and \(fixes) positions, about \(estimate?.rounded.arrival ?? -1) %")
        }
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

    // MARK: Arrival

    /// Why the car is there now, or nil. Never while it's still driving: a pin on the road you
    /// drive past to the car park was "arrived" 45–50 m out at 20 km/h.
    private func arrivalReason(straight: CLLocationDistance, now: Date) -> String? {
        let stillFor = slowNearSince.map { now.timeIntervalSince($0) } ?? -1
        if straight < Self.doorRadius && stillFor >= 10 { return "stopped at the door" }
        // With CarPlay on, the car is running: CarPlay going off says it's parked (see watchCarPlay).
        // Without it, two minutes still near the destination, longer than a red light; and five
        // minutes still is parked whatever CarPlay seems to say.
        if !inCarPlay && stillFor >= Self.parkedAfter { return "parked" }
        if stillFor >= 300 { return "parked 5 min" }
        return nil
    }

    // MARK: CarPlay

    /// Whether the phone is playing through CarPlay (or the car's audio) right now.
    private static var carAudio: Bool {
        AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .carAudio }
    }

    private func checkCarPlay() {
        let now = Self.carAudio
        if now != inCarPlay { log(now ? "CarPlay on" : "CarPlay off") }
        if now { sawCarPlay = true }
        inCarPlay = now
    }

    /// Near the destination, every few seconds: CarPlay going away is the car switched off, even
    /// when the parked phone sends no new positions.
    private func watchCarPlay() {
        carPlayTimer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, let plan = self.plan, !self.arrived else { return }
                self.checkCarPlay()
                guard let here = self.manager.location else { return }
                let straight = here.distance(from: CLLocation(latitude: plan.latitude, longitude: plan.longitude))
                // A parked phone sends few positions: look again here.
                if let reason = self.arrivalReason(straight: straight, now: Date()) {
                    self.log("arrived \(Int(straight)) m from \(plan.name), \(reason)")
                    self.arrive()
                    return
                }
                guard self.sawCarPlay, !self.inCarPlay, straight < Self.carPlayArrivalRadius else { return }
                self.log("arrived \(Int(straight)) m from \(plan.name), car off")
                self.arrive()
            }
        }
    }

    // MARK: The route's line

    private static func points(_ route: MKRoute) -> [MKMapPoint] {
        let line = route.polyline
        return (0..<line.pointCount).map { line.points()[$0] }
    }

    /// Metres from a position to the nearest part of the line; nil without a line.
    nonisolated static func distance(from coordinate: CLLocationCoordinate2D, toLine line: [MKMapPoint]) -> CLLocationDistance? {
        guard line.count >= 2 else { return nil }
        let p = MKMapPoint(coordinate)
        var best = CLLocationDistance.greatestFiniteMagnitude
        for i in 1..<line.count {
            let a = line[i - 1], b = line[i]
            let dx = b.x - a.x, dy = b.y - a.y
            let length = dx * dx + dy * dy
            let t = length > 0 ? max(0, min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / length)) : 0
            let nearest = MKMapPoint(x: a.x + t * dx, y: a.y + t * dy)
            best = min(best, p.distance(to: nearest))
        }
        return best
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
        guard #available(iOS 18.0, *) else { return note(String(localized: "Needs iOS 18 or later")) }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            return note(String(localized: "Live Activities are off for Klar. Turn them on in Settings › Apps › Klar."))
        }
        let attributes = ArrivalActivityAttributes(destination: plan.name, carName: model.carName, useMiles: model.useMiles)
        do {
            let activity = try Activity.request(attributes: attributes, content: .init(state: state, staleDate: nil), pushType: nil)
            activityProblem = nil
            log("started \(activity.id) state \(activity.activityState) of \(Activity<ArrivalActivityAttributes>.activities.count)")
        } catch {
            note(String(localized: "Couldn't show it on the Lock Screen: \(error.localizedDescription)"))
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
        UserDefaults.standard.set(Array(lines.suffix(300)), forKey: "tripActivityLog")
    }


    /// When the percent changes, or the distance has moved on for a minute.
    /// Whether the card would show another distance: tenths of a km below 10, whole km above.
    nonisolated static func distanceShowsDifferently(_ a: Double?, _ b: Double?) -> Bool {
        guard let a, let b else { return (a == nil) != (b == nil) }
        let step = min(a, b) < 10 ? 0.1 : 1
        return (a / step).rounded() != (b / step).rounded()
    }

    private func pushActivity() {
        guard let state = contentState() else { return }
        if let last = lastPushed, last.state.arrival == state.arrival, last.state.low == state.low, last.state.high == state.high,
           last.state.arrived == state.arrived, !Self.distanceShowsDifferently(last.state.remainingKm, state.remainingKm),
           Date().timeIntervalSince(last.at) < 60 { return }
        // The distance ticks down as you drive, like the map beside it; not more often than every 5 seconds.
        if let last = lastPushed, last.state.arrived == state.arrived, last.state.arrival == state.arrival,
           Date().timeIntervalSince(last.at) < 5 { return }
        lastPushed = (state, Date())
        let running = Activity<ArrivalActivityAttributes>.activities
        if running.isEmpty { log("update with no activity running: \(state.arrival) %") }
        // What the card was sent, twice a minute at most, to check it against the drive.
        if Date().timeIntervalSince(lastPushLogged ?? .distantPast) >= 30 || state.arrived {
            lastPushLogged = Date()
            let km = state.remainingKm.map { String(format: "%.1f km", $0) } ?? "no km"
            let front = UIApplication.shared.applicationState == .active ? "front" : "background"
            log("card: \(km), \(state.arrival) %, \(front), \(running.map { "\($0.activityState)" }.joined(separator: " "))")
        }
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

/// Whether the phone is playing through the car (CarPlay or the car's own audio), kept current
/// for views: plugged into the car means driving, even without a planned trip.
@MainActor
@Observable
final class CarAudioRoute {
    static let shared = CarAudioRoute()
    private(set) var isConnected = false

    private init() {
        update()
        NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.update() }
        }
    }

    private func update() {
        let connected = AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .carAudio }
        // Getting in and driving off without a planned trip: the climate is over too.
        if connected, !isConnected { CarModel.shared.preheatEndedByDriving() }
        isConnected = connected
    }
}

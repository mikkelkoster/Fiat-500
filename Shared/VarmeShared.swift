#if canImport(ActivityKit)
import ActivityKit
#endif
import Foundation

// Shared between the app and the widget extension: what the widgets show, and the Live Activity.

enum VarmeGroup {
    #if os(watchOS)
    static let id = "group.dk.koster.varme.watch"
    #else
    static let id = "group.dk.koster.varme"
    #endif
    static let snapshotKey = "snapshot"
    static var defaults: UserDefaults { UserDefaults(suiteName: id) ?? .standard }
}

/// Everything a widget needs, written by the app whenever the car's state changes.
struct CarSnapshot: Codable, Equatable {
    var carName: String
    var plate: String
    var stateOfCharge: Double?
    var rangeKm: Double?
    var useMiles: Bool
    var isCharging: Bool
    var isPluggedIn: Bool
    var isLocked: Bool?
    var preheatStartedAt: Date?
    var nextSchedule: String?
    /// Kept so snapshots written by older builds still decode; the app shows no car picture now.
    var hasCarImage: Bool
    var updatedAt: Date

    static let placeholder = CarSnapshot(carName: "500e", plate: "ED 35079", stateOfCharge: 100, rangeKm: 260, useMiles: false,
                                         isCharging: false, isPluggedIn: true, isLocked: true, preheatStartedAt: nil,
                                         nextSchedule: "Mon 07:30", hasCarImage: false, updatedAt: Date())

    static func load() -> CarSnapshot? {
        guard let data = VarmeGroup.defaults.data(forKey: VarmeGroup.snapshotKey) else { return nil }
        return try? JSONDecoder().decode(CarSnapshot.self, from: data)
    }

    func save() {
        VarmeGroup.defaults.set(try? JSONEncoder().encode(self), forKey: VarmeGroup.snapshotKey)
    }

    /// How long the car runs its climate before turning it off by itself. Fiat doesn't report it,
    /// so it's assumed: 15 minutes, the shortest seen on a 500e (a 2021 500e stops at 15, Klar's own 2022 at 30),
    /// so the countdown never says it's still on after the car has stopped.
    static let climateDuration: TimeInterval = 15 * 60

    var isPreheating: Bool {
        guard let preheatStartedAt else { return false }
        return Date().timeIntervalSince(preheatStartedAt) < Self.climateDuration
    }

    var rangeText: String {
        guard let rangeKm else { return "–" }
        return useMiles ? "\(Int(rangeKm / 1.609)) mi" : "\(Int(rangeKm)) km"
    }
}

#if canImport(ActivityKit) && os(iOS)
/// The preheat Live Activity: fixed facts in the attributes, the end time in the state.
struct PreheatActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var endDate: Date
        var warmBy: String?
        var stateOfCharge: Int?
        var rangeText: String?
    }
    var carName: String
    var plate: String
}

/// The trip Live Activity: the charge the car should arrive with, on the Lock Screen, in the
/// Dynamic Island and, from iOS 26, in CarPlay beside the map.
struct ArrivalActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// The best guess and the band around it, in whole percents.
        var arrival: Int
        var low: Int
        var high: Int
        var remainingKm: Double?
        /// The charge runs out before the destination.
        var short: Bool
        var arrived: Bool

        /// "38–45 %", or one number when the band is that narrow.
        var bandText: String { low == high ? "\(arrival) %" : "\(low)–\(high) %" }
    }
    var destination: String
    var carName: String
    var useMiles: Bool

    func distanceText(_ km: Double?) -> String? {
        guard let km else { return nil }
        let value = useMiles ? km / 1.609 : km
        let unit = useMiles ? "mi" : "km"
        return value < 10 ? String(format: "%.1f \(unit)", value) : "\(Int(value.rounded())) \(unit)"
    }
}
#endif

/// Deep links the widgets open the app with; the app sends the command.
enum VarmeLink {
    static let preheat = URL(string: "varme://preheat")!
    static let stop = URL(string: "varme://stop")!
    static let lock = URL(string: "varme://lock")!
    static let unlock = URL(string: "varme://unlock")!
    static let find = URL(string: "varme://find")!
    static let open = URL(string: "varme://open")!
    static let trip = URL(string: "varme://trip")!
}

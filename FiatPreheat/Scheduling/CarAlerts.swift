import Foundation
import UIKit
import UserNotifications

/// Notifications about the car, worked out by comparing each status read with the last one.
/// There is no server, so they arrive when the app reads the car: when it's open, and on the
/// background refreshes iOS grants (roughly every half hour to few hours, at iOS's discretion).
@MainActor
enum CarAlerts {
    enum Kind: String, CaseIterable, Identifiable {
        case charged, low, unlocked, service, lowVoltage
        var id: String { rawValue }
        var title: String {
            switch self {
            case .charged: String(localized: "Charging finished")
            case .low: String(localized: "Battery low")
            case .unlocked: String(localized: "Left unlocked")
            case .service: String(localized: "Service due")
            case .lowVoltage: String(localized: "12 V battery low")
            }
        }
        /// The notification that proves the alert gets through, one whole sentence per kind.
        var confirmTitle: String {
            switch self {
            case .charged: String(localized: "Charging finished alerts are on")
            case .low: String(localized: "Battery low alerts are on")
            case .unlocked: String(localized: "Left unlocked alerts are on")
            case .service: String(localized: "Service due alerts are on")
            case .lowVoltage: String(localized: "12 V battery low alerts are on")
            }
        }
    }

    static let lockCategoryID = "UNLOCKED"
    static let lockActionID = "LOCK_NOW"
    /// Below this the battery counts as low; it has to climb back over `lowReset` to warn again.
    static let lowLevel = 20.0
    static let lowReset = 25.0
    /// How long the car has to sit unlocked before the warning.
    static let unlockedGrace: TimeInterval = 10 * 60
    /// A service counts as due this close to it, by days or distance.
    static let serviceSoonDays = 30.0
    static let serviceSoonKm = 1000.0
    /// The 12 V battery is low under this. Resting, a healthy one reads 12.4–12.7 V; while the car
    /// charges it, about 14.5 V. A flat one is a common reason a car stops answering.
    static let lowVolts = 12.0
    static let voltsReset = 12.4

    static func serviceSoon(_ status: VehicleStatus) -> Bool {
        (status.serviceDays.map { $0 <= serviceSoonDays } ?? false) || (status.serviceKm.map { $0 <= serviceSoonKm } ?? false)
    }

    private static let defaults = UserDefaults.standard

    static func isOn(_ kind: Kind) -> Bool { defaults.bool(forKey: "alert.\(kind.rawValue)") }
    static func set(_ kind: Kind, _ on: Bool) { defaults.set(on, forKey: "alert.\(kind.rawValue)") }

    /// Posted when an alert is switched on, once notifications are allowed: proof they get through.
    static func confirm(_ kind: Kind) async {
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        guard settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional else { return }
        post(id: "confirm-\(kind.rawValue)", title: kind.confirmTitle, body: String(localized: "This is how they'll arrive."))
    }
    static var anyOn: Bool { Kind.allCases.contains(where: isOn) }

    private enum State {
        static let wasCharging = "alertState.wasCharging"
        static let lowSent = "alertState.lowSent"
        static let unlockedSince = "alertState.unlockedSince"
        static let unlockedSent = "alertState.unlockedSent"
        static let serviceSent = "alertState.serviceSent"
        static let lowVoltageSent = "alertState.lowVoltageSent"
        static let lastSoc = "alertState.lastSoc"
        static let plannedCharged = "alertState.plannedCharged"
    }

    static let plannedChargedID = "alert-charged-planned"

    /// Call with every fresh status; posts whatever changed into an alert.
    static func evaluate(_ status: VehicleStatus, carName: String, rangeText: String, now: Date = Date()) {
        // Charging finished.
        if let charging = status.isCharging {
            let lastSoc = defaults.object(forKey: State.lastSoc) as? Double
            let wasCharging = defaults.bool(forKey: State.wasCharging)
            let finished = chargeFinished(wasCharging: wasCharging, lastSoc: lastSoc, status: status)
            if wasCharging != charging || finished {
                KlarLog.add("charge: was \(wasCharging) now \(charging) plugged \(status.isPluggedIn.map(String.init) ?? "?") soc \(status.stateOfCharge.map { "\(Int($0))" } ?? "?") last \(lastSoc.map { "\(Int($0))" } ?? "?") finished \(finished) alertOn \(isOn(.charged)) report \(status.reportedAt.map { $0.formatted(date: .omitted, time: .shortened) } ?? "?")")
            }
            // A planned "should be charged" that has already gone off covers a plain finish.
            let plannedDelivered = (defaults.object(forKey: State.plannedCharged) as? Date).map { $0 <= now } ?? false
            if charging, isOn(.charged) {
                planChargedAlert(status, carName: carName, now: now)
            } else {
                cancelPlannedCharged()
            }
            if finished, isOn(.charged) {
                let level = status.stateOfCharge.map { "\(Int($0)) %" } ?? String(localized: "Charged")
                if plannedDelivered, (status.stateOfCharge ?? 100) >= 95 || status.isPluggedIn != true {
                    KlarLog.add("charged: covered by the planned alert")
                } else if let soc = status.stateOfCharge, soc < 95, status.isPluggedIn == true {
                    // Stopped well short of full and still plugged in: a pause, not a finish. The
                    // charger, a timer or the power company (smart charging, a busy grid) can do
                    // that, and neither the car nor Klar can tell which (seen 2026-12-03, Norlys).
                    post(id: "charged", title: String(localized: "\(carName) stopped charging at \(level)"),
                         body: String(localized: "Still plugged in. If you didn't expect it, your charger or power company may have paused it."))
                } else {
                    post(id: "charged", title: String(localized: "\(carName) is charged"), body: "\(level) · \(rangeText)")
                }
            }
            defaults.set(charging, forKey: State.wasCharging)
        }
        if let soc = status.stateOfCharge { defaults.set(soc, forKey: State.lastSoc) }

        // Low: once per dip under the line.
        if let soc = status.stateOfCharge {
            if soc < lowLevel, !defaults.bool(forKey: State.lowSent) {
                if isOn(.low), status.isCharging != true {
                    post(id: "low", title: String(localized: "Battery low"), body: String(localized: "\(carName) is at \(Int(soc)) % · \(rangeText)."))
                }
                defaults.set(true, forKey: State.lowSent)
            } else if soc >= lowReset {
                defaults.set(false, forKey: State.lowSent)
            }
        }

        // Service: once as it comes due, again after the next service resets the counters.
        if serviceSoon(status) {
            if !defaults.bool(forKey: State.serviceSent) {
                if isOn(.service) {
                    let daysText = status.serviceDays.map { String(localized: "\(Int($0)) days") }
                    let kmText = status.serviceKm.map { "\(Int($0)) km" }
                    let when: String
                    if let daysText, let kmText { when = String(localized: "\(daysText) or \(kmText)") } else { when = daysText ?? kmText ?? "" }
                    post(id: "service", title: String(localized: "\(carName) is due a service"), body: String(localized: "In \(when)."))
                }
                defaults.set(true, forKey: State.serviceSent)
            }
        } else if (status.serviceDays ?? 0) > serviceSoonDays * 2 {
            defaults.set(false, forKey: State.serviceSent)
        }

        // 12 V battery: once per dip.
        if let volts = status.auxBatteryVolts {
            if volts < lowVolts, !defaults.bool(forKey: State.lowVoltageSent) {
                if isOn(.lowVoltage) {
                    post(id: "lowVoltage", title: String(localized: "\(carName): 12 V battery low"),
                         body: String(localized: "It reads \(String(format: "%.1f", volts)) V. Driving or charging the car tops it up."))
                }
                defaults.set(true, forKey: State.lowVoltageSent)
            } else if volts >= voltsReset {
                defaults.set(false, forKey: State.lowVoltageSent)
            }
        }

        // Unlocked: only after it has stayed that way a while, so unlocking to get in doesn't warn.
        switch status.isLocked {
        case false?:
            let since = defaults.object(forKey: State.unlockedSince) as? Date ?? (status.reportedAt ?? now)
            defaults.set(since, forKey: State.unlockedSince)
            if now.timeIntervalSince(since) >= unlockedGrace, !defaults.bool(forKey: State.unlockedSent) {
                if isOn(.unlocked) {
                    post(id: "unlocked", title: String(localized: "\(carName) is unlocked"),
                         body: String(localized: "Since \(since.formatted(date: .omitted, time: .shortened))."), category: lockCategoryID)
                }
                defaults.set(true, forKey: State.unlockedSent)
            }
        case true?:
            defaults.removeObject(forKey: State.unlockedSince)
            defaults.set(false, forKey: State.unlockedSent)
        case nil:
            break
        }
    }

    /// iOS wakes Klar only now and then, so "charged" can come hours late or not at all. While the
    /// car charges and says how long it has left, a notification is booked for then: iOS delivers
    /// it even if Klar never runs. Each new read moves it, and it's withdrawn when charging stops.
    private static func planChargedAlert(_ status: VehicleStatus, carName: String, now: Date) {
        guard let minutes = status.minutesToFull, minutes > 0 else { return }
        let at = (status.reportedAt ?? now).addingTimeInterval(minutes * 60)
        guard at.timeIntervalSince(now) > 60 else { return }
        if let booked = defaults.object(forKey: State.plannedCharged) as? Date, abs(booked.timeIntervalSince(at)) < 120 { return }
        defaults.set(at, forKey: State.plannedCharged)
        let content = UNMutableNotificationContent()
        content.title = String(localized: "\(carName) should be charged by now")
        content.body = String(localized: "The car expected to finish at \(at.formatted(date: .omitted, time: .shortened)). Open Klar to see the battery.")
        content.sound = .default
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: at.timeIntervalSince(now), repeats: false)
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: plannedChargedID, content: content, trigger: trigger)) { error in
            KlarLog.add("charged planned for \(at.formatted(date: .omitted, time: .shortened))" + (error.map { " failed: \($0.localizedDescription)" } ?? ""))
        }
    }

    private static func cancelPlannedCharged() {
        guard let booked = defaults.object(forKey: State.plannedCharged) as? Date else { return }
        defaults.removeObject(forKey: State.plannedCharged)
        guard booked > Date() else { return }
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: [plannedChargedID])
        KlarLog.add("charged plan withdrawn: not charging")
    }

    /// Switching "Charging finished" off takes back a booked one too.
    static func setChargedOff() { cancelPlannedCharged() }

    /// Charging has finished since the last look: Klar saw it charging and now it isn't; or, since
    /// iOS lets Klar look only now and then, the whole charge happened in between, which shows as
    /// a car still plugged in, not charging, and at least 5 points fuller than last time.
    nonisolated static func chargeFinished(wasCharging: Bool, lastSoc: Double?, status: VehicleStatus) -> Bool {
        guard status.isCharging == false else { return false }
        if wasCharging { return true }
        guard status.isPluggedIn == true, let soc = status.stateOfCharge, let lastSoc else { return false }
        return soc - lastSoc >= 5
    }

    private static func post(id: String, title: String, body: String, category: String? = nil) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        if let category { content.categoryIdentifier = category }
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "alert-\(id)", content: content, trigger: nil)) { error in
            KlarLog.add("posted alert-\(id)" + (error.map { " failed: \($0.localizedDescription)" } ?? ""))
        }
    }
}

/// The lines kept in "statusLog" (last 150), safe from any thread. Read with Copy diagnostics.
enum KlarLog {
    nonisolated static func add(_ line: String) {
        let stamp = Date().formatted(date: .abbreviated, time: .standard)
        var lines = UserDefaults.standard.stringArray(forKey: "statusLog") ?? []
        lines.append("\(stamp) \(line)")
        UserDefaults.standard.set(Array(lines.suffix(150)), forKey: "statusLog")
    }
}

/// Why alerts that are switched on can't arrive, in the owner's words, or nil when nothing stops them.
@MainActor
enum AlertReadiness {
    static func problem() async -> String? {
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        switch settings.authorizationStatus {
        case .denied: return String(localized: "Notifications are off for Klar in iOS Settings.")
        case .notDetermined: return nil
        default: break
        }
        if settings.alertSetting == .disabled, settings.lockScreenSetting == .disabled, settings.notificationCenterSetting == .disabled {
            return String(localized: "Notifications for Klar are set not to show anywhere.")
        }
        if UIApplication.shared.backgroundRefreshStatus != .available {
            return String(localized: "Background App Refresh is off, so Klar can only check the car while it's open.")
        }
        if ProcessInfo.processInfo.isLowPowerModeEnabled {
            return String(localized: "Low Power Mode is on, so iOS lets Klar check the car less often.")
        }
        return nil
    }
}

/// What support needs to tell why an alert didn't arrive, as text the owner can paste into an email.
/// No account details, VIN or location.
@MainActor
enum Diagnostics {
    static func report() async -> String {
        let info = Bundle.main.infoDictionary
        let n = await UNUserNotificationCenter.current().notificationSettings()
        func text(_ s: UNNotificationSetting) -> String {
            switch s { case .enabled: "on"; case .disabled: "off"; case .notSupported: "n/a"; @unknown default: "?" }
        }
        let auth: String = switch n.authorizationStatus {
        case .authorized: "allowed"; case .denied: "denied"; case .notDetermined: "not asked"
        case .provisional: "provisional"; case .ephemeral: "ephemeral"; @unknown default: "?"
        }
        let bg: String = switch UIApplication.shared.backgroundRefreshStatus {
        case .available: "on"; case .denied: "off"; case .restricted: "restricted"; @unknown default: "?"
        }
        let status = CarModel.shared.status
        let unlock = Unlock.shared
        var lines = [
            "Klar \(info?["CFBundleShortVersionString"] as? String ?? "?") (\(info?["CFBundleVersion"] as? String ?? "?")), iOS \(UIDevice.current.systemVersion)",
            "Notifications: \(auth), alert \(text(n.alertSetting)), lock screen \(text(n.lockScreenSetting)), centre \(text(n.notificationCenterSetting)), sound \(text(n.soundSetting)), summary \(n.scheduledDeliverySetting == .enabled ? "on" : "off")",
            "Background App Refresh: \(bg), Low Power Mode: \(ProcessInfo.processInfo.isLowPowerModeEnabled ? "on" : "off")",
            "Alerts on: " + CarAlerts.Kind.allCases.filter(CarAlerts.isOn).map(\.rawValue).joined(separator: ", "),
            "Car: charging \(status?.isCharging.map(String.init) ?? "?"), plugged \(status?.isPluggedIn.map(String.init) ?? "?"), soc \(status?.stateOfCharge.map { "\(Int($0))" } ?? "?"), report \(status?.reportedAt?.formatted() ?? "?")",
            "Unlock: purchased \(unlock.purchased), paid app \(unlock.paidApp)",
            "--- log",
        ]
        lines += UserDefaults.standard.stringArray(forKey: "statusLog") ?? []
        return lines.joined(separator: "\n")
    }
}

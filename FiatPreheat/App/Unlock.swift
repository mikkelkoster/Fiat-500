import Foundation
import Observation
import StoreKit
import UIKit
import UserNotifications

/// Klar is free to download and to try with the owner's own car: everything to look at (battery,
/// range, where the car is, trips, widgets, alerts) and planning a trip with the arrival charge.
/// A subscription (monthly or yearly) unlocks everything that controls the car: climate,
/// schedules, locking, lights, the boot, charging, and following trips. Everyone gets all of it
/// free for the first 14 days, with no sign-up, to see what it is worth.
///
/// Two groups keep everything for good, with no subscription:
/// - Klar 1.0 and 1.1 were sold as paid apps. Anyone whose first download was one of those builds
///   has everything: the App Store's signed app transaction says which build that was.
/// - Klar 1.2 sold a one-time unlock (`productID`). It is no longer for sale, and nothing in Klar
///   offers it, but whoever bought it keeps it: the App Store still reports the purchase.
@MainActor
@Observable
final class Unlock {
    static let shared = Unlock()

    /// The one-time unlock from 1.2, no longer for sale. Kept so Restore purchase and the
    /// entitlements still recognise those who bought it.
    static let productID = "dk.koster.varme.unlock"
    /// The subscriptions, in one subscription group.
    static let monthlyID = "dk.koster.varme.plus.monthly"
    static let yearlyID = "dk.koster.varme.plus.yearly"
    nonisolated static let subscriptionIDs: Set<String> = [monthlyID, yearlyID]

    /// The paid app was builds 1–4 (1.0 and 1.1); 1.2 starts at build 10, so a resubmitted 1.1
    /// still counts. `originalAppVersion` is the build number (CFBundleVersion) on iOS.
    nonisolated static let lastPaidBuild = 9
    /// Days with everything open, counted from the first launch of the version that has the subscription.
    nonisolated static let trialDays = 14
    private static let trialReminderID = "trial-reminder"

    /// Commands anyone may send: stopping the climate, waking the car for fresh numbers, asking where it is.
    static let freeCommands: Set<RemoteCommand> = [.preconditionOff, .deepRefresh, .locate]

    private(set) var purchased: Bool { didSet { defaults.set(purchased, forKey: Keys.purchased) } }
    private(set) var paidApp: Bool { didSet { defaults.set(paidApp, forKey: Keys.paidApp) } }
    private(set) var subscribed: Bool { didSet { defaults.set(subscribed, forKey: Keys.subscribed) } }
    private(set) var monthly: Product?
    private(set) var yearly: Product?
    private(set) var busy = false
    private(set) var message: String?
    /// When the free days began. Kept in the Keychain, which survives deleting and reinstalling the app.
    private(set) var trialStart: Date

    private let defaults = UserDefaults.standard
    private var updates: Task<Void, Never>?
    private var productsLoaded = false

    private enum Keys {
        static let purchased = "unlock.purchased"
        static let paidApp = "unlock.paidApp"
        static let subscribed = "unlock.subscribed"
        static let trialStart = "unlock.trialStart"
    }

    private init() {
        purchased = defaults.bool(forKey: Keys.purchased)
        paidApp = defaults.bool(forKey: Keys.paidApp)
        subscribed = defaults.bool(forKey: Keys.subscribed)
        let saved = TrialStore.load() ?? defaults.object(forKey: Keys.trialStart) as? Date
        trialStart = saved ?? .now
        if saved == nil { TrialStore.save(trialStart) }
        defaults.set(trialStart, forKey: Keys.trialStart)
    }

    /// Everything is open: subscribed, bought, bought the paid app, or the sample car (which is for trying it all).
    var isUnlocked: Bool {
        if UserDefaults.standard.bool(forKey: "demoLocked") { return purchased || subscribed }
        #if DEBUG
        // Builds installed from Xcode (the developer's own phone) have everything.
        return true
        #else
        return purchased || paidApp || subscribed || inTrial || Demo.isActive
        #endif
    }

    /// Whole days of free use left, counting today; 0 once they are over.
    var trialDaysLeft: Int { Self.trialDaysLeft(start: trialStart, now: .now) }
    var inTrial: Bool { trialDaysLeft > 0 }

    /// Paid for in some way (or the paid app), as opposed to open for another reason (the sample
    /// car, a build from Xcode). Settings offers the purchase until this is true, so App Review
    /// can find it on the sample car.
    var owned: Bool { ownsForever || subscribed }

    /// The old one-time unlock or the paid app: open for good, nothing to renew or cancel.
    var ownsForever: Bool { purchased || paidApp }

    func allows(_ command: RemoteCommand) -> Bool {
        isUnlocked || Self.freeCommands.contains(command)
    }

    /// Call once at launch: listens for purchases made elsewhere (another device, Ask to Buy,
    /// a renewal, a refund) and checks what this Apple Account owns.
    func start() {
        guard updates == nil else { return }
        // A family member's purchase can reach this phone while Klar sits in the background;
        // look again each time Klar comes to the front instead of only at launch.
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification,
                                               object: nil, queue: .main) { [weak self] _ in
            Task { await self?.refresh() }
        }
        updates = Task.detached { [weak self] in
            for await update in Transaction.updates {
                if case .verified(let transaction) = update { await transaction.finish() }
                await self?.refresh()
            }
        }
        Task { await refresh(); await loadProducts() }
    }

    func loadProducts() async {
        guard !productsLoaded else { return }
        guard let found = try? await Product.products(for: Self.subscriptionIDs.sorted()) else { return }
        productsLoaded = true
        monthly = found.first { $0.id == Self.monthlyID }
        yearly = found.first { $0.id == Self.yearlyID }
    }

    /// Reads the purchases and the original download from the App Store's signed records.
    func refresh() async {
        var owns = false
        var subscribedNow = false
        var seen: [String] = []
        for await entitlement in Transaction.currentEntitlements {
            switch entitlement {
            case .verified(let transaction):
                // .purchased (this Apple Account) or .familyShared (a family member's purchase):
                // both unlock. Logged so support can tell which one a phone has.
                seen.append("\(transaction.productID) \(transaction.ownershipType.rawValue)\(transaction.revocationDate == nil ? "" : " revoked")")
                guard transaction.revocationDate == nil else { continue }
                if transaction.productID == Self.productID { owns = true }
                if Self.isSubscription(productID: transaction.productID) { subscribedNow = true }
            case .unverified(let transaction, let error):
                seen.append("\(transaction.productID) unverified: \(error.localizedDescription)")
            }
        }
        if owns != purchased || subscribedNow != subscribed || !seen.isEmpty {
            KlarLog.add("unlock: entitlements [\(seen.joined(separator: "; "))] owns \(owns) subscribed \(subscribedNow)")
        }
        purchased = owns
        subscribed = subscribedNow
        if !paidApp, case .verified(let app)? = try? await AppTransaction.shared {
            paidApp = Self.boughtAsPaidApp(originalAppVersion: app.originalAppVersion)
        }
        await updateTrialReminder()
    }

    /// One notice two days before the free days end, at 18:00, so the end is no surprise. Only if
    /// notifications are already allowed (Klar doesn't ask for them just for this), and never for
    /// someone who has paid.
    private func updateTrialReminder() async {
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: [Self.trialReminderID])
        guard !owned, let when = Self.trialReminderDate(start: trialStart), when > .now else { return }
        let settings = await center.notificationSettings()
        guard settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional else { return }
        let content = UNMutableNotificationContent()
        content.title = "Klar"
        content.body = String(localized: "Two days left of your free trial. Subscribe to keep climate, schedules and locking.")
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: when.timeIntervalSinceNow, repeats: false)
        try? await center.add(UNNotificationRequest(identifier: Self.trialReminderID, content: content, trigger: trigger))
    }

    /// The first download was a build sold as a paid app. The sandbox (TestFlight, Xcode) always
    /// says "1.0", which is not a build number, so testers see the free version.
    nonisolated static func boughtAsPaidApp(originalAppVersion: String) -> Bool {
        guard let build = Int(originalAppVersion) else { return false }
        return build >= 1 && build <= lastPaidBuild
    }

    nonisolated static func trialDaysLeft(start: Date, now: Date) -> Int {
        let left = start.addingTimeInterval(TimeInterval(trialDays) * 86_400).timeIntervalSince(now)
        return left > 0 ? min(trialDays, Int((left / 86_400).rounded(.up))) : 0
    }

    /// 18:00 on the day two days before the free days end.
    nonisolated static func trialReminderDate(start: Date, calendar: Calendar = .current) -> Date? {
        guard let day = calendar.date(byAdding: .day, value: trialDays - 2, to: start) else { return nil }
        return calendar.date(bySettingHour: 18, minute: 0, second: 0, of: day)
    }

    nonisolated static func isSubscription(productID: String) -> Bool {
        subscriptionIDs.contains(productID)
    }

    /// How much cheaper a year is than twelve months, in whole percent; nil when it is not cheaper.
    nonisolated static func yearlySavingPercent(monthly: Double, yearly: Double) -> Int? {
        let full = monthly * 12
        guard monthly > 0, yearly > 0, yearly < full else { return nil }
        return Int(((full - yearly) / full * 100).rounded())
    }

    /// Buys the subscription the owner picked.
    func buy(_ product: Product?) async {
        message = nil
        if product == nil { await loadProducts() }
        guard let product else {
            message = String(localized: "The App Store didn't answer. Check the connection and try again.")
            return
        }
        busy = true
        defer { busy = false }
        do {
            switch try await product.purchase() {
            case .success(.verified(let transaction)):
                await transaction.finish()
                if Self.isSubscription(productID: product.id) { subscribed = true }
            case .success(.unverified):
                message = String(localized: "The App Store couldn't confirm the purchase. Try Restore purchase.")
            case .pending:
                message = String(localized: "Waiting for approval. Klar unlocks as soon as it's approved.")
            case .userCancelled:
                break
            @unknown default:
                break
            }
        } catch {
            message = error.localizedDescription
        }
    }

    /// Asks the App Store again for what this Apple Account owns; it may ask the owner to sign in.
    func restore() async {
        message = nil
        busy = true
        defer { busy = false }
        do {
            try await AppStore.sync()
            await refresh()
            if !owned {
                message = String(localized: "No purchase or subscription found for this Apple Account. If someone in your family bought Klar, check that Purchase Sharing is on in Family Sharing, and that this iPhone uses your own Apple Account for Media & Purchases.")
            }
        } catch {
            message = error.localizedDescription
        }
    }

    /// Opens the App Store's own screen to change or cancel the subscription.
    func manageSubscription() async {
        guard let scene = UIApplication.shared.connectedScenes.first(where: { $0 is UIWindowScene }) as? UIWindowScene else { return }
        try? await AppStore.showManageSubscriptions(in: scene)
    }

    /// What Siri, the Watch and Control Center say when the free version is asked to control the car.
    static let lockedMessage = String(localized: "Climate, locking and lights are part of Klar's subscription. Open Klar to subscribe.")
}

/// The day the free days began, in the Keychain: it stays when the app is deleted, so reinstalling
/// doesn't give another 14 days.
private enum TrialStore {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "dk.koster.varme.trial",
        kSecAttrAccount as String: "start",
    ]

    static func load() -> Date? {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var found: AnyObject?
        guard SecItemCopyMatching(request as CFDictionary, &found) == errSecSuccess,
              let data = found as? Data, let text = String(data: data, encoding: .utf8),
              let seconds = TimeInterval(text) else { return nil }
        return Date(timeIntervalSince1970: seconds)
    }

    static func save(_ date: Date) {
        let data = Data(String(date.timeIntervalSince1970).utf8)
        if SecItemUpdate(query as CFDictionary, [kSecValueData as String: data] as CFDictionary) == errSecItemNotFound {
            var add = query
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            SecItemAdd(add as CFDictionary, nil)
        }
    }
}

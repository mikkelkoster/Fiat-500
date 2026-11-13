import Foundation
import Observation
import StoreKit

/// Klar is free to download and to try with the owner's own car: everything to look at (battery,
/// range, where the car is, trips, widgets, alerts), planning a trip with the arrival charge, and
/// one trip followed live in CarPlay. One purchase, no subscription, unlocks everything that
/// controls the car: climate, schedules, locking, lights, the boot, charging, and following trips.
///
/// Klar 1.0 and 1.1 were sold as paid apps. Anyone whose first download was one of those builds
/// has everything, with no purchase: the App Store's signed app transaction says which build that was.
@MainActor
@Observable
final class Unlock {
    static let shared = Unlock()

    static let productID = "dk.koster.varme.unlock"
    /// The paid app was builds 1–4 (1.0 and 1.1); 1.2 starts at build 10, so a resubmitted 1.1
    /// still counts. `originalAppVersion` is the build number (CFBundleVersion) on iOS.
    nonisolated static let lastPaidBuild = 9
    /// Trips followed live before Start trip needs the unlock.
    static let freeTrips = 1

    /// Commands anyone may send: stopping the climate, waking the car for fresh numbers, asking where it is.
    static let freeCommands: Set<RemoteCommand> = [.preconditionOff, .deepRefresh, .locate]

    private(set) var purchased: Bool { didSet { defaults.set(purchased, forKey: Keys.purchased) } }
    private(set) var paidApp: Bool { didSet { defaults.set(paidApp, forKey: Keys.paidApp) } }
    private(set) var product: Product?
    private(set) var busy = false
    private(set) var message: String?

    private let defaults = UserDefaults.standard
    private var updates: Task<Void, Never>?

    private enum Keys {
        static let purchased = "unlock.purchased"
        static let paidApp = "unlock.paidApp"
        static let tripsUsed = "unlock.tripsUsed"
    }

    private init() {
        purchased = defaults.bool(forKey: Keys.purchased)
        paidApp = defaults.bool(forKey: Keys.paidApp)
    }

    /// Everything is open: bought, bought the paid app, or the sample car (which is for trying it all).
    var isUnlocked: Bool {
        if UserDefaults.standard.bool(forKey: "demoLocked") { return purchased }
        #if DEBUG
        // Builds installed from Xcode (the developer's own phone) have everything.
        return true
        #else
        return purchased || paidApp || Demo.isActive
        #endif
    }

    /// Bought (or the paid app), as opposed to open for another reason (the sample car, a build
    /// from Xcode). Settings offers the purchase until this is true, so App Review can find it on
    /// the sample car.
    var owned: Bool { purchased || paidApp }

    func allows(_ command: RemoteCommand) -> Bool {
        isUnlocked || Self.freeCommands.contains(command)
    }

    var freeTripsLeft: Int { max(0, Self.freeTrips - defaults.integer(forKey: Keys.tripsUsed)) }
    var canStartTrip: Bool { isUnlocked || freeTripsLeft > 0 }

    /// Counts a trip started on the free version.
    func tripStarted() {
        guard !isUnlocked else { return }
        defaults.set(defaults.integer(forKey: Keys.tripsUsed) + 1, forKey: Keys.tripsUsed)
    }

    /// The price as the App Store shows it in the owner's country, e.g. "€7.99".
    var price: String? { product?.displayPrice }

    /// Call once at launch: listens for purchases made elsewhere (another device, Ask to Buy,
    /// a refund) and checks what this Apple Account owns.
    func start() {
        guard updates == nil else { return }
        updates = Task.detached { [weak self] in
            for await update in Transaction.updates {
                if case .verified(let transaction) = update { await transaction.finish() }
                await self?.refresh()
            }
        }
        Task { await refresh(); await loadProduct() }
    }

    func loadProduct() async {
        guard product == nil else { return }
        product = try? await Product.products(for: [Self.productID]).first
    }

    /// Reads the purchase and the original download from the App Store's signed records.
    func refresh() async {
        var owns = false
        for await entitlement in Transaction.currentEntitlements {
            if case .verified(let transaction) = entitlement,
               transaction.productID == Self.productID, transaction.revocationDate == nil {
                owns = true
            }
        }
        purchased = owns
        if !paidApp, case .verified(let app)? = try? await AppTransaction.shared {
            paidApp = Self.boughtAsPaidApp(originalAppVersion: app.originalAppVersion)
        }
    }

    /// The first download was a build sold as a paid app. The sandbox (TestFlight, Xcode) always
    /// says "1.0", which is not a build number, so testers see the free version.
    nonisolated static func boughtAsPaidApp(originalAppVersion: String) -> Bool {
        guard let build = Int(originalAppVersion) else { return false }
        return build >= 1 && build <= lastPaidBuild
    }

    func buy() async {
        message = nil
        await loadProduct()
        guard let product else {
            message = "The App Store didn't answer. Check the connection and try again."
            return
        }
        busy = true
        defer { busy = false }
        do {
            switch try await product.purchase() {
            case .success(.verified(let transaction)):
                await transaction.finish()
                purchased = true
            case .success(.unverified):
                message = "The App Store couldn't confirm the purchase. Try Restore purchase."
            case .pending:
                message = "Waiting for approval. Klar unlocks as soon as it's approved."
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
            if !isUnlocked { message = "No purchase found for this Apple Account." }
        } catch {
            message = error.localizedDescription
        }
    }

    /// What Siri, the Watch and Control Center say when the free version is asked to control the car.
    static let lockedMessage = "Climate, locking and lights are part of Klar's one-time unlock. Open Klar to unlock."
}

import SwiftUI
import StoreKit

/// The unlock, kept calm: one headline, three things it opens, two plans side by side, one green
/// button. What App Review requires stays on screen (price, period, renewal, Restore, Terms, Privacy)
/// in as little space as it can; the rest of the legal text lives in Terms of Use and Privacy Policy.
struct UnlockSheet: View {
    @Environment(\.dismiss) private var dismiss
    private var unlock = Unlock.shared
    @State private var selection: Plan = .yearly

    private enum Plan: CaseIterable {
        case yearly, monthly
    }

    private let termsURL = URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!
    private let privacyURL = URL(string: "https://klar-car.vercel.app/privacy.html")!

    private func product(for plan: Plan) -> Product? {
        switch plan {
        case .yearly: unlock.yearly
        case .monthly: unlock.monthly
        }
    }

    private var available: [Plan] { Plan.allCases.filter { product(for: $0) != nil } }
    /// The picked plan, or the first one the App Store returned if the picked one is missing.
    private var chosen: Plan? { available.contains(selection) ? selection : available.first }
    private var chosenProduct: Product? { chosen.flatMap { product(for: $0) } }

    private var savingPercent: Int? {
        guard let monthly = unlock.monthly, let yearly = unlock.yearly else { return nil }
        return Unlock.yearlySavingPercent(monthly: Double(truncating: monthly.price as NSDecimalNumber),
                                          yearly: Double(truncating: yearly.price as NSDecimalNumber))
    }

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Subscription", title: "Unlock Klar") { dismiss() }
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if unlock.inTrial {
                        Text("\(unlock.trialDaysLeft) days of free use left")
                            .font(V.sora(13, .semibold)).foregroundStyle(V.ground)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .background(Capsule().fill(V.text))
                    }
                    VStack(spacing: 10) {
                        FeatureRow(label: "Climate and schedules") { ClimateArt() }
                        FeatureRow(label: "Lock, unlock and lights") { LockArt() }
                        FeatureRow(label: "Charge on arrival in CarPlay") { ArrivalArt() }
                    }
                    // The two subscriptions are separate: said here, where the price is.
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Klar is an add-on").font(V.body).foregroundStyle(V.text)
                        Text("You still need your car brand's own paid plan (My Remote, Connect PLUS on newer Fiats, or Uconnect Services). Klar's subscription unlocks climate, schedules, locking, lights, the boot and trips in CarPlay. Battery, range and location stay free.")
                            .font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, V.gutter)
                .padding(.top, 14)
                .padding(.bottom, 20)
            }
            .scrollBounceBehavior(.basedOnSize)

            VStack(spacing: 12) {
                if available.count > 1 {
                    HStack(spacing: 10) {
                        ForEach(available, id: \.self) { plan in
                            if let product = product(for: plan) { planCard(plan, product) }
                        }
                    }
                }
                if let message = unlock.message {
                    Text(message).font(V.label).foregroundStyle(V.textMuted)
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                }
                VButton(title: buttonTitle, loading: unlock.busy, glass: true) {
                    Task { await unlock.buy(chosenProduct) }
                }
                .disabled(unlock.busy || chosenProduct == nil)
                if let product = chosenProduct {
                    Text(renewalTerms(product))
                        .font(V.sora(12)).foregroundStyle(V.textMuted)
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                }
                HStack(spacing: 18) {
                    Button("Restore") { Task { await unlock.restore() } }
                        .disabled(unlock.busy)
                    Link("Terms", destination: termsURL)
                    Link("Privacy", destination: privacyURL)
                }
                .font(V.sora(13)).foregroundStyle(V.textMuted)
                .frame(minHeight: 32)
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 8)
            .padding(.bottom, 12)
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        .task { await unlock.loadProducts() }
        .onChange(of: unlock.owned) { _, open in
            if open { Haptics.tap(.medium); dismiss() }
        }
    }

    private var buttonTitle: String { String(localized: "Subscribe") }

    /// What App Review requires next to the buy button: price, period and that it renews. How to cancel
    /// lives in Terms of Use.
    private func renewalTerms(_ product: Product) -> String {
        if chosen == .yearly {
            return String(localized: "\(product.displayPrice) a year. Renews automatically until you cancel in Settings.")
        }
        return String(localized: "\(product.displayPrice) a month. Renews automatically until you cancel in Settings.")
    }

    private func planCard(_ plan: Plan, _ product: Product) -> some View {
        let picked = chosen == plan
        let title: LocalizedStringKey = plan == .yearly ? "Yearly" : "Monthly"
        let unit: LocalizedStringKey = plan == .yearly ? "a year" : "a month"
        return Button { selection = plan } label: {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text(title).font(V.sora(15, .semibold)).foregroundStyle(V.text)
                    if plan == .yearly, let percent = savingPercent {
                        Text("−\(percent) %").font(V.sora(11, .semibold)).foregroundStyle(V.ground)
                            .padding(.horizontal, 7).padding(.vertical, 2)
                            .background(Capsule().fill(V.text))
                    }
                }
                Text(product.displayPrice).font(V.sora(22, .semibold)).foregroundStyle(V.text)
                Text(unit).font(V.label).foregroundStyle(V.textMuted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous)
                .strokeBorder(picked ? V.positive : Color.clear, lineWidth: 2))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(picked ? .isSelected : [])
    }
}

/// One feature as a full-width row: a small picture and its name.
private struct FeatureRow<Art: View>: View {
    let label: LocalizedStringKey
    @ViewBuilder var art: () -> Art

    var body: some View {
        HStack(spacing: 16) {
            art().frame(width: 84, height: 72)
            Text(label).font(V.sora(17, .medium)).foregroundStyle(V.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
    }
}

/// A temperature dial: the cabin warming to 21°.
private struct ClimateArt: View {
    var body: some View {
        ZStack {
            Circle().trim(from: 0.12, to: 0.88).stroke(V.textFaint.opacity(0.35), style: StrokeStyle(lineWidth: 6, lineCap: .round))
                .rotationEffect(.degrees(90))
            Circle().trim(from: 0.12, to: 0.68).stroke(V.positive, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                .rotationEffect(.degrees(90))
            Text("21°").font(V.sora(20, .semibold)).foregroundStyle(V.text)
        }
        .frame(width: 66, height: 66)
    }
}

/// The lock slider, mid-swipe.
private struct LockArt: View {
    var body: some View {
        ZStack(alignment: .leading) {
            Capsule().fill(V.ground.opacity(0.6)).frame(width: 74, height: 34)
            Capsule().fill(V.positive.opacity(0.25)).frame(width: 52, height: 34)
            Circle().fill(V.positive).frame(width: 28, height: 28).padding(.leading, 23)
                .overlay { Image(systemName: "lock.fill").font(.system(size: 12, weight: .bold)).foregroundStyle(V.ground).offset(x: 11.5) }
        }
    }
}

/// The charge the car will arrive with.
private struct ArrivalArt: View {
    var body: some View {
        ZStack {
            Circle().stroke(V.textFaint.opacity(0.35), lineWidth: 6)
            Circle().trim(from: 0, to: 0.62).stroke(V.positive, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                .rotationEffect(.degrees(-90))
            VStack(spacing: 0) {
                Text("62%").font(V.sora(17, .semibold)).foregroundStyle(V.text)
                Text("on arrival").font(V.sora(9)).foregroundStyle(V.textMuted)
            }
        }
        .frame(width: 66, height: 66)
    }
}

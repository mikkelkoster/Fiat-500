import SwiftUI

/// The one-time unlock: what it opens, the price from the App Store, Restore purchase.
struct UnlockSheet: View {
    @Environment(\.dismiss) private var dismiss
    private var unlock = Unlock.shared

    private let features: [(icon: String, title: String, detail: String)] = [
        ("navigation-arrow", "Charge on arrival in CarPlay", "Follow every trip right beside the map, on the Lock Screen and in the Dynamic Island."),
        ("flame", "Climate", "Warm or cool the car from your iPhone, Apple Watch, Siri or Control Center."),
        ("clock", "Schedules", "Ready by 07:30 on weekdays, saved in the car itself where it can."),
        ("lock", "Lock, unlock and the boot", "Slide to lock, or ask Siri. Flash the lights to spot the car."),
    ]

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "One-time purchase", title: "Unlock Klar") { dismiss() }
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Pay once and keep it. No subscription from Klar, and with Family Sharing everyone in the family can use it.")
                        .font(V.body).foregroundStyle(V.textMuted)
                        .fixedSize(horizontal: false, vertical: true)
                    VStack(spacing: 0) {
                        ForEach(Array(features.enumerated()), id: \.offset) { index, feature in
                            HStack(alignment: .top, spacing: 14) {
                                PhIcon(name: feature.icon, size: 22).foregroundStyle(V.amber)
                                    .frame(width: 40, height: 40)
                                    .background(Circle().fill(V.amber.opacity(0.14)))
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(feature.title).font(V.sora(16, .semibold)).foregroundStyle(V.text)
                                    Text(feature.detail).font(V.label).foregroundStyle(V.textMuted)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(.vertical, 14)
                            if index < features.count - 1 { Divider().overlay(V.raised).padding(.leading, 54) }
                        }
                    }
                    .padding(.horizontal, 16)
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.ground.opacity(0.5)))
                    .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))

                    Text("Free without it: battery and range, where the car is, past trips, widgets and alerts.")
                        .font(V.label).foregroundStyle(V.textMuted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, V.gutter)
                .padding(.top, 14)
                .padding(.bottom, 20)
            }
            .scrollBounceBehavior(.basedOnSize)

            VStack(spacing: 12) {
                if let message = unlock.message {
                    Text(message).font(V.label).foregroundStyle(V.amber)
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                }
                VButton(title: unlock.price.map { "Unlock for \($0)" } ?? "Unlock", loading: unlock.busy, glass: true) {
                    Task { await unlock.buy() }
                }
                .disabled(unlock.busy)
                Button("Restore purchase") { Task { await unlock.restore() } }
                    .font(V.label).foregroundStyle(V.text)
                    .frame(height: 36)
                    .disabled(unlock.busy)
                Text("Your car brand’s My Remote or Uconnect plan is separate, and still needed.")
                    .font(V.sora(12)).foregroundStyle(V.textFaint)
                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 8)
            .padding(.bottom, 12)
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        .task { await unlock.loadProduct() }
        .onChange(of: unlock.isUnlocked) { _, open in
            if open { Haptics.tap(.medium); dismiss() }
        }
    }
}

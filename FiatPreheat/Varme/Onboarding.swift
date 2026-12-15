import SwiftUI

/// First run, in as few steps as it takes: welcome, the brand, what it costs, sign in (the region is found by
/// trying), Live Activities, and into the app. Only an account without the remote package sees one
/// more screen, saying what it needs. The car's name and plate come from the brand and can be
/// edited in Settings.
struct OnboardingFlow: View {
    @Environment(CarModel.self) private var model
    @Environment(\.scenePhase) private var phase
    @State private var activitiesOn = LiveActivities.areOn
    /// Opens on a later step in the demo, for screenshots: -onboardingStep 2
    @State private var step = Demo.isActive ? UserDefaults.standard.integer(forKey: "onboardingStep") : 0
    @State private var brand: Brand = .fiat
    @State private var email = ""
    @State private var password = ""
    @State private var pin = ""
    @State private var signingIn = false
    @State private var error: String?

    var body: some View {
        ZStack {
            V.ground.ignoresSafeArea()
            switch step {
            case 0: welcome
            case 1: brandStep
            case 2: costStep
            case 3: signInStep
            case 4: packageStep
            default: liveActivitiesStep
            }
        }
        .preferredColorScheme(.dark)
        // Back from Settings: Live Activities may have been switched on.
        .onChange(of: phase) { _, phase in if phase == .active { activitiesOn = LiveActivities.areOn } }
        .animation(.easeInOut(duration: 0.25), value: step)
    }

    // MARK: Welcome

    private var welcome: some View {
        // What it is, what it does, who it's for: the name and one line, the covered car small in
        // its own light, six things it does, two buttons, and the brands it works with.
        VStack(spacing: 0) {
            Text("Klar").eyebrowStyle().padding(.top, 28)
            Text("Your EV.\nIn your hands.").font(V.sora(34, .light)).tracking(-1).multilineTextAlignment(.center)
                .foregroundStyle(V.text).padding(.top, 14)
            Spacer(minLength: 8)
            Image("intro-covered").resizable().aspectRatio(contentMode: .fit)
                .frame(maxWidth: 250)
                // The photo's studio backdrop fades into the page, so no edge of it shows.
                .mask(RadialGradient(colors: [.black, .black, .clear], center: .center, startRadius: 0, endRadius: 125))
                .accessibilityHidden(true)
            Spacer(minLength: 8)
            features
            Spacer(minLength: 20)
            VStack(spacing: 10) {
                VButton(title: "Get started") { step = 1 }
                // No car on hand (or App Review): the whole app on a made-up car.
                VButton(title: "Try with a sample car", prominent: false) { model.startSampleCar() }
                // How it's paid for, before anyone starts: the full story is on the next step.
                Text("Free to try · 14 days of everything · no sign-up")
                    .font(V.label).foregroundStyle(V.textMuted)
                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 2)
            }
            VStack(spacing: 10) {
                Text("Works with").eyebrowStyle()
                VStack(spacing: 10) {
                    HStack(spacing: 16) { ForEach([Brand.fiat, .jeep, .alfaRomeo, .maserati]) { BrandMark(brand: $0, scale: 0.6) } }
                    HStack(spacing: 16) { ForEach([Brand.chrysler, .dodge, .ram]) { BrandMark(brand: $0, scale: 0.6) } }
                    HStack(spacing: 16) { ForEach([Brand.abarth, .lancia]) { BrandMark(brand: $0, scale: 0.6) } }
                }
                .foregroundStyle(V.text)
                .opacity(0.6)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(String(localized: "Works with \(Brand.allCases.map(\.name).joined(separator: ", "))"))
            }
            .padding(.top, 22)
        }
        .padding(.horizontal, V.gutter).padding(.bottom, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(V.ground.ignoresSafeArea())
    }

    /// The six things the app does, an icon and two or three words each.
    private var features: some View {
        let items: [(icon: String, title: LocalizedStringKey)] = [
            ("battery", "Charge"), ("road", "Range"), ("wind", "Climate"),
            ("lock", "Lock & unlock"), ("map-pin", "Find on map"), ("sun", "Flash lights"),
        ]
        return LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 16) {
            ForEach(items, id: \.icon) { item in
                VStack(spacing: 6) {
                    PhIcon(name: item.icon, size: 22).foregroundStyle(V.text)
                    Text(item.title).font(V.label).foregroundStyle(V.textMuted).lineLimit(1).minimumScaleFactor(0.85)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    // MARK: Brand

    private var brandStep: some View {
        StepPage(step: 1, eyebrow: "Step 1 of 4", title: "Which car do you drive?", body: "Klar signs in with the account you already use in your car brand's app.") {
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                ForEach(Brand.allCases) { b in
                    Button {
                        Haptics.select(); brand = b
                    } label: {
                        BrandMark(brand: b)
                            .foregroundStyle(V.text)
                            .frame(maxWidth: .infinity).frame(height: 84)
                            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(brand == b ? V.raised : V.surface))
                            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(brand == b ? V.text : V.raised, lineWidth: brand == b ? 1.5 : 1))
                            .opacity(brand == b ? 1 : 0.75)
                    }
                    .buttonStyle(PressStyle())
                }
            }
        } footer: {
            VButton(title: "Continue") { step = 2 }
        }
    }

    // MARK: What it costs

    /// Said before signing in: Klar is free to try, the rest is free for 14 days and then a subscription,
    /// and the car brand's own remote subscription is separate.
    private var costStep: some View {
        StepPage(step: 2, eyebrow: "Step 2 of 4", title: "What it costs",
                 body: "Battery and range stay free. Try the rest free for 14 days.") {
            PaymentCard(brand: brand)
        } footer: {
            VButton(title: "Continue") { step = 3 }
        }
    }

    // MARK: Sign in

    private var signInStep: some View {
        StepPage(step: 3, eyebrow: "Step 3 of 4", title: "Sign in to \(brand.name)",
                 body: "Klar reaches your car through your \(brand.name) account. Use the same login and PIN as the \(brand.name) app.") {
            // What it needs, said before anyone signs in: the brand's own remote subscription.
            HStack(alignment: .top, spacing: 12) {
                PhIcon(name: "lock-open", size: 18).foregroundStyle(V.text).padding(.top, 2)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Needs \(brand.remotePackageName)").font(V.body).foregroundStyle(V.text)
                    Text("\(brand.name)'s subscription for controlling the car from your phone. Without it, Klar shows the battery and range only.")
                        .font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.surface))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
            VStack(spacing: 10) {
                FormField(placeholder: "Email", text: $email).textContentType(.username).keyboardType(.emailAddress)
                FormField(placeholder: "Password", text: $password, secure: true).textContentType(.password)
                FormField(placeholder: "4-digit PIN", text: $pin, secure: true).keyboardType(.numberPad)
                Text("The PIN is the one you chose in the \(brand.name) app. Make sure that app works first: if it can't reach your car, Klar can't either.")
                    .font(V.label).foregroundStyle(V.textMuted).frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
                if let error { Text(error).font(V.label).foregroundStyle(V.danger).frame(maxWidth: .infinity, alignment: .leading) }
            }
            VButton(title: signingIn ? "Signing in…" : "Sign in") { Task { await signIn() } }
                .disabled(signingIn || email.isEmpty || password.isEmpty || pin.count < 4)
                .padding(.top, 4)
            Text("Your login stays in this iPhone's Keychain and goes only to \(brand.name). Klar has no servers of its own.")
                .font(V.label).foregroundStyle(V.textMuted).frame(maxWidth: .infinity, alignment: .center).multilineTextAlignment(.center)
        } footer: { EmptyView() }
    }

    private func signIn() async {
        signingIn = true; error = nil
        defer { signingIn = false }
        do {
            // Where the car was sold is worked out by trying the brand's regions, the phone's first.
            try await model.signIn(email: email.trimmingCharacters(in: .whitespaces), password: password, pin: pin, brand: brand)
            Haptics.notify(.success)
            // Everything works: straight in. Something needs the remote package: say so first.
            if model.availability(of: .preconditionOn) == .needsSubscription { step = 4 } else { step = 5 }
        } catch {
            Haptics.notify(.error)
            self.error = error.localizedDescription
        }
    }

    // MARK: Remote package

    private var packageStep: some View {
        let package = brand.remotePackageName
        return StepPage(step: 3, eyebrow: "Signed in", title: "\(package) isn't active",
                        body: "You can see the battery and range now. Add \(package) in the \(brand.name) app to do the rest.") {
            VStack(spacing: 0) {
                PackageRow(ok: true, title: "Battery and range", detail: "Ready now")
                PackageRow(ok: false, title: "Climate, lock, find the car", detail: "With \(package)", last: true)
            }
            .padding(.horizontal, 16)
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.surface))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
            if let help = brand.remotePackageHelp {
                Text(help).font(V.label).foregroundStyle(V.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 12)
            }
        } footer: {
            VButton(title: "Continue") { step = 5 }
            Text("Added it? Pull down on the home screen to refresh.")
                .font(V.label).foregroundStyle(V.textMuted).multilineTextAlignment(.center)
        }
    }
}

extension OnboardingFlow {
    // MARK: Live Activities

    /// The climate countdown and the arrival charge live on the Lock Screen and in CarPlay, and
    /// only if Live Activities are on for Klar. iOS also asks, the first time one shows, whether to
    /// keep them: say so now, so the answer is Allow.
    var liveActivitiesStep: some View {
        StepPage(step: 4, eyebrow: "Step 4 of 4", title: "See it without opening Klar",
                 body: "The climate countdown and the charge you'll arrive with show on the Lock Screen, in the Dynamic Island and in CarPlay beside the map.") {
            LiveActivityPreview()
            HStack(alignment: .top, spacing: 12) {
                Circle().fill(V.raised).frame(width: 36, height: 36)
                    .overlay(PhIcon(name: activitiesOn ? "check" : "lock", size: 18).foregroundStyle(activitiesOn ? V.positive : V.amber))
                VStack(alignment: .leading, spacing: 2) {
                    Text(activitiesOn ? LocalizedStringKey("Live Activities are on") : LocalizedStringKey("Live Activities are off for Klar")).font(V.body).foregroundStyle(V.text)
                    Text(activitiesOn
                         ? LocalizedStringKey("When iOS asks whether to keep Klar's Live Activities, choose Allow.")
                         : LocalizedStringKey("Turn on Live Activities on Klar's page in Settings, then come back."))
                        .font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(16)
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.surface))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
        } footer: {
            if activitiesOn {
                VButton(title: "Continue") { model.finishOnboarding() }
            } else {
                VButton(title: "Open Settings") { LiveActivities.openSettings() }
                VButton(title: "Not now", prominent: false) { model.finishOnboarding() }
            }
        }
    }
}

/// What a Live Activity looks like on the Lock Screen: the arrival charge on a trip.
private struct LiveActivityPreview: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                HStack(spacing: 10) {
                    Circle().fill(V.amber.opacity(0.18)).frame(width: 32, height: 32)
                        .overlay(PhIcon(name: "navigation-arrow", size: 17).foregroundStyle(V.amber))
                    Text("To Odense").font(V.sora(14, .semibold)).foregroundStyle(V.text)
                }
                Spacer()
                Text("Klar").font(V.sora(12)).foregroundStyle(V.textMuted)
            }
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Arrive with about").font(V.sora(13)).foregroundStyle(V.textMuted)
                    HStack(alignment: .firstTextBaseline, spacing: 2) {
                        Text("29").font(V.sora(44, .ultraLight)).tracking(-2).foregroundStyle(V.amber)
                        Text("%").font(V.sora(16)).foregroundStyle(V.textMuted)
                    }
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    Text("118 km").font(V.sora(17, .semibold)).foregroundStyle(V.text)
                    Text("to go").font(V.sora(12)).foregroundStyle(V.textMuted)
                }
            }
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 26, style: .continuous).fill(.ultraThinMaterial))
        .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Example: arrive in Odense with about 29 percent")
    }
}

// MARK: - Pieces

private struct StepPage<Content: View, Footer: View>: View {
    let step: Int
    let eyebrow: LocalizedStringKey
    let title: LocalizedStringKey
    let body_: LocalizedStringKey?
    @ViewBuilder let content: Content
    @ViewBuilder let footer: Footer

    init(step: Int, eyebrow: LocalizedStringKey, title: LocalizedStringKey, body: LocalizedStringKey?, @ViewBuilder content: () -> Content, @ViewBuilder footer: () -> Footer) {
        self.step = step; self.eyebrow = eyebrow; self.title = title; self.body_ = body
        self.content = content(); self.footer = footer()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 6) {
                ForEach(1...4, id: \.self) { i in Capsule().fill(i <= step ? V.text : V.raised).frame(height: 4) }
            }
            .padding(.bottom, 22)
            Text(eyebrow).eyebrowStyle()
            Text(title).font(V.sora(32, .light)).tracking(-1).foregroundStyle(V.text).padding(.top, 8)
                .fixedSize(horizontal: false, vertical: true)
            if let body_ { Text(body_).font(V.body).foregroundStyle(V.textMuted).padding(.top, 12).fixedSize(horizontal: false, vertical: true) }
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 14) { content }.padding(.top, 20).padding(.bottom, 12)
            }
            .scrollBounceBehavior(.basedOnSize)
            VStack(spacing: 8) { footer }
        }
        .padding(.horizontal, V.gutter)
        .padding(.top, 12)
        .padding(.bottom, 16)
    }
}

struct FormField: View {
    let placeholder: LocalizedStringKey
    @Binding var text: String
    var secure = false
    @FocusState private var focused: Bool

    var body: some View {
        Group {
            if secure { SecureField(placeholder, text: $text) } else { TextField(placeholder, text: $text) }
        }
        .focused($focused)
        .font(V.body).foregroundStyle(V.text)
        .textInputAutocapitalization(.never).autocorrectionDisabled()
        .padding(.horizontal, 16).frame(height: 52)
        .background(Color.clear.contentShape(Rectangle()).onTapGesture { focused = true })
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(V.surface))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
    }
}

/// What Klar costs and what the car brand charges for, said plainly before signing in.
private struct PaymentCard: View {
    let brand: Brand

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            row(icon: "check", color: V.positive, title: "Klar is free to try",
                detail: "See your own car's battery, range and arrival charge first.")
            row(icon: "lock-open", color: V.amber, title: "14 days of everything",
                detail: "Climate, schedules, locking and trips in CarPlay, free for 14 days. Then a subscription, monthly or yearly.")
            row(icon: "clock", color: V.text, title: "Cancel any time",
                detail: "Manage or cancel in your Apple Account settings.")
            row(icon: "arrows-clockwise", color: V.textMuted, title: "\(brand.remotePackageName) is \(brand.name)'s subscription",
                detail: "Needed to control the car remotely. Bought from \(brand.name), not from Klar.")
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.surface))
        .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
        .padding(.top, 6)
    }

    private func row(icon: String, color: Color, title: LocalizedStringKey, detail: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 12) {
            PhIcon(name: icon, size: 18).foregroundStyle(color).padding(.top, 2)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(V.body).foregroundStyle(V.text)
                Text(detail).font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

private struct PackageRow: View {
    let ok: Bool
    let title: LocalizedStringKey
    let detail: LocalizedStringKey
    var last = false
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(V.raised).frame(width: 36, height: 36)
                .overlay(PhIcon(name: ok ? "check" : "lock", size: 18).foregroundStyle(ok ? V.positive : V.amber))
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(V.body).foregroundStyle(V.text)
                Text(detail).font(V.label).foregroundStyle(V.textMuted)
            }
            Spacer()
        }
        .padding(.vertical, 14)
        .overlay(alignment: .bottom) { if !last { Divider().overlay(V.outline).padding(.leading, 18) } }
    }
}

/// A brand's mark in white: the logo where it's a simple shape, the name set in Sora where the
/// logo is a coloured badge (Alfa Romeo, Chrysler). Sized as on the brand step; `scale` shrinks it.
struct BrandMark: View {
    let brand: Brand
    var scale: CGFloat = 1

    var body: some View {
        Group {
            switch brand {
            case .fiat: logo("logo-fiat", 30)
            case .jeep: logo("logo-jeep", 18)
            case .maserati: logo("logo-maserati", 26)
            case .dodge: logo("logo-dodge", 13)
            case .ram: logo("logo-ram", 12)
            case .alfaRomeo, .chrysler, .abarth, .lancia:
                Text(brand.name.uppercased()).font(V.sora(13 * scale, .semibold)).tracking(2 * scale).lineLimit(1).fixedSize()
            }
        }
        .accessibilityLabel(brand.name)
    }

    private func logo(_ name: String, _ height: CGFloat) -> some View {
        Image(name).renderingMode(.template).resizable().aspectRatio(contentMode: .fit).frame(height: height * scale)
    }
}

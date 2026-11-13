import ActivityKit
import SwiftUI
import WidgetKit

@main
struct VarmeWidgetBundle: WidgetBundle {
    var body: some Widget {
        BatteryWidget()
        PreheatWidget()
        CarWidget()
        PreheatLiveActivity()
        // The trip's arrival charge, from iOS 18: it comes with the small size CarPlay (iOS 26) and
        // the Apple Watch show, and a bundle can't offer a second version for iOS 17 alongside.
        if #available(iOS 18.0, *) {
            ArrivalLiveActivity()
        }
        if #available(iOS 18.0, *) {
            PreheatControl()
            LockControl()
        }
    }
}

// MARK: - Timeline

struct CarEntry: TimelineEntry {
    let date: Date
    let car: CarSnapshot
}

struct CarProvider: TimelineProvider {
    func placeholder(in context: Context) -> CarEntry { CarEntry(date: Date(), car: .placeholder) }
    func getSnapshot(in context: Context, completion: @escaping (CarEntry) -> Void) {
        completion(CarEntry(date: Date(), car: CarSnapshot.load() ?? .placeholder))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<CarEntry>) -> Void) {
        let car = CarSnapshot.load() ?? .placeholder
        // One entry now; the app reloads timelines whenever the car's state changes.
        completion(Timeline(entries: [CarEntry(date: Date(), car: car)], policy: .after(Date().addingTimeInterval(30 * 60))))
    }
}

// MARK: - Shared pieces

private struct WidgetIcon: View {
    let name: String
    var size: CGFloat = 20
    var body: some View {
        Image("ph-\(name)").renderingMode(.template).resizable().aspectRatio(contentMode: .fit).frame(width: size, height: size)
    }
}

private func batteryColor(_ soc: Double?) -> Color {
    guard let soc else { return V.textMuted }
    return soc >= 40 ? V.positive : soc >= 15 ? V.amber : V.danger
}

private struct BatteryRing: View {
    let soc: Double?
    let charging: Bool
    var lineWidth: CGFloat = 7
    var body: some View {
        ZStack {
            Circle().stroke(V.raised, lineWidth: lineWidth)
            Circle().trim(from: 0, to: CGFloat(min(100, max(0, soc ?? 0))) / 100)
                .stroke(charging ? V.positive : batteryColor(soc), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
    }
}

private extension View {
    func varmeWidgetBackground() -> some View {
        containerBackground(for: .widget) { V.surface }
    }
}

// MARK: - Battery widget (small + lock screen)

struct BatteryWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "dk.koster.varme.battery", provider: CarProvider()) { entry in
            BatteryWidgetView(car: entry.car)
        }
        .configurationDisplayName("Battery")
        .description("Charge, range and whether the car is locked.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct BatteryWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let car: CarSnapshot

    var body: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                BatteryRing(soc: car.stateOfCharge, charging: car.isCharging, lineWidth: 5).padding(3)
                Text(car.stateOfCharge.map { "\(Int($0))" } ?? "–").font(.system(size: 15, weight: .semibold))
            }
            .widgetURL(VarmeLink.open)
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                Text("\(car.carName) · \(car.stateOfCharge.map { "\(Int($0)) %" } ?? "–")").font(.headline)
                Text("\(car.rangeText) · \(car.isLocked == true ? "locked" : car.isLocked == false ? "unlocked" : "")").font(.caption)
            }
            .widgetURL(VarmeLink.open)
        case .accessoryInline:
            Text("\(car.carName) \(car.stateOfCharge.map { "\(Int($0)) %" } ?? "") · \(car.rangeText)")
                .widgetURL(VarmeLink.open)
        default:
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top) {
                    BatteryRing(soc: car.stateOfCharge, charging: car.isCharging).frame(width: 52, height: 52)
                    Spacer()
                    if let locked = car.isLocked {
                        HStack(spacing: 4) {
                            WidgetIcon(name: locked ? "lock" : "lock-open", size: 11)
                            Text(locked ? "Locked" : "Unlocked").font(V.sora(11))
                        }
                        .foregroundStyle(locked ? V.positive : V.danger)
                    }
                }
                Spacer()
                HStack(alignment: .firstTextBaseline, spacing: 2) {
                    Text(car.stateOfCharge.map { "\(Int($0))" } ?? "–").font(V.sora(34, .ultraLight)).tracking(-1.5).foregroundStyle(V.text)
                    Text("%").font(V.sora(14)).foregroundStyle(V.textMuted)
                }
                Text("\(car.rangeText) · \(car.carName)").font(V.sora(12)).foregroundStyle(V.textMuted).lineLimit(1)
            }
            .varmeWidgetBackground()
            .widgetURL(VarmeLink.open)
        }
    }
}

// MARK: - Preheat widget (small)

struct PreheatWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "dk.koster.varme.preheat", provider: CarProvider()) { entry in
            PreheatWidgetView(car: entry.car)
        }
        .configurationDisplayName("Climate")
        .description("One tap to warm or cool the cabin.")
        .supportedFamilies([.systemSmall])
    }
}

struct PreheatWidgetView: View {
    let car: CarSnapshot
    var body: some View {
        let heating = car.isPreheating
        VStack(alignment: .leading, spacing: 0) {
            Circle().fill(heating ? V.climate : V.text).frame(width: 52, height: 52)
                .overlay(WidgetIcon(name: "wind", size: 26).foregroundStyle(V.ground))
            Spacer()
            Text(heating ? "On" : "Climate").font(V.sora(16, .semibold)).foregroundStyle(V.text)
            Text(heating ? car.carName : (car.nextSchedule.map { "Next: \($0)" } ?? car.carName)).font(V.sora(12)).foregroundStyle(V.textMuted).lineLimit(1)
        }
        .varmeWidgetBackground()
        .widgetURL(heating ? VarmeLink.open : VarmeLink.preheat)
    }
}

// MARK: - Car widget (medium)

struct CarWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "dk.koster.varme.car", provider: CarProvider()) { entry in
            CarWidgetView(car: entry.car)
        }
        .configurationDisplayName("Your car")
        .description("The car, its charge, and Climate, Unlock and Find.")
        .supportedFamilies([.systemMedium])
    }
}

struct CarWidgetView: View {
    let car: CarSnapshot
    var body: some View {
        HStack(spacing: 18) {
            // The app's gauge in small: the charge as an arc, the number inside.
            let soc = min(100, max(0, car.stateOfCharge ?? 0))
            let color = car.isCharging ? V.positive : batteryColor(car.stateOfCharge)
            ZStack {
                // Three quarters of a circle, open at the bottom.
                Group {
                    Circle().trim(from: 0, to: 0.75).stroke(V.raised, style: StrokeStyle(lineWidth: 7, lineCap: .round))
                    Circle().trim(from: 0, to: 0.75 * soc / 100).stroke(color, style: StrokeStyle(lineWidth: 7, lineCap: .round))
                        .shadow(color: color.opacity(0.6), radius: 6)
                }
                .rotationEffect(.degrees(135))
                VStack(spacing: 0) {
                    HStack(alignment: .firstTextBaseline, spacing: 1) {
                        Text(car.stateOfCharge.map { "\(Int($0))" } ?? "–").font(V.sora(30, .ultraLight)).tracking(-1).foregroundStyle(V.text)
                        Text("%").font(V.sora(11)).foregroundStyle(V.textMuted)
                    }
                    if car.isCharging { WidgetIcon(name: "lightning", size: 12).foregroundStyle(V.positive) }
                }
            }
            .frame(width: 104, height: 104)
            VStack(alignment: .leading, spacing: 8) {
                Text(car.carName).font(V.sora(17)).foregroundStyle(V.text).lineLimit(1)
                Text("\(car.rangeText) · \(car.isCharging ? "charging" : car.isPluggedIn ? "plugged in" : car.isLocked == true ? "locked" : "")")
                    .font(V.sora(12)).foregroundStyle(V.textMuted).lineLimit(1)
                HStack(spacing: 8) {
                    Link(destination: car.isPreheating ? VarmeLink.open : VarmeLink.preheat) {
                        Circle().fill(car.isPreheating ? V.climate : V.text).frame(width: 40, height: 40)
                            .overlay(WidgetIcon(name: "wind", size: 18).foregroundStyle(V.ground))
                    }
                    Link(destination: car.isLocked == false ? VarmeLink.lock : VarmeLink.unlock) {
                        Circle().fill(V.raised).frame(width: 40, height: 40)
                            .overlay(Circle().strokeBorder(V.outline, lineWidth: 1))
                            .overlay(WidgetIcon(name: car.isLocked == false ? "lock-open" : "lock", size: 18).foregroundStyle(V.text))
                    }
                    Link(destination: VarmeLink.find) {
                        Circle().fill(V.raised).frame(width: 40, height: 40)
                            .overlay(Circle().strokeBorder(V.outline, lineWidth: 1))
                            .overlay(WidgetIcon(name: "map-pin", size: 18).foregroundStyle(V.text))
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .varmeWidgetBackground()
    }
}

// MARK: - Live Activity

struct PreheatLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PreheatActivityAttributes.self) { context in
            LockScreenActivity(context: context)
                .activityBackgroundTint(V.surface)
                .activitySystemActionForegroundColor(V.text)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    WidgetIcon(name: "wind", size: 28).foregroundStyle(V.climate).padding(.top, 8)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("Climate on").font(V.sora(13)).foregroundStyle(V.textMuted)
                        Text(timerInterval: Date()...context.state.endDate, countsDown: true)
                            .font(V.sora(34, .ultraLight)).tracking(-1).foregroundStyle(V.climate).monospacedDigit()
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Link(destination: VarmeLink.stop) {
                        Text("Stop").font(V.sora(14, .semibold)).foregroundStyle(V.ground)
                            .padding(.horizontal, 16).frame(height: 40).background(Capsule().fill(V.text))
                    }
                    .padding(.top, 10)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    ProgressView(timerInterval: Date()...context.state.endDate, countsDown: false, label: { EmptyView() }, currentValueLabel: { EmptyView() })
                        .tint(V.climate)
                        .padding(.top, 4)
                }
            } compactLeading: {
                WidgetIcon(name: "wind", size: 18).foregroundStyle(V.climate)
            } compactTrailing: {
                Text(timerInterval: Date()...context.state.endDate, countsDown: true, showsHours: false)
                    .font(V.sora(14, .semibold)).foregroundStyle(V.climate).monospacedDigit().frame(width: 44)
            } minimal: {
                ProgressView(timerInterval: Date()...context.state.endDate, countsDown: false, label: { EmptyView() }, currentValueLabel: { EmptyView() })
                    .progressViewStyle(.circular).tint(V.climate)
            }
            .keylineTint(V.climate)
        }
    }
}

private struct LockScreenActivity: View {
    let context: ActivityViewContext<PreheatActivityAttributes>
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                HStack(spacing: 10) {
                    Circle().fill(V.climate.opacity(0.18)).frame(width: 32, height: 32)
                        .overlay(WidgetIcon(name: "wind", size: 18).foregroundStyle(V.climate))
                    Text("Climate on in \(context.attributes.carName)").font(V.sora(14, .semibold)).foregroundStyle(V.text)
                }
                Spacer()
                Text(context.attributes.plate).font(V.sora(12)).foregroundStyle(V.textMuted)
            }
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(timerInterval: Date()...context.state.endDate, countsDown: true)
                        .font(V.sora(44, .ultraLight)).tracking(-2).foregroundStyle(V.climate).monospacedDigit()
                    Text([context.state.warmBy.map { "Ready by \($0)" }, context.state.stateOfCharge.map { "\($0) %" }, context.state.rangeText]
                        .compactMap { $0 }.joined(separator: " · "))
                        .font(V.sora(13)).foregroundStyle(V.textMuted)
                }
                Spacer()
                Link(destination: VarmeLink.stop) {
                    Text("Stop").font(V.sora(14, .semibold)).foregroundStyle(V.ground)
                        .padding(.horizontal, 18).frame(height: 40).background(Capsule().fill(V.text))
                }
            }
            ProgressView(timerInterval: Date()...context.state.endDate, countsDown: false, label: { EmptyView() }, currentValueLabel: { EmptyView() })
                .tint(V.climate)
        }
        .padding(16)
    }
}

// MARK: - Trip: the charge at arrival

@available(iOS 18.0, *)
struct ArrivalLiveActivity: Widget {
    var body: some WidgetConfiguration { ArrivalActivityContent.configuration.supplementalActivityFamilies([.small]) }
}

enum ArrivalActivityContent {
    static var configuration: some WidgetConfiguration {
        ActivityConfiguration(for: ArrivalActivityAttributes.self) { context in
            ArrivalActivityView(context: context)
                .activityBackgroundTint(V.surface)
                .activitySystemActionForegroundColor(V.text)
                .widgetURL(VarmeLink.trip)
        } dynamicIsland: { context in
            let state = context.state
            let color = arrivalColor(state)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    WidgetIcon(name: "navigation-arrow", size: 26).foregroundStyle(color).padding(.top, 8)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(headline(context)).font(V.sora(13)).foregroundStyle(V.textMuted).lineLimit(1)
                        HStack(alignment: .firstTextBaseline, spacing: 2) {
                            Text(state.short ? "0" : "\(state.arrival)").font(V.sora(34, .ultraLight)).tracking(-1).foregroundStyle(color)
                            Text("%").font(V.sora(14)).foregroundStyle(V.textMuted)
                        }
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    VStack(alignment: .trailing, spacing: 2) {
                        if let left = context.attributes.distanceText(state.remainingKm), !state.arrived {
                            Text(left).font(V.sora(15, .semibold)).foregroundStyle(V.text)
                            Text("to go").font(V.sora(12)).foregroundStyle(V.textMuted)
                        }
                    }
                    .padding(.top, 10)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Text(detail(context)).font(V.sora(12)).foregroundStyle(V.textMuted).lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            } compactLeading: {
                WidgetIcon(name: "navigation-arrow", size: 16).foregroundStyle(color)
            } compactTrailing: {
                Text(state.short ? "0 %" : "\(state.arrival) %").font(V.sora(14, .semibold)).foregroundStyle(color).monospacedDigit()
            } minimal: {
                Text("\(state.short ? 0 : state.arrival)").font(V.sora(13, .semibold)).foregroundStyle(color)
            }
            .keylineTint(color)
            .widgetURL(VarmeLink.trip)
        }
    }

    static func arrivalColor(_ state: ArrivalActivityAttributes.ContentState) -> Color {
        state.short ? V.danger : batteryColor(Double(state.arrival))
    }

    static func headline(_ context: ActivityViewContext<ArrivalActivityAttributes>) -> String {
        context.state.arrived ? "Arrived with" : context.state.short ? "Not enough charge" : "Arrive with about"
    }

    static func detail(_ context: ActivityViewContext<ArrivalActivityAttributes>) -> String {
        let state = context.state
        if state.arrived { return "\(context.attributes.destination) · \(context.attributes.carName)" }
        if state.short { return "Charge on the way to \(context.attributes.destination)" }
        return "\(state.bandText) at \(context.attributes.destination)"
    }
}

/// The Lock Screen banner, and the small card CarPlay and the Watch show.
private struct ArrivalActivityView: View {
    let context: ActivityViewContext<ArrivalActivityAttributes>

    var body: some View {
        if #available(iOS 18.0, *) {
            FamilyAware(context: context)
        } else {
            ArrivalBanner(context: context)
        }
    }

    @available(iOS 18.0, *)
    private struct FamilyAware: View {
        @Environment(\.activityFamily) private var family
        let context: ActivityViewContext<ArrivalActivityAttributes>
        var body: some View {
            if family == .small { ArrivalSmall(context: context) } else { ArrivalBanner(context: context) }
        }
    }
}

private struct ArrivalBanner: View {
    let context: ActivityViewContext<ArrivalActivityAttributes>
    var body: some View {
        let state = context.state
        let color = ArrivalActivityContent.arrivalColor(state)
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                HStack(spacing: 10) {
                    Circle().fill(color.opacity(0.18)).frame(width: 32, height: 32)
                        .overlay(WidgetIcon(name: "navigation-arrow", size: 17).foregroundStyle(color))
                    Text(state.arrived ? "At \(context.attributes.destination)" : "To \(context.attributes.destination)")
                        .font(V.sora(14, .semibold)).foregroundStyle(V.text).lineLimit(1)
                }
                Spacer()
                Text(context.attributes.carName).font(V.sora(12)).foregroundStyle(V.textMuted).lineLimit(1)
            }
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(ArrivalActivityContent.headline(context)).font(V.sora(13)).foregroundStyle(V.textMuted)
                    HStack(alignment: .firstTextBaseline, spacing: 2) {
                        Text(state.short ? "0" : "\(state.arrival)").font(V.sora(44, .ultraLight)).tracking(-2).foregroundStyle(color)
                        Text("%").font(V.sora(16)).foregroundStyle(V.textMuted)
                    }
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    if let left = context.attributes.distanceText(state.remainingKm), !state.arrived {
                        Text(left).font(V.sora(17, .semibold)).foregroundStyle(V.text)
                        Text("to go").font(V.sora(12)).foregroundStyle(V.textMuted)
                    }
                }
            }
            Text(state.arrived ? "Klar has stopped following the trip." : state.short ? "Not enough charge to get there. Charge on the way."
                 : "Between \(state.bandText). Klar updates it as you drive.")
                .font(V.sora(12)).foregroundStyle(state.short ? V.danger : V.textMuted).lineLimit(1)
        }
        .padding(16)
    }
}

/// CarPlay's and the Watch's small card: the number first, big enough to read at a glance.
private struct ArrivalSmall: View {
    let context: ActivityViewContext<ArrivalActivityAttributes>
    var body: some View {
        let state = context.state
        let color = ArrivalActivityContent.arrivalColor(state)
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 5) {
                WidgetIcon(name: "navigation-arrow", size: 12).foregroundStyle(color)
                Text(state.arrived ? "Arrived with" : "Arrive with").font(.system(size: 13, weight: .medium)).foregroundStyle(V.textMuted)
            }
            Text(state.short ? "Too little" : "\(state.arrival) %")
                .font(.system(size: 30, weight: .semibold, design: .rounded)).foregroundStyle(color).monospacedDigit()
                .minimumScaleFactor(0.6).lineLimit(1)
            Text([context.attributes.distanceText(state.arrived ? nil : state.remainingKm), context.attributes.destination]
                    .compactMap { $0 }.joined(separator: " · "))
                .font(.system(size: 12)).foregroundStyle(V.textMuted).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
    }
}

// MARK: - Control Center (iOS 18)

@available(iOS 18.0, *)
struct PreheatControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "dk.koster.varme.control.preheat") {
            ControlWidgetButton(action: OpenVarmeIntent(link: "preheat")) {
                Label("Climate", systemImage: "wind")
            }
        }
        .displayName("Climate")
        .description("Warm or cool the cabin to the car's own setting.")
    }
}

@available(iOS 18.0, *)
struct LockControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "dk.koster.varme.control.lock") {
            ControlWidgetButton(action: OpenVarmeIntent(link: "lock")) {
                Label("Lock car", systemImage: "lock")
            }
        }
        .displayName("Lock car")
        .description("Lock the doors.")
    }
}

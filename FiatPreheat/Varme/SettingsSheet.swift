import SwiftUI
import WeatherKit

/// The car's name, plate and colour, units, the owner's name, and the account.
struct SettingsSheet: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var activitiesOn = LiveActivities.areOn
    @State private var confirmSignOut = false
    @State private var showTrips = false
    @State private var showTimerLab = false
    @State private var showUnlock = false
    @State private var reportState: String?
    @State private var alerts: [CarAlerts.Kind: Bool] = Dictionary(uniqueKeysWithValues: CarAlerts.Kind.allCases.map { ($0, CarAlerts.isOn($0)) })

    var body: some View {
        @Bindable var model = model
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Settings", title: model.carName) { dismiss() }
            ScrollView(showsIndicators: false) {
                VStack(spacing: 16) {
                    // First, so the purchase (and Restore) is easy to find, on the sample car too.
                    unlockRow
                    VStack(spacing: 0) {
                        field("Vehicle name", text: $model.carName)
                        Divider().overlay(V.outline).padding(.leading, 18)
                        field("Plate", text: $model.plate, caps: true)
                    }
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))

                    if let status = model.status, status.odometerKm != nil || status.serviceDays != nil || status.auxBatteryVolts != nil {
                        carCard(status)
                    }

                    VMenuRow(title: "Distance", options: [(false, "Kilometres"), (true, "Miles")], selection: $model.useMiles)
                        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))

                    Button { showTrips = true } label: {
                        HStack {
                            Text("Trips").font(V.body).foregroundStyle(V.text)
                            Spacer()
                            PhIcon(name: "caret-right", size: 12).foregroundStyle(V.textMuted)
                        }
                        .padding(.horizontal, 18).frame(height: 56)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))

                    VStack(alignment: .leading, spacing: 0) {
                        Text("Alerts").font(V.label).foregroundStyle(V.textMuted)
                            .padding(.horizontal, 18).padding(.top, 16).padding(.bottom, 4)
                        ForEach(CarAlerts.Kind.allCases) { kind in
                            if kind != CarAlerts.Kind.allCases.first { Divider().overlay(V.outline).padding(.leading, 18) }
                            HStack {
                                Text(kind.title).font(V.body).foregroundStyle(V.text)
                                Spacer()
                                VSwitch(isOn: alertBinding(kind))
                            }
                            .padding(.leading, 18).padding(.trailing, 12).frame(height: 56)
                        }
                    }
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))

                    liveActivitiesRow

                    if model.vehicles.count > 1 {
                        VStack(spacing: 0) {
                            ForEach(model.vehicles) { vehicle in
                                Button {
                                    Task { await model.switchCar(to: vehicle.vin) }
                                } label: {
                                    HStack {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(vehicle.vin == model.selectedVIN ? model.carName : (model.savedName(for: vehicle) ?? vehicle.nickname ?? vehicle.model ?? "Car"))
                                                .font(V.body).foregroundStyle(V.text)
                                            Text(vehicle.vin).font(V.label).foregroundStyle(V.textFaint)
                                        }
                                        Spacer()
                                        if vehicle.vin == model.selectedVIN { PhIcon(name: "check", size: 16).foregroundStyle(V.positive) }
                                    }
                                    .padding(.horizontal, 18).frame(minHeight: 56)
                                }
                                .buttonStyle(.plain)
                                if vehicle.vin != model.vehicles.last?.vin { Divider().overlay(V.outline).padding(.leading, 18) }
                            }
                        }
                        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Text("Account").font(V.label).foregroundStyle(V.textMuted)
                        Text("\(model.account?.brand.name ?? "") · \(model.account?.email ?? "")").font(V.body).foregroundStyle(V.text)
                        if let vin = model.selectedVIN { Text(vin).font(V.label).foregroundStyle(V.textFaint).textSelection(.enabled) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(18)
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))

                    Button { confirmSignOut = true } label: {
                        Text(Demo.isSample ? "Leave sample car" : "Sign out").font(V.label).foregroundStyle(V.danger).frame(height: 44)
                    }
                    if !Demo.isActive {
                        // Everything Fiat says about the car, to paste into an email when something's missing.
                        Button {
                            reportState = "Reading…"
                            Task {
                                if let report = await model.carReport() {
                                    UIPasteboard.general.string = report
                                    Haptics.notify(.success)
                                    reportState = "Copied. Paste it into an email to hello@mikkelkoster.com."
                                } else {
                                    reportState = "Couldn't read the car just now."
                                }
                            }
                        } label: {
                            VStack(spacing: 4) {
                                Text("Copy car report").font(V.label).foregroundStyle(V.text)
                                if let reportState { Text(reportState).font(V.label).foregroundStyle(V.textMuted).multilineTextAlignment(.center) }
                            }
                            .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                    }
                    if CarTimerLab.isAvailable, !Demo.isActive {
                        Button { showTimerLab = true } label: {
                            Text("Test car timers").font(V.label).foregroundStyle(V.text).frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                    }
                    Text("Klar is an independent app, not affiliated with Stellantis or its brands.")
                        .font(V.label).foregroundStyle(V.textFaint).multilineTextAlignment(.center)
                    if let attribution = model.weatherAttribution, model.status?.outsideTemperature == nil {
                        // Apple asks for its mark and a legal link wherever its weather shows.
                        Link(destination: attribution.legalPageURL) {
                            AsyncImage(url: attribution.combinedMarkDarkURL) { image in
                                image.resizable().scaledToFit()
                            } placeholder: { Text("Apple Weather").font(V.label) }
                            .frame(height: 12)
                            .foregroundStyle(V.textFaint)
                        }
                    }
                }
                .padding(.horizontal, V.gutter)
                .padding(.top, 20)
                .padding(.bottom, 32)
            }
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet()
        // Back from Settings: Live Activities may have been switched on.
        .onChange(of: phase) { _, phase in if phase == .active { activitiesOn = LiveActivities.areOn } }
        .sheet(isPresented: $showTrips) { TripsSheet() }
        .sheet(isPresented: $showTimerLab) { CarTimerLab() }
        .sheet(isPresented: $showUnlock) { UnlockSheet() }
        .confirmationDialog(Demo.isSample ? "Leave the sample car?" : "Sign out of \(model.account?.brand.name ?? "the account")?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button(Demo.isSample ? "Leave" : "Sign out", role: .destructive) { Task { await model.signOut() }; dismiss() }
        }
    }

    /// The odometer, the next service and the 12 V battery, as the car last reported them.
    private func carCard(_ status: VehicleStatus) -> some View {
        let rows: [(String, String, Color)] = [
            status.odometerKm.map { ("Odometer", distance($0), V.text) },
            (status.serviceDays != nil || status.serviceKm != nil) ? ("Next service",
                [status.serviceDays.map { "\(Int($0)) days" }, status.serviceKm.map { distance($0) }].compactMap { $0 }.joined(separator: " or "),
                CarAlerts.serviceSoon(status) ? V.amber : V.text) : nil,
            status.auxBatteryVolts.map { v in
                // Over ~13.5 V the car is topping it up from the big battery: that's healthy, not "charging".
                ("12 V battery", String(format: "%.1f V", v) + (v < CarAlerts.lowVolts ? " · Low" : v < CarAlerts.voltsReset ? " · Fair" : " · Good"),
                 v < CarAlerts.lowVolts ? V.danger : V.text)
            },
        ].compactMap { $0 }
        return VStack(spacing: 0) {
            ForEach(rows.indices, id: \.self) { i in
                if i > 0 { Divider().overlay(V.outline).padding(.leading, 18) }
                HStack {
                    Text(rows[i].0).font(V.body).foregroundStyle(V.textMuted)
                    Spacer()
                    Text(rows[i].1).font(V.body).foregroundStyle(rows[i].2)
                }
                .padding(.horizontal, 18).frame(minHeight: 56)
            }
        }
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
    }

    private func distance(_ km: Double) -> String {
        let value = model.useMiles ? km / 1.609 : km
        return "\(value.formatted(.number.precision(.fractionLength(0)))) \(model.useMiles ? "mi" : "km")"
    }

    /// The one-time unlock: bought (or the paid app), or the way to it and to Restore purchase.
    private var unlockRow: some View {
        let unlock = Unlock.shared
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Klar").font(V.body).foregroundStyle(V.text)
                Text(unlock.owned ? "Everything unlocked. Thank you."
                     : Demo.isSample ? "Open on the sample car. Unlock to use it all with your own car."
                     : "Climate, schedules, locking and trips in CarPlay")
                    .font(V.label).foregroundStyle(V.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            if unlock.owned {
                Text("Unlocked").font(V.body).foregroundStyle(V.positive)
            } else {
                Button("Unlock") { showUnlock = true }
                    .font(V.sora(14, .semibold)).foregroundStyle(V.ground)
                    .padding(.horizontal, 14).frame(height: 36)
                    .background(Capsule().fill(V.amber))
            }
        }
        .padding(.leading, 18).padding(.trailing, 14).padding(.vertical, 12)
        .frame(minHeight: 56)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
    }

    /// Live Activities: on, or off with the way to Klar's page in Settings, where the switch is.
    private var liveActivitiesRow: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Live Activities").font(V.body).foregroundStyle(V.text)
                Text("Climate and arrival charge on the Lock Screen and in CarPlay").font(V.label).foregroundStyle(V.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            if activitiesOn {
                Text("On").font(V.body).foregroundStyle(V.positive)
            } else {
                Button("Turn on") { LiveActivities.openSettings() }
                    .font(V.sora(14, .semibold)).foregroundStyle(V.ground)
                    .padding(.horizontal, 14).frame(height: 36)
                    .background(Capsule().fill(V.amber))
            }
        }
        .padding(.leading, 18).padding(.trailing, 14).padding(.vertical, 12)
        .frame(minHeight: 56)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
    }

    private func alertBinding(_ kind: CarAlerts.Kind) -> Binding<Bool> {
        Binding(get: { alerts[kind] ?? false }, set: { on in
            alerts[kind] = on
            CarAlerts.set(kind, on)
            ScheduleCoordinator.shared.reschedule(model.schedules)
            if on {
                Task {
                    await ScheduleCoordinator.shared.requestPermission()
                    await CarAlerts.confirm(kind)
                }
            }
        })
    }

    private func field(_ title: String, text: Binding<String>, caps: Bool = false) -> some View {
        VTextRow(title: title, text: text, caps: caps)
    }
}


/// TestFlight only: writes a test timer into the car's last slot, so we can learn which kind of
/// timer a car accepts and whether it starts the climate on its own. Everything sent and
/// answered goes into a log to copy.
private struct CarTimerLab: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var service: ScheduleService?
    @State private var services: [String] = []
    @State private var slots: [[String: Any]] = []
    /// The last slot as it was when the screen first read it, to put back.
    @State private var original: [String: Any]?
    @State private var log = ""
    @State private var busy = false

    /// TestFlight and debug builds, never the App Store.
    static var isAvailable: Bool {
        #if DEBUG
        true
        #else
        Bundle.main.appStoreReceiptURL?.lastPathComponent == "sandboxReceipt"
        #endif
    }

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Test", title: "Car timers") { dismiss() }
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Writes a test timer into the car's last slot, 5 minutes from now, for today only. Watch whether the car starts the climate then, and copy the log back to Claude.")
                        .font(V.label).foregroundStyle(V.textMuted)
                    Text(service.map { "Service \($0.command) · \($0.version) · \($0.field)" } ?? "No timer service found")
                        .font(V.label).foregroundStyle(V.text)
                    ForEach(slots.indices, id: \.self) { i in
                        Text("Slot \(i + 1): \(Self.describe(slots[i]))").font(.system(size: 12, design: .monospaced)).foregroundStyle(V.text)
                    }
                    VButton(title: "Climate timer in 5 min", prominent: true, loading: busy) { Task { await write(type: "CLIMATE") } }
                        .disabled(busy || service == nil || slots.isEmpty)
                    VButton(title: "Charge + cabin timer in 5 min", prominent: false) { Task { await write(type: "CHARGE") } }
                        .disabled(busy || service == nil || slots.isEmpty)
                    VButton(title: "Put the slot back", prominent: false) { Task { await restore() } }
                        .disabled(busy || original == nil)
                    HStack {
                        Button("Reload") { Task { await load() } }
                        Spacer()
                        Button("Copy log") { UIPasteboard.general.string = log; Haptics.notify(.success) }
                    }
                    .font(V.label).foregroundStyle(V.text).disabled(busy)
                    Text(log.isEmpty ? "Log is empty." : log)
                        .font(.system(size: 11, design: .monospaced)).foregroundStyle(V.textMuted).textSelection(.enabled)
                }
                .padding(V.gutter)
            }
        }
        .background(V.surface.ignoresSafeArea())
        .varmeSheet([.large])
        .task { await load() }
    }

    private func load() async {
        busy = true
        defer { busy = false }
        do {
            let read = try await model.carTimerSlots()
            service = read.service
            services = read.services
            slots = read.slots
            if original == nil { original = read.slots.last }
            note("Read \(read.slots.count) slots via \(read.service?.command ?? "none"). Schedule-ish services: \(read.services.filter { $0.contains("CP") || $0.contains("CHRG") || $0.contains("SCHED") || $0.contains("PRECOND") || $0.contains("COMFORT") })")
            for (i, slot) in read.slots.enumerated() { note("slot \(i + 1) " + Self.json(slot)) }
        } catch {
            note("Read failed: \(error.localizedDescription)")
        }
    }

    /// The last slot as a timer that runs once, today, from 5 minutes from now for 15 minutes.
    private func write(type: String) async {
        guard let service, var slot = slots.last else { return }
        let start = Calendar.current.date(byAdding: .minute, value: 5, to: Date()) ?? Date()
        let end = start.addingTimeInterval(15 * 60)
        let today = ["sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"][Calendar.current.component(.weekday, from: start) - 1]
        slot["scheduleType"] = type
        slot["startTime"] = Self.clock(start)
        slot["endTime"] = Self.clock(end)
        slot["enableScheduleType"] = true
        slot["repeatSchedule"] = false
        slot["cabinPriority"] = true
        slot["chargeToFull"] = false
        slot["scheduledDays"] = Dictionary(uniqueKeysWithValues: ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"].map { ($0, $0 == today) })
        await send(slot, label: "\(type) \(Self.clock(start))–\(Self.clock(end)) \(today)", service: service)
    }

    private func restore() async {
        guard let service, let original else { return }
        await send(original, label: "put back", service: service)
    }

    private func send(_ slot: [String: Any], label: String, service: ScheduleService) async {
        busy = true
        var all = slots
        all[all.count - 1] = slot
        note("Writing \(label): " + Self.json(slot))
        do {
            let result = try await model.writeCarTimerSlots(all, service: service)
            note("Car answered: \(result)")
        } catch {
            note("Write failed: \(error.localizedDescription)")
        }
        busy = false
        try? await Task.sleep(for: .seconds(5))
        await load()
    }

    private func note(_ line: String) {
        log += "[\(Date().formatted(date: .omitted, time: .standard))] \(line)\n"
    }

    private static func clock(_ date: Date) -> String {
        let c = Calendar.current.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
    }

    private static func describe(_ slot: [String: Any]) -> String {
        let days = (slot["scheduledDays"] as? [String: Any] ?? [:]).filter { ($0.value as? Bool) == true }.keys.map { String($0.prefix(3)) }.sorted()
        return "\(slot["scheduleType"] ?? "?") \(slot["startTime"] ?? "?")–\(slot["endTime"] ?? "?") \((slot["enableScheduleType"] as? Bool) == true ? "on" : "off") repeat:\(slot["repeatSchedule"] ?? "?") cabin:\(slot["cabinPriority"] ?? "-") days:\(days.isEmpty ? "none" : days.joined(separator: ","))"
    }

    private static func json(_ value: Any) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]) else { return "\(value)" }
        return String(decoding: data, as: UTF8.self)
    }
}

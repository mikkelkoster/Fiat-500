import SwiftUI

/// The schedules, one card each with its own on/off, and Add. Tapping one opens the editor:
/// the time to leave, the days, and whether to skip when the car isn't plugged in. The car is
/// warm at the time shown; the app sends the command 20 minutes before, which the owner never
/// has to think about.
struct ScheduleSheet: View {
    @Environment(CarModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Which step shows. The editor works on its own copy (`draft`), which is never empty, so a
    /// step sliding away can't read a value that's already gone.
    private enum Page { case list, schedule }
    @State private var page: Page = .list
    @State private var draft = PreheatSchedule()
    @State private var isNew = false

    /// With no schedules yet the sheet opens straight on a new one, decided before it appears so
    /// nothing slides in sideways as it rises.
    init(startsEmpty: Bool = false) {
        if startsEmpty {
            _page = State(initialValue: .schedule)
            _draft = State(initialValue: Self.newSchedule(after: []))
            _isNew = State(initialValue: true)
        }
    }

    var body: some View {
        Group {
            switch page {
            case .schedule:
                ScheduleEditor(draft: $draft, isNew: isNew,
                               onSave: { save($0) },
                               onDelete: { delete($0) },
                               onClose: { model.schedules.isEmpty ? dismiss() : close() })
                    .transition(.move(edge: .trailing).combined(with: .opacity))
            case .list:
                list.transition(.move(edge: .leading).combined(with: .opacity))
            }
        }
        .animation(.timingCurve(0.2, 0.8, 0.2, 1, duration: 0.4), value: page)
        .task { await model.syncCarTimers() }
        .background(V.surface.ignoresSafeArea())
        // One height for every step, so the sheet doesn't jump while it opens.
        .varmeSheet([.large])
    }

    // MARK: List

    private var list: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Schedule", title: "Ready when you leave") { dismiss() }
            VStack(spacing: 10) {
                ForEach(model.schedules) { schedule in
                    ScheduleRow(schedule: schedule,
                                isOn: Binding(get: { schedule.isEnabled }, set: { on in
                                    var changed = schedule; changed.isEnabled = on; model.saveSchedule(changed)
                                })) {
                        isNew = false
                        draft = schedule
                        page = .schedule
                    }
                }
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 20)

            if !model.schedules.isEmpty, let note = syncNote {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(note).font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true)
                    if case .failed = model.carTimerSync {
                        Button("Try again") { Task { await model.syncCarTimers() } }.font(V.label).foregroundStyle(V.text)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, V.gutter + 4)
                .padding(.top, 14)
                .animation(.easeOut(duration: 0.2), value: note)
            }

            if !model.otherCarTimers.isEmpty { otherTimers }

            Spacer(minLength: 0)
            VButton(title: "Add schedule", icon: "plus", glass: true) { add() }
                .padding(.horizontal, V.gutter)
                .padding(.top, 20)
                .padding(.bottom, 24)
        }
    }

    /// Timers switched on in the car that aren't in the list above. The Fiat app doesn't show
    /// them, so this is the one place the owner can see and stop them.
    private var otherTimers: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Also on in the car").font(V.label).foregroundStyle(V.textMuted)
                .padding(.horizontal, 4)
            ForEach(model.otherCarTimers) { timer in
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(timer.title).font(V.body).foregroundStyle(V.text)
                        Text(timer.days).font(V.label).foregroundStyle(V.textMuted)
                    }
                    Spacer(minLength: 8)
                    Button {
                        Haptics.notify(.success)
                        Task { await model.turnOffCarTimer(slot: timer.slot) }
                    } label: {
                        Text("Turn off").font(V.label).foregroundStyle(V.text)
                            .padding(.vertical, 12).padding(.horizontal, 16)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                .padding(.leading, 16)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(V.text.opacity(0.05)))
            }
        }
        .padding(.horizontal, V.gutter)
        .padding(.top, 22)
        .transition(.opacity)
    }

    /// Where the schedules live: in the car, or as a reminder to tap.
    private var syncNote: String? {
        let on = model.schedules.filter(\.isEnabled)
        guard !on.isEmpty else { return nil }
        switch model.carTimerSync {
        case .saving: return String(localized: "Saving to the car…")
        case .failed(let reason): return String(localized: "Couldn't save to the car. \(reason) Until then, Klar reminds you to tap Start now.")
        case .unsupported: return String(localized: "This car can't keep timers, so Klar reminds you to tap Start now.")
        case .idle, .saved:
            let inCar = on.filter { model.schedulesInCar.contains($0.id) }.count
            if inCar == on.count { return String(localized: "Saved in the car. It runs on time, even with your phone off.") }
            if inCar > 0 { return String(localized: "The car has room for \(inCar). The others come as a reminder to tap Start now.") }
            return model.carKeepsTimers ? nil : String(localized: "Klar reminds you to tap Start now.")
        }
    }

    // MARK: Actions

    private func add() {
        isNew = true
        draft = Self.newSchedule(after: model.schedules)
        page = .schedule
    }

    /// A first schedule is weekday mornings; a second starts as the weekend one.
    private static func newSchedule(after existing: [PreheatSchedule]) -> PreheatSchedule {
        var schedule = PreheatSchedule()
        if existing.contains(where: { $0.weekdays == [2, 3, 4, 5, 6] }) {
            schedule.weekdays = [1, 7]
            schedule.readyHour = 9
            schedule.readyMinute = 0
        }
        return schedule
    }

    private func close() {
        page = .list
    }

    private func save(_ schedule: PreheatSchedule) {
        Haptics.notify(.success)
        model.saveSchedule(schedule)
        Task { await ScheduleCoordinator.shared.requestPermission() }
        close()
    }

    private func delete(_ schedule: PreheatSchedule) {
        model.deleteSchedule(schedule.id)
        if model.schedules.isEmpty { dismiss() } else { close() }
    }
}

/// One schedule in the list: the time large, the days under it, its own switch.
private struct ScheduleRow: View {
    let schedule: PreheatSchedule
    @Binding var isOn: Bool
    let edit: () -> Void

    var body: some View {
        // The switch has its own tap; anywhere else on the row opens the editor.
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(schedule.readyTimeText).font(V.sora(34, .light)).tracking(-1)
                    .foregroundStyle(isOn ? V.text : V.textFaint)
                    .monospacedDigit()
                Text(schedule.daysText).font(V.label).foregroundStyle(V.textMuted).lineLimit(1)
            }
            Spacer(minLength: 8)
            VSwitch(isOn: $isOn)
            PhIcon(name: "caret-right", size: 14).foregroundStyle(V.textFaint)
        }
        .padding(.leading, 20).padding(.trailing, 16)
        .contentShape(Rectangle())
        .onTapGesture(perform: edit)
        .accessibilityAction(named: "Edit", edit)
        .frame(height: 88)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
    }
}

/// Editing one schedule.
private struct ScheduleEditor: View {
    @Environment(CarModel.self) private var model
    @Binding var draft: PreheatSchedule
    let isNew: Bool
    let onSave: (PreheatSchedule) -> Void
    let onDelete: (PreheatSchedule) -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            VSheetHeader(eyebrow: "Schedule", title: isNew ? "New schedule" : "Edit schedule", onClose: onClose)

            VStack(spacing: 16) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Leave at").font(V.label).foregroundStyle(V.textMuted)
                        .padding(.leading, 22).padding(.top, 18)
                    DatePicker("Leave at", selection: leaveAt, displayedComponents: .hourAndMinute)
                        .datePickerStyle(.wheel)
                        .labelsHidden()
                        .colorScheme(.dark)
                        .frame(maxWidth: .infinity)
                        .frame(height: 180)
                        .clipped()
                        .onChange(of: draft.readyTimeText) { _, _ in Haptics.select() }
                }
                .padding(.bottom, 8)
                .background(RoundedRectangle(cornerRadius: 28, style: .continuous).fill(V.raised))

                HStack(spacing: 8) {
                    modeButton("Repeat", selected: !draft.isOnce) { repeating() }
                    modeButton("Once", selected: draft.isOnce) { once() }
                }

                if draft.isOnce {
                    HStack {
                        Text("Day").font(V.body).foregroundStyle(V.text)
                        Spacer()
                        DatePicker("Day", selection: onceDay, in: Calendar.current.startOfDay(for: Date())..., displayedComponents: .date)
                            .datePickerStyle(.compact)
                            .labelsHidden()
                            .colorScheme(.dark)
                    }
                    .padding(.horizontal, 20).frame(height: 60)
                    .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
                    if draft.hasPassed() {
                        Text("That time has passed. Pick a later time or another day.")
                            .font(V.label).foregroundStyle(V.textMuted)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                HStack(spacing: 0) {
                    ForEach(PreheatSchedule.weekOrder, id: \.self) { day in
                        if day != PreheatSchedule.weekOrder.first { Spacer(minLength: 4) }
                        let on = draft.weekdays.contains(day)
                        Button {
                            Haptics.select()
                            if on { draft.weekdays.remove(day) } else { draft.weekdays.insert(day) }
                        } label: {
                            Text(String(Calendar.current.veryShortWeekdaySymbols[day - 1]))
                                .font(on ? V.sora(14, .semibold) : V.sora(14))
                                .foregroundStyle(on ? V.ground : V.textMuted)
                                .frame(width: 46, height: 46)
                                .background(Circle().fill(on ? V.text : V.raised))
                        }
                        .buttonStyle(PressStyle())
                        .accessibilityLabel(Calendar.current.weekdaySymbols[day - 1])
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
                }

                // The car's own timers decide that themselves; this is for reminders.
                if !model.carKeepsTimers {
                    VSwitchRow(title: "Only when plugged in", isOn: $draft.onlyWhenPluggedIn)
                }
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 20)

            Spacer(minLength: 0)

            VStack(spacing: 8) {
                VButton(title: "Save schedule", glass: true) { onSave(draft) }
                    .disabled(!canSave)
                    .opacity(canSave ? 1 : 0.5)
                if !isNew {
                    Button { onDelete(draft) } label: {
                        Text("Delete schedule").font(V.label).foregroundStyle(V.danger).frame(height: 44)
                    }
                }
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 24)
            .padding(.bottom, 24)
        }
    }

    private var canSave: Bool { draft.isOnce ? !draft.hasPassed() : !draft.weekdays.isEmpty }

    private func modeButton(_ title: LocalizedStringKey, selected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            guard !selected else { return }
            Haptics.select()
            withAnimation(.easeOut(duration: 0.2)) { action() }
        } label: {
            Text(title)
                .font(selected ? V.sora(14, .semibold) : V.sora(14))
                .foregroundStyle(selected ? V.ground : V.textMuted)
                .frame(maxWidth: .infinity).frame(height: 40)
                .background(Capsule().fill(selected ? V.text : V.raised))
        }
        .buttonStyle(PressStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func repeating() {
        draft.onceOn = nil
        if draft.weekdays.isEmpty { draft.weekdays = [2, 3, 4, 5, 6] }
    }

    /// Today if the time is still ahead, otherwise tomorrow.
    private func once() {
        let today = Calendar.current.startOfDay(for: Date())
        draft.onceOn = today
        if draft.hasPassed() { draft.onceOn = Calendar.current.date(byAdding: .day, value: 1, to: today) }
    }

    private var onceDay: Binding<Date> {
        Binding(get: { draft.onceOn ?? Date() },
                set: { draft.onceOn = Calendar.current.startOfDay(for: $0) })
    }

    /// The leave time as a date for the wheel; only the hour and minute matter.
    private var leaveAt: Binding<Date> {
        Binding(
            get: { Calendar.current.date(bySettingHour: draft.readyHour, minute: draft.readyMinute, second: 0, of: Date()) ?? Date() },
            set: { date in
                let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
                draft.readyHour = parts.hour ?? draft.readyHour
                draft.readyMinute = parts.minute ?? draft.readyMinute
            }
        )
    }
}

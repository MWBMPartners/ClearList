//
//  ViewsListScheduleSheet.swift
//  Clearlist
//
//  Lets the user make a list recurring (auto-reset on a schedule) and/or set a
//  "check you have everything" completion reminder. Writes the schedule onto the
//  ClearList model and (re)arms notifications via NotificationService.
//

import SwiftUI
import SwiftData

struct ListScheduleSheet: View {
    @Bindable var list: ClearList
    @Environment(\.dismiss) private var dismiss

    private static let weekdaySymbols = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    if canRepeat { recurringSection }
                    reminderSection
    
                    Section {
                        Text(canRepeat
                             ? "Reset alerts and reminders are delivered on this device. A recurring list un-ticks its items the next time you open ClearList after the scheduled time."
                             : "Reminders are delivered on this device. Only the list's owner can make a shared list repeat.")
                            .font(.app(.footnote))
                            .foregroundStyle(.secondary)
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Schedule & Reminders")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .confirmationAction) { doneButton }
                #else
                ToolbarItem(placement: .automatic) { doneButton }
                #endif
            }
        }
    }

    /// A shared list repeats for everyone, so only its owner sets that.
    private var canRepeat: Bool { !list.isSharedRemotely || list.shareRole == "owner" }

    private var doneButton: some View {
        BarButton("Done", systemImage: "checkmark") { dismiss() }
            .fontWeight(.semibold)
    }

    // MARK: Recurring reset

    @ViewBuilder
    private var recurringSection: some View {
        Section {
            Picker("Repeat", selection: recurrenceBinding) {
                ForEach(RecurrenceFrequency.allCases) { freq in
                    Text(freq.label).tag(freq)
                }
            }

            if list.isRecurring {
                if list.recurrence == .weekly {
                    Picker("On", selection: $list.recurrenceWeekday.withDefault(1)) {
                        ForEach(1...7, id: \.self) { day in
                            Text(Self.weekdaySymbols[day - 1]).tag(day)
                        }
                    }
                } else if list.recurrence == .monthly {
                    Picker("Day of Month", selection: $list.recurrenceDay.withDefault(1)) {
                        ForEach(1...28, id: \.self) { day in Text("\(day)").tag(day) }
                    }
                }

                DatePicker("Time", selection: recurrenceTime, displayedComponents: .hourAndMinute)
            }
        } header: {
            Label("Recurring Reset", systemImage: "arrow.triangle.2.circlepath")
        } footer: {
            if list.isRecurring {
                Text(list.isSharedRemotely
                     ? "The list un-ticks everything for everyone on it, keeping the items and who's doing them — perfect for weekly chores."
                     : "The list un-ticks everything (keeping the same items) and alerts you — perfect for weekly packing or trips.")
            }
        }
        .onChange(of: list.recurrenceFrequency) { _, newValue in
            if newValue != 0 { list.lastResetAt = Date(); requestAuth() }
            apply()
        }
        .onChange(of: list.recurrenceWeekday) { apply() }
        .onChange(of: list.recurrenceDay) { apply() }
    }

    // MARK: Completion reminder

    @ViewBuilder
    private var reminderSection: some View {
        Section {
            Toggle("Remind Me to Finish", isOn: $list.reminderEnabled)

            if list.reminderEnabled {
                if list.isRecurring {
                    DatePicker("Remind At", selection: reminderTime, displayedComponents: .hourAndMinute)
                } else {
                    DatePicker("Remind At", selection: reminderDate,
                               displayedComponents: [.date, .hourAndMinute])
                }
            }
        } header: {
            Label("Completion Reminder", systemImage: "bell.badge")
        } footer: {
            if list.reminderEnabled {
                Text("You'll only be alerted if items are still to collect — e.g. a nudge before you leave to check you've packed everything.")
            }
        }
        .onChange(of: list.reminderEnabled) { _, newValue in
            if newValue {
                requestAuth()
                Self.armReminder(list)
            }
            apply()
        }
    }

    // MARK: Bindings

    private var recurrenceBinding: Binding<RecurrenceFrequency> {
        Binding(get: { list.recurrence }, set: { list.recurrence = $0 })
    }

    private var recurrenceTime: Binding<Date> {
        Binding(
            get: {
                Calendar.current.date(from: DateComponents(hour: list.recurrenceHour,
                                                           minute: list.recurrenceMinute)) ?? Date()
            },
            set: { newValue in
                let c = Calendar.current.dateComponents([.hour, .minute], from: newValue)
                list.recurrenceHour = c.hour ?? 20
                list.recurrenceMinute = c.minute ?? 0
                apply()
            }
        )
    }

    private var reminderTime: Binding<Date> {
        Binding(
            get: {
                Calendar.current.date(from: DateComponents(hour: list.reminderHour,
                                                           minute: list.reminderMinute)) ?? Date()
            },
            set: { newValue in
                let c = Calendar.current.dateComponents([.hour, .minute], from: newValue)
                list.reminderHour = c.hour ?? 17
                list.reminderMinute = c.minute ?? 0
                apply()
            }
        )
    }

    private var reminderDate: Binding<Date> {
        Binding(
            get: { list.reminderDate ?? Date().addingTimeInterval(3600) },
            set: { newValue in
                list.reminderDate = newValue
                let c = Calendar.current.dateComponents([.hour, .minute], from: newValue)
                list.reminderHour = c.hour ?? 17
                list.reminderMinute = c.minute ?? 0
                apply()
            }
        )
    }

    // MARK: Side effects

    /// F3 §7: switched on with no date on a list that doesn't repeat, the one-time reminder stores the time its picker
    /// shows (an hour from now, to the minute), so a reminder left at that time fires. Its hour and minute are kept as
    /// the repeating reminder's, as the picker's setter keeps them. A date already chosen, and a repeating list (which
    /// reminds at a time of day), are left as they are.
    static func armReminder(_ list: ClearList, now: Date = Date(), calendar: Calendar = .current) {
        guard list.reminderEnabled, !list.isRecurring, list.reminderDate == nil else { return }
        let later = now.addingTimeInterval(3600)
        let date = calendar.dateInterval(of: .minute, for: later)?.start ?? later
        list.reminderDate = date
        let c = calendar.dateComponents([.hour, .minute], from: date)
        list.reminderHour = c.hour ?? 17
        list.reminderMinute = c.minute ?? 0
    }

    private func apply() {
        list.markAsUpdated()
        NotificationService.shared.refresh(list)
    }

    private func requestAuth() {
        Task { await NotificationService.shared.requestAuthorizationIfNeeded() }
    }
}

/// Binding helper: project an optional Int binding with a default so a Picker can
/// drive it directly.
private extension Binding where Value == Int? {
    func withDefault(_ fallback: Int) -> Binding<Int> {
        Binding<Int>(get: { wrappedValue ?? fallback }, set: { wrappedValue = $0 })
    }
}

#Preview("Schedule Sheet") {
    ListScheduleSheet(list: ClearList(name: "Work Trip Packing", emoji: "🧳", listType: .packing))
        .modelContainer(.preview)
}

//
//  ViewsCancelByRow.swift
//  Clearlist
//
//  A booking's cancel-by date on the plan's own page (ClearList V2 G1): typed, changed or cleared, with its time zone.
//  Nothing is written before Save. Words are OWNER REVIEW.
//
//  Identifiers: `plan-cancel-by`, `plan-cancel-by-edit`; in the sheet `cancel-by-date`, `cancel-by-time-toggle`,
//  `cancel-by-time`, `cancel-by-zone`, `cancel-by-save`, `cancel-by-clear`, `cancel-by-cancel`.
//

import SwiftData
import SwiftUI

struct CancelByRow: View {
    let item: ListItem
    /// The zone the trip shows the plan in.
    let zone: TimeZone
    /// False on a view-only shared trip, where the date is only shown.
    let canEdit: Bool

    /// The row's button; none where the person may only read the trip.
    static func button(hasDate: Bool, canEdit: Bool) -> String? {
        guard canEdit else { return nil }
        return hasDate ? "Change Cancel-by Date" : "Add Cancel-by Date"
    }

    @Environment(\.modelContext) private var modelContext
    @State private var editing = false

    var body: some View {
        let text = TripHubText.cancelBy(item.cancelByText, now: TripTime.epoch(Date()))
        VStack(alignment: .leading, spacing: 4) {
            if let text {
                Text(text)
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
                    .accessibilityIdentifier("plan-cancel-by")
            }
            if let title = Self.button(hasDate: text != nil, canEdit: canEdit) {
                Button { editing = true } label: {
                    Label(title, systemImage: "clock.badge.exclamationmark")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("plan-cancel-by-edit")
            }
        }
        .sheet(isPresented: $editing) {
            CancelByEditor(stored: item.cancelBy, day: item.dayDate, zone: zone) { save($0) }
        }
    }

    private func save(_ value: StoredCancelBy?) {
        guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
        item.cancelBy = value
        item.list?.markAsUpdated()
        do { try modelContext.save() } catch {
            modelContext.undoUnsaved()
            return
        }
        AccessibilityNotification.Announcement(value == nil ? "Cancel-by date cleared" : "Cancel-by date saved").post()
        let context = modelContext
        Task {
            if value != nil { await NotificationService.shared.requestAuthorizationIfNeeded() }
            await NotificationService.shared.refreshDueReminders(in: context)
        }
    }
}

private struct CancelByEditor: View {
    let stored: StoredCancelBy?
    /// The plan's day, where the date starts.
    let day: String?
    let zone: TimeZone
    let save: (StoredCancelBy?) -> Void

    @Environment(\.dismiss) private var dismiss
    /// The wall clock, held as an instant in GMT so that no zone moves it.
    @State private var moment = Date()
    @State private var hasTime = false
    @State private var zoneName = ""
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        DatePicker("Date", selection: $moment, displayedComponents: .date)
                            .accessibilityIdentifier("cancel-by-date")
                        Toggle("Has a Time", isOn: $hasTime)
                            .accessibilityIdentifier("cancel-by-time-toggle")
                        if hasTime {
                            DatePicker("Time", selection: $moment, displayedComponents: .hourAndMinute)
                                .accessibilityIdentifier("cancel-by-time")
                        }
                        NavigationLink {
                            Pushed { CancelByZonePicker(selection: $zoneName) }
                        } label: {
                            LabeledContent("Time Zone", value: TripHubText.zoneName(zoneName))
                        }
                        .accessibilityIdentifier("cancel-by-zone")
                    } footer: {
                        Group {
                            Text(stored?.zoneAssumed == true
                                 ? "The message gave no time zone, so this one was assumed. Saving confirms it."
                                 : "ClearList reminds you the day before.")
                        }
                        .sectionNote()
                    }
                    if stored != nil {
                        Section {
                            Button("Clear Date", role: .destructive) {
                                save(nil)
                                dismiss()
                            }
                            .accessibilityIdentifier("cancel-by-clear")
                        }
                    }
                }
                .environment(\.timeZone, .gmt)
                .styledRow()
            }
            .styledList()
            .navigationTitle("Cancel By")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("cancel-by-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") {
                        if let value { save(value) }
                        dismiss()
                    }
                    .accessibilityIdentifier("cancel-by-save")
                }
            }
        }
        .appStyled()
        .onAppear(perform: load)
    }

    private var value: StoredCancelBy? {
        let parts = [TripTime.localDate(moment, zone: .gmt), hasTime ? clock : nil, zoneName].compactMap { $0 }
        return CancelBy(parts.joined(separator: " ")).map { StoredCancelBy($0) }
    }

    private var clock: String {
        let minute = TripTime.minuteOfDay(moment, zone: .gmt)
        return String(format: "%02d:%02d", minute / 60, minute % 60)
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        zoneName = stored?.by.zone ?? zone.identifier
        hasTime = stored?.by.time != nil
        let date = stored?.by.date ?? day ?? TripTime.localDate(Date(), zone: zone)
        let minute = stored?.by.time.flatMap(CancelBy.minute) ?? 18 * 60
        moment = TripTime.instant(day: date, minute: minute, zone: .gmt) ?? Date()
    }
}

private struct CancelByZonePicker: View {
    @Binding var selection: String

    @Environment(\.dismiss) private var dismiss
    @State private var search = ""

    private var zones: [String] {
        let all = TimeZone.knownTimeZoneIdentifiers.filter(BookingShape.isZone)
        return search.isEmpty ? all : all.filter {
            $0.replacingOccurrences(of: "_", with: " ").localizedCaseInsensitiveContains(search)
        }
    }

    var body: some View {
        List(zones, id: \.self) { name in
            Button {
                selection = name
                dismiss()
            } label: {
                HStack {
                    Text(name.replacingOccurrences(of: "_", with: " ")).foregroundStyle(.primary)
                    Spacer(minLength: 8)
                    if name == selection { Image(systemName: "checkmark").accessibilityHidden(true) }
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(name == selection ? .isSelected : [])
            .styledRow()
        }
        .styledList()
        .pageSearch(text: $search, prompt: "Search")
        .navigationTitle("Time Zone")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }
}

//
//  ViewsWhenWhere.swift
//  Clearlist
//
//  An item's reminders and the place its photo was taken (ClearList V2 A12, UNI-05 and UNI-06): a list's reminder
//  settings, an item's own, one tap to accept a reminder, and a place found from the words on a photo, which the person
//  confirms. Words are OWNER REVIEW.
//
//  Identifiers: `reminder-state`, `reminder-accept`, `reminder-change`, `reminder-as-list`, `reminders-on`,
//  `reminder-snooze`, `reminder-dismiss`, `reminder-restore`,
//  `reminder-days-<n>`, `place-find`, `place-option-<n>`, `place-search-self`, `capture-place-keep`.
//

import MapKit
import SwiftData
import SwiftUI

// MARK: - On the item's page

/// Under the details: what has passed, the reminder, and finding the place. Nothing for an item with no date or photo place.
struct ItemWhenWhere: View {
    let item: ListItem
    let model: ItemDetailsModel
    let accent: Color
    let readOnly: Bool

    @Environment(\.modelContext) private var modelContext
    @Environment(\.openURL) private var openURL
    /// The choices are in UserDefaults, which the view doesn't watch.
    @State private var revision = 0
    @State private var editing = false
    @State private var finding = false
    @State private var notificationsOff = false

    var body: some View {
        let facts = item.details
        let dated = facts.dates.contains { date in date.role.map(ItemDates.roles.contains) ?? false && date.basis?.isFirm ?? false }
        // A row that only shows another item has no reminder of its own: that item's page has it.
        let shownElsewhere = item.sameItemID != nil && ItemPlaces.places(of: item, in: modelContext).keptIn != nil
        let findable = !readOnly && CapturePlace.taken(facts) != nil && !CapturePlace.isPlaced(facts)
        // A booking's cancel-by date is reminded of even with no date in the details.
        let reminding = !shownElsewhere && (dated || item.cancelByText != nil)
        if reminding || findable {
            VStack(alignment: .leading, spacing: 8) {
                if reminding { reminder(facts) }
                if findable {
                    action("Find the Place…", "mappin.and.ellipse", "place-find") { finding = true }
                }
            }
            .sheet(isPresented: $editing) {
                ItemReminderSheet(item: item) { changed() }
            }
            .sheet(isPresented: $finding) {
                PlaceSuggestSheet(item: item, model: model)
            }
        }
    }

    @ViewBuilder
    private func reminder(_ facts: ItemFacts) -> some View {
        let _ = revision
        let now = Int(Date.now.timeIntervalSince1970)
        let store = DateReminderStore()
        let state = ItemDates.state(facts, now: now, zone: .current).state
        if state != "open" {
            note(state == "expired" ? String(localized: "Expired. It stays on your list.")
                 : String(localized: "Passed. It stays on your list."))
        }
        if let list = item.list, !item.isChecked, !item.isCrossedOut {
            let settings = store.settings(list: list.treeRootID)
            let override = store.override(item: item.reminderID)
            let on = override?.on ?? settings.on
            let me = SupabaseManager.shared.currentUserId
            let pending = ItemReminders.pending(item.reminderID, copies: ItemReminders.copies(of: item, in: modelContext),
                                                in: modelContext, now: now, zone: .current, myUserID: me, store: store)
            // Whatever will really come next: these dates', the due one or the cancel-by one.
            let next = ReminderPlan.next(dated: pending?.reminders.map(\.at) ?? [],
                                         others: ItemReminders.others(for: item, now: now, myUserID: me), now: now)
            if let next {
                note(String(localized: "Next reminder: \(Self.moment(next))"))
            } else if on {
                note(String(localized: "No reminder still to come."))
            }
            if on {
                action("Change Reminder…", "bell.badge", "reminder-change") { editing = true }
                answers(store, facts, pending, now: now, me: me)
            } else if Self.would(item, facts, settings, override, now: now) != nil {
                let days = override?.daysBefore ?? settings.daysBefore
                Button { accept() } label: {
                    Label(Self.offer(days), systemImage: "bell")
                        .appFont(size: 15, weight: .medium)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.bordered)
                .tint(accent)
                .accessibilityIdentifier("reminder-accept")
                action("Choose When…", "slider.horizontal.3", "reminder-change") { editing = true }
            }
            if override != nil {
                action("Use the List's Setting", "arrow.uturn.backward", "reminder-as-list") {
                    store.set(nil, item: item.reminderID)
                    changed()
                }
            }
            if next != nil && notificationsOff {
                note(String(localized: "Notifications are off for ClearList, so this won't arrive."))
                action("Open Settings", "gear", "reminder-settings") {
                    if let url = URL(string: "app-settings:") { openURL(url) }
                }
            }
        }
    }

    /// Snooze and dismiss, for the reminder that just came or else the next one of these dates'.
    @ViewBuilder
    private func answers(_ store: DateReminderStore, _ facts: ItemFacts, _ pending: ItemReminders.Pending?, now: Int,
                         me: String?) -> some View {
        if let pending {
            let thing = item.reminderID
            let came = ItemReminders.delivered(thing, facts: pending.item.details, store: store, now: now)
                .flatMap { came in
                    ItemReminders.open(pending.item, came, now: now, zone: .current, myUserID: me).map { (came, $0) }
                }
            let target = came ?? pending.reminders.first.flatMap { coming in
                ItemReminders.open(pending.item, coming, now: now, zone: .current, myUserID: me).map { (coming, $0) }
            }
            if let (reminder, end) = target {
                let choices = ItemReminders.choices(for: pending.item, now: now, end: end, zone: .current, store: store)
                if !choices.isEmpty {
                    Menu {
                        ForEach(choices, id: \.choice) { offered in
                            Button(Self.words(offered.choice)) { answer(reminder, offered.choice) }
                        }
                    } label: {
                        row("Snooze…", "zzz")
                    }
                    .tint(accent)
                    .accessibilityIdentifier("reminder-snooze")
                }
            }
            if let coming = pending.reminders.first {
                action("Dismiss Next Reminder", "bell.slash", "reminder-dismiss") { answer(coming, nil) }
            }
            if !store.hold(item: thing, mark: pending.since.mark).isEmpty {
                action("Undo Snooze and Dismiss", "arrow.uturn.backward", "reminder-restore") {
                    store.set(ReminderHold(), item: thing)
                    changed()
                }
            }
        }
    }

    private func answer(_ reminder: ItemReminder, _ choice: SnoozeChoice?) {
        ItemReminders.answer(ReminderResponse(thing: item.reminderID, reminder: reminder, choice: choice), in: modelContext,
                             myUserID: SupabaseManager.shared.currentUserId)
        changed()
    }

    static func words(_ choice: SnoozeChoice) -> String {
        switch choice {
        case .hour: String(localized: "In 1 Hour")
        case .evening: String(localized: "This Evening")
        case .tomorrow: String(localized: "Tomorrow")
        case .week: String(localized: "In a Week")
        }
    }

    /// The reminder there would be if this item's were on: whether to offer one.
    private static func would(_ item: ListItem, _ facts: ItemFacts, _ settings: ReminderSettings,
                              _ override: ReminderOverride?, now: Int) -> ItemReminder? {
        var trial = override ?? ReminderOverride()
        trial.on = true
        return ItemDates.reminders(item: item.reminderID.uuidString.lowercased(), facts: facts, settings: settings,
                                   override: trial, since: now, now: now, zone: .current).first
    }

    static func offer(_ days: [Int]) -> String {
        guard days.count == 1, let day = days.first else { return String(localized: "Remind Me Before These Dates") }
        switch day {
        case 0: return String(localized: "Remind Me on the Day")
        case 1: return String(localized: "Remind Me 1 Day Before")
        default: return String(localized: "Remind Me \(day) Days Before")
        }
    }

    static func moment(_ at: Int) -> String {
        Date(timeIntervalSince1970: TimeInterval(at)).formatted(date: .abbreviated, time: .shortened)
    }

    private func accept() {
        let store = DateReminderStore()
        var override = store.override(item: item.reminderID) ?? ReminderOverride()
        override.on = true
        store.set(override, item: item.reminderID)
        changed()
    }

    private func changed() {
        revision += 1
        let context = modelContext
        let wanted = DateReminderStore().override(item: item.reminderID)?.on == true
        Task {
            if wanted { notificationsOff = await !NotificationService.shared.requestAuthorizationIfNeeded() }
            await NotificationService.shared.refreshDueReminders(in: context)
        }
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .appFont(size: 13)
            .foregroundStyle(Theme.current.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("reminder-state")
    }

    private func row(_ title: LocalizedStringKey, _ icon: String) -> some View {
        Label(title, systemImage: icon)
            .appFont(size: 15, weight: .medium)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
    }

    private func action(_ title: LocalizedStringKey, _ icon: String, _ identifier: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { row(title, icon) }
        .buttonStyle(.plain)
        .foregroundStyle(accent)
        .accessibilityIdentifier(identifier)
    }
}

// MARK: - Settings

/// How many days before, and at what time: a list's and an item's.
private struct ReminderTimingRows: View {
    @Binding var days: [Int]
    @Binding var time: String

    static let offered = [0, 1, 3, 7, 14, 30]
    @State private var other = 2

    var body: some View {
        Section("How Long Before") {
            ForEach(Array(Set(Self.offered + days)).sorted(), id: \.self) { day in
                Toggle(Self.words(day), isOn: Binding(
                    get: { days.contains(day) },
                    set: { on in days = on ? (days + [day]).sorted() : days.filter { $0 != day } }))
                    .disabled(!days.contains(day) && days.count >= ItemDates.maxDaysBefore)
                    .accessibilityIdentifier("reminder-days-\(day)")
            }
            Stepper(value: $other, in: 2...365) {
                Text("Another: \(Self.words(other))")
            }
            .styledStepper()
            Button("Add \(Self.words(other))") { if !days.contains(other) { days = (days + [other]).sorted() } }
                .disabled(days.contains(other) || days.count >= ItemDates.maxDaysBefore)
                .frame(minHeight: 44)
        }
        Section {
            DatePicker("At", selection: ReminderClock.binding($time), displayedComponents: .hourAndMinute)
        }
    }

    static func words(_ day: Int) -> String {
        switch day {
        case 0: String(localized: "On the day")
        case 1: String(localized: "1 day before")
        default: String(localized: "\(day) days before")
        }
    }
}

/// "HH:MM" as a time picker's value.
private enum ReminderClock {
    static func binding(_ text: Binding<String>) -> Binding<Date> {
        Binding(get: {
            let minute = CivilDate.minutes(text.wrappedValue) ?? 540
            return Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: .now) ?? .now
        }, set: { date in
            let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
            text.wrappedValue = String(format: "%02d:%02d", parts.hour ?? 9, parts.minute ?? 0)
        })
    }
}

/// A list's reminders, for this person on this phone. Off until turned on.
struct ListDateRemindersSheet: View {
    let list: ClearList

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.openURL) private var openURL
    @State private var settings = ReminderSettings()
    @State private var loaded = false
    @State private var notificationsOff = false

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        Toggle("Remind Me About Dates", isOn: $settings.on)
                            .accessibilityIdentifier("reminders-on")
                    } footer: {
                        Text("For items on this list with a date. Only for you, on this iPhone. An item can have its own setting.")
                    }
                    if settings.on {
                        if notificationsOff {
                            Section {
                                Text("Notifications are off for ClearList, so reminders won't arrive.")
                                Button("Open Settings") { if let url = URL(string: "app-settings:") { openURL(url) } }
                                    .frame(minHeight: 44)
                            }
                        }
                        ReminderTimingRows(days: $settings.daysBefore, time: $settings.time)
                        Section("Which Dates") {
                            ForEach(ItemDates.roles, id: \.self) { role in
                                Toggle(ItemDetailText.role(role), isOn: Binding(
                                    get: { settings.roles.contains(role.rawValue) },
                                    set: { on in
                                        settings.roles = on ? settings.roles + [role.rawValue]
                                            : settings.roles.filter { $0 != role.rawValue }
                                    }))
                            }
                        }
                        Section {
                            Picker("Follow-ups", selection: $settings.followUps) {
                                Text("None").tag(0)
                                Text("Once More").tag(1)
                                Text("Twice More").tag(2)
                            }
                            Toggle("Quiet Hours", isOn: Binding(
                                get: { settings.quietFrom != nil },
                                set: { on in (settings.quietFrom, settings.quietTo) = on ? ("22:00", "08:00") : (nil, nil) }))
                            if settings.quietFrom != nil {
                                DatePicker("From", selection: ReminderClock.binding(Binding(
                                    get: { settings.quietFrom ?? "22:00" }, set: { settings.quietFrom = $0 })),
                                           displayedComponents: .hourAndMinute)
                                DatePicker("Until", selection: ReminderClock.binding(Binding(
                                    get: { settings.quietTo ?? "08:00" }, set: { settings.quietTo = $0 })),
                                           displayedComponents: .hourAndMinute)
                            }
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Date Reminders")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                }
            }
        }
        .onAppear {
            guard !loaded else { return }
            settings = DateReminderStore().settings(list: list.treeRootID)
            loaded = true
        }
        .onChange(of: settings) { old, new in
            DateReminderStore().set(new, list: list.treeRootID)
            guard new.on && !old.on else { return }
            Task { notificationsOff = await !NotificationService.shared.requestAuthorizationIfNeeded() }
        }
        .onDisappear {
            let context = modelContext
            Task { await NotificationService.shared.refreshDueReminders(in: context) }
        }
    }
}

/// One item's own choice, which wins over its list's.
private struct ItemReminderSheet: View {
    let item: ListItem
    let saved: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var on = true
    @State private var days = [1]
    @State private var time = "09:00"
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        Toggle("Remind Me About This", isOn: $on)
                            .accessibilityIdentifier("reminders-on")
                    }
                    if on { ReminderTimingRows(days: $days, time: $time) }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Reminder")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            guard !loaded, let list = item.list else { return }
            let store = DateReminderStore()
            let settings = store.settings(list: list.treeRootID), override = store.override(item: item.reminderID)
            (days, time) = (override?.daysBefore ?? settings.daysBefore, override?.time ?? settings.time)
            on = override?.on ?? true
            loaded = true
        }
    }

    private func save() {
        let store = DateReminderStore()
        var override = store.override(item: item.reminderID) ?? ReminderOverride()
        override.on = on
        // What is off has no timing of its own to keep.
        (override.daysBefore, override.time) = on ? (days, time) : (nil, nil)
        store.set(override, item: item.reminderID)
        saved()
        dismiss()
    }
}

// MARK: - Place

/// Places near where the photo was taken whose name fits, for the person to choose. The search is sent to Apple Maps
/// only when they open this: the name shown and the area around the photo's position, nothing else.
struct PlaceSuggestSheet: View {
    let item: ListItem
    let model: ItemDetailsModel

    @Environment(\.dismiss) private var dismiss
    @State private var options: [(place: Place, matched: Bool)]?
    @State private var chosen: Place?

    private var name: String { CapturePlace.searchName(item.details, title: item.name) ?? "" }

    var body: some View {
        NavigationStack {
            List {
                Group {
                    Section {
                        if let options {
                            if options.isEmpty {
                                Text("No places found near where the photo was taken.")
                                    .foregroundStyle(.secondary)
                            }
                            ForEach(Array(options.enumerated()), id: \.offset) { index, option in
                                Button { pick(option.place) } label: {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(option.place.name)
                                        if let address = option.place.address, !address.isEmpty {
                                            Text(address).appFont(size: 13).foregroundStyle(.secondary)
                                        }
                                        if option.matched {
                                            Text("Its name matches the photo, close to where you took it")
                                                .appFont(size: 13).foregroundStyle(.secondary)
                                        }
                                    }
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityElement(children: .combine)
                                .accessibilityIdentifier("place-option-\(index)")
                            }
                        } else {
                            ProgressView().frame(maxWidth: .infinity, minHeight: 44)
                        }
                    } header: {
                        Text("Near where the photo was taken: “\(name)”")
                    } footer: {
                        Text(item.list?.isSharedRemotely == true
                             ? String(localized: "Everyone on this list will see the place you choose.")
                             : String(localized: "Nothing is added until you choose."))
                    }
                    Section {
                        NavigationLink("Search for Another Name") {
                            Pushed { PlaceSearchView(initialQuery: name, near: point) { pick($0) } }
                        }
                        .accessibilityIdentifier("place-search-self")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Find the Place")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
            }
            // A shared list's place is left out unless the person says so again.
            .confirmationDialog("Share this place with everyone on the list?", isPresented: Binding(
                get: { chosen != nil }, set: { if !$0 { chosen = nil } }), titleVisibility: .visible) {
                Button("Share Place") { if let chosen { add(chosen) } }
                Button("Cancel", role: .cancel) {}
            }
        }
        .task { options = await search() }
    }

    private var point: TravelPoint? {
        CapturePlace.taken(item.details).flatMap(CapturePlace.fix).map { TravelPoint(lat: $0.lat, lng: $0.lon) }
    }

    private func search() async -> [(place: Place, matched: Bool)] {
        let facts = item.details
        guard !name.isEmpty, let taken = CapturePlace.taken(facts).flatMap(CapturePlace.fix) else { return [] }
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = name
        request.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: taken.lat, longitude: taken.lon),
                                            latitudinalMeters: 1000, longitudinalMeters: 1000)
        guard let response = try? await MKLocalSearch(request: request).start() else { return [] }
        let places = response.mapItems.prefix(8).compactMap { PlaceSearch.place(from: $0, title: name, subtitle: "") }
        let record = CaptureLocationStore(scope: SupabaseManager.shared.accountScope).record(item: item.id)
        let sign = PlaceMatch.Sign(lines: record?.lines ?? [], fix: record?.fix ?? taken, takenAt: record?.takenAt,
                                   isCamera: true, isPoster: CapturePlace.isPoster(facts))
        let found = places.enumerated().map { index, place in
            PlaceMatch.Found(id: String(index), name: place.name, lat: place.latitude, lon: place.longitude)
        }
        let answer = PlaceMatch.match(sign, found)
        let ranked = answer.options.compactMap { Int($0.id) }
        let order = ranked + places.indices.filter { !ranked.contains($0) }
        return order.prefix(PlaceMatch.maxOptions).map { (places[$0], answer.verdict == "matched" && $0 == ranked.first) }
    }

    private func pick(_ place: Place) {
        if item.list?.isSharedRemotely == true { chosen = place } else { add(place) }
    }

    private func add(_ place: Place) {
        let added = model.change(item, String(localized: "Place added")) { item in
            CapturePlace.choosing(name: place.name, address: place.address, lat: place.latitude, lon: place.longitude,
                                  maps: place.appleMapsID, in: item.details).map(item.setDetails) ?? false
        }
        if added {
            item.list?.markAsUpdated()
            dismiss()
        }
    }
}

// MARK: - In the review

/// Where a capture's photo was taken, before its item is saved: kept unless turned off.
struct InboxCapturePlaceRow: View {
    let capture: UUID
    let item: UUID

    @State private var record: CaptureLocationStore.Record?
    @State private var keep = true

    private var store: CaptureLocationStore { CaptureLocationStore(scope: SupabaseManager.shared.accountScope) }

    var body: some View {
        Group {
            if let record {
                Toggle(isOn: $keep) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Keep where you took this photo")
                            .appFont(size: 15, weight: .medium)
                        Text("Within about \(Int(record.fix.accuracy.rounded(.up))) m. Not sent to ClearList or the AI service, and not shown to anyone you share with.")
                            .appFont(size: 12)
                            .foregroundStyle(.secondary)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                }
                .frame(minHeight: 44)
                .accessibilityIdentifier("capture-place-keep")
                .onChange(of: keep) {
                    if keep { store.add(record) } else { store.remove(capture: capture) }
                }
            }
        }
        .task {
            guard record == nil else { return }
            // The position may still be arriving.
            for _ in 0..<10 {
                store.link(capture: capture, item: item)
                if let found = store.record(capture: capture) { record = found; return }
                try? await Task.sleep(for: .seconds(1))
                if Task.isCancelled { return }
            }
        }
    }
}

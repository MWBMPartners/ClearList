//
//  ViewsPlanDetailsSection.swift
//  Clearlist
//
//  Item Details' "Plan" section (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): the day, a start and a length
//  or end in the stop's zone, the place, a booking reference and a cost. A change of day or time re-flows the
//  affected days (§7).
//

import SwiftData
import SwiftUI

extension MinorUnits {
    /// "24.50" → 2450 in the currency's minor units; nil for text that isn't an amount or has more decimals than the
    /// currency has. Whole text, no floating point. (A plan's cost refuses extra decimals; a bill's amounts round them
    /// half up instead, `MinorUnits.parse` in UtilitiesBillMath.swift.)
    static func parseExact(_ text: String, code: String, locale: Locale = .current) -> Int? {
        var input = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let separator = locale.decimalSeparator ?? "."
        if separator != ".", input.contains(separator) {
            guard !input.contains(".") else { return nil }
            input = input.replacingOccurrences(of: separator, with: ".")
        }
        let parts = input.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        guard !input.isEmpty, (1...2).contains(parts.count), parts.allSatisfy({ $0.allSatisfy { ("0"..."9").contains($0) } }),
              !(parts[0].isEmpty && parts.count == 1) else { return nil }
        let digits = exponent(code)
        let fraction = parts.count == 2 ? parts[1] : ""
        guard fraction.count <= digits, parts[0].count <= 15 else { return nil }
        let whole = Int(parts[0].isEmpty ? "0" : parts[0]) ?? 0
        let padded = fraction + String(repeating: "0", count: digits - fraction.count)
        var scale = 1
        for _ in 0..<digits { scale *= 10 }
        let (product, overflow) = whole.multipliedReportingOverflow(by: scale)
        guard !overflow else { return nil }
        return product + (Int(padded) ?? 0)
    }

    /// 2450 → "24.50" for editing (the locale's separator).
    static func plain(_ minor: Int, code: String, locale: Locale = .current) -> String {
        let digits = exponent(code)
        guard digits > 0 else { return String(minor) }
        var scale = 1
        for _ in 0..<digits { scale *= 10 }
        let fraction = String(minor % scale)
        let padded = String(repeating: "0", count: digits - fraction.count) + fraction
        return "\(minor / scale)\(locale.decimalSeparator ?? ".")\(padded)"
    }
}

struct PlanDetailsSection: View {
    @Bindable var item: ListItem
    /// The pages of the sheet's stack.
    @Binding var path: [PlacePage]

    var body: some View {
        if let stop = item.list {
            TripTreeReader(rootID: stop.treeRootID) { lists in
                PlanDetailsFields(item: item, path: $path, stop: stop, lists: lists)
            }
        }
    }
}

private enum PlanLength: String, CaseIterable, Identifiable {
    case none = "No End", end = "Ends At", duration = "Duration"
    var id: String { rawValue }
}

private struct BookingRefField: View {
    /// The stored reference.
    let reference: String
    let save: (String) -> Void

    @State private var draft = TypingDraft()
    @FocusState private var focused: Bool

    var body: some View {
        TextField("Optional", text: Binding(get: { draft.text ?? reference }, set: {
            draft.type(String($0.prefix(ServerBounds.bookingRefLength)), save: save)
        }))
        .multilineTextAlignment(.trailing)
        .submitLabel(.done)
        .focused($focused)
        .accessibilityIdentifier("plan-booking-ref")
        .onChange(of: focused) { if !focused { draft.finish() } }
        .onDisappear { draft.finish() }
    }
}

private struct PlanDetailsFields: View {
    @Bindable var item: ListItem
    @Binding var path: [PlacePage]
    let stop: ClearList
    let lists: [ClearList]

    @Environment(\.modelContext) private var modelContext
    @Environment(\.deviceZone) private var deviceZone
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    @State private var costText = ""
    @State private var currency = CurrencyFormat.currencyCode
    @State private var loaded = false

    private var zone: TimeZone { TripTree.zone(of: stop, in: lists) }
    private var days: [String] { TripTree.days(of: stop, in: lists) }
    private var accent: Color { Theme.current.listBaseColor(stop.accentColorHex) }

    /// "Times are Tokyo time (GMT+9). Starts at 02:00 your time.", only where the stop's zone differs from the phone's.
    private var zoneFooter: String? {
        TripZoneText.planFooter(stopZone: zone, deviceZone: deviceZone, start: item.startAt, days: days, now: Date())
    }

    private var anchorDay: String {
        item.dayDate ?? item.startAt.map { TripTime.localDate($0, zone: zone) } ?? days.first ?? TripTime.localDate(Date(), zone: zone)
    }

    private var length: PlanLength {
        item.endAt != nil ? .end : (item.durationMinutes != nil ? .duration : .none)
    }

    var body: some View {
        VStack(spacing: 0) {
            Text("Plan")
                .appFont(size: 13, weight: .semibold)
                .textCase(.uppercase)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 6)
            VStack(spacing: 12) {
                dayRow
                Divider()
                timeRows
                Divider()
                placeRows
                Divider()
                HStack {
                    Text("Booking Reference").appFont(size: 15).foregroundStyle(.secondary)
                    Spacer()
                    BookingRefField(reference: item.bookingRef ?? "") { reference in
                        guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
                        item.bookingRef = reference.isEmpty ? nil : reference
                    }
                }
                Divider()
                costRows
                // A booking's cancel-by date and what its confirmation said (V2 P7-3).
                if V2Flags.isShellOn(stored: v2Stored) { BookingPlanRows(item: item, lists: lists) }
            }
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            if let footer = zoneFooter {
                Text(verbatim: footer)
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 6)
                    .padding(.horizontal, 4)
                    .accessibilityIdentifier("plan-zone-footer")
            }
        }
        .onAppear(perform: load)
        .navigationDestination(for: PlacePage.self) { page in
            PlaceSearchView(initialQuery: page.query) { picked in
                item.place = picked
                if notesQuery != nil { item.notes = TripPlanEdits.removingPlaceLine(from: item.notes) }
                path = []
            }
        }
        .environment(\.timeZone, zone)
    }

    // MARK: Day and time

    private var dayRow: some View {
        HStack {
            Text("Day").appFont(size: 15).foregroundStyle(.secondary)
            Spacer()
            Picker("Day", selection: Binding<String?>(get: { item.dayDate }, set: { setDay($0) })) {
                Text("Ideas").tag(String?.none)
                ForEach(days, id: \.self) { Text(TripText.headerDate($0)).tag(Optional($0)) }
            }
            .labelsHidden()
            .accessibilityIdentifier("plan-day")
        }
    }

    @ViewBuilder
    private var timeRows: some View {
        HStack {
            Toggle("Time", isOn: Binding(get: { item.startAt != nil }, set: { setTimed($0) }))
                .appFont(size: 15)
                .accessibilityIdentifier("plan-time-toggle")
        }
        if let start = item.startAt {
            DatePicker("Starts", selection: Binding(get: { start }, set: { setStart($0) }), displayedComponents: .hourAndMinute)
                .accessibilityIdentifier("plan-starts")
            HStack {
                Text("Length").appFont(size: 15).foregroundStyle(.secondary)
                Spacer()
                Picker("Length", selection: Binding(get: { length }, set: { setLength($0) })) {
                    ForEach(PlanLength.allCases) { Text($0.rawValue).tag($0) }
                }
                .labelsHidden()
                .accessibilityIdentifier("plan-length")
            }
            if let end = item.endAt {
                DatePicker("Ends", selection: Binding(get: { end }, set: { setEnd($0) }), displayedComponents: .hourAndMinute)
                    .accessibilityIdentifier("plan-ends")
            } else if let minutes = item.durationMinutes {
                Stepper(value: Binding(get: { minutes }, set: { setDuration($0) }), in: 15...1440, step: 15) {
                    Text(TripText.duration(minutes: minutes)).monospacedDigit()
                }
                .styledStepper()
                .accessibilityIdentifier("plan-duration")
            }
        }
    }

    private func spanBefore() -> PlanSpan? {
        guard let start = item.startAt, item.dayDate != nil else { return nil }
        let s = TripTime.epoch(start)
        return PlanSpan(start: s, end: PlanPlanEnd.epoch(item) ?? s)
    }

    private func reflowAfter(_ before: PlanSpan?) {
        guard let day = item.dayDate else { return }
        TripPlanEdits.reflow(day: day, in: stop, changed: item, before: before, zone: zone)
    }

    private func setDay(_ day: String?) {
        guard day != item.dayDate else { return }
        TripPlanEdits.move(item, toDay: day, in: stop, zone: zone)
    }

    /// On: 09:00 on the plan's day (F2 §4.1's one rule, `TripPlanEdits.setTime`). Off: no time.
    private func setTimed(_ on: Bool) {
        TripPlanEdits.setTime(item, minute: on ? 540 : nil, in: stop, zone: zone, anchorDay: anchorDay)
    }

    private func setStart(_ date: Date) {
        guard item.startAt != nil else { return }
        TripPlanEdits.setTime(item, minute: TripTime.minuteOfDay(date, zone: zone), in: stop, zone: zone, anchorDay: anchorDay)
    }

    private func setLength(_ new: PlanLength) {
        let before = spanBefore()
        guard let start = item.startAt else { return }
        let minutes = item.endAt.map { max(15, Int($0.timeIntervalSince(start) / 60)) } ?? item.durationMinutes ?? 60
        switch new {
        case .none: item.endAt = nil; item.durationMinutes = nil
        case .end: item.endAt = start.addingTimeInterval(TimeInterval(minutes) * 60); item.durationMinutes = nil
        case .duration: item.durationMinutes = min(1440, minutes); item.endAt = nil
        }
        reflowAfter(before)
    }

    private func setEnd(_ date: Date) {
        let before = spanBefore()
        guard let start = item.startAt else { return }
        let day = TripTime.localDate(start, zone: zone)
        let minute = max(TripTime.minuteOfDay(date, zone: zone), TripTime.minuteOfDay(start, zone: zone))
        item.endAt = TripTime.instant(day: day, minute: minute, zone: zone)
        reflowAfter(before)
    }

    private func setDuration(_ minutes: Int) {
        let before = spanBefore()
        item.durationMinutes = minutes
        reflowAfter(before)
    }

    // MARK: Place

    private func findPlace() { path = [PlacePage(query: item.placeName ?? notesQuery ?? "")] }

    private var notesQuery: String? {
        guard let notes = item.notes, notes.hasPrefix("📍 ") else { return nil }
        return String(notes.dropFirst(3).prefix(while: { $0 != "\n" }))
    }

    @ViewBuilder
    private var placeRows: some View {
        if let place = item.place {
            Button { findPlace() } label: {
                HStack(spacing: 10) {
                    Image(systemName: "mappin.and.ellipse").foregroundStyle(.secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(place.name).font(.app(.body)).foregroundStyle(.primary)
                        if let address = place.address, !address.isEmpty {
                            Text(address).font(.app(.footnote)).foregroundStyle(.secondary).lineLimit(2)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel([place.name, place.address].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", "))
            .accessibilityHint("Changes the place")
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("plan-place")
            Button("Remove Place", role: .destructive) { item.place = nil }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("plan-place-remove")
        } else {
            Button { findPlace() } label: {
                Label(notesQuery.map { "Find “\($0)” on Map" } ?? "Find on Map", systemImage: "magnifyingglass")
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("plan-place-search")
        }
    }

    // MARK: Booking and cost

    private var costRows: some View {
        VStack(spacing: 12) {
            HStack {
                Text("Cost").appFont(size: 15).foregroundStyle(.secondary)
                Spacer()
                TextField("0.00", text: $costText)
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .multilineTextAlignment(.trailing)
                    .frame(maxWidth: 140)
                    .accessibilityIdentifier("plan-cost")
                    .onChange(of: costText) { _, _ in commitCost() }
            }
            NavigationLink {
                CurrencyPickerView(selection: $currency)
            } label: {
                HStack {
                    Text("Currency").appFont(size: 15).foregroundStyle(.secondary)
                    Spacer()
                    Text(currency).foregroundStyle(.primary)
                }
            }
            .accessibilityIdentifier("plan-currency")
            .onChange(of: currency) { _, _ in commitCost() }
        }
    }

    private func commitCost() {
        guard loaded else { return }
        let trimmed = costText.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            item.costMinor = nil
            item.currency = nil
        } else if let minor = MinorUnits.parseExact(trimmed, code: currency), let cost = ServerBounds.cost(minor, currency) {
            item.costMinor = cost.minor
            item.currency = cost.currency
        }
    }

    private func load() {
        guard !loaded else { return }
        if let code = item.currency { currency = code } else {
            // The last currency used in this trip, else the app's.
            let used = TripTree.tree(rootID: stop.treeRootID, in: lists).flatMap(\.items).filter { $0.costMinor != nil }
                .sorted { $0.createdAt > $1.createdAt }.compactMap(\.currency).first
            if let used { currency = used }
        }
        if let minor = item.costMinor { costText = MinorUnits.plain(minor, code: currency) }
        loaded = true
    }
}

/// A plan's end as epoch seconds (`endAt`, else start + duration, else the start).
private enum PlanPlanEnd {
    static func epoch(_ item: ListItem) -> Int? { item.planEnd.map(TripTime.epoch) }
}

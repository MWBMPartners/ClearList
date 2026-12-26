//
//  ViewsTripOverviewView.swift
//  Clearlist
//
//  The trip overview (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): the header with the flip-clock countdown
//  and the weather, then a vertical timeline of stop cards, "Add Stop", and the plans that sit in no stop. During the
//  trip the header's "Day 3 of 7" leads to today's stop (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §2.3).
//
//  The page is a plain `VStack`, never a `LazyVStack`, for the stop agenda's reason (see ViewsStopAgendaView): V2's hub is
//  several times a stop card's height, and a lazy stack guessing the heights of what it hasn't built could go on for
//  minutes on iOS 26. A trip's stops are few enough to lay out whole.
//

import SwiftData
import SwiftUI

struct TripOverviewView: View {
    let node: ClearList
    let lists: [ClearList]
    let access: TripAccess
    let actions: TripNodeActions
    @Binding var reordering: Bool

    @Environment(\.modelContext) private var modelContext
    @State private var detailItem: ListItem?
    @State private var tapGate = RowTapGate()

    private var accent: Color { Theme.current.listBaseColor(node.accentColorHex) }
    private var stops: [ClearList] { TripTree.children(of: node.id, in: lists) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                TripHeader(node: node, lists: lists, accent: accent)
                    .padding(.bottom, 12)
                // V2 only (it shows nothing otherwise).
                TripHubSection(node: node, lists: lists, access: access, actions: actions)
                ForEach(stops, id: \.id) { stop in
                    timelineRow(stop, indent: 0)
                    ForEach(TripTree.children(of: stop.id, in: lists), id: \.id) { sub in
                        timelineRow(sub, indent: 24)
                    }
                }
                if access.showsAddStop, !reordering, TripTree.canAddChild(to: node, in: lists) {
                    Button { actions.addStop(node) } label: {
                        // On a stop's own overview these are its sub-stops, as its card's menu calls them.
                        Label(node.isStop ? "Add Sub-stop" : "Add Stop", systemImage: "plus.circle.fill")
                            .appFont(size: 17, weight: .semibold)
                            .frame(minHeight: 44)
                    }
                    .tint(accent)
                    .padding(.top, 4)
                    .accessibilityIdentifier("trip-add-stop")
                } else if access.showsOwnerOnlyNote {
                    Text("Only the trip's owner can add stops.")
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .padding(.top, 8)
                        .accessibilityIdentifier("trip-owner-only")
                }
                notInAStop
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 24)
        }
        .accessibilityIdentifier("trip-overview")
        .sheet(item: $detailItem) { item in
            ItemDetailSheet(item: item, accentColor: accent, forceReadOnly: !access.canEdit)
        }
    }

    // MARK: Timeline

    private func timelineRow(_ stop: ClearList, indent: CGFloat) -> some View {
        let siblings = TripTree.children(of: stop.parentListID ?? node.id, in: lists)
        return HStack(alignment: .top, spacing: 12) {
            VStack(spacing: 0) {
                Circle().fill(accent).frame(width: 10, height: 10).padding(.top, 20)
                Rectangle().fill(accent.opacity(0.3)).frame(width: 2).frame(maxHeight: .infinity)
            }
            .frame(width: 10)
            .accessibilityHidden(true)
            StopCard(stop: stop, lists: lists, accent: accent, access: access, reordering: reordering,
                     isFirst: siblings.first?.id == stop.id, isLast: siblings.last?.id == stop.id, actions: actions) { up in
                TripTreeEdits.move(stop, up: up, in: lists)
                try? modelContext.save()
            }
        }
        .padding(.leading, indent)
        .padding(.bottom, 12)
    }

    // MARK: Plans in no stop

    /// The plans in no stop in the order they show: sort order, ties broken by id.
    static func sortedPlans(_ plans: [ListItem]) -> [ListItem] {
        plans.sorted { $0.sortOrder != $1.sortOrder ? $0.sortOrder < $1.sortOrder : $0.id.sortsBefore($1.id) }
    }

    @ViewBuilder
    private var notInAStop: some View {
        let plans = Self.sortedPlans(TripPlanEdits.plans(of: node))
        if !plans.isEmpty {
            let ops = TripPlanOps(context: modelContext, stop: node, lists: lists), actions = ops.cardActions(days: [])
            Text("Not in a Stop")
                .appFont(size: 15, weight: .semibold)
                .foregroundStyle(.secondary)
                .padding(.top, 20)
                .padding(.bottom, 6)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("trip-not-in-stop")
            ForEach(plans, id: \.id) { item in
                PlanCard(item: item, zone: ops.zone, accent: accent, access: access,
                         actions: actions(item) { detailItem = item }, tapGate: tapGate)
                    .padding(.bottom, 8)
            }
        }
    }
}

// MARK: - Header

struct TripHeader: View {
    let node: ClearList
    let lists: [ClearList]
    let accent: Color

    @State private var weatherDay: WeatherDay?

    private var tripDays: [String] { TripTree.tripDays(rootID: node.id, in: lists) }

    var body: some View {
        let zone = TripTree.zone(of: node, in: lists)
        let nodes = TripTree.tree(rootID: node.id, in: lists)
        let first = tripDays.first
        let starts = nodes.flatMap { list in list.items.filter { $0.dayDate == first }.compactMap(\.startAt) }
        let target = TripCountdown.target(firstDay: first, startsOnFirstDay: starts, zone: zone)
        let phase = TripCountdown.phase(target: target, days: tripDays, today: TripTime.localDate(Date(), zone: zone), now: Date())
        VStack(alignment: .leading, spacing: 8) {
            Text(node.name)
                .appFont(size: 28, weight: .bold)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let first {
                Text(TripText.dayRange(first: first, last: tripDays.last))
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
            }
            switch phase {
            case .before(let date):
                VStack(alignment: .leading, spacing: 4) {
                    FlipClockView(date: date, accentHex: node.accentColorHex)
                    Text("until the trip")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("trip-countdown")
            case .during(let day, let total):
                if let today = TripToday.stop(rootID: node.id, lists: lists) {
                    // F2 §2.3: one tap from the overview to today's stop.
                    NavigationLink(value: TripRoute.node(today.id)) {
                        HStack(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Day \(day) of \(total)")
                                    .appFont(size: 17, weight: .semibold)
                                    .foregroundStyle(.primary)
                                Text("Today in \(today.name)")
                                    .appFont(size: 15)
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.right")
                                .appFont(size: 13, weight: .semibold)
                                .foregroundStyle(.tertiary)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Day \(day) of \(total), Today in \(today.name)")
                    .accessibilityHint("Opens today's stop")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("trip-today")
                } else {
                    Text("Day \(day) of \(total)")
                        .appFont(size: 17, weight: .semibold)
                        .accessibilityIdentifier("trip-progress")
                }
            case .after:
                EmptyView()
            }
            if let request = WeatherRequest.forList(node) {
                WeatherStrip(request: request, placeName: node.effectivePlace?.name ?? "", accentColor: accent) { weatherDay = $0 }
                    .padding(.horizontal, -16)
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("trip-weather")
            }
        }
        .padding(.top, 8)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("trip-header")
        .sheet(item: $weatherDay) { day in
            if let request = WeatherRequest.forList(node) {
                WeatherDaySheet(day: day, request: request, placeName: node.effectivePlace?.name ?? "")
            }
        }
    }
}

// MARK: - Stop card

struct StopCard: View {
    let stop: ClearList
    let lists: [ClearList]
    let accent: Color
    let access: TripAccess
    let reordering: Bool
    let isFirst: Bool
    let isLast: Bool
    let actions: TripNodeActions
    let move: (Bool) -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    @AppStorage("clearlist.temperatureUnit") private var temperatureUnitRaw = "auto"

    private var days: [String] { TripTree.days(of: stop, in: lists) }
    private var planCount: Int { TripTree.tree(rootID: stop.id, in: lists).reduce(0) { $0 + $1.items.count } }
    private var subStops: Int { TripTree.children(of: stop.id, in: lists).count }
    private var uuid: String { stop.id.uuidString.lowercased() }

    /// Weather is loaded only for stops under way or starting within 14 days.
    private var request: WeatherRequest? {
        guard let first = days.first, let last = days.last else { return nil }
        let zone = TripTree.zone(of: stop, in: lists)
        let today = TripTime.localDate(Date(), zone: zone)
        let soon = TripTime.addingDays(14, to: today) ?? today
        guard last >= today, first <= soon else { return nil }
        return WeatherRequest.forList(stop)
    }

    var body: some View {
        let card = cardContent
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        Group {
            if reordering {
                HStack {
                    card
                    VStack {
                        Button { move(true) } label: { Image(systemName: "arrow.up").frame(width: 44, height: 44) }
                            .disabled(isFirst)
                            .accessibilityLabel("Move \(stop.name) Up")
                        Button { move(false) } label: { Image(systemName: "arrow.down").frame(width: 44, height: 44) }
                            .disabled(isLast)
                            .accessibilityLabel("Move \(stop.name) Down")
                    }
                }
                .accessibilityIdentifier("stop-card-\(uuid)")
            } else {
                NavigationLink(value: TripRoute.node(stop.id)) {
                    card
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(label)
                }
                .buttonStyle(.plain)
                .accessibilityHint("Opens the stop")
                .accessibilityIdentifier("stop-card-\(uuid)")
                .contextMenu { if access.showsStopMenu { menu } }
            }
        }
    }

    private var cardContent: some View {
        let weather = weatherDays
        let dates = datesText
        return VStack(alignment: .leading, spacing: 4) {
            Text(stop.name)
                .appFont(size: 17, weight: .semibold)
                .foregroundStyle(.primary)
                .multilineTextAlignment(.leading)
            if typeSize.isAccessibilitySize {
                if let dates { Text(dates).appFont(size: 15).foregroundStyle(.secondary) }
                weatherRow(weather)
            } else {
                HStack(alignment: .firstTextBaseline) {
                    if let dates { Text(dates).appFont(size: 15).foregroundStyle(.secondary) }
                    Spacer(minLength: 8)
                    weatherRow(weather)
                }
            }
            HStack(spacing: 8) {
                Text(TripText.planCount(planCount))
                if subStops > 0 { Text("·"); Text(TripText.stopCount(subStops)) }
            }
            .appFont(size: 13)
            .foregroundStyle(.secondary)
        }
        .task(id: request?.cacheKey) {
            if let request { await WeatherStore.shared.load(request) }
        }
    }

    private var datesText: String? {
        days.first.map { TripText.dayRange(first: $0, last: days.last) }
    }

    private var weatherDays: [WeatherDay] {
        guard let request, let forecast = WeatherStore.shared.forecast(request) else { return [] }
        let set = Set(days)
        return Array(forecast.days.filter { set.contains($0.date) }.prefix(4))
    }

    @ViewBuilder
    private func weatherRow(_ weather: [WeatherDay]) -> some View {
        let fahrenheit = TemperatureUnit.from(temperatureUnitRaw).resolved()
        if !weather.isEmpty {
            HStack(spacing: 8) {
                ForEach(weather) { day in
                    HStack(spacing: 2) {
                        Image(systemName: WeatherConditions.symbol(day.condition))
                            .weatherGlyph()
                            .appFont(size: 14)
                        Text(TemperatureText.degrees(day.highC, fahrenheit: fahrenheit))
                            .appFont(size: 12, weight: .medium)
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    private var label: String {
        var parts = [stop.name]
        if let datesText { parts.append(datesText) }
        parts.append(TripText.planCount(planCount))
        if subStops > 0 { parts.append(TripText.stopCount(subStops)) }
        return parts.joined(separator: ", ")
    }

    /// The stop's menu, named as the stop's own More menu names the same actions; Delete last and alone.
    @ViewBuilder
    private var menu: some View {
        Section {
            Button { actions.editStop(stop) } label: { Label("Stop Details…", systemImage: "info.circle") }
            if TripSheet.offersStay(stop, in: lists) {
                Button { actions.addStay(stop) } label: { Label("Add Stay…", systemImage: "bed.double") }
            }
            if TripTree.canAddChild(to: stop, in: lists) {
                Button { actions.addStop(stop) } label: { Label("Add Sub-stop…", systemImage: "plus") }
            }
        }
        Section {
            if !isFirst { Button { move(true) } label: { Label("Move Up", systemImage: "arrow.up") } }
            if !isLast { Button { move(false) } label: { Label("Move Down", systemImage: "arrow.down") } }
            if subStops == 0 {
                Button { actions.moveOut(stop) } label: { Label("Move Out of Trip", systemImage: "rectangle.portrait.and.arrow.right") }
            }
        }
        Section {
            Button(role: .destructive) { actions.deleteStop(stop) } label: { Label("Delete Stop", systemImage: "trash") }
        }
    }
}

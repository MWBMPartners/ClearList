//
//  ViewsStopAgendaView.swift
//  Clearlist
//
//  A stop's screen (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): a day strip pinned above one continuous
//  agenda, Ideas first, then a sticky header per day. Plans drag onto a day header, a chip or the Ideas header to
//  move there (every drag has the menu equivalents on the card), and the add bar adds to the day in view.
//

import SwiftData
import SwiftUI

/// Where an add bar's text goes: the parser, the plan, and the place lookup that follows without holding the bar up.
@MainActor
enum TripAddPlan {
    @discardableResult
    static func submit(_ text: String, day: String?, fallbackMinute: Int? = nil, stop: ClearList, days: [String], zone: TimeZone,
                       context: ModelContext) -> Bool {
        // A dragged plan's payload isn't a plan name.
        guard PlanDrag.plan(in: text.trimmingCharacters(in: .whitespacesAndNewlines)) == nil,
              let draft = PlanTextParser.parse(text, locale: .current),
              let item = TripPlanEdits.addPlan(draft, fallbackMinute: fallbackMinute, day: day, to: stop, days: days, zone: zone,
                                               in: context) else { return false }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        if let query = draft.placeQuery {
            let near = stop.effectivePlace
            Task { @MainActor in
                guard let place = await PlanPlaceResolver.resolve(query, near: near),
                      ListViewSafety.isAvailable(item, in: context) else { return }
                applyLateLookup(place, query: query, to: item)
            }
        }
        return true
    }

    /// The late lookup's result lands only if the person hasn't picked a place meanwhile, and replaces only the
    /// "📍 query" note line.
    static func applyLateLookup(_ place: Place, query: String, to item: ListItem) {
        guard item.place == nil else { return }
        item.place = place
        item.notes = TripPlanEdits.removingPlaceLine(from: item.notes, query: query)
    }
}

/// The add bar's field in the lists' style, for plans.
struct PlanAddBar<Trailing: View>: View {
    @Binding var text: String
    let placeholder: String
    let identifier: String
    let accentHex: String
    let onSubmit: () -> Void
    @ViewBuilder var trailing: Trailing
    @FocusState private var focused: Bool

    var body: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.style == .compact ? 12 : 100, style: .continuous)
        HStack(spacing: 6) {
            Image(systemName: "plus")
                .appFont(size: 17, weight: .semibold)
                .foregroundStyle(theme.style == .ledger ? theme.textSecondary : theme.listBaseColor(accentHex))
                .frame(width: 28)
                .accessibilityHidden(true)
            TextField(placeholder, text: $text)
                .appFont(size: theme.style == .compact ? 15 : 16)
                .focused($focused)
                .submitLabel(.done)
                .onSubmit(onSubmit)
                .accessibilityIdentifier(identifier)
            trailing
        }
        .padding(.leading, theme.style == .ledger ? 0 : 12)
        .padding(.trailing, theme.style == .ledger ? 0 : 8)
        .frame(minHeight: 48)
        .background {
            switch theme.style {
            case .ledger: EmptyView()
            case .compact: shape.fill(theme.addBar)
            default: shape.fill(theme.style == .native ? theme.field : theme.addBar)
            }
        }
        .overlay(alignment: .top) {
            if theme.style == .ledger { Rectangle().fill(theme.rule).frame(height: 1) }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(theme.canvas)
    }
}

/// Lifts a card by long press when the person may move plans.
struct PlanDraggable: ViewModifier {
    let id: UUID
    let enabled: Bool

    @ViewBuilder func body(content: Content) -> some View {
        if enabled { content.draggable(PlanDrag.payload(id)) } else { content }
    }
}

struct DayRoute: Hashable, Identifiable {
    let stop: UUID
    let day: String
    var id: String { "\(stop)|\(day)" }
}

/// The forecast of a node as the agenda reads it, day by day.
struct StopWeather {
    var byDay: [String: TripText.DayWeather] = [:]
    var symbols: [String: String] = [:]
    var attribution: WeatherAttribution?
    /// When the shown forecast was fetched, if it is no longer fresh ("Updated 14:05" under the attribution).
    var updated: Date?

    @MainActor
    init(node: ClearList) {
        guard let request = WeatherRequest.forList(node), let forecast = WeatherStore.shared.forecast(request) else { return }
        updated = WeatherStore.shared.updatedAt(request)
        let fahrenheit = TemperatureUnit.from(UserDefaults.standard.string(forKey: TemperatureUnit.defaultsKey) ?? "auto").resolved()
        for day in forecast.days {
            let name = WeatherConditions.table[day.condition]?.name ?? day.condition
            let symbol = WeatherConditions.symbol(day.condition)
            byDay[day.date] = TripText.DayWeather(conditionName: name, symbol: symbol,
                                                  high: TemperatureText.degrees(day.highC, fahrenheit: fahrenheit))
            symbols[day.date] = symbol
        }
        attribution = byDay.isEmpty ? nil : forecast.attribution
        if byDay.isEmpty { updated = nil }
    }
}

struct StopAgendaView: View {
    let node: ClearList
    let lists: [ClearList]
    let access: TripAccess
    let actions: TripNodeActions
    /// An archived trip's screen: no votes (M9c §A6).
    var readOnly = false

    @Environment(\.modelContext) private var modelContext
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.deviceZone) private var deviceZone
    @State private var selectedDay: String?
    @State private var firstHeaderBelowTop = true
    @State private var text = ""
    @State private var detailItem: ListItem?
    @State private var openDay: DayRoute?
    @State private var dropTarget: String?
    @State private var tapGate = RowTapGate()
    @State private var scrollRequest: String?
    @State private var selectionPinned = false

    /// Ideas are at the top until the first day's header sticks; a chip tap leaves them at once.
    private var ideasAtTop: Bool { firstHeaderBelowTop && !selectionPinned }

    private var days: [String] { TripTree.days(of: node, in: lists) }
    private var tripDays: [String] { TripTree.tripDays(rootID: node.treeRootID, in: lists) }
    private var zone: TimeZone { TripTree.zone(of: node, in: lists) }
    private var accent: Color { Theme.current.listBaseColor(node.accentColorHex) }
    private var votes: SharedVotes { SharedVotes.shared }
    private var showsVotes: Bool { StopAgendaVotes.shows(node: node, lists: lists, readOnly: readOnly, votes: votes) }
    private var ops: TripPlanOps { TripPlanOps(context: modelContext, stop: node, lists: lists) }

    var body: some View {
        let weather = StopWeather(node: node)
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                // The identifier sits on the strip and the agenda, not on the whole column: an identifier on the column
                // would replace the zone note's.
                Group {
                    if !days.isEmpty {
                        DayStrip(days: days, selected: selectedDay ?? days.first, weather: weather, dropTarget: $dropTarget,
                                 canDrop: access.allowsDrag, onSelect: { select($0, proxy) }, onOpen: { openDay = DayRoute(stop: node.id, day: $0) },
                                 onDrop: drop)
                    }
                }
                .accessibilityIdentifier("stop-agenda")
                if let banner = zoneBanner {
                    TripZoneNoteView(banner: banner) { actions.editStop(node) }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 4)
                }
                agenda(weather, proxy)
                    .accessibilityIdentifier("stop-agenda")
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if access.showsAddBar {
                PlanAddBar(text: $text, placeholder: placeholder, identifier: "add-plan", accentHex: node.accentColorHex,
                           onSubmit: submit) { EmptyView() }
            }
        }
        .sheet(item: $detailItem) { item in ItemDetailSheet(item: item, accentColor: accent, forceReadOnly: !access.canEdit) }
        .navigationDestination(item: $openDay) { route in
            TripDayView(stopID: route.stop, rootID: node.treeRootID, initialDay: route.day, readOnly: !access.canEdit)
        }
        .task(id: node.id) { if StopAgendaVotes.opens(node: node, lists: lists, readOnly: readOnly) { votes.open(listIDs: [node.id]) } }
        .task(id: WeatherRequest.forList(node)?.cacheKey) {
            if let request = WeatherRequest.forList(node) { await WeatherStore.shared.load(request) }
        }
    }

    /// The zone note (or the zone-less note) under the day strip; also on a stop without days.
    private var zoneBanner: TripZoneBanner? {
        TripZoneText.banner(stopZone: zone, hasZone: TripTree.hasZone(of: node, in: lists),
                            timedPlanCount: TripPlanEdits.plans(of: node).filter { $0.startAt != nil }.count,
                            deviceZone: deviceZone, days: days, now: Date(), canEdit: access.canEdit)
    }

    private var placeholder: String {
        TripAddBar.placeholder(selected: selectedDay, days: days, ideasAtTop: ideasAtTop)
    }

    // MARK: Agenda

    private func agenda(_ weather: StopWeather, _ proxy: ScrollViewProxy) -> some View {
        let showsVotes = showsVotes
        let ideas = TripPlanEdits.ideas(of: node, days: days, tallies: showsVotes ? votes.tallies(listID: node.id) : nil)
        let byVotes = StopAgendaVotes.byVotes(showsVotes, ideas: ideas, node: node, votes: votes)
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 8, pinnedViews: [.sectionHeaders]) {
                if days.isEmpty { noDatesCard }
                if isEmptyTrip { emptyCard }
                Section {
                    if ideas.isEmpty {
                        Text("Ideas without a day go here. Drag one onto a day to plan it.")
                            .font(.app(.footnote))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 16)
                    }
                    ForEach(ideas, id: \.id) { card($0, idea: true, showsVotes: showsVotes) }
                } header: {
                    ideasHeader(count: ideas.count, byVotes: byVotes).id("ideas")
                }
                ForEach(days, id: \.self) { day in
                    let plans = TripPlanEdits.plans(of: node, on: day)
                    Section {
                        if plans.isEmpty {
                            Text("Nothing planned")
                                .font(.app(.footnote))
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, 16)
                                .accessibilityIdentifier("day-empty-\(day)")
                        }
                        let gapTo = Dictionary(TravelGaps.pairs(plans.map(TripPlanEdits.travelPlan)).map { ($0.from, $0.to) }, uniquingKeysWith: { first, _ in first })
                        let byID = Dictionary(plans.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
                        ForEach(plans, id: \.id) { plan in
                            card(plan, idea: false)
                            // The next live plan, which skips crossed-out ones (the A to C gap across a crossed-out B).
                            if let next = gapTo[plan.id.uuidString].flatMap({ byID[$0] }) {
                                TravelGapSlot(from: plan, to: next, stop: node, zone: zone, tripDays: tripDays, canEdit: access.canEdit)
                            }
                        }
                    } header: {
                        let header = DayHeader(number: TripTime.dayNumber(day, in: tripDays) ?? 1, day: day, weather: weather.byDay[day],
                                  canDrop: access.allowsDrag,
                                  onOpen: { openDay = DayRoute(stop: node.id, day: day) }, onDrop: drop)
                        if day == days.first {
                            // Ideas are at the top until the first day's header reaches the top and sticks.
                            header
                                .onGeometryChange(for: Bool.self) { $0.frame(in: .named("agenda")).minY > 2 } action: { firstHeaderBelowTop = $0 }
                                .id("day-\(day)")
                        } else {
                            header.id("day-\(day)")
                        }
                    }
                }
                if let attribution = weather.attribution {
                    WeatherAttributionRow(attribution: attribution).padding(.top, 8)
                    if let updated = weather.updated {
                        Text(verbatim: WeatherText.updated(updated, now: Date(), deviceZone: deviceZone))
                            .appFont(size: 13)
                            .foregroundStyle(.tertiary)
                            .padding(.horizontal, 16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("weather-updated")
                    }
                }
                Color.clear.frame(height: 8)
            }
            .scrollTargetLayout()
            .animation(reduceMotion ? nil : .snappy, value: ideas.map(\.id))
        }
        .coordinateSpace(name: "agenda")
        .onScrollTargetVisibilityChange(idType: String.self, threshold: 0.01) { ids in
            let visibleDays = ids.compactMap { $0.hasPrefix("day-") ? String($0.dropFirst(4)) : nil }.sorted()
            // A chip tap's selection stands until the person scrolls the agenda themselves.
            if !selectionPinned, let first = visibleDays.first { selectedDay = first }
        }
        .scrollIndicators(.hidden)
        .onScrollPhaseChange { _, phase in if phase == .interacting { selectionPinned = false } }
        .simultaneousGesture(DragGesture(minimumDistance: 12).onChanged { _ in selectionPinned = false })
        .onChange(of: scrollRequest) { _, id in
            guard let id else { return }
            if reduceMotion { proxy.scrollTo(id, anchor: .top) } else { withAnimation { proxy.scrollTo(id, anchor: .top) } }
            scrollRequest = nil
        }
    }

    private var isEmptyTrip: Bool {
        !node.isStop && TripTree.children(of: node.id, in: lists).isEmpty && days.isEmpty && node.effectivePlace == nil
            && TripPlanEdits.plans(of: node).isEmpty
    }

    private func card(_ item: ListItem, idea: Bool, showsVotes: Bool = false) -> some View {
        PlanCard(item: item, zone: zone, accent: accent, access: access,
                 actions: ops.actions(for: item, days: days) { detailItem = item }, isIdea: idea,
                 vote: idea && showsVotes && !item.isCrossedOut ? vote(for: item) : nil, tapGate: tapGate)
            .modifier(PlanDraggable(id: item.id, enabled: access.allowsDrag))
            .padding(.horizontal, 16)
    }

    private func vote(for item: ListItem) -> PlanVote {
        let listID = node.id
        let tally = votes.tally(itemID: item.id, listID: listID)
        return PlanVote(tally: tally) { votes.setVote(!tally.mine, itemID: item.id, listID: listID) }
    }

    private func ideasHeader(count: Int, byVotes: Bool) -> some View {
        let theme = Theme.current
        return HStack {
            Text("Ideas").appFont(size: 15, weight: .semibold)
            Text("\(count)").appFont(size: 15).foregroundStyle(.secondary)
            Spacer()
            if byVotes {
                Text("Most votes first")
                    .appFont(size: 13)
                    .foregroundStyle(theme.textSecondary)
                    .accessibilityIdentifier("stop-ideas-sorted")
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(dropTarget == "ideas" ? accent.opacity(0.2) : theme.canvas)
        .contentShape(Rectangle())
        .dropDestination(for: String.self) { items, _ in drop(items, toDay: nil) } isTargeted: { dropTarget = $0 ? "ideas" : (dropTarget == "ideas" ? nil : dropTarget) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(byVotes ? "Ideas, \(count), most votes first" : "Ideas, \(count)")
        .accessibilityAddTraits(.isHeader)
        .accessibilityIdentifier("stop-ideas")
    }

    private var noDatesCard: some View {
        HStack {
            Text("Add dates to plan by day").font(.app(.subheadline))
            Spacer()
            if access.canShape {
                Button("Add Dates") { actions.editStop(node) }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("stop-add-dates")
            }
        }
        .padding(12)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
    }

    private var emptyCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Where and when?").font(.app(.headline))
            Text("Add the trip's place and dates, then plan by day or add stops.")
                .font(.app(.subheadline))
                .foregroundStyle(.secondary)
            if access.canShape {
                HStack {
                    Button("Add Dates and Place") { actions.editStop(node) }
                        .accessibilityIdentifier("trip-add-details")
                    Button("Add Stop") { actions.addStop(node) }
                        .accessibilityIdentifier("trip-add-stop")
                }
                .buttonStyle(.bordered)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("trip-empty")
    }

    // MARK: Actions

    private func select(_ day: String, _ proxy: ScrollViewProxy) {
        selectedDay = day
        selectionPinned = true
        scrollRequest = "day-\(day)"
    }

    private func submit() {
        let target = TripAddBar.targetDay(selected: selectedDay, days: days, ideasAtTop: ideasAtTop)
        if TripAddPlan.submit(text, day: target, stop: node, days: days, zone: zone, context: modelContext) { text = "" }
    }

    private func drop(_ payloads: [String], toDay day: String?) -> Bool {
        dropTarget = nil
        guard access.allowsDrag else { return false }
        var moved = false
        for payload in payloads {
            guard let id = PlanDrag.plan(in: payload), let plan = node.items.first(where: { $0.id == id }) else { continue }
            ops.moveToDay(plan, day)
            moved = true
        }
        if moved { try? modelContext.save() }
        return moved
    }
}

// MARK: - Day strip

struct DayStrip: View {
    let days: [String]
    let selected: String?
    let weather: StopWeather
    @Binding var dropTarget: String?
    let canDrop: Bool
    let onSelect: (String) -> Void
    let onOpen: (String) -> Void
    let onDrop: ([String], String?) -> Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(days, id: \.self) { day in
                        DayChip(day: day, isSelected: day == selected, weather: weather.byDay[day], symbol: weather.symbols[day],
                                isTargeted: dropTarget == day, canDrop: canDrop, onSelect: { onSelect(day) },
                                onOpen: { onOpen(day) }, onDrop: { onDrop($0, day) },
                                onTarget: { dropTarget = $0 ? day : (dropTarget == day ? nil : dropTarget) })
                            .id(day)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .onChange(of: selected) { _, day in
                guard let day else { return }
                if reduceMotion { proxy.scrollTo(day, anchor: .center) } else { withAnimation { proxy.scrollTo(day, anchor: .center) } }
            }
        }
        .background(Theme.current.canvas)
        .accessibilityIdentifier("day-strip")
    }
}

struct DayChip: View {
    let day: String
    let isSelected: Bool
    let weather: TripText.DayWeather?
    let symbol: String?
    let isTargeted: Bool
    let canDrop: Bool
    let onSelect: () -> Void
    let onOpen: () -> Void
    let onDrop: ([String]) -> Bool
    let onTarget: (Bool) -> Void

    @ScaledMetric(relativeTo: .caption) private var weekdaySize: CGFloat = 12
    @ScaledMetric(relativeTo: .title3) private var numberSize: CGFloat = 20
    @ScaledMetric(relativeTo: .body) private var symbolSize: CGFloat = 16

    var body: some View {
        let accent = Theme.current.accent
        VStack(spacing: 2) {
            Text(TripText.weekday(day))
                .font(.app(size: weekdaySize, weight: .semibold))
                .foregroundStyle(isSelected ? Color.white : Color.secondary)
            Text(TripText.dayOfMonth(day))
                .font(.app(size: numberSize, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(isSelected ? Color.white : Color.primary)
            if let symbol {
                Image(systemName: symbol)
                    .weatherGlyph()
                    .font(.app(size: symbolSize))
            } else {
                Color.clear.frame(width: 1, height: symbolSize)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .frame(minWidth: 44, minHeight: 44)
        .background(isSelected ? accent : (isTargeted ? accent.opacity(0.3) : accent.opacity(0.1)),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .fixedSize()
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .onLongPressGesture(minimumDuration: 0.4, perform: onOpen)
        .dropDestination(for: String.self) { items, _ in canDrop ? onDrop(items) : false } isTargeted: { onTarget($0) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(TripText.dayLabel(day, weather: weather))
        .accessibilityHint("Scrolls to the day")
        .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
        .accessibilityAction(named: "Open Day", onOpen)
        .accessibilityAction(.default, onSelect)
        .accessibilityIdentifier("day-chip-\(day)")
    }
}

// MARK: - Day header

struct DayHeader: View {
    let number: Int
    let day: String
    let weather: TripText.DayWeather?
    let canDrop: Bool
    let onOpen: () -> Void
    let onDrop: ([String], String?) -> Bool
    @State private var isTargeted = false

    var body: some View {
        let theme = Theme.current
        HStack(spacing: 4) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { title; weatherText }
                VStack(alignment: .leading, spacing: 2) { title; weatherText }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(TripText.dayHeaderLabel(number: number, day: day, weather: weather))
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier("day-header-\(day)")
            Spacer(minLength: 0)
            Button(action: onOpen) {
                Image(systemName: "chevron.right.circle")
                    .appFont(size: 22)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Open Day \(number)")
            .accessibilityIdentifier("day-open-\(day)")
        }
        .padding(.leading, 16)
        .padding(.trailing, 6)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(isTargeted ? theme.accent.opacity(0.25) : theme.surface)
        .contentShape(Rectangle())
        .dropDestination(for: String.self) { items, _ in canDrop ? onDrop(items, day) : false } isTargeted: { isTargeted = $0 }
    }

    private var title: some View {
        Text(TripText.dayTitle(number: number, day: day)).appFont(size: 15, weight: .semibold)
    }

    @ViewBuilder private var weatherText: some View {
        if let weather {
            HStack(spacing: 3) {
                Text("·")
                Image(systemName: weather.symbol).weatherGlyph()
                Text(weather.high).monospacedDigit()
            }
            .appFont(size: 15)
            .foregroundStyle(.secondary)
        }
    }
}

/// The stop screen's vote rules (M9c §A6), apart from the view so each is unit-tested (`StopAgendaVotesTests`): the UI
/// tests can't open an archived trip's screen over a live root, nor a board whose only votes are on a crossed-out idea.
enum StopAgendaVotes {
    /// Whether `node`'s Idea cards carry votes: a shared trip that isn't archived, on a screen that isn't read-only (an
    /// archived trip's), once this account is a member and the server has votes (`SharedVotes.showsVotes`).
    static func shows(node: ClearList, lists: [ClearList], readOnly: Bool, votes: SharedVotes) -> Bool {
        guard !readOnly, let root = TripTree.root(of: node, in: lists), root.isSharedRemotely, !root.isArchived else { return false }
        return votes.showsVotes(listID: node.id)
    }

    /// Whether the board reads "most votes first": votes are shown and a live (not crossed-out) idea has one.
    static func byVotes(_ showsVotes: Bool, ideas: [ListItem], node: ClearList, votes: SharedVotes) -> Bool {
        let byVotes = showsVotes && ideas.contains { !$0.isCrossedOut && votes.tally(itemID: $0.id, listID: node.id).count > 0 }
        return byVotes
    }

    /// Whether the screen asks the store for the stop's votes as it appears: not on an archived trip's (read-only)
    /// screen, and only on a shared trip, whose stops have votes to pull (Android's `TripViewModel.votesShown`).
    static func opens(node: ClearList, lists: [ClearList], readOnly: Bool) -> Bool {
        !readOnly && TripTree.root(of: node, in: lists)?.isSharedRemotely == true
    }
}

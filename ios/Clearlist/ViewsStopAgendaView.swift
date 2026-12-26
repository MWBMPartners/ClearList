//
//  ViewsStopAgendaView.swift
//  Clearlist
//
//  A stop's screen (holiday plan M5, docs/plans/designs/M5-trips.md §6.3, F1 §1): a strip of Ideas, day and All chips
//  above the agenda. It opens on one day; Ideas shows the ideas, All the continuous agenda (Ideas first, then a sticky
//  header per day). Plans drag onto a day header, a day chip, the Ideas chip or the Ideas header to move there (every
//  drag has the menu equivalents on the card), and the add bar adds to what the selection shows.
//
//  The agenda is a plain `VStack`, not a `LazyVStack`: a lazy stack guesses the height of the rows it hasn't built, and
//  with AI suggestion cards (several times a plan's height, and changing height as they're decided) its placement never
//  settled, so All could hang at 100% CPU (docs/IOS_RECOMMENDED_CHANGES.md 1.47). A stop's agenda is short enough to
//  lay out whole; the sticky headers are drawn with `AgendaSection`, which moves them where they're drawn, never in
//  layout, so scrolling lays nothing out.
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

/// The add bar's field in the lists' style, for plans. While it has focus and adds to a day, the ideas that match its
/// text sit right above it, one tap from that day (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §3).
struct PlanAddBar<Trailing: View>: View {
    @Binding var text: String
    let placeholder: String
    let identifier: String
    let accentHex: String
    /// The ideas to offer (already picked by `IdeaSuggestions`); none, or no `ideaDay`, shows no row.
    var ideas: [ListItem] = []
    /// The day a tapped idea goes to: the bar's day. Nil when the bar adds to Ideas.
    var ideaDay: String? = nil
    var onPickIdea: (ListItem) -> Void = { _ in }
    /// Set to true to give the field the keyboard (F2 §1.2: a trip just made in New List).
    var focusRequest = false
    /// Return: true when a plan was added. The field then keeps the keyboard for the next plan (F5 §4,
    /// docs/plans/designs/F5-trip-setup.md, as the list's add bar does); Return on an empty bar still closes it.
    let onSubmit: () -> Bool
    @ViewBuilder var trailing: Trailing
    @FocusState private var focused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var showsIdeas: Bool { focused && ideaDay != nil && !ideas.isEmpty }

    var body: some View {
        VStack(spacing: 0) {
            if showsIdeas, let day = ideaDay {
                IdeaSuggestionRow(ideas: ideas, day: day, accentHex: accentHex) { idea in
                    #if canImport(UIKit)
                    HapticFeedback.notification(.success)
                    #endif
                    onPickIdea(idea)
                }
                .transition(.opacity)
            }
            field
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.15), value: showsIdeas)
        .task(id: focusRequest) {
            guard focusRequest else { return }
            // After the push settles: focus asked for during a navigation transition is dropped.
            // A cancelled wait (the screen left, or the request ended) focuses nothing.
            do { try await Task.sleep(for: .milliseconds(450)) } catch { return }
            focused = true
        }
    }

    private var field: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.style == .compact ? 12 : 100, style: .continuous)
        return HStack(spacing: 6) {
            Image(systemName: "plus")
                .appFont(size: 17, weight: .semibold)
                .foregroundStyle(theme.style == .ledger ? theme.textSecondary : theme.listBaseColor(accentHex))
                .iconColumn(28)
                .accessibilityHidden(true)
            TextField(placeholder, text: $text)
                .appFont(size: theme.style == .compact ? 15 : 16)
                .focused($focused)
                .submitLabel(.done)
                .onSubmit { if onSubmit() { focused = true } }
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

/// Up to three ideas above a day's add bar (F2 §3.2), and under an empty day (F4 §3): `lightbulb` and the name; a tap
/// plans the idea on `day`.
struct IdeaSuggestionRow: View {
    let ideas: [ListItem]
    let day: String
    let accentHex: String
    /// The row's identifier, and its chips' before their idea's lowercase uuid: an empty day's are its own (F4 §3).
    var identifier = "idea-suggestions"
    var chipPrefix = "idea-suggestion-"
    let onPick: (ListItem) -> Void

    var body: some View {
        let theme = Theme.current
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(ideas, id: \.id) { idea in
                    Button { onPick(idea) } label: {
                        Label {
                            Text(idea.name).lineLimit(2)
                        } icon: {
                            Image(systemName: "lightbulb").foregroundStyle(theme.listBaseColor(accentHex))
                        }
                        .appFont(size: 15, weight: .medium)
                        .foregroundStyle(theme.text)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .frame(maxWidth: 240)
                        .background(Capsule().fill(theme.field))
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(TripText.planIdeaOn(name: idea.name, day: day))
                    .accessibilityIdentifier("\(chipPrefix)\(idea.id.uuidString.lowercased())")
                }
            }
            .padding(.horizontal, 16)
        }
        .padding(.top, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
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
    /// What the screen shows (F1 §1). Nil until the first read, which applies the opening rule; never remembered.
    @State private var selection: StopAgendaSelection?
    /// Where All is scrolled to; it only steers the add bar there.
    @State private var scroll = AgendaScrollState()
    @State private var text = ""
    @State private var detailItem: ListItem?
    @State private var openDay: DayRoute?
    @State private var dropTarget: String?
    @State private var tapGate = RowTapGate()
    /// F2 §1.2: a trip just made in New List gives its add bar the keyboard, once.
    @State private var focusAddBar = false

    private var today: String { TripTime.localDate(Date(), zone: zone) }
    /// The selection on screen: the stored one, reconciled with the days that exist (nil when there are none).
    private var current: StopAgendaSelection? { StopAgendaSelection.reconciled(selection, days: days, today: today) }

    private var days: [String] { TripTree.days(of: node, in: lists) }
    private var tripDays: [String] { TripTree.tripDays(rootID: node.treeRootID, in: lists) }
    private var zone: TimeZone { TripTree.zone(of: node, in: lists) }
    private var accent: Color { Theme.current.listBaseColor(node.accentColorHex) }
    private var votes: SharedVotes { SharedVotes.shared }
    private var showsVotes: Bool { StopAgendaVotes.shows(node: node, lists: lists, readOnly: readOnly, votes: votes) }
    private var ops: TripPlanOps { TripPlanOps(context: modelContext, stop: node, lists: lists) }

    var body: some View {
        let weather = StopWeather(node: node)
        VStack(spacing: 0) {
            // The identifier sits on the strip and the agenda, not on the whole column: an identifier on the column
            // would replace the zone note's.
            Group {
                if let current {
                    DayStrip(days: days, selection: current, ideaCount: ideaCount, weather: weather, dropTarget: $dropTarget,
                             canDrop: access.allowsDrag, onSelect: select, onOpen: { openDay = DayRoute(stop: node.id, day: $0) },
                             onDrop: drop)
                }
            }
            .accessibilityIdentifier("stop-agenda")
            if let banner = zoneBanner {
                TripZoneNoteView(banner: banner) { actions.editStop(node) }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 4)
            }
            // The views cross-fade over each other: in the column itself the outgoing one would keep its own slot during the
            // transition, so the two would share the height for a moment.
            ZStack {
                agenda(weather)
                    .accessibilityIdentifier("stop-agenda")
            }
        }
        .onAppear {
            if selection == nil { selection = current }
            if TripStart.takeFresh(node.id) { focusAddBar = true }
        }
        // Once: the bar's focus task runs again each time this screen reappears (Back from a day), so the request ends
        // when the screen first goes.
        .onDisappear { focusAddBar = false }
        .tripAIVisible(trip: node.treeRootID)
        .onChange(of: days) { _, _ in selection = current }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if access.showsAddBar {
                StopAgendaAddBar(scroll: scroll, selection: current, days: days, text: $text, accentHex: node.accentColorHex,
                                 ideas: TripPlanEdits.ideas(of: node, days: days,
                                                            tallies: showsVotes ? votes.tallies(listID: node.id) : nil),
                                 focusRequest: focusAddBar,
                                 onPickIdea: { idea, day, minute in
                                     ops.planIdea(idea, on: day, minute: minute)
                                     text = ""
                                 },
                                 onSubmit: submit)
            }
        }
        .sheet(item: $detailItem) { item in ItemDetailSheet(item: item, accentColor: accent, forceReadOnly: !access.canEdit) }
        .pushes(item: $openDay) { route in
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

    private var ideaCount: Int { TripPlanEdits.ideas(of: node, days: days, tallies: nil).count }

    // MARK: Agenda

    private func agenda(_ weather: StopWeather) -> some View {
        let showsVotes = showsVotes
        let ideas = TripPlanEdits.ideas(of: node, days: days, tallies: showsVotes ? votes.tallies(listID: node.id) : nil)
        let byVotes = StopAgendaVotes.byVotes(showsVotes, ideas: ideas, node: node, votes: votes)
        let view = current
        let allDays = days
        let cards = ops.cardActions(days: allDays)
        return ScrollView {
            // Laid out whole, never lazily (1.47): see the file's header.
            VStack(alignment: .leading, spacing: 8) {
                // V2 only, and only on a trip without stops (it shows nothing otherwise).
                TripHubSection(node: node, lists: lists, access: access, actions: actions,
                               addIdea: access.showsAddBar ? { addIdea() } : nil)
                    .padding(.horizontal, 16)
                // One card, and only for someone who can add the dates: an empty trip's card already offers them.
                if access.canShape {
                    if isEmptyTrip { emptyCard } else if days.isEmpty { noDatesCard }
                }
                if view == nil || view == .ideas || view == .all {
                    AgendaSection(name: "ideas") {
                        ideasHeader(count: ideas.count, byVotes: byVotes)
                    } content: {
                        ideasBody(ideas, showsVotes: showsVotes, cards: cards)
                    }
                    .id("ideas")
                }
                if case .day(let day) = view {
                    daySection(day, weather: weather, tracksTop: false, cards: cards, ideas: access.canEdit ? ideas : [])
                    attribution(weather)
                } else if view == .all {
                    ForEach(days, id: \.self) { daySection($0, weather: weather, tracksTop: $0 == days.first, cards: cards) }
                    attribution(weather)
                }
                Color.clear.frame(height: 8)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .scrollTargetLayout()
            .animation(reduceMotion ? nil : .snappy, value: ideas.map(\.id))
        }
        .id(view)
        .transition(.opacity)
        .coordinateSpace(name: "agenda")
        .onScrollTargetVisibilityChange(idType: String.self, threshold: 0.01) { ids in
            guard view == .all else { return }
            // A day's section answers to "day-<day>" (or its place in the days, "<day>").
            let visibleDays = ids.compactMap { id in
                id.hasPrefix("day-") ? String(id.dropFirst(4)) : (allDays.contains(id) ? id : nil)
            }.sorted()
            if let first = visibleDays.first, scroll.dayInView != first { scroll.dayInView = first }
        }
        .scrollIndicators(.hidden)
    }

    @ViewBuilder private func ideasBody(_ ideas: [ListItem], showsVotes: Bool, cards: @escaping CardActions) -> some View {
        // A tip about dragging, so only for someone who can drag.
        if ideas.isEmpty, access.allowsDrag {
            Text("Ideas without a day go here. Drag one onto a day to plan it.")
                .font(.app(.footnote))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 16)
        }
        ForEach(ideas, id: \.id) { card($0, actions: cards, idea: true, showsVotes: showsVotes) }
        // AI suggestions with no time (or a day this stop no longer has), under their own label (AI trips I2).
        let suggestions = TripAIPlacement.ideaDrafts(TripAIScreen.drafts(trip: node.treeRootID, stop: node.id), days: days)
        if !suggestions.isEmpty {
            TripAIIdeasHeader()
            ForEach(suggestions) { aiRow($0) }
        }
    }

    private var treeRoot: ClearList { TripTree.root(of: node, in: lists) ?? node }

    private func aiRow(_ draft: TripAISuggestion) -> some View {
        TripAIDraftRow(draft: draft, root: treeRoot, lists: lists, zone: zone, accent: accent)
    }

    /// One day's header, plans and travel gaps; in All the first day's header also tells when the Ideas leave the top.
    /// Today starts with Now and next (F4 §1); an empty day offers up to three of `ideas`, one tap each (F4 §3). The
    /// section carries the day's scroll id (`day-<day>`), so All knows which day is under the header.
    private func daySection(_ day: String, weather: StopWeather, tracksTop: Bool, cards: @escaping CardActions,
                            ideas: [ListItem] = []) -> some View {
        let plans = TripPlanEdits.plans(of: node, on: day)
        let offered = plans.isEmpty
            ? IdeaSuggestions.pick(query: "", ideas: ideas, name: { $0.name }, crossedOut: { $0.isCrossedOut }) : []
        return AgendaSection(name: "day-\(day)") {
            let header = DayHeader(number: TripTime.dayNumber(day, in: tripDays) ?? 1, day: day, weather: weather.byDay[day],
                                   canDrop: access.allowsDrag,
                                   onOpen: { openDay = DayRoute(stop: node.id, day: day) }, onDrop: drop)
            if tracksTop {
                header
                    .onGeometryChange(for: Bool.self) { $0.frame(in: .named("agenda")).minY > 2 } action: { below in
                        if scroll.firstHeaderBelowTop != below { scroll.firstHeaderBelowTop = below }
                    }
            } else {
                header
            }
        } content: {
            // Only a live plan with a time can be now or next (`TripNowNext.compute`), so other days get no empty row.
            if day == today && plans.contains(where: { $0.startAt != nil && !$0.isCrossedOut }) {
                NowNextBanner(plans: plans.map(TripPlanEdits.timedPlan), zone: zone,
                              pins: DayMap.pins(plans.map { DayMapPlan($0) }, defaultMode: TravelDefaults.mode))
                    .padding(.horizontal, 16)
            }
            let suggestions = TripAIScreen.drafts(trip: node.treeRootID, stop: node.id)
            if plans.isEmpty && !suggestions.contains(where: { $0.dayDate == day && $0.startAt != nil }) {
                Text("Nothing planned")
                    .font(.app(.subheadline))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 16)
                    .accessibilityIdentifier("day-empty-\(day)")
            }
            if suggestions.contains(where: { $0.dayDate == day && $0.startAt != nil }) {
                TripAIDayActions(root: treeRoot, lists: lists, stop: node.id, day: day, accent: accent)
            }
            if !offered.isEmpty {
                IdeaSuggestionRow(ideas: offered, day: day, accentHex: node.accentColorHex, identifier: "day-ideas-\(day)",
                                  chipPrefix: "day-idea-\(day)-") { idea in
                    #if canImport(UIKit)
                    HapticFeedback.notification(.success)
                    #endif
                    ops.planIdea(idea, on: day, minute: nil)
                }
            }
            let gapTo = Dictionary(TravelGaps.pairs(plans.map(TripPlanEdits.travelPlan)).map { ($0.from, $0.to) }, uniquingKeysWith: { first, _ in first })
            let byID = Dictionary(plans.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
            let rows = TripAIPlacement.rows(plans: plans.map(TripPlanEdits.timedPlan), drafts: suggestions, day: day)
            ForEach(rows) { row in
                switch row {
                case .draft(let draft):
                    aiRow(draft)
                case .plan(let id):
                    if let plan = byID[id] {
                        card(plan, actions: cards, idea: false)
                        // The next live plan, which skips crossed-out ones (the A to C gap across a crossed-out B).
                        if let next = gapTo[plan.id.uuidString].flatMap({ byID[$0] }) {
                            TravelGapSlot(from: plan, to: next, stop: node, zone: zone, tripDays: tripDays, canEdit: access.canEdit,
                                          asksOnlyOnScreen: true)
                        }
                    }
                }
            }
        }
        .id("day-\(day)")
    }

    @ViewBuilder private func attribution(_ weather: StopWeather) -> some View {
        if let attribution = weather.attribution {
            WeatherAttributionRow(attribution: attribution).padding(.top, 8)
            if let updated = weather.updated {
                Text(verbatim: WeatherText.updated(updated, now: Date(), deviceZone: deviceZone))
                    .appFont(size: 13)
                    .foregroundStyle(Theme.current.textTertiary)
                    .padding(.horizontal, 16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("weather-updated")
            }
        }
    }

    private var isEmptyTrip: Bool {
        !node.isStop && TripTree.children(of: node.id, in: lists).isEmpty && days.isEmpty && node.effectivePlace == nil
            && TripPlanEdits.plans(of: node).isEmpty
    }

    private func card(_ item: ListItem, actions: CardActions, idea: Bool, showsVotes: Bool = false) -> some View {
        PlanCard(item: item, zone: zone, accent: accent, access: access,
                 actions: actions(item) { detailItem = item }, isIdea: idea,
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
            Button("Add Dates") { actions.editStop(node) }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("stop-add-dates")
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
            HStack {
                Button("Add Dates and Place") { actions.editStop(node) }
                    .accessibilityIdentifier("trip-add-details")
                Button("Add Stop") { actions.addStop(node) }
                    .accessibilityIdentifier("trip-add-stop")
            }
            .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("trip-empty")
    }

    // MARK: Actions

    /// A chip tap; a drop onto a chip never comes here, so it leaves the selection alone.
    private func select(_ new: StopAgendaSelection) {
        guard new != current else { return }
        if new == .all { scroll.firstHeaderBelowTop = true; scroll.dayInView = nil }
        if reduceMotion { selection = new } else { withAnimation(.easeInOut(duration: 0.15)) { selection = new } }
    }

    /// The hub's "Add an Idea": the add bar on Ideas, with the keyboard.
    private func addIdea() {
        if current != nil { select(.ideas) }
        focusAddBar = false
        Task { focusAddBar = true }
    }

    private func submit() -> Bool {
        let target = TripAddBar.targetDay(selection: current, days: days, dayInView: scroll.dayInView,
                                          ideasAtTop: scroll.firstHeaderBelowTop)
        guard TripAddPlan.submit(text, day: target, stop: node, days: days, zone: zone, context: modelContext) else {
            return false
        }
        text = ""
        return true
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

/// Where All is scrolled to: the first day in view, and whether the Ideas are still at the top (until the first day's header
/// reaches the top). The agenda writes it as it scrolls and only the add bar reads it, so scrolling never rebuilds the
/// agenda itself: a rebuild there could feed back into the scroll and never settle (docs/IOS_RECOMMENDED_CHANGES.md 1.45).
@MainActor @Observable
final class AgendaScrollState {
    var dayInView: String?
    var firstHeaderBelowTop = true
}

/// The add bar under a stop's agenda. Its placeholder (and the day its idea suggestions go to) follows `scroll`, so only
/// this view redraws while All scrolls.
private struct StopAgendaAddBar: View {
    let scroll: AgendaScrollState
    let selection: StopAgendaSelection?
    let days: [String]
    @Binding var text: String
    let accentHex: String
    /// The stop's ideas in the screen's order (votes first where votes show).
    let ideas: [ListItem]
    let focusRequest: Bool
    /// An idea suggestion tapped: the idea, the bar's day, and the time typed in the bar, if any (F2 §3.3).
    let onPickIdea: (ListItem, String, Int?) -> Void
    let onSubmit: () -> Bool

    var body: some View {
        let target = TripAddBar.targetDay(selection: selection, days: days, dayInView: scroll.dayInView,
                                          ideasAtTop: scroll.firstHeaderBelowTop)
        let typed = IdeaSuggestions.typed(text)
        let shown = target == nil ? [] : IdeaSuggestions.pick(query: typed.query, ideas: ideas, name: { $0.name },
                                                              crossedOut: { $0.isCrossedOut })
        PlanAddBar(text: $text, placeholder: TripAddBar.placeholder(selection: selection, days: days, dayInView: scroll.dayInView,
                                                                     ideasAtTop: scroll.firstHeaderBelowTop),
                   identifier: "add-plan", accentHex: accentHex, ideas: shown, ideaDay: target,
                   onPickIdea: { idea in if let target { onPickIdea(idea, target, typed.startMinute) } },
                   focusRequest: focusRequest, onSubmit: onSubmit) { EmptyView() }
    }
}

// MARK: - Sections

/// A section of the agenda: its header, then its rows. While the section scrolls under the top of the agenda its header
/// stays there, and the next section's header pushes it off, as a lazy stack's pinned header does. The header is moved
/// where it's drawn (`visualEffect`), from the scroll view's and the section's bounds, so scrolling never lays the agenda
/// out again and nothing is written while it scrolls (1.47; the add bar's scroll state is 1.45's).
struct AgendaSection<Header: View, Content: View>: View {
    /// The section's coordinate space, unique on the screen ("ideas", "day-<day>").
    let name: String
    @ViewBuilder var header: Header
    @ViewBuilder var content: Content

    var body: some View {
        let name = name
        VStack(alignment: .leading, spacing: 8) {
            header
                .visualEffect { effect, proxy in
                    effect.offset(y: AgendaPin.offset(header: proxy.size.height, visible: proxy.bounds(of: .scrollView),
                                                      section: proxy.bounds(of: .named(name))))
                }
                // Over the rows that scroll under it.
                .zIndex(1)
            content
        }
        .coordinateSpace(.named(name))
    }
}

/// How far a section's header moves down from its place to stay at the top of the visible area (`AgendaSection`).
nonisolated enum AgendaPin {
    /// `visible` and `section` are in the header's own coordinates (its top at 0): down by as much as the visible area's
    /// top is below the header's place, never above that place, and never past the section's end.
    static func offset(header height: CGFloat, visible: CGRect?, section: CGRect?) -> CGFloat {
        guard let visible, let section else { return 0 }
        return max(0, min(visible.minY, section.maxY - height))
    }
}

// MARK: - Day strip

struct DayStrip: View {
    let days: [String]
    let selection: StopAgendaSelection
    let ideaCount: Int
    let weather: StopWeather
    @Binding var dropTarget: String?
    let canDrop: Bool
    let onSelect: (StopAgendaSelection) -> Void
    let onOpen: (String) -> Void
    let onDrop: ([String], String?) -> Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    StripChip(caption: "Ideas", big: .text("\(ideaCount)"), symbol: "lightbulb", isSelected: selection == .ideas,
                              isTargeted: dropTarget == "ideas", canDrop: canDrop, label: "Ideas, \(ideaCount)",
                              hint: "Shows the ideas", identifier: "day-chip-ideas", onSelect: { onSelect(.ideas) },
                              onDrop: { onDrop($0, nil) },
                              onTarget: { dropTarget = $0 ? "ideas" : (dropTarget == "ideas" ? nil : dropTarget) })
                        .id("ideas")
                    ForEach(days, id: \.self) { day in
                        DayChip(day: day, isSelected: selection == .day(day), weather: weather.byDay[day], symbol: weather.symbols[day],
                                isTargeted: dropTarget == day, canDrop: canDrop, onSelect: { onSelect(.day(day)) },
                                onOpen: { onOpen(day) }, onDrop: { onDrop($0, day) },
                                onTarget: { dropTarget = $0 ? day : (dropTarget == day ? nil : dropTarget) })
                            .id(day)
                    }
                    StripChip(caption: "All", big: .symbol("list.bullet"), symbol: nil, isSelected: selection == .all, isTargeted: false,
                              canDrop: false, label: "All Days", hint: "Shows the full itinerary", identifier: "day-chip-all",
                              onSelect: { onSelect(.all) }, onDrop: { _ in false }, onTarget: { _ in })
                        .id("all")
                }
                // Every chip takes the tallest chip's height (content centred), at any text size.
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            // The screen can open on a later day (today, mid-trip), whose chip may be off the strip's edge.
            .onAppear { proxy.scrollTo(Self.chipID(selection), anchor: .center) }
            .onChange(of: selection) { _, new in
                let id = Self.chipID(new)
                if reduceMotion { proxy.scrollTo(id, anchor: .center) } else { withAnimation { proxy.scrollTo(id, anchor: .center) } }
            }
        }
        .background(Theme.current.canvas)
        .accessibilityIdentifier("day-strip")
    }

    private static func chipID(_ selection: StopAgendaSelection) -> String {
        switch selection {
        case .ideas: "ideas"
        case .all: "all"
        case .day(let day): day
        }
    }
}

/// The Ideas and All chips: the day chip's three slots (caption, big line, small symbol).
struct StripChip: View {
    enum Big { case text(String), symbol(String) }

    let caption: String
    let big: Big
    let symbol: String?
    let isSelected: Bool
    let isTargeted: Bool
    let canDrop: Bool
    let label: String
    let hint: String
    let identifier: String
    let onSelect: () -> Void
    let onDrop: ([String]) -> Bool
    let onTarget: (Bool) -> Void

    @ScaledMetric(relativeTo: .caption) private var captionSize: CGFloat = 12
    @ScaledMetric(relativeTo: .title3) private var bigSize: CGFloat = 20
    @ScaledMetric(relativeTo: .body) private var symbolSize: CGFloat = 16

    var body: some View {
        // Selected: the style's filled accent with its own ink (white on Tint's or Ledger's light dark-mode accent was
        // 1.1–1.2:1).
        let theme = Theme.current
        let accent = theme.accent
        VStack(spacing: 2) {
            Text(caption)
                .font(.app(size: captionSize, weight: .semibold))
                .foregroundStyle(isSelected ? theme.onAccentFill : theme.textSecondary)
            Group {
                switch big {
                case .text(let text): Text(text).monospacedDigit()
                case .symbol(let name): Image(systemName: name)
                }
            }
            .font(.app(size: bigSize, weight: .semibold))
            .foregroundStyle(isSelected ? theme.onAccentFill : Color.primary)
            if let symbol {
                Image(systemName: symbol)
                    .font(.app(size: symbolSize))
                    .foregroundStyle(isSelected ? theme.onAccentFill : theme.textSecondary)
            } else {
                Color.clear.frame(width: 1, height: symbolSize)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .frame(minWidth: 44, minHeight: 44)
        .frame(maxHeight: .infinity)
        .background(isSelected ? theme.accentFill : (isTargeted ? accent.opacity(0.3) : accent.opacity(0.1)),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .fixedSize(horizontal: true, vertical: false)
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .dropDestination(for: String.self) { items, _ in canDrop ? onDrop(items) : false } isTargeted: { onTarget($0) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityHint(hint)
        .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
        .accessibilityAction(.default, onSelect)
        .accessibilityIdentifier(identifier)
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
        let theme = Theme.current
        let accent = theme.accent
        VStack(spacing: 2) {
            Text(TripText.weekday(day))
                .font(.app(size: weekdaySize, weight: .semibold))
                .foregroundStyle(isSelected ? theme.onAccentFill : theme.textSecondary)
            Text(TripText.dayOfMonth(day))
                .font(.app(size: numberSize, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(isSelected ? theme.onAccentFill : Color.primary)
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
        .frame(maxHeight: .infinity)
        .background(isSelected ? theme.accentFill : (isTargeted ? accent.opacity(0.3) : accent.opacity(0.1)),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .fixedSize(horizontal: true, vertical: false)
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .onLongPressGesture(minimumDuration: 0.4, perform: onOpen)
        .dropDestination(for: String.self) { items, _ in canDrop ? onDrop(items) : false } isTargeted: { onTarget($0) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(TripText.dayLabel(day, weather: weather))
        .accessibilityHint("Shows the day")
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

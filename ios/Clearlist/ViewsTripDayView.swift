//
//  ViewsTripDayView.swift
//  Clearlist
//
//  One day of a stop (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): the time rail with a plan card per row,
//  free time between timed plans, "Now and next" on today, a quick-add bar with a time button, swiping between
//  days. Plans check and cross out like list items; dragging a card onto another reorders the day and re-flows it.
//  Deviation: reordering is a drag of one card onto another (plus Move Earlier/Later) rather than `.onMove`, which
//  iOS only offers in edit mode.
//

import SwiftData
import SwiftUI

struct TripDayView: View {
    let stopID: UUID
    let rootID: UUID
    let initialDay: String
    let readOnly: Bool

    var body: some View {
        TripTreeReader(rootID: rootID) { lists in
            if let stop = lists.first(where: { $0.id == stopID }) {
                TripDayContent(stop: stop, lists: lists, initialDay: initialDay, readOnly: readOnly)
            } else {
                Color.clear
            }
        }
        .modifier(FollowsDeviceZone())
        .countsAsPushedInDetail()
    }
}

private struct TripDayContent: View {
    let stop: ClearList
    let lists: [ClearList]
    let initialDay: String
    let readOnly: Bool

    @Environment(\.modelContext) private var modelContext
    @State private var day = ""
    @State private var editingStop = false
    @State private var exportScope: TripCalendar.Scope?
    @State private var detailItem: ListItem?
    @State private var tapGate = RowTapGate()
    @State private var showMap = false
    @State private var showOptimise = false
    /// What Undo needs after "Use This Order" (the toast shows for 5 s).
    @State private var optimiseUndo: OptimiseUndo?
    @State private var undoTask: Task<Void, Never>?

    private var days: [String] { TripTree.days(of: stop, in: lists) }
    private var tripDays: [String] { TripTree.tripDays(rootID: stop.treeRootID, in: lists) }
    private var zone: TimeZone { TripTree.zone(of: stop, in: lists) }
    private var root: ClearList { TripTree.root(of: stop, in: lists) ?? stop }
    private var access: TripAccess {
        readOnly ? TripAccess(canShape: false, canEdit: false) : TripAccess(isShared: root.isSharedRemotely, role: root.shareRole)
    }
    private var accent: Color { Theme.current.listBaseColor(stop.accentColorHex) }
    private var current: String { days.contains(day) ? day : (days.first ?? initialDay) }
    private var index: Int? { days.firstIndex(of: current) }

    var body: some View {
        pages
            .accessibilityIdentifier("trip-day")
            .navigationTitle(TripText.dayTitle(number: TripTime.dayNumber(current, in: tripDays) ?? 1, day: current))
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { toolbar }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if access.showsAddBar {
                    DayQuickAddBar(stop: stop, day: current, days: days, zone: zone, accentHex: stop.accentColorHex)
                }
            }
            .sheet(item: $detailItem) { item in ItemDetailSheet(item: item, accentColor: accent, forceReadOnly: !access.canEdit) }
            .sheet(isPresented: $showMap) { DayMapSheet(stop: stop, lists: lists, day: current) }
            .sheet(isPresented: $showOptimise) {
                OptimiseDaySheet(stop: stop, lists: lists, day: current) { showUndo($0) }
            }
            .overlay(alignment: .bottom) {
                if let undo = optimiseUndo {
                    TripUndoToast(message: undo.message, systemImage: "wand.and.stars") {
                        DayOptimiseEdits.undo(undo, stop: stop, context: modelContext)
                        dismissUndo()
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 72)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(.easeInOut(duration: 0.2), value: optimiseUndo?.message)
            .sheet(isPresented: $editingStop) { StopDetailsSheet(mode: .edit(node: stop), lists: lists) { _ in } }
            .tripCalendarExport($exportScope, root: root, lists: lists)
            .onAppear { if day.isEmpty { day = initialDay } }
            .modifier(TripChannelSubscription(node: stop, readOnly: readOnly))
            .tripAIVisible(trip: stop.treeRootID)
            .background(Theme.current.canvas.ignoresSafeArea())
    }

    @ViewBuilder
    private var pages: some View {
        #if canImport(UIKit)
        TabView(selection: $day) {
            ForEach(days, id: \.self) { page($0).tag($0) }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        #else
        page(current)
        #endif
    }

    private func page(_ day: String) -> some View {
        DayPage(stop: stop, lists: lists, day: day, isCurrent: day == current, access: access, tapGate: tapGate,
                editPlace: { editingStop = true }) { detailItem = $0 }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        #if canImport(UIKit)
        ToolbarItemGroup(placement: .topBarTrailing) { buttons }
        #else
        ToolbarItemGroup(placement: .automatic) { buttons }
        #endif
    }

    @ViewBuilder
    private var buttons: some View {
        if TripFeatures.dayMap, DayMap.isAvailable(TripPlanEdits.plans(of: stop, on: current).map { DayMapPlan($0) }) {
            Button { showMap = true } label: { BarIcon("Map", systemImage: "map") }
                .accessibilityLabel("Map")
                .accessibilityIdentifier("day-map")
        }
        if !readOnly, canOptimise {
            // Optimise Day and Export Day to Calendar in a menu, so the bar keeps Map and the day arrows.
            Menu {
                Button { showOptimise = true } label: { Label("Optimise Day…", systemImage: "wand.and.stars") }
                    .accessibilityIdentifier("day-optimise")
                Button { exportScope = .day(node: stop.id, day: current) } label: {
                    Label("Export Day to Calendar", systemImage: "calendar.badge.plus")
                }
                .accessibilityIdentifier("day-export-calendar")
            } label: { BarIcon("More options", systemImage: "ellipsis") }
            .accessibilityLabel("More options")
            .accessibilityIdentifier("day-more")
        } else if !readOnly {
            // A day that can't be optimised would leave the menu one item, so Export Day to Calendar is one tap.
            Button { exportScope = .day(node: stop.id, day: current) } label: {
                BarIcon("Export Day to Calendar", systemImage: "calendar.badge.plus")
            }
            .accessibilityLabel("Export Day to Calendar")
            .accessibilityIdentifier("day-export-calendar")
        }
        Button { step(-1) } label: { BarIcon("Previous Day", systemImage: "chevron.left").flipsForRightToLeftLayoutDirection(true) }
            .disabled((index ?? 0) == 0)
            .accessibilityLabel("Previous Day")
            .accessibilityIdentifier("day-previous")
        Button { step(1) } label: { BarIcon("Next Day", systemImage: "chevron.right").flipsForRightToLeftLayoutDirection(true) }
            .disabled((index ?? 0) >= days.count - 1)
            .accessibilityLabel("Next Day")
            .accessibilityIdentifier("day-next")
    }

    /// "Optimise Day" shows when the person can edit, the day has 2 to 20 plans that can move, and it isn't past.
    private var canOptimise: Bool {
        access.canEdit && current >= TripTime.localDate(Date(), zone: zone)
            && DayOptimise.isEligible(DayOptimiseEdits.plans(of: stop, on: current))
    }

    private func showUndo(_ undo: OptimiseUndo) {
        undoTask?.cancel()
        optimiseUndo = undo
        TripUndoToast.announce(undo.message)
        undoTask = Task {
            try? await Task.sleep(for: .seconds(5))
            guard !Task.isCancelled else { return }
            optimiseUndo = nil
        }
    }

    private func dismissUndo() {
        undoTask?.cancel()
        optimiseUndo = nil
    }

    private func step(_ delta: Int) {
        guard let index, days.indices.contains(index + delta) else { return }
        withAnimation { day = days[index + delta] }
    }
}

// MARK: - One day

private struct DayPage: View {
    let stop: ClearList
    let lists: [ClearList]
    let day: String
    /// The page on screen: only it asks for travel times (a neighbouring page doesn't fetch ahead).
    let isCurrent: Bool
    let access: TripAccess
    let tapGate: RowTapGate
    /// The zone-less note's "Add a Place": opens the stop's details.
    let editPlace: () -> Void
    let open: (ListItem) -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.deviceZone) private var deviceZone
    @ScaledMetric(relativeTo: .caption) private var railWidth: CGFloat = 56
    @AppStorage(LeaveReminders.key) private var leaveReminders = true
    @AppStorage(LeaveReminders.dismissedKey) private var leaveDismissed = false
    /// Notification permission, for the "Know when to leave" card (nil until read).
    @State private var leaveAuth: LeaveAuthorization?

    private var zone: TimeZone { TripTree.zone(of: stop, in: lists) }
    private var accent: Color { Theme.current.listBaseColor(stop.accentColorHex) }
    private var ops: TripPlanOps { TripPlanOps(context: modelContext, stop: stop, lists: lists) }
    private var tripDays: [String] { TripTree.tripDays(rootID: stop.treeRootID, in: lists) }
    private var treeRoot: ClearList { TripTree.root(of: stop, in: lists) ?? stop }

    var body: some View {
        let plans = TripPlanEdits.plans(of: stop, on: day)
        let rows = plans.map(TripPlanEdits.rowPlan)
        let overlaps = TripDayRows.overlaps(rows)
        let free = TripDayRows.freeTime(rows)
        let gapTo = Dictionary(TravelGaps.pairs(plans.map(TripPlanEdits.travelPlan)).map { ($0.from, $0.to) }, uniquingKeysWith: { first, _ in first })
        let byID = Dictionary(plans.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
        List {
            if let banner = zoneBanner {
                TripZoneNoteView(banner: banner, onAddPlace: editPlace)
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
            }
            if TripTime.localDate(Date(), zone: zone) == day {
                if isCurrent, LeavePrompt.shows(enabled: leaveReminders, notAskedYet: LeavePromptCard.notAskedYet(leaveAuth),
                                                dismissed: leaveDismissed, isToday: true,
                                                hasUpcomingTimedPlan: LeavePromptCard.hasUpcomingTimedPlan(plans, now: LeavePromptCard.now)) {
                    LeavePromptCard(status: $leaveAuth)
                        .listRowSeparator(.hidden)
                        .listRowBackground(Color.clear)
                }
                NowNextBanner(plans: plans.map(TripPlanEdits.timedPlan), zone: zone,
                              pins: DayMap.pins(plans.map { DayMapPlan($0) }, defaultMode: TravelDefaults.mode))
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
            }
            if plans.isEmpty {
                Text("Nothing planned")
                    .font(.app(.subheadline))
                    .foregroundStyle(.secondary)
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("day-empty-\(day)")
                // F4 §3: up to three of the stop's ideas, one tap from this day, for people who can edit.
                let offered = access.canEdit
                    ? IdeaSuggestions.pick(query: "", ideas: TripPlanEdits.ideas(of: stop, days: TripTree.days(of: stop, in: lists)),
                                           name: { $0.name }, crossedOut: { $0.isCrossedOut })
                    : []
                if !offered.isEmpty {
                    IdeaSuggestionRow(ideas: offered, day: day, accentHex: stop.accentColorHex, identifier: "day-ideas-\(day)",
                                      chipPrefix: "day-idea-\(day)-") { idea in
                        #if canImport(UIKit)
                        HapticFeedback.notification(.success)
                        #endif
                        ops.planIdea(idea, on: day, minute: nil)
                    }
                    .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
                }
            }
            let suggestions = TripAIScreen.drafts(trip: stop.treeRootID, stop: stop.id)
            let timedSuggestions = suggestions.filter { $0.dayDate == day && $0.startAt != nil }
            if !timedSuggestions.isEmpty {
                TripAIDayActions(root: treeRoot, lists: lists, stop: stop.id, day: day, accent: accent)
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
            }
            let aiRows = TripAIPlacement.rows(plans: plans.map(TripPlanEdits.timedPlan), drafts: suggestions, day: day)
            let offsets = Dictionary(plans.enumerated().map { ($1.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
            ForEach(aiRows) { aiRow in
              if case .draft(let draft) = aiRow {
                TripAIDraftRow(draft: draft, root: treeRoot, lists: lists, zone: zone, accent: accent)
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
              } else if case .plan(let planID) = aiRow, let offset = offsets[planID] {
                let item = plans[offset]
                let next = gapTo[item.id.uuidString].flatMap { byID[$0] } // skips crossed-out plans, like the rules
                VStack(spacing: 0) {
                    PlanRailRow(item: item, zone: zone, accent: accent, access: access, railWidth: railWidth,
                                overlap: overlaps[item.id.uuidString], tapGate: tapGate,
                                actions: ops.actions(for: item, days: TripTree.days(of: stop, in: lists)) { open(item) })
                    if let minutes = free[item.id.uuidString] {
                        FreeTimeRow(id: item.id, minutes: minutes, railWidth: railWidth)
                    }
                    if let next {
                        TravelGapSlot(from: item, to: next, stop: stop, zone: zone, tripDays: tripDays, leading: railWidth + 26,
                                      active: isCurrent, canEdit: access.canEdit)
                    }
                }
                .modifier(PlanDraggable(id: item.id, enabled: access.allowsDrag))
                .dropDestination(for: String.self) { payloads, _ in _ = reorder(payloads, before: offset, in: plans) }
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    if access.canEdit {
                        Button(role: .destructive) { ops.delete(item) } label: { Label("Delete", systemImage: "trash") }
                        Button { ops.moveToDay(item, nil) } label: { Label("Move to Ideas", systemImage: "lightbulb") }
                            .tint(.orange)
                    }
                }
                .swipeActions(edge: .leading, allowsFullSwipe: false) {
                    if access.canEdit {
                        Button { ops.toggleCheck(item) } label: {
                            Label(item.isChecked ? "Not Done" : "Done",
                                  systemImage: item.isChecked ? "arrow.uturn.backward" : "checkmark.circle.fill")
                        }
                        .tint(item.isChecked ? .blue : .green)
                    }
                }
              }
            }
        }
        .styledList()
        .listStyle(.plain)
        .scrollIndicators(.hidden)
        .accessibilityIdentifier("day-page-\(day)")
        .task(id: isCurrent) { if isCurrent { leaveAuth = await SystemLeaveNotificationCenter().authorization() } }
    }

    /// The zone note, the first row above "Now and next".
    private var zoneBanner: TripZoneBanner? {
        TripZoneText.banner(stopZone: zone, hasZone: TripTree.hasZone(of: stop, in: lists),
                            timedPlanCount: TripPlanEdits.plans(of: stop).filter { $0.startAt != nil }.count,
                            deviceZone: deviceZone, days: TripTree.days(of: stop, in: lists), now: Date(), canEdit: access.canEdit)
    }

    /// A card dropped on another takes its place: the moved plan ends up at that index (§7.3).
    private func reorder(_ payloads: [String], before offset: Int, in plans: [ListItem]) -> Bool {
        guard access.canEdit, let id = payloads.compactMap(PlanDrag.plan(in:)).first,
              let from = plans.firstIndex(where: { $0.id == id }), from != offset else { return false }
        withAnimation { TripPlanEdits.reorder(day: day, in: stop, moving: plans[from], to: offset, zone: zone) }
        try? modelContext.save()
        return true
    }
}

// MARK: - Rows

struct PlanRailRow: View {
    @Environment(\.deviceZone) private var deviceZone
    let item: ListItem
    let zone: TimeZone
    let accent: Color
    let access: TripAccess
    let railWidth: CGFloat
    let overlap: String?
    let tapGate: RowTapGate
    let actions: PlanActions

    var body: some View {
        let theme = Theme.current
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .trailing, spacing: 2) {
                if let start = item.startAt {
                    Text(TripText.time(start, zone: zone))
                        .appFont(size: 15, weight: .semibold)
                        .monospacedDigit()
                    if let end = item.planEnd, end != start {
                        Text(TripText.time(end, zone: zone))
                            .appFont(size: 13)
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                    }
                    if let mine = TripText.yourTime(start, stopZone: zone, deviceZone: deviceZone) {
                        Text(mine).appFont(size: 11).foregroundStyle(theme.textTertiary)
                    }
                }
            }
            .frame(width: railWidth, alignment: .trailing)
            .padding(.top, 14)
            .accessibilityHidden(true)
            VStack(spacing: 0) {
                Group {
                    if item.startAt != nil {
                        Circle().fill(accent)
                    } else {
                        Circle().strokeBorder(accent, lineWidth: 2)
                    }
                }
                .frame(width: 10, height: 10)
                .padding(.top, 20)
                Rectangle().fill(accent.opacity(0.3)).frame(width: 2).frame(maxHeight: .infinity)
            }
            .frame(width: 10)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                PlanCard(item: item, zone: zone, accent: accent, access: access, actions: actions, tapGate: tapGate)
                if let overlap {
                    Text(overlap)
                        .appFont(size: 12, weight: .medium)
                        .foregroundStyle(Color.warningText)
                        .padding(.leading, 6)
                        .accessibilityIdentifier("plan-overlap-\(item.id.uuidString.lowercased())")
                }
            }
            .padding(.bottom, 8)
        }
    }
}

struct FreeTimeRow: View {
    let id: UUID
    let minutes: Int
    let railWidth: CGFloat

    var body: some View {
        HStack(spacing: 8) {
            Color.clear.frame(width: railWidth)
            Rectangle().fill(Color.secondary.opacity(0.3)).frame(width: 2, height: 24)
                .frame(width: 10)
            Text("\(TripText.duration(minutes: minutes)) free")
                .appFont(size: 13)
                .foregroundStyle(.secondary)
            Spacer()
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("day-free-\(id.uuidString.lowercased())")
    }
}

/// "Now" and "Next" on today (M9a §2), on the Day screen and at the top of today in the stop's agenda (F4 §1). When the
/// "Next" plan has a place, Directions opens Apple Maps there from where you are, by the leg's mode (F4 §2).
struct NowNextBanner: View {
    let plans: [TimedPlan]
    let zone: TimeZone
    /// The day's map pins (`DayMap.pins`): the "Next" plan's gives the card its Directions.
    var pins: [DayMapPin] = []

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        TimelineView(.everyMinute) { context in
            let result = TripNowNext.compute(plans, now: Self.now(context.date))
            let now = result.current.flatMap { TripNowNext.nowLine($0, zone: zone) }
            let next = result.next.flatMap { TripNowNext.nextLine($0, zone: zone) }
            if now != nil || next != nil {
                let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                                                          : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
                layout {
                    VStack(alignment: .leading, spacing: 2) {
                        if let now { Text(now).appFont(size: 15, weight: .semibold) }
                        if let next { Text(next).appFont(size: 15).foregroundStyle(now == nil ? Color.primary : Theme.current.textSecondary) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityElement(children: .combine)
                    if let target = TripNowNext.directions(result, pins: pins) {
                        directionsButton(target)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(12)
                .background(Theme.current.accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("day-now-next")
            }
        }
    }

    private func directionsButton(_ pin: DayMapPin) -> some View {
        let theme = Theme.current
        return Button {
            if let url = DayMap.appleMaps(to: pin.point, mode: pin.modeIn) { TravelOpener.openAppleMaps(url) }
        } label: {
            Label {
                Text("Directions").foregroundStyle(theme.text)
            } icon: {
                Image(systemName: "arrow.triangle.turn.up.right.diamond").foregroundStyle(theme.accent)
            }
            .appFont(size: 15, weight: .semibold)
            .padding(.horizontal, 14)
            .frame(minHeight: 44)
            .background(Capsule().fill(theme.surface))
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .fixedSize()
        .accessibilityLabel("Directions to \(pin.name)")
        .accessibilityIdentifier("now-next-directions")
    }

    /// The moment the card reads: now, or in the debug build's UI tests (`-clearlist.uiTestNowNextClock <minute>`) that
    /// minute of today in London, the seeded trip's zone, as the leave card's clock is fixed (F4 §2).
    static func now(_ date: Date) -> Date {
        #if DEBUG
        if let raw = UserDefaults.standard.string(forKey: "clearlist.uiTestNowNextClock"), let minute = Int(raw),
           let london = TimeZone(identifier: "Europe/London") {
            return TripTime.instant(day: TripTime.localDate(date, zone: london), minute: minute, zone: london) ?? date
        }
        #endif
        return date
    }
}

// MARK: - Quick add

struct DayQuickAddBar: View {
    let stop: ClearList
    let day: String
    let days: [String]
    let zone: TimeZone
    let accentHex: String

    @Environment(\.modelContext) private var modelContext
    @State private var text = ""
    @State private var minute: Int?
    @State private var showTime = false
    @State private var picked = Date()

    var body: some View {
        // F2 §3: the stop's ideas matching the text, one tap from this day.
        let typed = IdeaSuggestions.typed(text)
        let ideas = IdeaSuggestions.pick(query: typed.query, ideas: TripPlanEdits.ideas(of: stop, days: days),
                                         name: { $0.name }, crossedOut: { $0.isCrossedOut })
        PlanAddBar(text: $text, placeholder: "Add a plan…", identifier: "day-add-plan", accentHex: accentHex, ideas: ideas,
                   ideaDay: day, onPickIdea: { plan($0, minute: typed.startMinute ?? minute) }, onSubmit: submit) {
            Button {
                // The wheel opens at the time already chosen, else 09:00 on this day (the plan card's `beginTimeEdit`), each
                // time. Nothing is chosen until the wheel turns or Done is tapped.
                picked = TripTime.instant(day: day, minute: minute ?? 540, zone: zone) ?? Date()
                showTime = true
            } label: {
                // The clock reads it as a control, not a state.
                HStack(spacing: 4) {
                    Image(systemName: "clock")
                    Text(minute.map(timeText) ?? "No Time")
                }
                .appFont(size: 14, weight: .medium)
                .padding(.horizontal, 10)
                .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(minute.map { "Time, \(timeText($0))" } ?? "Time, no time")
            .accessibilityIdentifier("day-add-time")
            .popover(isPresented: $showTime) {
                // The plan card's picker (ViewsPlanCard.swift `timePopover`): a wheel, "No Time" and "Done", which takes the time shown.
                VStack(spacing: 12) {
                    DatePicker("Time", selection: $picked, displayedComponents: .hourAndMinute)
                        #if canImport(UIKit)
                        .datePickerStyle(.wheel)
                        #endif
                        .labelsHidden()
                        .environment(\.timeZone, zone)
                        .onChange(of: picked) { _, date in minute = TripTime.minuteOfDay(date, zone: zone) }
                    HStack(spacing: 24) {
                        Button("No Time") { minute = nil; showTime = false }
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("day-add-any-time")
                        Button("Done") {
                            minute = TripTime.minuteOfDay(picked, zone: zone)
                            showTime = false
                        }
                        .fontWeight(.semibold)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("day-add-time-done")
                    }
                }
                .padding()
                .presentationCompactAdaptation(.popover)
                .frame(minWidth: 240)
            }
        }
    }

    private func timeText(_ minute: Int) -> String {
        TripText.time(TripTime.instant(day: day, minute: minute, zone: zone) ?? Date(), zone: zone)
    }

    private func submit() -> Bool {
        guard TripAddPlan.submit(text, day: day, fallbackMinute: minute, stop: stop, days: days, zone: zone,
                                 context: modelContext) else { return false }
        text = ""
        minute = nil
        return true
    }

    /// F2 §3.3: the idea moves to this day (keeping its remembered time of day), and takes the typed time, else the
    /// time button's, when there is one.
    private func plan(_ idea: ListItem, minute: Int?) {
        guard ListViewSafety.isAvailable(idea, in: modelContext) else { return }
        withAnimation {
            TripPlanEdits.move(idea, toDay: day, in: stop, zone: zone)
            if let minute { TripPlanEdits.setTime(idea, minute: minute, in: stop, zone: zone) }
        }
        try? modelContext.save()
        text = ""
        self.minute = nil
    }
}

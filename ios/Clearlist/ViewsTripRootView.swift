//
//  ViewsTripRootView.swift
//  Clearlist
//
//  A trip's entry (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): routing between the trip overview, a stop's
//  agenda and a day, the toolbar and sheets every node shares, and the plan edits the cards ask for.
//  Deviation: the route stack is the enclosing one (Home's detail column, or the Archive's), not a nested
//  `NavigationStack`, so Back to Lists keeps working; pushes go through `NavigationLink(value:)` and
//  `navigationDestination(item:)`.
//

import SwiftData
import SwiftUI

enum TripRoute: Hashable {
    case node(UUID)
    case day(stop: UUID, day: String)
}

/// The trip's lists, fetched once for the screens below it.
struct TripTreeReader<Content: View>: View {
    @Query private var lists: [ClearList]
    private let content: ([ClearList]) -> Content

    init(rootID: UUID, @ViewBuilder content: @escaping ([ClearList]) -> Content) {
        _lists = Query(filter: #Predicate<ClearList> { $0.id == rootID || $0.rootListID == rootID })
        self.content = content
    }

    var body: some View { content(TripTree.uniqueLists(lists.filter { !$0.isDeleted })) }
}

extension TripTree {
    /// Each id once, in the given order.
    static func uniqueLists(_ lists: [ClearList]) -> [ClearList] {
        var seen: Set<UUID> = []
        return lists.filter { seen.insert($0.id).inserted }
    }
}

struct TripRootView: View {
    let rootID: UUID
    var readOnly = false

    var body: some View {
        TripNodeView(nodeID: rootID, rootID: rootID, readOnly: readOnly)
            .navigationDestination(for: TripRoute.self) { route in
                switch route {
                case .node(let id): TripNodeView(nodeID: id, rootID: rootID, readOnly: readOnly)
                case .day(let stop, let day): TripDayView(stopID: stop, rootID: rootID, initialDay: day, readOnly: readOnly)
                }
            }
            .modifier(TripDayLinkOpener(rootID: rootID, readOnly: readOnly))
            .modifier(TripTodayOpener(rootID: rootID, readOnly: readOnly))
    }
}

/// F2 §2.2 (docs/plans/designs/F2-fewer-taps-itineraries.md): a trip opened during it goes straight to today's stop
/// (`TripToday.stop`), whose agenda opens on today. Once per trip screen: Back returns to the overview, which doesn't
/// push again; opening the trip from Home again does. Never for a read-only trip, or when a day link is waiting (that
/// link decides where the trip opens).
struct TripTodayOpener: ViewModifier {
    let rootID: UUID
    let readOnly: Bool
    @AppStorage(LeaveReminders.openTripDayKey) private var openTripDay = ""
    @Query private var lists: [ClearList]
    @State private var decided = false
    @State private var todayStop: UUID?

    init(rootID: UUID, readOnly: Bool) {
        self.rootID = rootID
        self.readOnly = readOnly
        _lists = Query(filter: #Predicate<ClearList> { $0.id == rootID || $0.rootListID == rootID })
    }

    func body(content: Content) -> some View {
        content
            .task(id: lists.count) {
                guard !decided else { return }
                let live = TripTree.uniqueLists(lists.filter { !$0.isDeleted })
                // Decided once, as the trip first loads (the root and its stops come from one fetch). A stop added later (a
                // trip's first stop, proposed on today) is never pushed over the screen the person is using, and a tap that
                // leaves the overview during the settle below cancels the push rather than postponing it.
                guard live.contains(where: { $0.id == rootID }) else { return }
                decided = true
                // A day link read now, before its own opener clears it: it wins, and this trip doesn't open on today.
                guard !readOnly, openTripDay.isEmpty,
                      let target = TripToday.stop(rootID: rootID, lists: live)?.id else { return }
                // The same settle `TripDayLinkOpener` waits: a push during the push that showed the trip is dropped.
                do { try await Task.sleep(for: .milliseconds(600)) } catch { return }
                todayStop = target
            }
            .navigationDestination(item: $todayStop) { id in
                TripNodeView(nodeID: id, rootID: rootID, readOnly: readOnly)
            }
    }
}

/// Opens the day a link or a "Leave in 10 min" reminder named (M9a §2.8): `clearlist.openTripDay` = "<stop>|<day>".
/// When the stop is in this trip the Day screen is pushed once and the key cleared; a key that isn't valid is cleared,
/// and one naming another trip's stop is left for that trip.
struct TripDayLinkOpener: ViewModifier {
    let rootID: UUID
    let readOnly: Bool
    @AppStorage(LeaveReminders.openTripDayKey) private var openTripDay = ""
    @Query private var lists: [ClearList]
    @State private var requestedDay: TripDayRequest?

    init(rootID: UUID, readOnly: Bool) {
        self.rootID = rootID
        self.readOnly = readOnly
        _lists = Query(filter: #Predicate<ClearList> { $0.id == rootID || $0.rootListID == rootID })
    }

    func body(content: Content) -> some View {
        content
            .task(id: "\(openTripDay)|\(lists.count)") {
                // Let the push that brought this trip on screen finish: a second push during it is dropped.
                // A restart of this task (the tree loaded more lists) cancels the wait: the new run does the opening.
                if !openTripDay.isEmpty {
                    do { try await Task.sleep(for: .milliseconds(600)) } catch { return }
                }
                open()
            }
            .navigationDestination(item: $requestedDay) { request in
                TripDayView(stopID: request.stop, rootID: rootID, initialDay: request.day, readOnly: readOnly)
            }
    }

    /// What to do with the stored key, given the stops this trip has.
    enum Resolution: Equatable {
        case open(TripDayRequest)
        /// Not a valid key.
        case clear
        /// Another trip's stop (or nothing stored): left for its own screen.
        case keep
    }

    static func resolve(_ stored: String, stops: Set<UUID>) -> Resolution {
        guard !stored.isEmpty else { return .keep }
        guard let target = TripDayLink.parseStored(stored), let stop = UUID(uuidString: target.stopID) else { return .clear }
        return stops.contains(stop) ? .open(TripDayRequest(stop: stop, day: target.day)) : .keep
    }

    private func open() {
        let stops = Set(TripTree.uniqueLists(lists.filter { !$0.isDeleted }).map(\.id))
        switch Self.resolve(openTripDay, stops: stops) {
        case .open(let request):
            requestedDay = request
            openTripDay = ""
        case .clear: openTripDay = ""
        case .keep: break
        }
    }
}

/// Each trip screen holds the trip's realtime channel while it is on screen (the engine counts the holders per
/// root), so pushing a stop or a Day screen over another never leaves the trip unsubscribed.
struct TripChannelSubscription: ViewModifier {
    let node: ClearList
    let readOnly: Bool

    func body(content: Content) -> some View {
        content
            .onAppear { if !readOnly { SharedListSyncEngine.shared.subscribe(to: node) } }
            .onDisappear { if !readOnly { SharedListSyncEngine.shared.unsubscribe(from: node.id) } }
    }
}

// MARK: - Plan edits for the cards

@MainActor
struct TripPlanOps {
    let context: ModelContext
    let stop: ClearList
    let lists: [ClearList]
    var engine: SharedListSyncEngine { .shared }

    var zone: TimeZone { TripTree.zone(of: stop, in: lists) }

    func toggleCheck(_ item: ListItem) {
        guard ListViewSafety.isAvailable(item, in: context) else { return }
        withAnimation(.spring(response: 0.4, dampingFraction: 0.7)) {
            item.toggleChecked(by: stop.isSharedRemotely ? engine.myName : nil)
            stop.markAsUpdated()
        }
        engine.itemToggled(item, in: stop)
        ItemPlaces.ticked([item], in: context)
    }

    func toggleCrossOut(_ item: ListItem) {
        guard !item.isChecked, ListViewSafety.isAvailable(item, in: context) else { return }
        withAnimation(.easeInOut(duration: 0.2)) {
            item.toggleCrossedOut(in: stop, myName: engine.myName)
            stop.markAsUpdated()
        }
        if stop.isSharedRemotely { engine.pushItem(item, listID: stop.id) }
    }

    func moveToDay(_ item: ListItem, _ day: String?) {
        guard ListViewSafety.isAvailable(item, in: context) else { return }
        withAnimation { TripPlanEdits.move(item, toDay: day, in: stop, zone: zone) }
    }

    func shift(_ item: ListItem, by delta: Int) {
        guard ListViewSafety.isAvailable(item, in: context) else { return }
        withAnimation { _ = TripPlanEdits.shift(item, by: delta, in: stop, zone: zone) }
        try? context.save()
    }

    /// F2 §4.1: the card's time and "Set Time…"; nil clears it.
    func setTime(_ item: ListItem, _ minute: Int?) {
        guard ListViewSafety.isAvailable(item, in: context) else { return }
        withAnimation { TripPlanEdits.setTime(item, minute: minute, in: stop, zone: zone) }
        try? context.save()
    }

    /// F2 §3.3: an idea suggestion tapped above a day's add bar. The idea moves to `day` (keeping its remembered time
    /// of day), and takes `minute` when the bar's text had a time.
    func planIdea(_ idea: ListItem, on day: String, minute: Int?) {
        guard ListViewSafety.isAvailable(idea, in: context) else { return }
        withAnimation {
            TripPlanEdits.move(idea, toDay: day, in: stop, zone: zone)
            if let minute { TripPlanEdits.setTime(idea, minute: minute, in: stop, zone: zone) }
        }
        try? context.save()
    }

    func moveToStop(_ item: ListItem, _ target: ClearList) {
        guard ListViewSafety.isAvailable(item, in: context), target.id != stop.id else { return }
        let targetDays = TripTree.days(of: target, in: lists)
        let keep = item.dayDate.flatMap { targetDays.contains($0) ? $0 : nil }
        withAnimation {
            let copy = TripTreeEdits.movePlan(item, to: target, day: keep, lists: lists, in: context,
                                              added: { engine.itemAdded($0, in: $1) },
                                              beforeDelete: { engine.itemWillBeDeleted($0) })
            if let day = copy.dayDate {
                TripPlanEdits.reflow(day: day, in: target, changed: copy, before: nil, zone: TripTree.zone(of: target, in: lists))
            }
        }
    }

    func delete(_ item: ListItem) {
        guard ListViewSafety.isAvailable(item, in: context) else { return }
        engine.itemWillBeDeleted(item)
        withAnimation {
            stop.removeItem(item)
            context.delete(item)
        }
    }

    func actions(for item: ListItem, days: [String], open: @escaping () -> Void) -> PlanActions {
        let others = TripTree.tree(rootID: stop.treeRootID, in: lists).filter { $0.id != stop.id && $0.isStop }
        let sameDay = item.dayDate.map { TripPlanEdits.plans(of: stop, on: $0) } ?? []
        let index = sameDay.firstIndex { $0.id == item.id }
        return PlanActions(
            open: open,
            toggleCheck: { toggleCheck(item) },
            toggleCrossOut: { toggleCrossOut(item) },
            moveToDay: { moveToDay(item, $0) },
            moveToIdeas: { moveToDay(item, nil) },
            moveToStop: { moveToStop(item, $0) },
            delete: { delete(item) },
            days: days,
            stops: others,
            moveEarlier: index.flatMap { $0 > 0 ? { shift(item, by: -1) } : nil },
            moveLater: index.flatMap { $0 < sameDay.count - 1 ? { shift(item, by: 1) } : nil },
            setTime: item.dayDate == nil ? nil : { setTime(item, $0) },
            today: TripToday.day(in: days, zone: zone),
            movesAsCopy: !engine.canRemove(item, from: stop))
    }
}

// MARK: - A node: overview or agenda, with the shared chrome

/// What the cards of the overview ask the node's chrome to do.
struct TripNodeActions {
    var addStop: (ClearList) -> Void
    var editStop: (ClearList) -> Void
    /// F5 §3 (docs/plans/designs/F5-trip-setup.md): a hotel and its nights.
    var addStay: (ClearList) -> Void
    var deleteStop: (ClearList) -> Void
    var moveOut: (ClearList) -> Void
}

enum TripSheet: Identifiable {
    case addStop(parent: UUID)
    case editStop(UUID)
    case addStay(stop: UUID)
    var id: String {
        switch self {
        case .addStop(let parent): "add-\(parent)"
        case .editStop(let id): "edit-\(id)"
        case .addStay(let stop): "stay-\(stop)"
        }
    }

    /// F5 §3: a leg, the node a stay goes in: no stops of its own and a night (two days or more).
    static func isStayLeg(_ node: ClearList, in lists: [ClearList]) -> Bool {
        TripTree.children(of: node.id, in: lists).isEmpty && TripTree.days(of: node, in: lists).count >= 2
    }

    /// F6 §2 (docs/plans/designs/F6-stay-finds-its-leg.md): Add Stay is offered on a leg, and on a node with one below.
    static func offersStay(_ node: ClearList, in lists: [ClearList]) -> Bool {
        isStayLeg(node, in: lists) || TripTree.descendants(of: node.id, in: lists).contains { isStayLeg($0, in: lists) }
    }

    /// F6 §1: the legs at or below `node`, in the trip's order: by first day, then tree order.
    static func stayLegs(under node: ClearList, in lists: [ClearList]) -> [ClearList] {
        var legs: [(leg: ClearList, first: String, order: Int)] = []
        for (order, candidate) in ([node] + TripTree.descendants(of: node.id, in: lists)).enumerated()
        where isStayLeg(candidate, in: lists) {
            if let first = TripTree.days(of: candidate, in: lists).first { legs.append((candidate, first, order)) }
        }
        return legs.sorted { ($0.first, $0.order) < ($1.first, $1.order) }.map { $0.leg }
    }

    /// F6 §1: a leg as `TripStay.leg` reads it. Its point is its place's, else the nearest ancestor's, as booking import
    /// reads a stop's (`BookingPlans.Tree.coordinate`).
    static func stayLeg(_ leg: ClearList, in lists: [ClearList]) -> TripStay.Leg {
        let byID = TripTree.index(lists)
        var point: TravelPoint?
        var current: ClearList? = leg
        for _ in 0..<TripLayout.maxDepth {
            guard let node = current else { break }
            if let place = node.effectivePlace {
                point = TravelPoint(lat: place.latitude, lng: place.longitude)
                break
            }
            current = node.parentListID.flatMap { byID[$0] }
        }
        let plans = TripPlanEdits.plans(of: leg)
        // F8 §1: its stays' hotels say where it is too, while it has nights left.
        return TripStay.Leg(id: leg.id.uuidString, name: leg.name, point: point, days: TripTree.days(of: leg, in: lists),
                            plans: plans.map { (name: $0.name, day: $0.dayDate) },
                            stays: TripStay.stays(plans: plans.map { (name: $0.name, place: $0.place) }))
    }
}

struct TripNodeView: View {
    let nodeID: UUID
    let rootID: UUID
    let readOnly: Bool

    var body: some View {
        TripTreeReader(rootID: rootID) { lists in
            if let node = lists.first(where: { $0.id == nodeID }) {
                TripNodeContent(node: node, lists: lists, readOnly: readOnly)
            } else {
                Color.clear
            }
        }
        .modifier(FollowsDeviceZone())
        .modifier(PushedWhen(nodeID != rootID))
    }
}

/// Counts as pushed inside the list's column only when `pushed`.
private struct PushedWhen: ViewModifier {
    let pushed: Bool
    init(_ pushed: Bool) { self.pushed = pushed }

    @ViewBuilder func body(content: Content) -> some View {
        if pushed { content.countsAsPushedInDetail() } else { content }
    }
}

private struct TripNodeContent: View {
    let node: ClearList
    let lists: [ClearList]
    let readOnly: Bool

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @AppStorage(ShiftLaterPlans.key) private var shiftLater = true
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    @State private var sheet: TripSheet?
    @State private var reordering = false
    @State private var showShare = false
    @State private var showActivity = false
    @State private var showAI = false
    @State private var stopToDelete: ClearList?
    @State private var stopToMoveOut: ClearList?
    @State private var moveOutError: String?
    @State private var undo: TripPlanEdits.Undo?
    @State private var undoTask: Task<Void, Never>?
    @State private var firstStopPrompt: FirstStopPrompt?
    #if canImport(UIKit)
    @State private var showImportBooking = false
    @State private var exportScope: TripCalendar.Scope?
    @State private var bookingToast: String?
    #endif
    // Bills (seams review S1) and alerts (S2), as a list's screen has them.
    @State private var showBillScanner = false
    @State private var showBills = false
    @State private var showTripExpense = false
    @State private var showTripBalances = false
    @State private var openBill: BillRef?
    @State private var toast: String?
    @State private var toastImage = "checkmark.circle.fill"
    @State private var toastTask: Task<Void, Never>?
    /// F7 §4: after a stay is added, the leg the next one would go in, offered with Add Next Stay for a few seconds.
    @State private var nextStay: String?
    @State private var nextStayTask: Task<Void, Never>?
    /// Keeps a personal trip's bill count live.
    @Query(sort: \Bill.createdAt, order: .reverse) private var localBills: [Bill]

    struct FirstStopPrompt {
        let stop: ClearList
        let name: String
        let from: ClearList
    }

    private var root: ClearList { TripTree.root(of: node, in: lists) ?? node }
    private var access: TripAccess {
        readOnly ? TripAccess(canShape: false, canEdit: false) : TripAccess(isShared: root.isSharedRemotely, role: root.shareRole)
    }
    private var children: [ClearList] { TripTree.children(of: node.id, in: lists) }

    private var actions: TripNodeActions {
        TripNodeActions(
            addStop: { sheet = .addStop(parent: $0.id) },
            editStop: { sheet = .editStop($0.id) },
            addStay: { sheet = .addStay(stop: $0.id) },
            deleteStop: { stopToDelete = $0 },
            moveOut: { stopToMoveOut = $0 })
    }

    var body: some View {
        // The node's stops and the lists its bills cover, each a walk over every list: once per render, for the screen
        // and the toolbar.
        let children = self.children
        let billScope = self.billScope
        return Group {
            if children.isEmpty || showsAgenda(despite: children) {
                StopAgendaView(node: node, lists: lists, access: access, actions: actions, readOnly: readOnly)
            } else {
                TripOverviewView(node: node, lists: lists, access: access, actions: actions, reordering: $reordering)
            }
        }
        .stage { $0
            .background(Theme.current.canvas.ignoresSafeArea())
            .modifier(TripChannelSubscription(node: node, readOnly: readOnly))
            .modifier(TripNodeBills(node: node, lists: lists, readOnly: readOnly, showScanner: $showBillScanner,
                                    showBills: $showBills, openBill: $openBill))
            .modifier(BalanceSheets(scope: .trip(rootID: node.treeRootID), expenseList: node,
                                    routeListIDs: node.isSharedRemotely && !readOnly ? TripTree.tree(rootID: node.treeRootID, in: lists).map(\.id) : [],
                                    showBalances: $showTripBalances, showExpense: $showTripExpense))
            .toolbar { toolbar(children: children, billScope: billScope) }
            .overlay(alignment: .bottom) {
                if let undo {
                    TripUndoToast(message: undo.message, systemImage: "lightbulb") {
                        if let stop = lists.first(where: { $0.id == undo.stopID }) { TripPlanEdits.undo(undo, on: stop) }
                        dismissUndo()
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 72)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                } else if let nextStay {
                    // F7 §4: a suggestion, never a step: it goes by itself, and Add Stay opens on the trip, which suggests
                    // the next leg with nights left (`TripStay.Pick.opening`).
                    TripUndoToast(message: "Stay added. Next: \(nextStay)", systemImage: "bed.double", action: "Add Next Stay",
                                  actionID: "trip-next-stay") {
                        dismissNextStay()
                        sheet = .addStay(stop: root.id)
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 72)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                } else if let toast {
                    TripToast(message: toast, systemImage: toastImage)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 72)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
        .stage { $0
            .animation(.easeInOut(duration: 0.2), value: undo?.message)
            .animation(.easeInOut(duration: 0.2), value: nextStay)
            .animation(.easeInOut(duration: 0.2), value: toast)
        }
        #if canImport(UIKit)
        .stage { $0
            .overlay(alignment: .bottom) {
                if let message = bookingToast {
                    BookingAddedToast(message: message) { bookingToast = nil }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 72)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(.easeInOut(duration: 0.2), value: bookingToast)
            .sheet(isPresented: $showImportBooking) {
                BookingImportView(target: .trip(root.id), onAdded: { bookingToast = $0 })
            }
            .tripCalendarExport($exportScope, root: root, lists: lists)
        }
        #endif
        .stage { $0
            .sheet(item: $sheet) { sheet in
                switch sheet {
                case .addStop(let parentID):
                    if let parent = lists.first(where: { $0.id == parentID }) {
                        StopDetailsSheet(mode: .add(parent: parent), lists: lists) { result in
                            if let stop = result.stop, result.parentHadPlansBeforeFirstStop {
                                firstStopPrompt = FirstStopPrompt(stop: stop, name: stop.name, from: parent)
                            }
                        }
                    }
                case .editStop(let id):
                    if let stop = lists.first(where: { $0.id == id }) {
                        StopDetailsSheet(mode: .edit(node: stop), lists: lists) { result in
                            if let undo = result.undo { show(undo) }
                        }
                    }
                case .addStay(let id):
                    if let stop = lists.first(where: { $0.id == id }) {
                        StopDetailsSheet(mode: .stay(stop: stop), lists: lists) { result in
                            if let next = result.nextStay { offerNextStay(next) }
                        }
                    }
                }
            }
            .sheet(isPresented: $showShare) {
                ShareListSheet(list: root, planCount: TripTree.tree(rootID: root.id, in: lists).reduce(0) { $0 + $1.items.count },
                               onLeave: { dismiss() })
            }
            .sheet(isPresented: $showAI) {
                TripAISheet(root: root, lists: lists, openedAt: node.isStop ? node : nil)
            }
            #if DEBUG
            .task {
                guard StyleGallery.screen == "tripai", !node.isStop else { return }
                try? await Task.sleep(for: .milliseconds(800))
                showAI = true
            }
            #endif
            .tripAIVisible(trip: root.id)
            .sheet(isPresented: $showActivity) {
                ActivityFeedSheet(entries: engine.activityByList[engine.channelRootID(of: node)] ?? [])
            }
        }
        .stage { $0
            .confirmationDialog(stopToDelete.map { "Delete “\($0.name)”?" } ?? "", isPresented: .init(
                get: { stopToDelete != nil }, set: { if !$0 { stopToDelete = nil } }), titleVisibility: .visible) {
                Button("Delete Stop", role: .destructive) { if let stop = stopToDelete { delete(stop) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(root.isSharedRemotely ? "Its plans and sub-stops are deleted for everyone on the trip."
                                           : "Its plans and sub-stops are deleted.")
            }
            .alert("Move Out of Trip", isPresented: .init(get: { stopToMoveOut != nil }, set: { if !$0 { stopToMoveOut = nil } })) {
                Button("Move Out") { if let stop = stopToMoveOut { moveOut(stop) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("\(stopToMoveOut?.name ?? "The stop") becomes a list of its own.")
            }
            .alert("Couldn't Move the Stop", isPresented: .init(get: { moveOutError != nil }, set: { if !$0 { moveOutError = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(moveOutError ?? "") }
            .alert("Move the Trip's Plans into \(firstStopPrompt?.name ?? "")?", isPresented: .init(
                get: { firstStopPrompt != nil }, set: { if !$0 { firstStopPrompt = nil } })) {
                Button("Move Plans") { if let prompt = firstStopPrompt { movePlans(into: prompt.stop, from: prompt.from) } }
                Button("Keep Them in the Trip", role: .cancel) {}
            }
            .navigationTitle(node.name)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    /// V2: a trip whose only lists are checklists (a packing list, say) keeps its agenda and add bar; the hub lists them.
    private func showsAgenda(despite children: [ClearList]) -> Bool {
        V2Flags.isShellOn(stored: v2Stored) && !node.isStop
            && children.allSatisfy { TripHubFacts.isChecklist($0, of: node) && $0.eventDate == nil && $0.effectivePlace == nil }
    }

    // MARK: Toolbar

    @ToolbarContentBuilder
    private func toolbar(children: [ClearList], billScope: [ClearList]) -> some ToolbarContent {
        #if canImport(UIKit)
        ToolbarItemGroup(placement: .topBarTrailing) { buttons(children: children, billScope: billScope) }
        #else
        ToolbarItemGroup(placement: .automatic) { buttons(children: children, billScope: billScope) }
        #endif
    }

    @ViewBuilder
    private func buttons(children: [ClearList], billScope: [ClearList]) -> some View {
        if reordering {
            Button("Done") { withAnimation { reordering = false } }
                .accessibilityIdentifier("trip-reorder-done")
        } else if !readOnly {
            // The list's Share button: its symbol, and its words with the trip's noun.
            Button { showShare = true } label: {
                BarIcon(root.isSharedRemotely ? "Sharing" : "Share", systemImage: root.isSharedRemotely ? "person.2" : "square.and.arrow.up")
            }
            .accessibilityLabel(root.isSharedRemotely ? "Manage shared trip" : "Share trip")
            .accessibilityIdentifier("trip-share")
            // Owner or admin on a server that has it, signed in: nothing otherwise (AI trips I3).
            TripAIButton(trip: root.id) { showAI = true }
            moreMenu(children: children, billScope: billScope)
        }
    }

    private func moreMenu(children: [ClearList], billScope: [ClearList]) -> some View {
        Menu {
            // Plan: what goes into this trip or stop.
            Section {
                if access.canEdit {
                    Button { sheet = .editStop(node.id) } label: {
                        Label(node.isStop ? "Stop Details…" : "Trip Details…", systemImage: "info.circle")
                    }
                    .accessibilityIdentifier("trip-details")
                    #if canImport(UIKit)
                    // Always into the whole trip, whichever stop this is (M9b §1.2).
                    Button { showImportBooking = true } label: { Label("Import Booking…", systemImage: "envelope.open") }
                        .accessibilityIdentifier("trip-import-booking")
                    #endif
                    if TripSheet.offersStay(node, in: lists) {
                        Button { sheet = .addStay(stop: node.id) } label: { Label("Add Stay…", systemImage: "bed.double") }
                            .accessibilityIdentifier("trip-add-stay")
                    }
                }
                if access.canShape {
                    if TripTree.canAddChild(to: node, in: lists) {
                        Button { sheet = .addStop(parent: node.id) } label: {
                            Label(node.isStop ? "Add Sub-stop…" : "Add Stop…", systemImage: "plus")
                        }
                    }
                    if children.count > 1 {
                        Button { withAnimation { reordering = true } } label: {
                            Label("Reorder Stops", systemImage: "arrow.up.arrow.down.circle")
                        }
                    }
                }
                Toggle(isOn: $shiftLater) { Label("Shift Later Plans", systemImage: "arrow.right.to.line") }
            }
            billItems(billScope: billScope)
            // Share and export.
            Section {
                if root.isSharedRemotely {
                    Button { showActivity = true } label: { Label("Activity", systemImage: "clock.arrow.circlepath") }
                    Button { setAlertsMuted(!alertsMuted) } label: {
                        Label(alertsMuted ? "Unmute Alerts" : "Mute Alerts", systemImage: alertsMuted ? "bell" : "bell.slash")
                    }
                    .accessibilityIdentifier("trip-mute")
                }
                #if canImport(UIKit)
                // The whole trip, whichever stop this is, for every role: export only reads (M9b §2.1).
                Button { exportScope = .trip } label: { Label("Export to Calendar", systemImage: "calendar.badge.plus") }
                    .accessibilityIdentifier("trip-export-calendar")
                #endif
            }
            // The trip itself: the owner's changes to its shape, then Delete last and alone.
            if access.canShape, children.isEmpty {
                Section {
                    if !node.isStop {
                        Button { turnBack() } label: { Label("Turn Back into a List", systemImage: "list.bullet") }
                            .accessibilityIdentifier("trip-turn-back")
                    } else {
                        Button { stopToMoveOut = node } label: {
                            Label("Move Out of Trip", systemImage: "rectangle.portrait.and.arrow.right")
                        }
                        .accessibilityIdentifier("trip-move-out")
                    }
                }
            }
            if access.canShape, node.isStop {
                Section {
                    Button(role: .destructive) { stopToDelete = node } label: { Label("Delete Stop", systemImage: "trash") }
                }
            }
        } label: { BarIcon("More options", systemImage: "ellipsis") }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("trip-more")
    }

    // MARK: Bills (seams review S1) and alerts (S2)

    /// The lists this screen's bills cover: the node and everything below it.
    private var billScope: [ClearList] { TripBills.scope(of: node, in: lists) }

    private var billScanShown: Bool {
        TripBills.showsScan(node: node, access: access, readOnly: readOnly,
                            sharedCanCreate: SharedBills.shared.canCreate(listID: node.id))
    }

    private func billCount(scope billScope: [ClearList]) -> Int {
        TripBills.count(scope: billScope, isShared: node.isSharedRemotely, sharedBills: { SharedBills.shared.bills(listID: $0) },
                        personalListIDs: localBills.map(\.listID))
    }

    /// The trip has payments, so Balances is worth opening even with no bill left.
    private var hasSettlements: Bool {
        let ids = Set(TripTree.tree(rootID: node.treeRootID, in: lists).map(\.id))
        if node.isSharedRemotely { return ids.contains { !SharedBills.shared.settlements(listID: $0).isEmpty } }
        return LocalBillStore(context: modelContext).settlementCount(listID: node.treeRootID) > 0
    }

    /// "Scan Bill" (onto this node) and "Bills (n)" (this node's and its stops'), as a list's More menu has them.
    @ViewBuilder
    private func billItems(billScope: [ClearList]) -> some View {
        let scan = billScanShown
        let count = billCount(scope: billScope)
        let expense = scan && (node.isSharedRemotely ? SharedBills.shared.balancesAvailable == true : true)
        let balances = !readOnly && (count > 0 || hasSettlements)
        if scan || count > 0 || balances {
            // A Divider, not a Section: on iOS 27 items inside a Menu's Section lose their accessibility identifiers.
            Divider()
            Group {
                if scan {
                    Button { showBillScanner = true } label: {
                        Label("Scan Bill…", systemImage: "person.2.crop.square.stack")
                    }
                    .accessibilityIdentifier("list-scan-bill")
                }
                if expense {
                    Button { showTripExpense = true } label: { Label("Add Expense…", systemImage: "plus.circle") }
                        .accessibilityIdentifier("trip-add-expense")
                }
                if count > 0 {
                    Button { showBills = true } label: {
                        Label("Bills (\(count))", systemImage: "list.bullet.rectangle")
                    }
                    .accessibilityIdentifier("list-bills")
                }
                if balances {
                    Button { showTripBalances = true } label: { Label("Balances", systemImage: "arrow.left.arrow.right") }
                        .accessibilityIdentifier("trip-balances")
                }
            }
        }
    }

    /// Mutes are read and written on the trip's root (the server reads them there).
    private var alertsMuted: Bool { engine.alertsMuted(listID: node.id) }

    private func setAlertsMuted(_ muted: Bool) {
        let listID = node.id
        Task {
            do {
                try await engine.setAlertsMuted(muted, listID: listID)
                show(toast: muted ? "Alerts muted for this trip" : "Alerts back on for this trip")
            } catch {
                show(toast: "Couldn't change alerts. Check your connection.", systemImage: "exclamationmark.triangle")
            }
        }
    }

    private func show(toast message: String, systemImage: String = "checkmark.circle.fill") {
        toastTask?.cancel()
        toastImage = systemImage
        toast = message
        AccessibilityNotification.Announcement(message).post()
        toastTask = Task {
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled else { return }
            toast = nil
        }
    }

    // MARK: Actions

    private func turnBack() {
        guard TripTreeEdits.turnBackIntoList(node, in: lists) else { return }
        try? modelContext.save()
    }

    private func delete(_ stop: ClearList) {
        let subtree = TripTreeEdits.subtree(of: stop, in: lists)
        engine.treeListsWillBeDeleted(stop)
        let deletingNode = subtree.contains { $0.id == node.id }
        let handOn = ItemPlaces.handingOver(subtree.flatMap(\.items), in: modelContext)
        withAnimation { for list in subtree { modelContext.delete(list) } }
        handOn()
        try? modelContext.save()
        if deletingNode { dismiss() }
    }

    private func moveOut(_ stop: ClearList) {
        if stop.isSharedRemotely {
            Task {
                do {
                    try await engine.moveStopOutOfSharedTrip(stop)
                    if stop.id == node.id { dismiss() }
                } catch {
                    moveOutError = TripMoveOut.message(for: error)
                }
            }
        } else if TripTreeEdits.moveOutOfTrip(stop, lists: lists) {
            try? modelContext.save()
            if stop.id == node.id { dismiss() }
        }
    }

    private func movePlans(into stop: ClearList, from parent: ClearList) {
        let days = TripTree.days(of: stop, in: lists)
        let ops = TripPlanOps(context: modelContext, stop: parent, lists: lists)
        for item in TripPlanEdits.plans(of: parent) {
            let keep = item.dayDate.flatMap { days.contains($0) ? $0 : nil }
            TripTreeEdits.movePlan(item, to: stop, day: keep, lists: lists, in: modelContext,
                                   added: { ops.engine.itemAdded($0, in: $1) },
                                   beforeDelete: { ops.engine.itemWillBeDeleted($0) })
        }
        try? modelContext.save()
    }

    private func show(_ value: TripPlanEdits.Undo) {
        undoTask?.cancel()
        undo = value
        TripUndoToast.announce(value.message)
        undoTask = Task {
            try? await Task.sleep(for: .seconds(5))
            guard !Task.isCancelled else { return }
            undo = nil
        }
    }

    private func dismissUndo() {
        undoTask?.cancel()
        undo = nil
    }

    /// F7 §4: Add Next Stay, for 6 seconds (a second longer than Undo: it has a leg's name to read).
    private func offerNextStay(_ leg: String) {
        nextStayTask?.cancel()
        nextStay = leg
        TripUndoToast.announce("Stay added. Next: \(leg)", action: "Add Next Stay")
        nextStayTask = Task {
            try? await Task.sleep(for: .seconds(6))
            guard !Task.isCancelled else { return }
            nextStay = nil
        }
    }

    private func dismissNextStay() {
        nextStayTask?.cancel()
        nextStay = nil
    }
}

/// A trip screen's bills (seams review S1), as a list's screen has them: the pick banner above its content, the
/// bill sheets (Scan Bill onto the node; Bills over the node and its stops; a bill's claim screen), its lists' bills
/// pulled when it appears, and a bill alert (`clearlist.openBillID`) opened on the screen of the list it's on: the
/// screen on top opens its own list's bill, or pushes the trip's list that has it, which then opens it.
private struct TripNodeBills: ViewModifier {
    let node: ClearList
    let lists: [ClearList]
    let readOnly: Bool
    @Binding var showScanner: Bool
    @Binding var showBills: Bool
    @Binding var openBill: BillRef?

    @State private var pendingBill: BillRef?
    @State private var pushedNode: UUID?
    @State private var isShowing = false
    @State private var dismissedBanners = BillBannerStore.dismissed()
    @AppStorage("clearlist.openBillID") private var openBillID: String = ""

    private var scope: [ClearList] { TripBills.scope(of: node, in: lists) }
    private var isShared: Bool { node.isSharedRemotely && !readOnly }

    private func billToPick(in scope: [ClearList]) -> BillSnapshot? {
        guard isShared else { return nil }
        return TripBills.billToPick(scope: scope, bills: { SharedBills.shared.bills(listID: $0) },
                                    myUserID: SupabaseManager.shared.currentUserId, dismissed: dismissedBanners)
    }

    func body(content: Content) -> some View {
        // The node and what's below it, walked once per render for the banner, the sheets and the subscription.
        let scope = self.scope
        return content
            .safeAreaInset(edge: .top, spacing: 0) { banner(scope) }
            .modifier(BillSheets(list: node, billsScope: .trip(node: node, scope: scope), showScanner: $showScanner,
                                 showBills: $showBills, openBill: $openBill, pendingBill: $pendingBill, onDismiss: {}))
            .navigationDestination(item: $pushedNode) { id in
                TripNodeView(nodeID: id, rootID: node.treeRootID, readOnly: readOnly)
            }
            .onAppear { isShowing = true }
            .onDisappear { isShowing = false }
            .task(id: node.id) {
                if isShared { SharedBills.shared.open(listIDs: scope.map(\.id)) }
            }
            .task(id: "\(openBillID)|\(isShowing)") { await openRequestedBill() }
    }

    @ViewBuilder private func banner(_ scope: [ClearList]) -> some View {
        if let bill = billToPick(in: scope) {
            BillPickBanner(bill: bill, accent: Theme.current.listBaseColor(node.accentColorHex)) {
                openBill = BillRef(id: bill.id, listID: bill.listID, isShared: true)
            } onDismiss: {
                withAnimation {
                    dismissedBanners.insert(bill.id)
                    BillBannerStore.dismiss(bill.id)
                }
            }
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }

    /// Opens the bill a notification asked for once it has loaded (polled for up to 20 s, then forgotten), when this
    /// screen is the one on top.
    private func openRequestedBill() async {
        guard isShowing, isShared, !openBillID.isEmpty, let id = UUID(uuidString: openBillID) else { return }
        for _ in 0..<40 {
            if let bill = SharedBills.shared.bill(id: id) {
                switch TripBills.alertRoute(billListID: bill.listID, node: node, lists: lists) {
                case .open:
                    openBillID = ""
                    openBill = BillRef(id: id, listID: bill.listID, isShared: true)
                case .push(let target):
                    pushedNode = target
                case .ignore:
                    break
                }
                return
            }
            try? await Task.sleep(for: .milliseconds(500))
            if Task.isCancelled { return }
        }
        if SharedBills.shared.bill(id: id) == nil { openBillID = "" }
    }
}

/// "Alerts muted for this trip": the app's one toast (`ToastBar`, house style 12), read as one element.
struct TripToast: View {
    let message: String
    var systemImage = "checkmark.circle.fill"

    var body: some View {
        ToastBar(message: message, systemImage: systemImage)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("trip-toast")
    }
}

/// "Moved 3 plans to Ideas" with Undo, drawn as the app's one toast (`ToastBar`, house style 12: its symbol, the message,
/// the action in the brand colour), keeping its own identifiers on the message and the action. F7 §4: "Stay added. Next:
/// Cape Town" with Add Next Stay, in the same design.
struct TripUndoToast: View {
    let message: String
    var systemImage = "arrow.uturn.backward"
    var action: LocalizedStringKey = "Undo"
    var actionID = "trip-undo"
    let onUndo: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text(message)
                .font(.app(.subheadline, weight: .medium))
                .lineLimit(2)
                .accessibilityIdentifier("trip-undo-message")
            Spacer(minLength: 8)
            Button(action, action: onUndo)
                .font(.app(.subheadline, weight: .bold))
                .foregroundStyle(AppTheme.brand)
                .frame(minWidth: 44, minHeight: 44)
                .accessibilityIdentifier(actionID)
        }
        .frame(minHeight: 44)
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .shadow(color: .black.opacity(0.15), radius: 12, y: 4)
    }

    /// What VoiceOver hears when the toast appears, as the list screens' undo toast says it.
    static func announce(_ message: String, action: String = "Undo") {
        AccessibilityNotification.Announcement("\(message). \(action) available.").post()
    }
}

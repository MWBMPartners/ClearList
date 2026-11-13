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
        withAnimation { TripPlanEdits.shift(item, by: delta, in: stop, zone: zone) }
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
            moveLater: index.flatMap { $0 < sameDay.count - 1 ? { shift(item, by: 1) } : nil })
    }
}

// MARK: - A node: overview or agenda, with the shared chrome

/// What the cards of the overview ask the node's chrome to do.
struct TripNodeActions {
    var addStop: (ClearList) -> Void
    var editStop: (ClearList) -> Void
    var deleteStop: (ClearList) -> Void
    var moveOut: (ClearList) -> Void
}

enum TripSheet: Identifiable {
    case addStop(parent: UUID)
    case editStop(UUID)
    var id: String {
        switch self {
        case .addStop(let parent): "add-\(parent)"
        case .editStop(let id): "edit-\(id)"
        }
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
    @State private var sheet: TripSheet?
    @State private var reordering = false
    @State private var showShare = false
    @State private var showActivity = false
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
            deleteStop: { stopToDelete = $0 },
            moveOut: { stopToMoveOut = $0 })
    }

    var body: some View {
        Group {
            if children.isEmpty {
                StopAgendaView(node: node, lists: lists, access: access, actions: actions)
            } else {
                TripOverviewView(node: node, lists: lists, access: access, actions: actions, reordering: $reordering)
            }
        }
        .background(Theme.current.canvas.ignoresSafeArea())
        .modifier(TripChannelSubscription(node: node, readOnly: readOnly))
        .toolbar { toolbar }
        .overlay(alignment: .bottom) {
            if let undo {
                TripUndoToast(message: undo.message) {
                    if let stop = lists.first(where: { $0.id == undo.stopID }) { TripPlanEdits.undo(undo, on: stop) }
                    dismissUndo()
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 72)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.easeInOut(duration: 0.2), value: undo?.message)
        #if canImport(UIKit)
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
        #endif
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
            }
        }
        .sheet(isPresented: $showShare) { ShareListSheet(list: root, onLeave: { dismiss() }) }
        .sheet(isPresented: $showActivity) {
            ActivityFeedSheet(entries: engine.activityByList[engine.channelRootID(of: node)] ?? [])
        }
        .confirmationDialog(stopToDelete.map { "Delete \($0.name)?" } ?? "", isPresented: .init(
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
        .alert("Move the trip's plans into \(firstStopPrompt?.name ?? "")?", isPresented: .init(
            get: { firstStopPrompt != nil }, set: { if !$0 { firstStopPrompt = nil } })) {
            Button("Move Plans") { if let prompt = firstStopPrompt { movePlans(into: prompt.stop, from: prompt.from) } }
            Button("Keep Them in the Trip", role: .cancel) {}
        }
        .navigationTitle(node.name)
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    // MARK: Toolbar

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
        if reordering {
            Button("Done") { withAnimation { reordering = false } }
                .accessibilityIdentifier("trip-reorder-done")
        } else if !readOnly {
            Button { showShare = true } label: { BarIcon("Share", systemImage: "person.badge.plus") }
                .accessibilityLabel("Share")
                .accessibilityIdentifier("trip-share")
            moreMenu
        }
    }

    private var moreMenu: some View {
        Menu {
            if access.canEdit {
                Button { sheet = .editStop(node.id) } label: {
                    Label(node.isStop ? "Stop Details" : "Trip Details", systemImage: "info.circle")
                }
                .accessibilityIdentifier("trip-details")
                #if canImport(UIKit)
                // Always into the whole trip, whichever stop this is (M9b §1.2).
                Button { showImportBooking = true } label: { Label("Import Booking…", systemImage: "envelope.open") }
                    .accessibilityIdentifier("trip-import-booking")
                #endif
            }
            if access.canShape {
                if TripTree.canAddChild(to: node, in: lists) {
                    Button { sheet = .addStop(parent: node.id) } label: { Label("Add Stop", systemImage: "plus") }
                }
                if children.count > 1 {
                    Button { withAnimation { reordering = true } } label: {
                        Label("Reorder Stops", systemImage: "arrow.up.arrow.down.circle")
                    }
                }
            }
            Toggle(isOn: $shiftLater) { Label("Shift Later Plans", systemImage: "arrow.right.to.line") }
            if root.isSharedRemotely {
                Button { showActivity = true } label: { Label("Activity", systemImage: "clock.arrow.circlepath") }
            }
            #if canImport(UIKit)
            // The whole trip, whichever stop this is, for every role: export only reads (M9b §2.1).
            Button { exportScope = .trip } label: { Label("Export to Calendar", systemImage: "calendar.badge.plus") }
                .accessibilityIdentifier("trip-export-calendar")
            #endif
            if access.canShape {
                if !node.isStop, children.isEmpty {
                    Button { turnBack() } label: { Label("Turn Back into a List", systemImage: "list.bullet") }
                        .accessibilityIdentifier("trip-turn-back")
                }
                if node.isStop, children.isEmpty {
                    Button { stopToMoveOut = node } label: {
                        Label("Move Out of Trip", systemImage: "rectangle.portrait.and.arrow.right")
                    }
                    .accessibilityIdentifier("trip-move-out")
                }
                if node.isStop {
                    Button(role: .destructive) { stopToDelete = node } label: { Label("Delete Stop", systemImage: "trash") }
                }
            }
        } label: { BarIcon("More options", systemImage: "ellipsis") }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("trip-more")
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
        withAnimation { for list in subtree { modelContext.delete(list) } }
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
                    moveOutError = "Connect to the internet to move a stop out of a shared trip."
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
}

/// "Moved 3 plans to Ideas" with Undo (the list screens' undo toast style).
struct TripUndoToast: View {
    let message: String
    let onUndo: () -> Void

    var body: some View {
        HStack {
            Text(message)
                .appFont(size: 14)
                .foregroundStyle(.secondary)
                .lineLimit(2)
                .accessibilityIdentifier("trip-undo-message")
            Spacer()
            Button("Undo", action: onUndo)
                .appFont(size: 14, weight: .semibold)
                .foregroundStyle(.blue)
                .frame(minHeight: 44)
                .accessibilityIdentifier("trip-undo")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 4)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .shadow(color: .black.opacity(0.12), radius: 8, y: 2)
    }
}

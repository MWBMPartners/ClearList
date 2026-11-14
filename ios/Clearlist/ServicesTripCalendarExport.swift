//
//  ServicesTripCalendarExport.swift
//  Clearlist
//
//  Calendar export, the app's side (holiday plan M9b T7b, docs/plans/designs/M9b-bookings-ics-offline.md §2.5):
//  the trip's value snapshot for `TripCalendar.ics`, the `.ics` file written under the temporary directory, and the
//  modifier that runs an export from a button: nothing to export gives the "Nothing to Export" alert and no file, a
//  write failure gives "Couldn't Export", otherwise the system share sheet opens on the file. No network.
//  Android: `TripCalendarShare.kt`.
//

import Foundation
import SwiftData
import SwiftUI

enum TripCalendarExport {
    /// What an export came to.
    enum Outcome: Equatable {
        case nothing
        case file(URL)
        case failed
    }

    /// The snapshot of the tree under `root`: every live node with its resolved zone, days and bounded place, and every
    /// live plan of those nodes (an item with a day). Deleted lists and items never reach it; crossed-out and Ideas
    /// plans do (the writer leaves them out), so the scope rules stay in one pure place. Plans are read as the trip
    /// screens read them (`TripPlanEdits.plans(of:)`): each id once, so two copies CloudKit briefly mirrors never
    /// become two events with one UID.
    static func snapshot(root: ClearList, lists: [ClearList], now: Date) -> TripCalendar.Snapshot {
        let tree = TripTree.tree(rootID: root.id, in: lists)
        let nodes = tree.map { node -> TripCalendar.Node in
            let days = TripTree.days(of: node, in: lists)
            return TripCalendar.Node(
                id: node.id, parent: node.id == root.id ? nil : node.parentListID, name: node.name,
                zoneID: TripTree.zone(of: node, in: lists).identifier, firstDay: days.first, lastDay: days.last,
                place: ServerBounds.place(node.place), order: node.sortOrderInParent ?? 0)
        }
        let plans = tree.flatMap { node in
            TripPlanEdits.plans(of: node).map { item in
                TripCalendar.Plan(
                    id: item.id, node: node.id, name: item.name, dayDate: item.dayDate, startAt: item.startAt, endAt: item.endAt,
                    durationMinutes: item.durationMinutes, place: ServerBounds.place(item.place), bookingRef: item.bookingRef,
                    costMinor: item.costMinor, currency: item.currency, notes: item.notes, link: item.link,
                    crossedOut: item.isCrossedOut, sortOrder: item.sortOrder)
            }
        }
        return TripCalendar.Snapshot(title: root.name, exportedAt: now, nodes: nodes, plans: plans)
    }

    /// The file's name for `scope`: `"<name>.ics"` for the trip, `"<name> - Day <n>.ics"` for a day.
    static func fileName(_ snapshot: TripCalendar.Snapshot, scope: TripCalendar.Scope) -> String {
        switch scope {
        case .trip: return TripCalendar.fileName(title: snapshot.title, dayNumber: nil)
        case .day(_, let day):
            return TripCalendar.fileName(title: snapshot.title, dayNumber: TripCalendar.dayNumber(day, nodes: snapshot.nodes))
        }
    }

    /// The folder the files go to: `<temporary>/Calendar`.
    static func folder(in base: URL = FileManager.default.temporaryDirectory) -> URL {
        base.appendingPathComponent("Calendar", isDirectory: true)
    }

    /// Writes `ics` as UTF-8 without a byte-order mark to `<base>/Calendar/<name>`, replacing a file of that name.
    static func write(_ ics: String, name: String, in base: URL = FileManager.default.temporaryDirectory) throws -> URL {
        let directory = folder(in: base)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent(name)
        try Data(ics.utf8).write(to: url, options: .atomic)
        return url
    }

    /// Builds, and writes, one export. `.nothing` writes no file.
    static func export(root: ClearList, lists: [ClearList], scope: TripCalendar.Scope, now: Date = Date(),
                       in base: URL = FileManager.default.temporaryDirectory) -> Outcome {
        let snapshot = snapshot(root: root, lists: lists, now: now)
        guard let ics = TripCalendar.ics(snapshot, scope: scope) else { return .nothing }
        guard let url = try? write(ics, name: fileName(snapshot, scope: scope), in: base) else { return .failed }
        return .file(url)
    }
}

extension View {
    /// Runs a calendar export whenever `scope` is set (and clears it): the share sheet for the file, or an alert.
    func tripCalendarExport(_ scope: Binding<TripCalendar.Scope?>, root: ClearList, lists: [ClearList]) -> some View {
        #if canImport(UIKit)
        modifier(TripCalendarExportModifier(scope: scope, root: root, lists: lists))
        #else
        self
        #endif
    }
}

#if canImport(UIKit)
private struct TripCalendarExportModifier: ViewModifier {
    @Binding var scope: TripCalendar.Scope?
    let root: ClearList
    let lists: [ClearList]

    private struct SharedFile: Identifiable {
        let url: URL
        var id: URL { url }
    }

    @State private var file: SharedFile?
    @State private var nothingToExport = false
    @State private var failed = false

    func body(content: Content) -> some View {
        content
            .onChange(of: scope) { _, requested in
                guard let requested else { return }
                scope = nil
                switch TripCalendarExport.export(root: root, lists: lists, scope: requested) {
                case .nothing: nothingToExport = true
                case .failed: failed = true
                case .file(let url): file = SharedFile(url: url)
                }
            }
            .sheet(item: $file) { ShareSheetView(items: [$0.url]) }
            .alert("Nothing to Export", isPresented: $nothingToExport) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Give plans a day first: plans in Ideas aren't exported.")
            }
            .alert("Couldn't Export", isPresented: $failed) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("The calendar file couldn't be written.")
            }
    }
}
#endif

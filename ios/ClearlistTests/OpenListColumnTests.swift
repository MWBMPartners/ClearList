import Foundation
import SwiftUI
import Testing
@testable import Clearlist

/// When the person has left the open list, on a narrow Lists. The events come in the order the iPhone sends them: at a Back the
/// screen underneath comes on as the animation starts, and the one that leaves goes off as it ends.
@MainActor
struct OpenListColumnTests {
    /// Lists, with a list opened over it.
    private func listOpen() -> OpenListColumn {
        let column = OpenListColumn()
        column.listsAppeared(listOpen: false)
        column.listAppeared()
        column.listsDisappeared()
        return column
    }

    /// A list with a screen opened inside it: a stop, a project's list.
    private func insideOpen() -> OpenListColumn {
        let column = listOpen()
        #expect(!column.insideChanged(by: 1))
        #expect(!column.listDisappeared())
        return column
    }

    @Test func aListOpensWithoutBeingTakenForLeft() {
        let column = OpenListColumn()
        column.listsAppeared(listOpen: false)
        // Seen when a list is opened a second time: on, off and on again before Lists is covered.
        column.listAppeared()
        #expect(!column.listDisappeared())
        column.listAppeared()
        column.listsDisappeared()
        #expect(!column.listsShows)
    }

    @Test func backToListsLeavesTheList() {
        let column = listOpen()
        column.listsAppeared(listOpen: true)
        #expect(column.listDisappeared())
        #expect(!column.listDisappeared(), "Told once")
    }

    @Test func backFromAScreenInsideKeepsTheListAndTheNextBackLeavesIt() {
        let column = insideOpen()
        column.listAppeared()
        #expect(column.inside == 1, "The split view's report comes now, and isn't believed")
        #expect(!column.insideChanged(by: -1))
        column.listsAppeared(listOpen: true)
        #expect(column.listDisappeared())
    }

    @Test func backFromADayToItsStopKeepsTheList() {
        let column = insideOpen()
        #expect(!column.insideChanged(by: 1))
        #expect(!column.insideChanged(by: -1), "The day covers the stop")
        #expect(!column.insideChanged(by: 1))
        #expect(!column.insideChanged(by: -1), "The stop is back")
        #expect(column.inside == 1)
    }

    /// Lists chosen from the Back button's menu, with a stop on screen: the list itself never comes on.
    @Test func straightToListsFromInsideLeavesTheList() {
        let column = insideOpen()
        column.listsAppeared(listOpen: true)
        #expect(column.insideChanged(by: -1))
    }

    @Test func aBackSwipeLetGoHalfwayLeavesNothing() {
        let column = listOpen()
        column.listsAppeared(listOpen: true)
        column.listsDisappeared()
        #expect(!column.listDisappeared(), "Another tab, afterwards")
    }

    /// Another tab takes every screen off, and coming back puts them on.
    @Test func anotherTabLeavesNothing() {
        let list = listOpen()
        #expect(!list.listDisappeared())
        list.listAppeared()
        let stop = insideOpen()
        #expect(!stop.insideChanged(by: -1))
        #expect(!stop.insideChanged(by: 1))
        #expect(stop.inside == 1)
    }

    /// Lists comes on as the scene widens, perhaps before the app knows it has.
    @Test func wideningLeavesNothing() {
        let column = listOpen()
        column.listsAppeared(listOpen: true)
        column.widened()
        #expect(!column.listDisappeared())
    }

    /// The split view's own report closes the list only when nothing is open inside it; what the app asks for never does.
    @Test func onlyTheSplitViewsReportLeavesTheList() {
        var column = ReportedColumn()
        column.shown = .detail
        column.shown = .sidebar
        column.reported = .detail
        #expect(column.timesLeft == 0)
        column.reported = .sidebar
        #expect(column.timesLeft == 1 && column.shown == .sidebar)
        _ = column.list.insideChanged(by: 1)
        column.reported = .sidebar
        #expect(column.timesLeft == 1)
    }

    /// Every screen a list's own screens can push says it is inside the list, or Back from it would close the list. The trip's
    /// stops and days say so themselves.
    @Test func everyScreenOpenedInsideAListSaysSo() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        for name in ["ViewsListDetailView", "ViewsProjectPage", "ViewsMealPlanPage", "ViewsRecipePage", "ViewsGroupPage", "ViewsTripRootView",
                     "ViewsTripOverviewView", "ViewsStopAgendaView", "ViewsTripDayView"] {
            let lines = try String(contentsOf: app.appending(path: "\(name).swift"), encoding: .utf8).components(separatedBy: "\n")
            for (index, line) in lines.enumerated() where !line.trimmingCharacters(in: .whitespaces).hasPrefix("//") {
                guard [".navigationDestination(", ".pushes(", "NavigationLink {"].contains(where: line.contains) else { continue }
                let page = lines[index...min(index + 5, lines.count - 1)].joined(separator: "\n")
                #expect(["countsAsPushedInDetail()", "TripNodeView(", "TripDayView("].contains { page.contains($0) },
                        "\(name):\(index + 1) opens a screen inside a list: use insideList or countsAsPushedInDetail()")
            }
        }
    }

    /// `Pushed` says why: no page is pushed but by `pushes` or as a link's `Pushed`.
    @Test func everyPushedPageIsKeptAsItsClosure() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        for file in try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil) where file.pathExtension == "swift" {
            let lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n")
            for (index, line) in lines.enumerated() where !line.trimmingCharacters(in: .whitespaces).hasPrefix("//") {
                let place = "\(file.lastPathComponent):\(index + 1)"
                if line.contains("navigationDestination(") { #expect(line.contains("{ pages[$0] }") || line.contains("{ _ in Pushed(page) }"), "\(place): use pushes") }
                guard line.contains("NavigationLink {") || line.contains("NavigationLink(\"") else { continue }
                #expect(line.contains("{ Pushed {") || lines[index + 1].trimmingCharacters(in: .whitespaces).hasPrefix("Pushed {"), "\(place): the link's page as Pushed { }")
            }
        }
    }

    /// Nothing but the closure, and the same one for the same value: bytes a copy can't leave different.
    @Test func aPushedPageIsOnlyItsClosure() {
        func bytes<Value>(_ value: Value) -> [UInt8] { withUnsafeBytes(of: value) { Array($0) } }
        let pages = Pages<Int, Text> { Text("\($0)") }
        #expect(bytes(pages[1]) == bytes(pages[1]))
        #expect(bytes(pages[1]) != bytes(pages[2]))
        #expect(MemoryLayout<Pushed<Text>>.size == 2 * MemoryLayout<Int>.size)
    }
}

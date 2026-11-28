//
//  StopAgendaVotesTests.swift
//  ClearlistTests
//
//  The stop screen's vote rules (M9c §A6; `StopAgendaVotes`, ViewsStopAgendaView.swift): when a stop's Idea cards carry
//  votes, when the board reads "most votes first", and when the screen asks the store for the stop's votes. Each condition
//  on its own, which the UI tests can't reach: the Archive only shows archived trips, so an archived trip's (read-only)
//  screen never has a live root there, and every seed has votes on a live idea. Android: `TripStateVotesTest`,
//  `TripVotesScreenTest` (testAnArchivedTripShowsNoVoteButton, testVotesOnlyOnACrossedOutIdeaDoNotSortTheBoard).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A trip with one stop and three ideas, over a store whose server has votes (`VoteDevice`: no network).
@MainActor
private final class Board {
    let device = VoteDevice()
    let container: ModelContainer
    let context: ModelContext
    let root: ClearList
    let stop: ClearList
    let ideas: [ListItem]
    var lists: [ClearList] { [root, stop] }

    init(shared: Bool = true) throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let root = ClearList(name: "Italy", emoji: "🧭")
        root.layout = TripLayout.itinerary
        root.isSharedRemotely = shared
        root.shareRole = shared ? "editor" : nil
        context.insert(root)
        let stop = ClearList(name: "Rome", emoji: "🧭")
        stop.layout = TripLayout.itinerary
        stop.parentListID = root.id
        stop.rootListID = root.id
        stop.fileUnderTrip()
        TripTreeEdits.inheritSharing(stop, from: root)
        context.insert(stop)
        let ideas = ["Colosseum", "Trevi", "Old idea"].enumerated().map { index, name -> ListItem in
            let item = ListItem(name: name)
            item.sortOrder = index
            context.insert(item)
            item.list = stop
            return item
        }
        try context.save()
        self.container = container
        self.context = context
        self.root = root
        self.stop = stop
        self.ideas = ideas
    }

    /// Other people's votes on the stop's ideas (by index), pulled as the stop's screen would.
    func votes(_ counts: [Int: Int]) async {
        await device.start()
        for (index, count) in counts {
            for user in 0..<count {
                device.server.put(item: ideas[index].id, list: stop.id, user: "00000000-0000-4000-8000-0000000000b\(user)", voted: true)
            }
        }
        await device.votes.refresh(listIDs: [stop.id])
    }

    func shows(readOnly: Bool = false) -> Bool {
        StopAgendaVotes.shows(node: stop, lists: lists, readOnly: readOnly, votes: device.votes)
    }

    func byVotes(_ showsVotes: Bool = true) -> Bool {
        StopAgendaVotes.byVotes(showsVotes, ideas: TripPlanEdits.ideas(of: stop, days: []), node: stop, votes: device.votes)
    }

    func remove() { device.remove() }
}

@MainActor
@Suite(.serialized) struct StopAgendaVotesTests {
    @Test func aSharedTripsStopShowsVotesToEveryMember() async throws {
        let board = try Board()
        defer { board.remove() }
        await board.votes([1: 2])
        for role in ["owner", "editor", "viewer"] {
            board.device.role = role
            #expect(board.shows(), "\(role)")
        }
    }

    @Test func anArchivedTripShowsNoVoteButton() async throws {
        // An archived trip's screens are read-only (ArchivedListDetailView); the root stays live here, so only the screen's
        // own guard can turn the votes off.
        let board = try Board()
        defer { board.remove() }
        await board.votes([1: 2])
        #expect(board.shows())
        #expect(!board.shows(readOnly: true))
        #expect(!StopAgendaVotes.opens(node: board.stop, lists: board.lists, readOnly: true), "An archived trip pulls no votes")
    }

    @Test func anArchivedRootShowsNoVoteButton() async throws {
        let board = try Board()
        defer { board.remove() }
        await board.votes([1: 2])
        board.root.isArchived = true
        #expect(!board.shows())
    }

    @Test func aPersonalTripShowsNoVotesEvenWhenTheStoreHoldsSome() async throws {
        let board = try Board(shared: false)
        defer { board.remove() }
        await board.votes([1: 2])
        #expect(board.device.votes.showsVotes(listID: board.stop.id), "The store would show them (its role is faked)")
        #expect(!board.shows())
        #expect(!StopAgendaVotes.opens(node: board.stop, lists: board.lists, readOnly: false), "Nothing to pull for a personal trip")
    }

    @Test func noVotesWhereTheStoreDoesNotShowThem() async throws {
        let board = try Board()
        defer { board.remove() }
        await board.votes([1: 2])
        board.device.role = "revoked"
        #expect(!board.shows(), "A revoked member")
        board.device.role = "editor"
        #expect(!StopAgendaVotes.shows(node: board.stop, lists: [board.stop], readOnly: false, votes: board.device.votes),
                "A stop whose trip isn't on the device")
        let old = try Board()
        defer { old.remove() }
        old.device.server.hasVotes = false
        await old.votes([:])
        #expect(!old.shows(), "A server without votes")
    }

    @Test func votesOnlyOnACrossedOutIdeaDoNotSortTheBoard() async throws {
        let board = try Board()
        defer { board.remove() }
        await board.votes([2: 3])
        board.ideas[2].crossedOutAt = Date()
        #expect(!board.byVotes(), "A crossed-out idea weighs nothing, so the board keeps its order")
        board.ideas[2].crossedOutAt = nil
        #expect(board.byVotes())
        #expect(!board.byVotes(false), "No votes shown, no \"most votes first\"")
    }

    @Test func theStopOpensItsVotesOnlyOnASharedTripsLiveScreen() async throws {
        let board = try Board()
        defer { board.remove() }
        #expect(StopAgendaVotes.opens(node: board.stop, lists: board.lists, readOnly: false))
        #expect(!StopAgendaVotes.opens(node: board.stop, lists: board.lists, readOnly: true))
        board.root.isSharedRemotely = false
        #expect(!StopAgendaVotes.opens(node: board.stop, lists: board.lists, readOnly: false))
    }
}

//
//  DeepLinkRouteTests.swift
//  ClearlistTests
//
//  The widget deep links (docs/widgets/DESIGN.md W21): every URL, its parameters, the unknown-id fallback, the request a
//  link leaves for the list it opens, and where `clearlist://directions` goes. Android's `AppLinkRouter` tests read the
//  same table. No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let listID = "00000000-0000-4000-a000-0000000000a1"
private let tripID = "00000000-0000-4000-a000-0000000000b2"
private let planID = "00000000-0000-4000-a000-0000000000c3"

private func route(_ text: String) -> DeepLinkRoute? { URL(string: text).flatMap(DeepLinkRoute.parse) }

@Suite struct DeepLinkRouteTests {
    @Test func everyRouteParses() {
        #expect(route("clearlist://add?list=\(listID)") == .add(list: listID))
        #expect(route("clearlist://shop?list=\(listID)") == .shop(list: listID))
        #expect(route("clearlist://review?list=\(listID)") == .review(list: listID))
        #expect(route("clearlist://group?id=\(listID)") == .group(id: listID))
        #expect(route("clearlist://scan") == .scan)
        #expect(route("clearlist://inbox") == .inbox)
        #expect(route("clearlist://directions?trip=\(tripID)&plan=\(planID)") == .directions(trip: tripID, plan: planID))
    }

    @Test func idsComeBackLowercaseAndAnyParameterOrderWorks() {
        #expect(route("clearlist://add?list=\(listID.uppercased())") == .add(list: listID))
        #expect(route("clearlist://directions?plan=\(planID)&trip=\(tripID)&extra=1") == .directions(trip: tripID, plan: planID))
        #expect(route("CLEARLIST://ADD?list=\(listID)") == .add(list: listID))
    }

    @Test func aLinkWithoutItsParameterOrWithAnIdThatIsNotAUUIDIsNotARoute() {
        for text in ["clearlist://add", "clearlist://add?list=", "clearlist://add?list=groceries", "clearlist://shop?id=\(listID)",
                     "clearlist://review?list=12345", "clearlist://group?list=\(listID)", "clearlist://directions?trip=\(tripID)",
                     "clearlist://directions?plan=\(planID)", "clearlist://directions?trip=x&plan=y"] {
            #expect(route(text) == nil, "\(text)")
        }
    }

    @Test func otherSchemesAndHostsAreLeftToTheirOwnHandlers() {
        #expect(route("https://clearlist.app/add?list=\(listID)") == nil)
        #expect(route("clearlist://list?id=\(listID)") == nil)
        #expect(route("clearlist://additems?listId=\(listID)&items=a") == nil)
        #expect(route("clearlist://recipe?code=ABC") == nil)
        #expect(route("clearlist://unknown") == nil)
        #expect(route("clearlist://") == nil)
    }

    @Test func aRouteBuildsTheURLTheWidgetsLinkTo() throws {
        let routes: [DeepLinkRoute] = [.add(list: listID), .shop(list: listID), .review(list: listID), .group(id: listID), .scan, .inbox,
                                       .directions(trip: tripID, plan: planID)]
        for value in routes { #expect(DeepLinkRoute.parse(try #require(value.url)) == value, "\(value)") }
        #expect(DeepLinkRoute.add(list: listID).url?.absoluteString == "clearlist://add?list=\(listID)")
    }
}

// MARK: - What a link asks of the list it opens

@Suite(.serialized) struct ListOpenActionTests {
    private func defaults() throws -> UserDefaults {
        let suite = "DeepLinkRouteTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    @Test func aRequestIsHandedToTheListThatOpensAndConsumedOnce() throws {
        let defaults = try defaults()
        let list = UUID(uuidString: listID)!
        ListOpenAction.request(.add, in: defaults)
        #expect(defaults.string(forKey: ListOpenAction.requestKey) == "add")
        ListOpenAction.handOff(listID: list, in: defaults)
        #expect(defaults.string(forKey: ListOpenAction.requestKey) == nil)
        #expect(ListOpenAction.consume(for: UUID(), in: defaults) == nil, "another list leaves it alone")
        #expect(ListOpenAction.consume(for: list, in: defaults) == .add)
        #expect(ListOpenAction.consume(for: list, in: defaults) == nil, "once")
    }

    @Test func eachActionRoundTripsAndAnUnknownOneIsDropped() throws {
        let defaults = try defaults()
        let list = UUID(uuidString: listID)!
        for action in [ListOpenAction.add, .shop, .review] {
            ListOpenAction.request(action, in: defaults)
            ListOpenAction.handOff(listID: list, in: defaults)
            #expect(ListOpenAction.consume(for: list, in: defaults) == action)
        }
        defaults.set("delete-everything", forKey: ListOpenAction.requestKey)
        ListOpenAction.handOff(listID: list, in: defaults)
        #expect(ListOpenAction.consume(for: list, in: defaults) == nil)
        #expect(defaults.string(forKey: ListOpenAction.requestKey) == nil)
    }

    @Test func aHandOffWithNoRequestAttachesNothing() throws {
        let defaults = try defaults()
        ListOpenAction.handOff(listID: UUID(), in: defaults)
        #expect(defaults.string(forKey: ListOpenAction.handedKey) == nil)
    }

    @Test func clearingEndsAWaitingRequest() throws {
        let defaults = try defaults()
        let list = UUID(uuidString: listID)!
        ListOpenAction.request(.shop, in: defaults)
        ListOpenAction.handOff(listID: list, in: defaults)
        ListOpenAction.request(.review, in: defaults)
        ListOpenAction.clear(in: defaults)
        #expect(ListOpenAction.consume(for: list, in: defaults) == nil)
        #expect(defaults.string(forKey: ListOpenAction.requestKey) == nil)
    }

    @Test func theControlsKeysAreTheOnesTheDesignNames() {
        #expect(ListOpenAction.requestKey == "clearlist.openListAction")
        #expect(ListOpenAction.scannerKey == "clearlist.openReceiptScanner")
    }
}

// MARK: - Directions

@MainActor
@Suite struct DirectionsLinkTests {
    private func store() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(for: ClearList.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, ModelContext(container))
    }

    private func makeTrip(in context: ModelContext, archived: Bool = false) -> (trip: ClearList, stop: ClearList) {
        let trip = ClearList(name: "Lisbon", isArchived: archived)
        trip.id = UUID(uuidString: tripID)!
        trip.layout = TripLayout.itinerary
        let stop = ClearList(name: "Day trip")
        stop.parentListID = trip.id
        stop.rootListID = trip.id
        context.insert(trip)
        context.insert(stop)
        return (trip, stop)
    }

    private func plan(in stop: ClearList, context: ModelContext, withPlace: Bool) -> ListItem {
        let item = ListItem(name: "Tower")
        item.id = UUID(uuidString: planID)!
        item.list = stop
        item.dayDate = "2026-12-19"
        if withPlace { item.place = Place(name: "Torre de Belém", latitude: 38.6916, longitude: -9.2160) }
        context.insert(item)
        return item
    }

    @Test func aPlanWithAPlaceOpensAppleMapsWalking() throws {
        let (container, context) = try store()
        _ = container
        let (_, stop) = makeTrip(in: context)
        _ = plan(in: stop, context: context, withPlace: true)
        let target = ContentView.directionsTarget(trip: tripID, plan: planID, in: context, accountScope: "acct")
        let expected = DayMap.appleMaps(to: TravelPoint(lat: 38.6916, lng: -9.2160), mode: .walk)
        #expect(target == .maps(try #require(expected)))
        #expect(expected?.absoluteString.hasPrefix("https://maps.apple.com/?daddr=38.691600,-9.216000") == true)
    }

    @Test func aPlanWithoutAPlaceOpensTheTripsDay() throws {
        let (container, context) = try store()
        _ = container
        let (_, stop) = makeTrip(in: context)
        _ = plan(in: stop, context: context, withPlace: false)
        let target = ContentView.directionsTarget(trip: tripID, plan: planID, in: context, accountScope: "acct")
        #expect(target == .day(trip: tripID, stop: stop.id.uuidString.lowercased(), day: "2026-12-19"))
    }

    @Test func anUnknownPlanOpensTheTripAndAnUnknownTripOpensHome() throws {
        let (container, context) = try store()
        _ = container
        _ = makeTrip(in: context)
        #expect(ContentView.directionsTarget(trip: tripID, plan: planID, in: context, accountScope: "acct")
                == .day(trip: tripID, stop: tripID, day: nil))
        #expect(ContentView.directionsTarget(trip: "00000000-0000-4000-a000-0000000000ff", plan: planID, in: context, accountScope: "acct") == .none)
    }

    @Test func aPlanOfAnotherTripDoesNotLeakItsPlace() throws {
        let (container, context) = try store()
        _ = container
        let other = ClearList(name: "Other")
        other.layout = TripLayout.itinerary
        context.insert(other)
        let (_, _) = makeTrip(in: context)
        _ = plan(in: other, context: context, withPlace: true)
        let target = ContentView.directionsTarget(trip: tripID, plan: planID, in: context, accountScope: "acct")
        #expect(target == .day(trip: tripID, stop: tripID, day: nil))
    }

    @Test func anArchivedTripOpensHome() throws {
        let (container, context) = try store()
        _ = container
        let (_, stop) = makeTrip(in: context, archived: true)
        _ = plan(in: stop, context: context, withPlace: true)
        #expect(ContentView.directionsTarget(trip: tripID, plan: planID, in: context, accountScope: "acct") == .none)
    }

    @Test func aGroupRequestOpensOnlyAVisibleGroup() throws {
        let (container, context) = try store()
        _ = container
        let group = ClearList(name: "Holiday")
        group.layout = GroupLayout.group
        context.insert(group)
        #expect(HomeView.requestedList(group.id.uuidString.lowercased(), in: context)?.id == group.id)
        #expect(HomeView.requestedList(UUID().uuidString, in: context) == nil)
    }
}

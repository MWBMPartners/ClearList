//
//  TripAISurfacesTests.swift
//  ClearlistTests
//
//  AI trips I4: suggestions are drafts, and a draft is not a plan. With the trip's cached AI state full of `suggested`
//  drafts and of `accepted` ones nobody has applied yet, the companion surfaces (calendar export, Now and next, leave
//  reminders, the widget and Live Activity snapshots, the Watch payload) must produce exactly what they produce with no
//  state at all; once `TripAILocalApply` has made a plan of an accepted draft, every surface shows it like any plan.
//  Android ports these as `TripAiSurfacesTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let london = TimeZone(identifier: "Europe/London")!
private let british = Locale(identifier: "en_GB")
private let day1 = "2026-06-02"
private let day2 = "2026-06-03"
private let tripID = UUID(uuidString: "00000000-0000-4000-a000-0000000000e1")!
private let me = UUID(uuidString: "00000000-0000-4000-8000-0000000000ee")!
private let exportedAt = Date(timeIntervalSince1970: 1_794_564_000)

private func instant(_ day: String, _ minute: Int) -> Date { TripTime.instant(day: day, minute: minute, zone: london)! }

/// A personal trip: a root with one London stop of two days and two timed plans of the person's own on the first.
@MainActor
private struct Trip {
    let container: ModelContainer
    let context: ModelContext
    let root: ClearList
    let stop: ClearList
    var lists: [ClearList] { [root, stop] }

    init() throws {
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        root = ClearList(id: tripID, name: "Spring tour", emoji: "🧭", listType: .general, accentColorHex: "#2DD4BF")
        root.layout = TripLayout.itinerary
        root.backupAccountScope = "acct"
        root.eventDate = TripTime.noon(day: day1, zone: london)
        root.eventEndDate = TripTime.noon(day: day2, zone: london)
        context.insert(root)
        let place = Place(name: "London", address: "England", latitude: 51.5074, longitude: -0.1278, appleMapsID: nil,
                          timeZoneID: "Europe/London")
        stop = TripTreeEdits.addStop(named: "London", place: place, firstDay: day1, lastDay: day2, under: root, lists: [root],
                                     in: context)!
        plan("Museum", minute: 600)
        plan("Lunch", minute: 840)
    }

    @discardableResult
    func plan(_ name: String, minute: Int, day: String = day1) -> ListItem {
        let item = ListItem(name: name, emoji: "", category: .other, sortOrder: stop.items.count)
        item.dayDate = day
        item.startAt = instant(day, minute)
        item.durationMinutes = 60
        context.insert(item)
        stop.items.append(item)
        return item
    }
}

/// Everything the companion surfaces make of one trip.
private struct Surfaces: Equatable {
    var tripCalendar: String?
    var dayCalendar: String?
    var nowNext: [NowNextPlan]
    var leaveNotices: [LeaveNotices.Notice]
    var widgetEntries: [NowNextEntry]
    var activity: NowNextActivityPlanner.Target?
    var widgetLists: [WidgetListSnapshot]
    /// The payload as the Watch decodes it (the bytes' key order isn't stable from one encoding to the next).
    var watchPayload: [WidgetListSnapshot]?

    static let now = TripTime.epoch(instant(day1, 480))

    @MainActor
    static func of(_ trip: Trip) -> Surfaces {
        let snapshot = TripCalendarExport.snapshot(root: trip.root, lists: trip.lists, now: exportedAt)
        let provider = NoETA()
        let store = TravelETAStore(provider: provider, cache: TravelCache(directory: nil))
        let collected = NowNextCollector.collect(in: trip.context, accountScope: "acct", store: store, myUserID: nil)
        // A travel time on every plan so the leave reminders have something to work from.
        let plans = collected.plans.map { plan -> NowNextPlan in
            var timed = plan
            timed.travelSeconds = 600
            return timed
        }
        let target = NowNext.activityTarget(plans, now: now).flatMap { plan in
            collected.trips[plan.tripID].map { NowNextActivityPlanner.target(plan, trip: $0, locale: british) }
        }
        let widgetLists = ContentView.widgetSnapshots(of: trip.lists, accountScope: "acct")
        return Surfaces(
            tripCalendar: TripCalendar.ics(snapshot, scope: .trip),
            dayCalendar: TripCalendar.ics(snapshot, scope: .day(node: trip.stop.id, day: day1)),
            nowNext: plans,
            leaveNotices: LeaveNotices.plan(plans, now: now, fired: [:]),
            widgetEntries: NowNextText.snapshot(plans, trips: collected.trips, now: now, locale: british),
            activity: target,
            widgetLists: widgetLists,
            watchPayload: WatchPayload.encoded(widgetLists).flatMap { try? JSONDecoder().decode([WidgetListSnapshot].self, from: $0) })
    }
}

private final class NoETA: TravelETAProviding, @unchecked Sendable {
    func eta(for request: TravelRequest) async throws -> TravelETA? { nil }
}

private func draft(_ name: String, stop: UUID, minute: Int?, day: String? = day1, status: String = "suggested", item: UUID? = nil) -> TripAISuggestion {
    TripAISuggestion(id: UUID(), listId: stop, name: name, dayDate: day, startAt: minute.map { instant(day ?? day1, $0) },
                     endAt: minute.map { instant(day ?? day1, $0 + 60) }, zone: "Europe/London", status: status, acceptedItemId: item,
                     createdAt: exportedAt)
}

private func state(_ drafts: [TripAISuggestion]) -> TripAIState {
    TripAIState(tripId: tripID, mode: .local, ownerId: me, suggestions: drafts, serverTime: exportedAt)
}

#if DEBUG
/// The real store holding `state` as the trip's cached state (the way a poll or the cache leaves it).
@MainActor
private func store(holding state: TripAIState) -> TripAIStore {
    let session = SupabaseSession(accessToken: "token", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(3600),
                                  userId: me.uuidString.lowercased())
    let manager = SupabaseManager(transport: { _ in throw URLError(.notConnectedToInternet) }, session: session)
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("trip-ai-surfaces-\(UUID().uuidString)")
    let suite = "trip-ai-surfaces-\(UUID().uuidString)"
    let store = TripAIStore(supabase: manager, cacheDirectory: directory, defaults: UserDefaults(suiteName: suite)!,
                            now: { exportedAt }, sleep: { _ in false })
    store.seedForUITests(state, scope: "acct")
    return store
}
#endif

@MainActor
@Suite struct TripAISurfacesTests {
    #if DEBUG
    /// Drafts of every kind, on the surfaces' own day, in between the person's plans, on another day, and untimed.
    @Test func draftsStayOutOfCompanionSurfaces() throws {
        let trip = try Trip()
        let before = Surfaces.of(trip)
        #expect(before.tripCalendar != nil && before.dayCalendar != nil)
        #expect(before.nowNext.count == 2 && before.leaveNotices.count == 2 && before.widgetEntries.count == 2)
        #expect(before.activity != nil && !before.widgetLists.isEmpty && before.watchPayload != nil)

        let drafts = [
            draft("AI Walk in Hyde Park", stop: trip.stop.id, minute: 720),
            draft("AI Tea at Fortnum", stop: trip.stop.id, minute: 960),
            draft("AI Sky Garden", stop: trip.stop.id, minute: 660, day: day2),
            draft("AI Greenwich Idea", stop: trip.stop.id, minute: nil, day: nil),
            // Accepted on the server, the plan not made on this device yet.
            draft("AI Accepted Concert", stop: trip.stop.id, minute: 1_080, status: "accepted", item: UUID()),
            draft("AI Accepted Idea", stop: trip.stop.id, minute: nil, day: nil, status: "accepted", item: UUID()),
            draft("AI Discarded", stop: trip.stop.id, minute: 700, status: "discarded"),
        ]
        let held = store(holding: state(drafts))
        #expect(held.state(for: tripID)?.suggestions.count == drafts.count, "The store holds them all")

        let after = Surfaces.of(trip)
        #expect(after == before)
        #expect(after.tripCalendar == before.tripCalendar && after.dayCalendar == before.dayCalendar)
        #expect(after.nowNext == before.nowNext && after.leaveNotices == before.leaveNotices)
        #expect(after.widgetEntries == before.widgetEntries && after.activity == before.activity)
        #expect(after.widgetLists == before.widgetLists)
        #expect(after.watchPayload == before.watchPayload)
        let everything = [after.tripCalendar, after.dayCalendar].compactMap { $0 } + after.nowNext.map(\.name)
            + after.widgetEntries.map(\.planName) + after.widgetLists.flatMap { $0.items.map(\.name) }
        for text in everything { #expect(!text.contains("AI ")) }
        #expect(trip.stop.items.count == 2, "Holding a state never makes a plan")

        // A draft that is applied on a trip that is not a local one still isn't a plan: only a local trip's accepted
        // drafts are ever inserted.
        var ledger: Set<String> = []
        var shared = state(drafts)
        shared.mode = .shared
        #expect(try TripAILocalApply.apply(shared, lists: trip.lists, context: trip.context, ledger: &ledger).isEmpty)
        let again = Surfaces.of(trip)
        #expect(again.tripCalendar == before.tripCalendar && again.dayCalendar == before.dayCalendar)
        #expect(again.nowNext == before.nowNext && again.leaveNotices == before.leaveNotices)
        #expect(again.widgetEntries == before.widgetEntries && again.activity == before.activity)
        #expect(again.widgetLists == before.widgetLists)
        #expect(again.watchPayload == before.watchPayload)
        #expect(again == before)

        // Applying a local state inserts the accepted ones only, never a suggested or discarded one.
        let added = try TripAILocalApply.apply(state(drafts), lists: trip.lists, context: trip.context, ledger: &ledger)
        #expect(Set(added.map(\.name)) == ["AI Accepted Concert", "AI Accepted Idea"])
        withExtendedLifetime(held) {}
    }

    @Test func acceptedPlanJoinsTheSurfacesLikeAnyPlan() throws {
        let trip = try Trip()
        let before = Surfaces.of(trip)
        let itemID = UUID()
        let accepted = draft("AI Walk in Hyde Park", stop: trip.stop.id, minute: 720, status: "accepted", item: itemID)
        let suggested = draft("AI Never Accepted", stop: trip.stop.id, minute: 780)
        var ledger: Set<String> = []
        let added = try TripAILocalApply.apply(state([accepted, suggested]), lists: trip.lists, context: trip.context, ledger: &ledger)
        #expect(added.map(\.id) == [itemID])

        let after = Surfaces.of(trip)
        let id = itemID.uuidString.lowercased()
        #expect(after != before)
        #expect(after.tripCalendar?.contains("SUMMARY:AI Walk in Hyde Park") == true)
        #expect(after.dayCalendar?.contains("SUMMARY:AI Walk in Hyde Park") == true)
        #expect(after.tripCalendar?.contains("AI Never Accepted") == false)
        let walk = try #require(after.nowNext.first { $0.id == id })
        #expect(walk.name == "AI Walk in Hyde Park" && walk.start == TripTime.epoch(instant(day1, 720)) && walk.zoneID == "Europe/London")
        #expect(walk.stopID == trip.stop.id.uuidString.lowercased() && walk.tripID == tripID.uuidString.lowercased())
        #expect(after.nowNext.count == 3 && after.leaveNotices.contains { $0.plan.id == id })
        #expect(after.widgetEntries.map(\.planID) == after.nowNext.sorted { ($0.start, $0.id) < ($1.start, $1.id) }.map(\.id))
        #expect(after.widgetLists.first { $0.id == trip.stop.id.uuidString }?.items.map(\.name).contains("AI Walk in Hyde Park") == true)
        #expect(after.widgetLists.flatMap { $0.items.map(\.name) }.contains("AI Never Accepted") == false)
        #expect(after.watchPayload != nil && after.watchPayload != before.watchPayload)
        // The plan the person's Museum gives the Live Activity is still the next one; the new plan sits between the two.
        #expect(after.activity == before.activity)
        let order = after.widgetEntries.map(\.planName)
        #expect(order == ["Museum", "AI Walk in Hyde Park", "Lunch"])
    }
    #endif
}
